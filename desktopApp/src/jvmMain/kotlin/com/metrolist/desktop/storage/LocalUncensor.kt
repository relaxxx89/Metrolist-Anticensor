/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * Catalog reload model adapted from spicetify-uncensor (MIT, see UncensorMatcher.kt).
 */

package com.metrolist.desktop.storage

import androidx.compose.runtime.snapshotFlow
import com.metrolist.desktop.utils.AppLogger
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isLive
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.model.isVideoSong
import com.metrolist.shared.network.sharedOkHttpClient
import com.metrolist.shared.playback.ffmpeg.LocalAudioTags
import com.metrolist.shared.playback.ffmpeg.measureLocalLoudnessDb
import com.metrolist.shared.playback.ffmpeg.readLocalAudioTags
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.Request
import java.io.File
import java.io.IOException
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
import java.util.LinkedHashMap
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal object LocalUncensor {
    const val PROFILE_ID = "local-uncensor"
    private const val CATALOG_URL = "https://raw.githubusercontent.com/Hazzz895/FckCensorData/main/README.md"
    private const val MAX_CATALOG_BYTES = 5_000_000
    private val headings = Regex("(?m)^## +")
    private val trackLink = Regex("""<a href="https://music\.yandex\.ru/track/\d+">(.*?)</a>""")
    private val artistLink = Regex("""<a href="https://music\.yandex\.ru/artist/\d+">(.*?)</a>""")
    val extensions = listOf("mp3", "flac", "ogg", "opus", "wav", "m4a", "aac", "webm")
    private val extensionSet = extensions.toSet()
    private const val MAX_LOUDNESS_ENTRIES = 128
    private const val MAX_PENDING_MEASUREMENTS = 16
    private const val MAX_MEASURED_SECONDS = 3L * 60 * 60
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
    private val pendingLoudness = mutableSetOf<String>()

    // Measurements run in the application scope handed to start(), never an orphan scope.
    // The mutex (held across the suspending ffmpeg call) allows one active child process;
    // pendingLoudness bounds queued work. A limitedParallelism(1) dispatcher would not:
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
        scope.launch(Dispatchers.IO) {
            snapshotFlow { Settings.shared.localUncensorEnabled }.collectLatest { enabled ->
                if (!enabled) return@collectLatest
                while (true) {
                    val interval =
                        try {
                            refreshCatalog()
                            6.hours
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            AppLogger.warning("LocalUncensor", "Could not refresh the track catalog", error)
                            15.minutes
                        }
                    delay(interval)
                }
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
        putLoudness(
            file.absolutePath,
            LoudnessEntry(
                stamp,
                // A previously measured loudness wins over a tag-less re-read of the same file.
                tags?.perceptualLoudnessDb ?: existing?.loudnessDb,
                tags != null || existing?.hasTags == true,
                // Files over the measurement cap are marked done so neither a
                // scan nor playback ever queues them for measurement.
                existing?.measured == true || (seconds ?: 0L) > MAX_MEASURED_SECONDS,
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

    internal fun parseCatalog(markdown: String): Set<String> {
        val section = headings.split(markdown, limit = 3).getOrNull(1) ?: return emptySet()
        if (!section.contains("</table>")) return emptySet()

        fun text(link: MatchResult): String =
            link.groupValues[1]
                .replace("&amp;", "&")
                .replace('\t', ' ')
                .trim()
        return section
            .splitToSequence("<tr>")
            .drop(1)
            .mapNotNull { row ->
                val title = trackLink.find(row)?.let(::text) ?: return@mapNotNull null
                val artists =
                    artistLink
                        .findAll(row)
                        .map(::text)
                        .filter(String::isNotBlank)
                        .joinToString(";")
                if (title.isBlank() || artists.isEmpty()) null else "$artists\t$title"
            }.toSet()
    }

    @Synchronized
    fun refreshCatalog(force: Boolean = false) {
        val settings = Settings.shared
        val request = Request.Builder().url(CATALOG_URL)
        val etag = settings.localUncensorETag
        if (!force && settings.localUncensorCatalog.isNotEmpty() && etag.isNotBlank()) request.header("If-None-Match", etag)
        sharedOkHttpClient.newCall(request.build()).execute().use { response ->
            if (response.code == 304 && settings.localUncensorCatalog.isNotEmpty()) return
            check(response.isSuccessful)
            val data = response.body.byteStream().readNBytes(MAX_CATALOG_BYTES + 1)
            check(data.size <= MAX_CATALOG_BYTES)
            val catalog = parseCatalog(data.decodeToString())
            check(catalog.isNotEmpty())
            settings.localUncensorCatalog = catalog.sorted().joinToString("\n")
            settings.localUncensorETag = response.header("ETag").orEmpty()
        }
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

    private fun updateRules(transform: (Map<String, String?>) -> Map<String, String?>) {
        // The whole read-modify-write is serialized so concurrent setRule/reset
        // calls cannot overwrite each other's updates.
        synchronized(rulesLock) {
            val updated = transform(parseRulesLocked(Settings.shared.localUncensorRules))
            val encoded = Json.encodeToString(updated)
            Settings.shared.localUncensorRules = encoded
            rulesCache = encoded to updated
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

    private fun matchedFile(
        song: SongItem,
        overrides: Map<String, String?>,
    ): File? {
        if (song.id in overrides) return overrides[song.id]?.let(::File)?.takeIf(::isAudio)
        val local = index.value
        if (local.folder != folder || !listed(song)) return null
        val target = UncensorMatcher.song(song)
        return UncensorMatcher.best(target, song.duration, local.byTitle[target.lookup].orEmpty())
    }

    fun fileFor(song: SongItem): File? {
        if (!Settings.shared.localUncensorEnabled || !supports(song)) return null
        return try {
            matchedFile(song, rules())
        } catch (_: Exception) {
            null
        }
    }

    private fun enqueueMeasurement(
        file: File,
        stamp: FileStamp,
    ) {
        if (!Settings.shared.audioNormalization) return
        val existing = getLoudnessEntry(file, stamp)
        if (existing?.loudnessDb != null || existing?.measured == true) return
        if ((existing?.seconds ?: 0L) > MAX_MEASURED_SECONDS) return
        val key = file.absolutePath
        synchronized(loudnessLock) {
            if (key in pendingLoudness || pendingLoudness.size >= MAX_PENDING_MEASUREMENTS) return
            pendingLoudness.add(key)
        }
        val scope = loudnessScope
        if (scope == null) {
            synchronized(loudnessLock) { pendingLoudness.remove(key) }
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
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
                    if (entry?.loudnessDb != null || entry?.measured == true) return@launch
                }
                if ((entry?.seconds ?: 0L) > MAX_MEASURED_SECONDS) return@launch
                val measuredDb =
                    measureMutex.withLock {
                        // One active ffmpeg child at a time, held across the suspension.
                        measureLocalLoudnessDb(file)
                    }
                if (stampOf(file) == stamp) {
                    val current = getLoudnessEntry(file, stamp)
                    putLoudness(
                        key,
                        LoudnessEntry(
                            stamp,
                            current?.loudnessDb ?: measuredDb,
                            current?.hasTags ?: false,
                            measured = true,
                            current?.seconds,
                        ),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Leave the entry unmeasured so a later play can retry the measurement.
            } finally {
                synchronized(loudnessLock) { pendingLoudness.remove(key) }
            }
        }
    }

    /**
     * Loudness for a replacement file without blocking playback: tag values and completed
     * measurements come from the bounded cache. On a miss (or an unmeasured hit) the current
     * play proceeds unnormalized and tag reading plus measurement run in the background.
     */
    private suspend fun loudnessFor(file: File): Double? {
        val stamp = stampOf(file) ?: return null
        val existing = getLoudnessEntry(file, stamp)
        if (existing == null ||
            (
                existing.loudnessDb == null &&
                    !existing.measured &&
                    (existing.seconds ?: 0L) <= MAX_MEASURED_SECONDS
            )
        ) {
            enqueueMeasurement(file, stamp)
        }
        return existing?.loudnessDb
    }

    private suspend fun localResource(
        song: SongItem,
        file: File,
    ): PlaybackResource =
        localPlaybackResource(
            songId = song.id,
            path = file.absolutePath,
            song = song,
            profileId = PROFILE_ID,
            loudnessDb = null,
            perceptualLoudnessDb = loudnessFor(file),
        )

    fun isReplacement(resource: PlaybackResource): Boolean =
        resource.profileId == PROFILE_ID || resource.profileId == SoundCloudUncensor.PROFILE_ID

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
        if (!Settings.shared.localUncensorAutoStream || song.id in overrides || !listed(song)) return null
        return SoundCloudUncensor.streamResource(song)
    }
}
