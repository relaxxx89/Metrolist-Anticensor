/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * Catalog reload model adapted from spicetify-uncensor (MIT, see UncensorMatcher.kt).
 */

package com.metrolist.desktop.storage

import androidx.compose.runtime.snapshotFlow
import com.metrolist.desktop.utils.AppLogger
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isLive
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.model.isVideoSong
import com.metrolist.shared.playback.ffmpeg.LocalAudioTags
import com.metrolist.shared.playback.ffmpeg.measureLocalLoudnessDb
import com.metrolist.shared.playback.ffmpeg.readLocalAudioTags
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.uncensor.UncensorCatalog
import com.metrolist.shared.uncensor.isIntactManagedUncensorDownload
import com.metrolist.shared.uncensor.isManagedUncensorDownload
import com.metrolist.shared.utils.XdgUtils
import com.metrolist.shared.utils.replaceText
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.koin.mp.KoinPlatform
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

internal object LocalUncensor {
    const val PROFILE_ID = "local-uncensor"
    val extensions = listOf("mp3", "flac", "ogg", "opus", "wav", "m4a", "aac", "webm")
    private val extensionSet = extensions.toSet()
    private const val MAX_LOUDNESS_ENTRIES = 128
    private const val MAX_PENDING_MEASUREMENTS = 16
    private const val MAX_MEASURED_SECONDS = 3L * 60 * 60
    private const val LOUDNESS_PERSIST_INTERVAL_MS = 60_000L
    private const val LOUDNESS_PERSIST_DELTA_DB = 0.1
    private const val MAX_RULES_IMPORT_BYTES = 10L * 1024 * 1024
    private val WATCH_DEBOUNCE = 2.seconds
    private val WATCH_FALLBACK = 30.seconds
    private val defaultFolder by lazy {
        val home = File(System.getProperty("user.home"))
        System.getenv("METROLIST_MUSIC_DIR")?.let(::File)?.normalize()?.takeIf {
            it.isAbsolute && it.parentFile != null && it != home
        } ?: File(home, "Music")
    }
    val folder: File get() =
        Settings.shared.localUncensorFolder
            .takeIf(String::isNotBlank)
            ?.let(::File) ?: defaultFolder
    val downloadDir: File get() = File(folder, "Metrolist Uncensor")

    private data class CachedFile(
        val size: Long,
        val modified: Long,
        val recording: UncensorMatcher.Recording?,
        val loudnessDb: Double?,
        val hasTags: Boolean,
    )

    private data class FileStamp(
        val size: Long,
        val modified: Long,
    )

    private data class LoudnessEntry(
        val stamp: FileStamp,
        val loudnessDb: Double?,
        val hasTags: Boolean,
        val measured: Boolean,
        val seconds: Long? = null,
    )

    private val loudnessLock = Any()
    private val loudnessCache = LinkedHashMap<String, LoudnessEntry>(16, 0.75f, true)
    private val inFlightMeasurements = mutableMapOf<String, Deferred<Double?>>()
    private val stateDir by lazy {
        File(XdgUtils.getXdgStateHome(), "metrolist").also { runCatching { it.mkdirs() } }
    }
    private val loudnessStore by lazy {
        UncensorLoudnessStore(File(stateDir, "uncensor-loudness.json"))
    }
    private val catalogStateFile by lazy { File(stateDir, "uncensor-catalog-state.txt") }
    private val catalogStateLock = Any()
    private val _catalogUpdatedAtMs = MutableStateFlow<Long?>(null)
    val catalogUpdatedAtMs = _catalogUpdatedAtMs.asStateFlow()

    private data class LoudnessPersistState(
        val lufs: Double,
        val persistedAtMs: Long,
    )

    private data class PendingLoudness(
        val key: String,
        val size: Long,
        val modified: Long,
        val lufs: Double,
    )

    private val loudnessPersistLock = Any()
    private val loudnessPersistState = mutableMapOf<String, LoudnessPersistState>()
    private val pendingLoudness = mutableMapOf<String, PendingLoudness>()

    private fun fileLoudnessKey(file: File): String = "file:${file.absolutePath}"

    private fun streamLoudnessKey(trackId: Long): String = "sc:$trackId"

    // Measurements run in the application scope handed to start(), never an orphan scope.
    // The mutex (held across the suspending ffmpeg call) allows one active child process;
    // inFlightMeasurements bounds deduplicated work. A limitedParallelism(1) dispatcher would not:
    // the measurement suspends while its child runs, freeing the lane for the next file.
    private val measureMutex = Mutex()

    @Volatile private var loudnessScope: CoroutineScope? = null

    data class Library(
        val folder: File?,
        val byTitle: Map<String, List<UncensorMatcher.Recording>>,
    ) {
        val count = byTitle.values.sumOf { it.size }
    }

    private val emptyLibrary = Library(null, emptyMap())
    private val index = MutableStateFlow(emptyLibrary)
    val library = index.asStateFlow()

    fun start(scope: CoroutineScope) {
        loudnessScope = scope
        UncensorCatalog.start(scope) { error ->
            AppLogger.warning("LocalUncensor", "Could not refresh the track catalog", error)
        }
        scope.launch(Dispatchers.IO) {
            snapshotFlow { Settings.shared.localUncensorCatalog }.collect { catalogText ->
                updateCatalogUpdatedAt(catalogText)
            }
        }
        scope.launch(Dispatchers.IO) {
            snapshotFlow { if (Settings.shared.localUncensorEnabled) folder else null }.collectLatest { root ->
                index.value = emptyLibrary
                if (root == null || !root.isAbsolute || root.parentFile == null) return@collectLatest
                var previous = emptyMap<File, CachedFile>()
                var watcher = createWatcher(root)
                // Scan immediately, including when watch registration failed, then wait.
                var needsScan = true
                try {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (needsScan) {
                            needsScan = false
                            try {
                                // A missing root scans as empty instead of failing the walk.
                                val next = scan(root, previous)
                                if (next != previous || index.value.folder != root) {
                                    index.value =
                                        Library(root, next.values.mapNotNull { it.recording }.groupBy { it.identity.lookup })
                                }
                                previous = next
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                AppLogger.warning("LocalUncensor", "Could not scan local recordings", error)
                            }
                        }
                        val activeWatcher = watcher
                        if (activeWatcher == null) {
                            // Registration failed (e.g. inotify limits) or the root vanished:
                            // retry registration and rescan on a slow cancellable cadence.
                            delay(WATCH_FALLBACK)
                            watcher = createWatcher(root)
                            needsScan = true
                            continue
                        }
                        try {
                            var relevant = false
                            var recreateWatcher = false

                            fun process(key: WatchKey) {
                                val directory = key.watchable() as? Path
                                for (event in key.pollEvents()) {
                                    when (event.kind()) {
                                        StandardWatchEventKinds.OVERFLOW -> {
                                            recreateWatcher = true
                                        }

                                        else -> {
                                            val name = event.context() as? Path
                                            val path = name?.let { directory?.resolve(it) }
                                            if (event.kind() == StandardWatchEventKinds.ENTRY_CREATE &&
                                                path != null &&
                                                Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) &&
                                                !Files.isSymbolicLink(path)
                                            ) {
                                                if (!registerWatcherTree(path, activeWatcher)) {
                                                    recreateWatcher = true
                                                } else {
                                                    relevant = true
                                                }
                                            } else if (name
                                                    ?.fileName
                                                    ?.toString()
                                                    ?.substringAfterLast('.', "")
                                                    ?.lowercase() in
                                                extensionSet
                                            ) {
                                                // Only audio names can change the index; other
                                                // noise (partial downloads, artwork) must not
                                                // trigger a full walk.
                                                relevant = true
                                            }
                                        }
                                    }
                                }
                                if (!key.reset()) recreateWatcher = true
                            }
                            // Block on the kernel queue until an event; poll is
                            // interruptible via runInterruptible on cancellation.
                            var key: WatchKey? =
                                runInterruptible(Dispatchers.IO) {
                                    activeWatcher.poll(5, TimeUnit.MINUTES)
                                }
                            val timedOut = key == null
                            while (key != null) {
                                process(key)
                                key = activeWatcher.poll()
                            }
                            if (relevant && !recreateWatcher) {
                                // Let a burst or an in-progress write settle instead of
                                // walking once per event, then drain what arrived meanwhile.
                                delay(WATCH_DEBOUNCE)
                                var drained = activeWatcher.poll()
                                while (drained != null) {
                                    process(drained)
                                    drained = activeWatcher.poll()
                                }
                            }
                            if (recreateWatcher) {
                                runCatching { activeWatcher.close() }
                                watcher = createWatcher(root)
                                needsScan = true
                            } else if (relevant || timedOut) {
                                needsScan = true
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: ClosedWatchServiceException) {
                            watcher = null
                            needsScan = true
                        }
                    }
                } finally {
                    runCatching { watcher?.close() }
                }
            }
        }
    }

    private fun createWatcher(root: File): WatchService? {
        if (!Files.isDirectory(root.toPath())) return null
        val watcher =
            try {
                FileSystems.getDefault().newWatchService()
            } catch (_: Exception) {
                return null
            }
        return if (registerWatcherTree(root.toPath(), watcher)) {
            watcher
        } else {
            runCatching { watcher.close() }
            null
        }
    }

    private fun registerWatcherTree(
        start: Path,
        watcher: WatchService,
    ): Boolean =
        try {
            Files.walkFileTree(
                start,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(
                        dir: Path,
                        attrs: BasicFileAttributes,
                    ): FileVisitResult {
                        if (attrs.isSymbolicLink) return FileVisitResult.SKIP_SUBTREE
                        dir.register(
                            watcher,
                            StandardWatchEventKinds.ENTRY_CREATE,
                            StandardWatchEventKinds.ENTRY_DELETE,
                            StandardWatchEventKinds.ENTRY_MODIFY,
                        )
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(
                        file: Path,
                        exc: IOException,
                    ): FileVisitResult = FileVisitResult.CONTINUE
                },
            )
            true
        } catch (_: Exception) {
            false
        }

    private fun stampOf(file: File): FileStamp? =
        try {
            val attrs =
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            FileStamp(attrs.size(), attrs.lastModifiedTime().toMillis())
        } catch (_: Exception) {
            null
        }

    private fun getLoudnessEntry(
        file: File,
        stamp: FileStamp,
    ): LoudnessEntry? =
        synchronized(loudnessLock) {
            loudnessCache[file.absolutePath]?.takeIf { it.stamp == stamp }
        }

    private fun putLoudness(
        key: String,
        entry: LoudnessEntry,
    ) {
        synchronized(loudnessLock) {
            loudnessCache[key] = entry
            while (loudnessCache.size > MAX_LOUDNESS_ENTRIES) {
                // Evict an unmeasured entry first so measured results (and >3h
                // skip markers) survive priming by a large library scan.
                val victim =
                    loudnessCache.entries.firstOrNull { !it.value.measured }?.key
                        ?: loudnessCache.keys.first()
                loudnessCache.remove(victim)
            }
        }
    }

    private fun recordTags(
        file: File,
        stamp: FileStamp,
        tags: LocalAudioTags?,
    ) {
        val existing = getLoudnessEntry(file, stamp)
        val seconds = tags?.seconds ?: existing?.seconds
        tags?.perceptualLoudnessDb?.let { lufs ->
            val key = fileLoudnessKey(file)
            loudnessStore.put(key, stamp.size, stamp.modified, lufs, authoritative = true)
            rememberPersistedLoudness(key, lufs)
        }
        putLoudness(
            file.absolutePath,
            LoudnessEntry(
                stamp,
                // A previously measured loudness wins over a tag-less re-read of the same file.
                tags?.perceptualLoudnessDb ?: existing?.loudnessDb,
                tags != null || existing?.hasTags == true,
                // Tagged loudness and files over the measurement cap are complete so neither a
                // scan nor playback ever queues them for measurement.
                existing?.measured == true || tags?.perceptualLoudnessDb != null || (seconds ?: 0L) > MAX_MEASURED_SECONDS,
                seconds,
            ),
        )
    }

    private suspend fun scan(
        root: File,
        previous: Map<File, CachedFile>,
    ): Map<File, CachedFile> {
        if (!Files.isDirectory(root.toPath())) return emptyMap()
        val context = currentCoroutineContext()
        val next = mutableMapOf<File, CachedFile>()
        Files.walkFileTree(
            root.toPath(),
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(
                    dir: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult = if (attrs.isSymbolicLink) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

                override fun visitFile(
                    path: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    context.ensureActive()
                    if (!attrs.isRegularFile) return FileVisitResult.CONTINUE
                    val file = path.toFile()
                    if (file.extension.lowercase() !in extensionSet || attrs.size() < 1024) {
                        return FileVisitResult.CONTINUE
                    }
                    // One stat per file feeds the size/mtime cache, the loudness cache and the
                    // recording identity instead of re-statting for each check.
                    val stamp = FileStamp(attrs.size(), attrs.lastModifiedTime().toMillis())
                    val cached =
                        previous[file]?.takeIf { it.size == stamp.size && it.modified == stamp.modified }
                    if (cached != null) {
                        // Unchanged files are not re-primed into the loudness cache:
                        // doing so on every scan churns the bounded LRU and evicts
                        // measured entries when the library exceeds its size.
                        next[file] = cached
                        return FileVisitResult.CONTINUE
                    }
                    val tags =
                        try {
                            context.ensureActive()
                            readLocalAudioTags(file)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            null
                        }
                    next[file] =
                        CachedFile(
                            stamp.size,
                            stamp.modified,
                            tags?.let { UncensorMatcher.recording(file, it) },
                            tags?.perceptualLoudnessDb,
                            tags != null,
                        )
                    recordTags(file, stamp, tags)
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(
                    file: Path,
                    exc: IOException,
                ): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        return next
    }

    @Volatile private var catalog = "" to emptyMap<String, List<UncensorMatcher.Identity>>()
    private val catalogLock = Any()

    private fun catalogTracks(text: String): Map<String, List<UncensorMatcher.Identity>> {
        val cached = catalog
        if (cached.first == text) return cached.second
        return synchronized(catalogLock) {
            val current = catalog
            if (current.first == text) {
                current.second
            } else {
                val parsed = text to UncensorMatcher.catalog(text)
                catalog = parsed
                parsed.second
            }
        }
    }

    fun listed(song: SongItem): Boolean {
        val tracks = catalogTracks(Settings.shared.localUncensorCatalog)
        val target = UncensorMatcher.song(song)
        return tracks[target.lookup]?.any(target::matches) == true
    }

    @Volatile private var rulesCache: Pair<String, Map<String, String?>> = "" to emptyMap()
    private val rulesLock = Any()

    // A missing entry means automatic matching. An explicit null disables it for this video ID.
    // The parsed map is cached against the raw setting so playback and UI lookups do not
    // re-deserialize the JSON on every call. Callers of parseRulesLocked hold rulesLock.
    private fun parseRulesLocked(raw: String): Map<String, String?> {
        val cached = rulesCache
        if (cached.first == raw) return cached.second
        val parsed: Map<String, String?> =
            try {
                Json.decodeFromString(raw)
            } catch (_: IllegalArgumentException) {
                emptyMap()
            }
        rulesCache = raw to parsed
        return parsed
    }

    fun rules(): Map<String, String?> {
        val raw = Settings.shared.localUncensorRules
        if (rulesCache.first == raw) return rulesCache.second
        return synchronized(rulesLock) { parseRulesLocked(Settings.shared.localUncensorRules) }
    }

    private fun updateRules(transform: (Map<String, String?>) -> Map<String, String?>): Map<String, String?> {
        // The whole read-modify-write is serialized so concurrent setRule/reset
        // calls cannot overwrite each other's updates.
        return synchronized(rulesLock) {
            val updated = transform(parseRulesLocked(Settings.shared.localUncensorRules))
            val encoded = Json.encodeToString(updated)
            Settings.shared.localUncensorRules = encoded
            rulesCache = encoded to updated
            updated
        }
    }

    private fun hasReadableTags(file: File): Boolean {
        val stamp = stampOf(file) ?: return false
        if (getLoudnessEntry(file, stamp)?.hasTags == true) return true
        if (!isAudio(file)) return false
        val tags =
            try {
                readLocalAudioTags(file)
            } catch (_: Exception) {
                null
            }
        recordTags(file, stamp, tags)
        return tags != null
    }

    fun setRule(
        id: String,
        file: File?,
    ) {
        // Expensive probing stays outside the lock; only the map update is serialized.
        if (file != null) require(isAudio(file) && hasReadableTags(file))
        updateRules { it + (id to file?.absolutePath) }
    }

    fun reset(id: String) {
        updateRules { it - id }
    }

    fun bindDownloadedRecording(
        song: SongItem,
        file: File,
    ): Boolean = bindDownloadedRecordings(listOf(song to file)) > 0

    /**
     * Validates downloaded files and persists automatic bindings in one atomic settings update.
     * Existing manual bindings and exclusions win; stale automatic download bindings can be
     * replaced by a successful new download.
     * Returns how many entries resolve to a usable local file.
     */
    fun bindDownloadedRecordings(entries: List<Pair<SongItem, File>>): Int {
        val candidates = LinkedHashMap<String, String>()
        for ((song, file) in entries) {
            if (!supports(song) || !isUsableDownloadedFile(file)) continue
            if (song.id !in candidates) candidates[song.id] = file.absolutePath
        }
        if (candidates.isEmpty()) return 0
        val updated =
            updateRules { current ->
                val additions =
                    candidates.filter { (songId, path) ->
                        if (songId !in current) {
                            true
                        } else {
                            val existing = current[songId]
                            existing != null && isManagedDownloadRule(songId, existing) && existing != path
                        }
                    }
                if (additions.isEmpty()) current else current + additions
            }
        return candidates.count { (songId, path) ->
            val rule = updated[songId]
            rule != null && (rule == path || isUsableRule(songId, rule))
        }
    }

    fun exportRulesJson(): String = Json.encodeToString(rules())

    /** Replaces every rule with the imported map, validating shape before changing settings. */
    fun importRules(text: String): Int {
        require(text.toByteArray().size <= MAX_RULES_IMPORT_BYTES) { "Rules file is too large" }
        val parsed: Map<String, String?> = Json.decodeFromString(text)
        val validated =
            parsed
                .mapValues { (id, path) ->
                    require(id.isNotBlank()) { "Rule id is blank" }
                    require(path == null || (path.isNotBlank() && File(path).isAbsolute)) {
                        "Rule path must be absolute"
                    }
                    path
                }.filterKeys { it.isNotBlank() }
        updateRules { validated }
        return validated.size
    }

    fun supports(song: SongItem): Boolean =
        !song.isLocal && !song.isUploaded && !song.isLive && !song.isPodcast && !song.isVideoSong && !song.id.startsWith("local_")

    internal fun isAudio(file: File): Boolean {
        if (!file.isAbsolute || file.extension.lowercase() !in extensionSet) return false
        val attrs =
            try {
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: Exception) {
                return false
            }
        return attrs.isRegularFile && attrs.size() >= 1024 && Files.isReadable(file.toPath())
    }

    private fun isUsableDownloadedFile(file: File): Boolean = isAudio(file) && isIntactManagedUncensorDownload(file)

    private fun isUsableRule(
        songId: String,
        path: String,
    ): Boolean {
        val file = File(path)
        if (!isAudio(file)) return false
        return !isManagedDownloadRule(songId, path) || isIntactManagedUncensorDownload(file)
    }

    // A missing automatic download binding behaves like an absent rule; manual overrides and exclusions still block.
    private fun isManagedDownloadRule(
        songId: String,
        raw: String?,
    ): Boolean {
        if (raw == null) return false
        val name = File(raw).name
        return name.isNotBlank() && isManagedUncensorDownload(songId, name)
    }

    private fun hasBlockingOverride(
        songId: String,
        overrides: Map<String, String?>,
    ): Boolean {
        if (songId !in overrides) return false
        val raw = overrides[songId] ?: return true
        return !isManagedDownloadRule(songId, raw)
    }

    private fun matchedFile(
        song: SongItem,
        overrides: Map<String, String?>,
    ): File? {
        if (song.id in overrides) {
            val raw = overrides[song.id] ?: return null
            val file = File(raw)
            if (isUsableRule(song.id, raw)) return file
            if (!isManagedDownloadRule(song.id, raw)) return null
        }
        val local = index.value
        if (local.folder != folder || !listed(song)) return null
        val target = UncensorMatcher.song(song)
        val candidates =
            local.byTitle[target.lookup].orEmpty().filter { recording ->
                !isManagedUncensorDownload(song.id, recording.file.name) ||
                    isIntactManagedUncensorDownload(recording.file)
            }
        return UncensorMatcher.best(target, song.duration, candidates)
    }

    fun fileFor(song: SongItem): File? {
        if (!Settings.shared.localUncensorEnabled || !supports(song)) return null
        return try {
            matchedFile(song, rules())
        } catch (_: Exception) {
            null
        }
    }

    private fun measurementKey(
        file: File,
        stamp: FileStamp,
    ): String = "${fileLoudnessKey(file)}\n${stamp.size}:${stamp.modified}"

    /**
     * One shared measurement per file and stamp, so a foreground await and a background upgrade
     * never run the same work twice. The job owns persisting and seeding its result; callers only
     * read its return value.
     */
    private fun measurementJob(
        file: File,
        stamp: FileStamp,
    ): Deferred<Double?>? {
        val scope = loudnessScope ?: return null
        val key = measurementKey(file, stamp)
        var created: Deferred<Double?>? = null
        val job =
            synchronized(loudnessLock) {
                inFlightMeasurements[key]
                    ?: run {
                        if (inFlightMeasurements.size >= MAX_PENDING_MEASUREMENTS) return null
                        val createdJob = scope.async(Dispatchers.IO, CoroutineStart.LAZY) { measureAndPersistLoudness(file, stamp) }
                        inFlightMeasurements[key] = createdJob
                        createdJob.invokeOnCompletion {
                            synchronized(loudnessLock) {
                                if (inFlightMeasurements[key] === createdJob) inFlightMeasurements.remove(key)
                            }
                        }
                        created = createdJob
                        createdJob
                    }
            }
        created?.start()
        return job
    }

    private suspend fun measureAndPersistLoudness(
        file: File,
        stamp: FileStamp,
    ): Double? {
        var entry = getLoudnessEntry(file, stamp)
        if (entry == null || !entry.hasTags) {
            // Tag probing happens here, in the background, never on playback.
            val tags =
                try {
                    readLocalAudioTags(file)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
            if (tags != null) recordTags(file, stamp, tags)
            entry = getLoudnessEntry(file, stamp)
        }
        if (entry?.measured == true) return entry.loudnessDb
        if ((entry?.seconds ?: 0L) > MAX_MEASURED_SECONDS) return entry?.loudnessDb
        val measuredDb =
            try {
                measureMutex.withLock {
                    // One active ffmpeg child at a time, held across the suspension.
                    measureLocalLoudnessDb(file)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Leave the entry unmeasured so a later play can retry the measurement.
                null
            }
        if (measuredDb == null || stampOf(file) != stamp) return null
        val current = getLoudnessEntry(file, stamp)
        val storedLoudness = current?.loudnessDb?.takeIf { current.measured } ?: measuredDb
        putLoudness(
            file.absolutePath,
            LoudnessEntry(
                stamp,
                storedLoudness,
                current?.hasTags ?: false,
                measured = true,
                current?.seconds,
            ),
        )
        val key = fileLoudnessKey(file)
        loudnessStore.put(key, stamp.size, stamp.modified, storedLoudness, authoritative = true)
        rememberPersistedLoudness(key, storedLoudness)
        return storedLoudness
    }

    private fun enqueueMeasurement(
        file: File,
        stamp: FileStamp,
    ) {
        if (!Settings.shared.audioNormalization) return
        val existing = getLoudnessEntry(file, stamp)
        if (existing?.measured == true) return
        if ((existing?.seconds ?: 0L) > MAX_MEASURED_SECONDS) return
        // The shared job persists and seeds its result when it finishes, even after a foreground timeout.
        measurementJob(file, stamp)
    }

    private fun seedLoudness(
        file: File,
        stamp: FileStamp,
        lufs: Double,
        measured: Boolean,
    ) {
        val existing = getLoudnessEntry(file, stamp)
        putLoudness(
            file.absolutePath,
            LoudnessEntry(
                stamp,
                lufs,
                existing?.hasTags ?: false,
                measured = measured,
                existing?.seconds,
            ),
        )
    }

    /**
     * Loudness for a replacement file. Authoritative persisted measurements and tag values seed the
     * bounded cache immediately. A non-authoritative live estimate is used for this play and upgraded
     * in the background. On a miss the play starts unnormalized while a background measurement runs and
     * applies on the next play; only an already-complete shared measurement can be reused now.
     */
    private suspend fun loudnessFor(
        file: File,
        stamp: FileStamp,
    ): Double? {
        loudnessStore.getEntry(fileLoudnessKey(file), stamp.size, stamp.modified)?.let { stored ->
            seedLoudness(file, stamp, stored.lufs, measured = stored.authoritative)
            if (!stored.authoritative) enqueueMeasurement(file, stamp)
            return stored.lufs
        }
        val existing = getLoudnessEntry(file, stamp)
        if (existing?.measured == true) return existing.loudnessDb
        if ((existing?.seconds ?: 0L) > MAX_MEASURED_SECONDS) return existing?.loudnessDb
        if (existing?.loudnessDb != null) {
            enqueueMeasurement(file, stamp)
            return existing.loudnessDb
        }
        if (Settings.shared.audioNormalization) {
            val job = measurementJob(file, stamp)
            if (job != null && job.isCompleted) {
                val measured =
                    try {
                        job.await()
                    } catch (error: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        null
                    } catch (_: Exception) {
                        null
                    }
                if (measured != null && stampOf(file) == stamp) return measured
            }
        }
        return null
    }

    private fun loudnessFile(url: String): File? =
        runCatching {
            if (url.startsWith("file:", ignoreCase = true)) {
                val uri = URI(url)
                if (!uri.scheme.equals("file", ignoreCase = true) || !uri.authority.isNullOrEmpty()) {
                    null
                } else {
                    File(uri)
                }
            } else {
                File(url)
            }
        }.getOrNull()?.takeIf { it.isAbsolute }

    /** Persists a provisional live-measured loudness non-authoritatively for replacement resources that lack metadata. */
    fun recordMeasuredLoudness(
        resource: PlaybackResource,
        lufs: Double,
    ) {
        when (resource.profileId) {
            PROFILE_ID -> {
                val file = loudnessFile(resource.url) ?: return
                val identity = resource.loudnessIdentity ?: return
                val separator = identity.indexOf(':')
                if (separator <= 0) return
                val size = identity.substring(0, separator).toLongOrNull() ?: return
                val modified = identity.substring(separator + 1).toLongOrNull() ?: return
                val stamp = stampOf(file) ?: return
                if (stamp.size != size || stamp.modified != modified) return
                throttleMeasuredLoudness(fileLoudnessKey(file), stamp.size, stamp.modified, lufs)
            }

            SoundCloudUncensor.PROFILE_ID -> {
                val identity = resource.loudnessIdentity ?: return
                if (!identity.startsWith("track:")) return
                val trackId = identity.removePrefix("track:").toLongOrNull() ?: return
                throttleMeasuredLoudness(streamLoudnessKey(trackId), 0L, 0L, lufs)
            }
        }
    }

    /** Writes pending live loudness estimates, e.g. when playback moves to another track. */
    fun flushPendingLoudness() {
        synchronized(loudnessPersistLock) {
            if (pendingLoudness.isEmpty()) return
            val now = System.currentTimeMillis()
            for (pending in pendingLoudness.values) {
                loudnessStore.put(pending.key, pending.size, pending.modified, pending.lufs)
                loudnessPersistState[pending.key] = LoudnessPersistState(pending.lufs, now)
            }
            pendingLoudness.clear()
        }
    }

    private fun rememberPersistedLoudness(
        key: String,
        lufs: Double,
    ) {
        synchronized(loudnessPersistLock) {
            loudnessPersistState[key] = LoudnessPersistState(lufs, System.currentTimeMillis())
            pendingLoudness.remove(key)
        }
    }

    private fun throttleMeasuredLoudness(
        key: String,
        size: Long,
        modified: Long,
        lufs: Double,
    ) {
        if (!lufs.isFinite() || lufs !in -70.0..0.0) return
        val now = System.currentTimeMillis()
        synchronized(loudnessPersistLock) {
            val previous = loudnessPersistState[key]
            if (previous == null) {
                val stored = loudnessStore.getEntry(key, size, modified)?.lufs
                if (stored != null && abs(stored - lufs) <= LOUDNESS_PERSIST_DELTA_DB) {
                    loudnessPersistState[key] = LoudnessPersistState(stored, now)
                    return
                }
                loudnessStore.put(key, size, modified, lufs)
                loudnessPersistState[key] = LoudnessPersistState(lufs, now)
                return
            }
            if (now - previous.persistedAtMs >= LOUDNESS_PERSIST_INTERVAL_MS ||
                abs(lufs - previous.lufs) > LOUDNESS_PERSIST_DELTA_DB
            ) {
                loudnessStore.put(key, size, modified, lufs)
                loudnessPersistState[key] = LoudnessPersistState(lufs, now)
                pendingLoudness.remove(key)
            } else {
                pendingLoudness[key] = PendingLoudness(key, size, modified, lufs)
            }
        }
    }

    fun streamLoudness(trackId: Long): Double? = loudnessStore.get(streamLoudnessKey(trackId), 0L, 0L)

    private suspend fun localResource(
        song: SongItem,
        file: File,
    ): PlaybackResource {
        val stamp = stampOf(file)
        val resource =
            localPlaybackResource(
                songId = song.id,
                path = file.absolutePath,
                song = song,
                profileId = PROFILE_ID,
                loudnessDb = null,
                perceptualLoudnessDb = stamp?.let { loudnessFor(file, it) },
            )
        return if (stamp != null) resource.copy(loudnessIdentity = "${stamp.size}:${stamp.modified}") else resource
    }

    fun isReplacement(resource: PlaybackResource): Boolean =
        resource.profileId == PROFILE_ID || resource.profileId == SoundCloudUncensor.PROFILE_ID

    fun localFileForResource(resource: PlaybackResource): File? =
        resource
            .takeIf { it.profileId == PROFILE_ID }
            ?.url
            ?.let(::loudnessFile)
            ?.takeIf(::isAudio)

    data class LibraryReport(
        val total: Int,
        val supported: Int,
        val inCatalog: Int,
        val matched: Int,
        val missing: List<SongItem>,
    )

    /**
     * Library songs covered by the catalog and not matched by an indexed file or manual rule.
     * Returns null when the database is unavailable, so callers can fall back to local index stats.
     */
    suspend fun libraryReport(): LibraryReport? =
        withContext(Dispatchers.IO) {
            val database =
                runCatching { KoinPlatform.getKoinOrNull()?.getOrNull<MusicDatabase>() }.getOrNull()
                    ?: return@withContext null
            runCatching {
                val songs =
                    database
                        .dao()
                        .songsByCreateDateAsc()
                        .first()
                        .map { it.toSongItem() }
                val supportedSongs = songs.filter(::supports)
                val songRules = rules()
                val inCatalog = supportedSongs.filter(::listed)
                var matched = 0
                val missing = mutableListOf<SongItem>()
                for (song in inCatalog) {
                    if (matchedFile(song, songRules) != null) {
                        matched++
                    } else if (!hasBlockingOverride(song.id, songRules)) {
                        missing += song
                    }
                }
                LibraryReport(
                    total = songs.size,
                    supported = supportedSongs.size,
                    inCatalog = inCatalog.size,
                    matched = matched,
                    missing = missing,
                )
            }.onFailure { error ->
                AppLogger.warning("LocalUncensor", "Could not read library coverage", error)
            }.getOrNull()
        }

    private fun updateCatalogUpdatedAt(catalogText: String) {
        if (catalogText.isBlank()) return
        val digest = sha256Hex(catalogText)
        synchronized(catalogStateLock) {
            val lines = runCatching { catalogStateFile.readLines() }.getOrNull()
            val savedDigest = lines?.getOrNull(0)
            val savedTime = lines?.getOrNull(1)?.toLongOrNull()
            if (savedDigest == digest && savedTime != null && savedTime > 0) {
                _catalogUpdatedAtMs.value = savedTime
                return
            }
            val now = System.currentTimeMillis()
            runCatching {
                catalogStateFile.parentFile?.mkdirs()
                catalogStateFile.replaceText("$digest\n$now")
            }.onFailure { error ->
                AppLogger.warning("LocalUncensor", "Could not save catalog update time", error)
            }
            _catalogUpdatedAtMs.value = now
        }
    }

    private fun sha256Hex(text: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(text.toByteArray())
            .joinToString("") { byte -> (byte.toInt() and 0xFF).toString(16).padStart(2, '0') }

    suspend fun resource(song: SongItem): PlaybackResource? {
        if (!Settings.shared.localUncensorEnabled || !supports(song)) return null
        val overrides = rules()
        val file =
            try {
                matchedFile(song, overrides)
            } catch (_: Exception) {
                null
            }
        if (file != null) return localResource(song, file)
        if (!Settings.shared.localUncensorAutoStream || hasBlockingOverride(song.id, overrides) || !listed(song)) return null
        val streamed = SoundCloudUncensor.streamResource(song)
        // Settings, rules and local matches can change while network resolution is in flight.
        if (!Settings.shared.localUncensorEnabled || !supports(song)) return null
        val latestOverrides = rules()
        val latestFile =
            try {
                matchedFile(song, latestOverrides)
            } catch (_: Exception) {
                null
            }
        if (latestFile != null) return localResource(song, latestFile)
        if (streamed == null) return null
        if (hasBlockingOverride(song.id, latestOverrides) || !Settings.shared.localUncensorAutoStream || !listed(song)) return null
        return streamed
    }
}
