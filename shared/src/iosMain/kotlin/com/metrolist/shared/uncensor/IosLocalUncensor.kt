/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.uncensor

import androidx.compose.runtime.snapshotFlow
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isLive
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.model.isVideoSong
import com.metrolist.shared.network.bodyAsTextLimited
import com.metrolist.shared.network.createHttpClient
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.settings.IosNativeFiles
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.youtube.playback.PlaybackResource
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import platform.AVFoundation.AVMetadataCommonKeyArtist
import platform.AVFoundation.AVMetadataCommonKeyTitle
import platform.AVFoundation.AVMetadataItem
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.commonKey
import platform.AVFoundation.commonMetadata
import platform.AVFoundation.duration
import platform.AVFoundation.stringValue
import platform.CoreMedia.CMTimeGetSeconds
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileSize
import platform.Foundation.NSFileType
import platform.Foundation.NSFileTypeDirectory
import platform.Foundation.NSFileTypeRegular
import platform.Foundation.NSNumber
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.Foundation.NSUserDomainMask
import platform.Foundation.closeFile
import platform.Foundation.create
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.fileHandleForReadingAtPath
import platform.Foundation.fileHandleForWritingAtPath
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.writeToFile
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal object IosLocalUncensor {
    const val PROFILE_ID = "local-uncensor"

    // Only containers iOS AVPlayer decodes directly; other formats would fail playback without fallback.
    // Ogg/Opus are excluded because AVFoundation does not decode Ogg containers; FLAC is supported by AVPlayer.
    val extensions = listOf("mp3", "m4a", "aac", "wav", "flac")
    private val extensionSet = extensions.toSet()
    private const val TAG = "IosLocalUncensor"
    private const val MAX_SCAN_DEPTH = 16
    private const val MAX_SCAN_FILES = 20_000
    private const val MIN_AUDIO_BYTES = 1024L
    private const val MAX_AUDIO_BYTES = 512L * 1024L * 1024L
    private const val MAX_HLS_PLAYLIST_BYTES = 1_000_000
    private const val AUDIO_SNIFF_BYTES = 64

    // 16 source bytes become at most 32 hex characters; with a 180-byte stem and suffixes this stays within 255 bytes.
    private const val MAX_MANAGED_SONG_ID_BYTES = 16
    private val scanInterval = 30.seconds
    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient by lazy { createHttpClient() }

    private val startLock = SynchronizedObject()
    private var startedScope: CoroutineScope? = null
    private val rescanSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val scanCacheLock = SynchronizedObject()
    private val scanCache = mutableMapOf<String, ScanEntry>()
    private val catalogLock = SynchronizedObject()
    private var catalogCache: Pair<String, Map<String, List<UncensorMatcher.Identity>>> = "" to emptyMap()
    private val rulesLock = SynchronizedObject()
    private var rulesCache: Pair<String, Map<String, String?>> = "" to emptyMap()
    private val loudnessLock = SynchronizedObject()
    private var loudnessStore: UncensorLoudnessStore? = null
    private val excludedLock = SynchronizedObject()
    private val excludedSongIds = mutableSetOf<String>()
    private val sessionOriginalLock = SynchronizedObject()
    private val sessionOriginalIds = mutableSetOf<String>()

    internal data class Library(
        val folderLabel: String,
        val byTitle: Map<String, List<UncensorRecording>>,
        val count: Int,
    )

    private data class ScanEntry(
        val stamp: String,
        val name: String,
        val recording: UncensorRecording?,
    )

    private data class Match(
        val path: String,
        val name: String,
        val seconds: Long?,
    )

    private val _library = MutableStateFlow(Library("", emptyMap(), 0))
    val library = _library.asStateFlow()

    private val documentsDirectory: String? by lazy {
        (NSFileManager.defaultManager.URLsForDirectory(NSDocumentDirectory, NSUserDomainMask).firstOrNull() as? NSURL)?.path
    }

    val folderPath: String
        get() = documentsDirectory?.let { "$it/Metrolist Uncensor" }.orEmpty()

    private val loudnessPath: String? by lazy {
        val support =
            NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true)
                .firstOrNull() as? String ?: return@lazy null
        "$support/Metrolist/uncensor-loudness.json"
    }

    fun start(scope: CoroutineScope) {
        val alreadyStarted =
            synchronized(startLock) {
                if (startedScope === scope) {
                    true
                } else {
                    startedScope = scope
                    false
                }
            }
        if (alreadyStarted) return
        scope.coroutineContext[Job]?.invokeOnCompletion {
            synchronized(startLock) {
                if (startedScope === scope) startedScope = null
            }
        }
        runCatching { ensureFolder() }
        UncensorCatalog.start(scope) { error ->
            Logger.w(TAG, "Could not refresh local uncensor catalog", error)
        }
        scope.launch(Dispatchers.IO) {
            snapshotFlow { Settings.shared.localUncensorEnabled }
                .collectLatest { enabled ->
                    _library.value = Library(folderPath, emptyMap(), 0)
                    if (!enabled) return@collectLatest
                    while (currentCoroutineContext().isActive) {
                        try {
                            val scanned = scanAll()
                            _library.value = scanned
                            Logger.d(
                                TAG,
                                "Scanned library folder=${scanned.folderLabel} recordings=${scanned.count} titles=${scanned.byTitle.size}",
                            )
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Logger.w(TAG, "Could not scan local recordings", error)
                        }
                        withTimeoutOrNull(scanInterval) { rescanSignal.first() }
                    }
                }
        }
    }

    fun requestRescan() {
        synchronized(excludedLock) { excludedSongIds.clear() }
        signalRescan()
    }

    private fun signalRescan() {
        rescanSignal.tryEmit(Unit)
    }

    fun exclude(songId: String) {
        synchronized(excludedLock) { excludedSongIds.add(songId) }
    }

    private fun isExcluded(songId: String): Boolean = synchronized(excludedLock) { songId in excludedSongIds }

    fun isSessionOriginal(songId: String): Boolean = synchronized(sessionOriginalLock) { songId in sessionOriginalIds }

    fun setSessionOriginal(
        songId: String,
        original: Boolean,
    ) {
        synchronized(sessionOriginalLock) {
            if (original) sessionOriginalIds.add(songId) else sessionOriginalIds.remove(songId)
        }
    }

    private fun ensureFolder(): String? {
        val path = folderPath
        if (path.isEmpty()) return null
        val fileManager = NSFileManager.defaultManager
        if (fileManager.fileExistsAtPath(path)) return path
        val created =
            runCatching {
                fileManager.createDirectoryAtPath(
                    path,
                    withIntermediateDirectories = true,
                    attributes = null,
                    error = null,
                )
            }.getOrDefault(false)
        return path.takeIf { created }
    }

    private fun scanAll(): Library {
        val folder = ensureFolder() ?: return Library(folderPath, emptyMap(), 0)
        val fileManager = NSFileManager.defaultManager
        val recordings = mutableMapOf<String, UncensorRecording>()
        val seen = mutableSetOf<String>()
        val pending = ArrayDeque<Pair<String, Int>>()
        pending.add(folder to 0)
        var files = 0
        while (pending.isNotEmpty() && files < MAX_SCAN_FILES) {
            val (directory, depth) = pending.removeLast()
            if (depth > MAX_SCAN_DEPTH) continue
            val names = fileManager.contentsOfDirectoryAtPath(directory, error = null)?.filterIsInstance<String>() ?: continue
            for (name in names) {
                if (files >= MAX_SCAN_FILES) break
                if (name.startsWith(".")) continue
                val path = "$directory/$name"
                val attributes = fileManager.attributesOfItemAtPath(path, error = null) ?: continue
                val type = attributes.get(NSFileType) as? String
                if (type == NSFileTypeDirectory) {
                    if (depth < MAX_SCAN_DEPTH) pending.add(path to depth + 1)
                    continue
                }
                if (type != NSFileTypeRegular) continue
                val extension = name.substringAfterLast('.', "").lowercase()
                if (extension !in extensionSet) continue
                val size = (attributes.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L
                if (size < MIN_AUDIO_BYTES) continue
                val modified = modifiedMillis(attributes)
                files++
                if (!seen.add(path)) continue
                val stamp = "$size:$modified"
                val cached = synchronized(scanCacheLock) { scanCache[path]?.takeIf { it.stamp == stamp } }
                val recording =
                    if (cached != null) {
                        cached.recording
                    } else {
                        val tags = readAudioTags(path)
                        UncensorMatcher.recording(path, name, tags).also { recording ->
                            synchronized(scanCacheLock) { scanCache[path] = ScanEntry(stamp, name, recording) }
                        }
                    }
                if (recording != null) recordings[path] = recording
            }
        }
        if (files < MAX_SCAN_FILES) {
            synchronized(scanCacheLock) {
                val gone = scanCache.keys.filterNot { it in seen }
                gone.forEach(scanCache::remove)
            }
        }
        val byTitle = recordings.values.groupBy { it.identity.lookup }
        return Library(folderPath, byTitle, recordings.size)
    }

    private fun modifiedMillis(attributes: Map<Any?, *>): Long =
        ((attributes.get(NSFileModificationDate) as? NSDate)?.timeIntervalSince1970 ?: 0.0)
            .times(1000.0)
            .toLong()

    private fun readAudioTags(path: String): UncensorAudioTags? =
        runCatching {
            val asset = AVURLAsset(uRL = NSURL.fileURLWithPath(path), options = null)
            val seconds =
                CMTimeGetSeconds(asset.duration)
                    .takeIf { it.isFinite() && it > 0.0 }
                    ?.toLong()
            var artist: String? = null
            var title: String? = null
            for (item in asset.commonMetadata.filterIsInstance<AVMetadataItem>()) {
                val value = item.stringValue?.trim()?.takeIf(String::isNotEmpty) ?: continue
                when (item.commonKey) {
                    AVMetadataCommonKeyArtist -> if (artist == null) artist = value
                    AVMetadataCommonKeyTitle -> if (title == null) title = value
                }
            }
            UncensorAudioTags(artist = artist, title = title, seconds = seconds)
                .takeUnless { it.artist == null && it.title == null && it.seconds == null }
        }.getOrNull()

    private fun mimeTypeFromName(name: String): String? =
        when (name.substringAfterLast('.', "").lowercase()) {
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "m4a", "aac" -> "audio/mp4"
            "flac" -> "audio/flac"
            else -> null
        }

    private fun resolveRelative(relativeName: String): String? {
        val name = relativeName.trim()
        if (name.isEmpty() || name.startsWith("/")) return null
        val segments = name.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        val folder = folderPath
        if (folder.isEmpty()) return null
        return "$folder/$name"
    }

    private fun fileAttributes(path: String): Map<Any?, *>? =
        runCatching { NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null) }.getOrNull()

    private fun isAudioFile(
        path: String,
        name: String,
    ): Boolean {
        val extension = name.substringAfterLast('.', "").lowercase()
        if (extension !in extensionSet) return false
        val attributes = fileAttributes(path) ?: return false
        if (attributes.get(NSFileType) != NSFileTypeRegular) return false
        val size = (attributes.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L
        return size >= MIN_AUDIO_BYTES
    }

    private fun fileSize(path: String): Long {
        val attributes = fileAttributes(path) ?: return 0L
        return (attributes.get(NSFileSize) as? NSNumber)?.longLongValue ?: 0L
    }

    fun displayName(key: String): String = if (key.isBlank()) "" else key.trimEnd('/').substringAfterLast('/')

    private fun catalogTracks(text: String): Map<String, List<UncensorMatcher.Identity>> {
        val cached = synchronized(catalogLock) { catalogCache }
        if (cached.first == text) return cached.second
        val parsed = UncensorMatcher.catalog(text)
        return synchronized(catalogLock) {
            val current = catalogCache
            if (current.first == text) {
                current.second
            } else {
                catalogCache = text to parsed
                parsed
            }
        }
    }

    fun listed(song: SongItem): Boolean {
        val tracks = catalogTracks(Settings.shared.localUncensorCatalog)
        val target = UncensorMatcher.song(song)
        return tracks[target.lookup]?.any(target::matches) == true
    }

    private fun parseRulesLocked(raw: String): Map<String, String?> {
        val cached = rulesCache
        if (cached.first == raw) return cached.second
        val parsed: Map<String, String?> =
            runCatching { json.decodeFromString<Map<String, String?>>(raw) }
                .getOrDefault(emptyMap())
        rulesCache = raw to parsed
        return parsed
    }

    fun rules(): Map<String, String?> {
        val raw = Settings.shared.localUncensorRules
        return synchronized(rulesLock) {
            val cached = rulesCache
            if (cached.first == raw) cached.second else parseRulesLocked(raw)
        }
    }

    private fun updateRules(transform: (Map<String, String?>) -> Map<String, String?>?): Boolean =
        synchronized(rulesLock) {
            val current = parseRulesLocked(Settings.shared.localUncensorRules)
            val updated = transform(current) ?: return@synchronized false
            val encoded = json.encodeToString<Map<String, String?>>(updated)
            Settings.shared.localUncensorRules = encoded
            rulesCache = encoded to updated
            true
        }

    fun setRule(
        id: String,
        relativeName: String?,
    ) {
        synchronized(excludedLock) { excludedSongIds.remove(id) }
        setSessionOriginal(id, original = false)
        if (relativeName != null) {
            val path = resolveRelative(relativeName) ?: error("Invalid relative file name")
            require(isAudioFile(path, relativeName)) { "The file is not a readable audio file" }
        }
        updateRules { it + (id to relativeName?.trim()) }
    }

    fun reset(id: String) {
        synchronized(excludedLock) { excludedSongIds.remove(id) }
        updateRules { it - id }
        setSessionOriginal(id, original = false)
    }

    fun supports(song: SongItem): Boolean =
        !song.isLocal && !song.isUploaded && !song.isLive && !song.isPodcast && !song.isVideoSong && !song.id.startsWith("local_")

    private fun matchFor(
        song: SongItem,
        overrides: Map<String, String?>,
    ): Match? {
        if (song.id in overrides) {
            val raw = overrides[song.id] ?: return null
            val name = raw.trim()
            val managed = isManagedRuleName(name, song.id)
            val path = resolveRelative(name)
            if (path != null && (if (managed) isUsableManagedFile(path, name) else isAudioFile(path, name))) {
                return Match(path, displayName(name), null)
            }
            if (!managed) return null
            // A missing or corrupt managed download behaves as an unbound song so automatic matching can continue.
        }
        val local = _library.value
        if (!listed(song)) return null
        val target = UncensorMatcher.song(song)
        val best =
            UncensorMatcher.best(target, song.duration, local.byTitle[target.lookup].orEmpty()) { recording ->
                if (isManagedRuleName(recording.name, song.id)) {
                    isUsableManagedFile(recording.key, recording.name)
                } else {
                    isAudioFile(recording.key, recording.name)
                }
            }
        return best?.let { Match(it.key, it.name, it.seconds) }
    }

    fun hasLocalMatch(song: SongItem): Boolean {
        if (!Settings.shared.localUncensorEnabled || !supports(song)) return false
        return runCatching { matchFor(song, rules()) != null }.getOrDefault(false)
    }

    fun localMatchName(song: SongItem): String? {
        if (!Settings.shared.localUncensorEnabled || !supports(song)) return null
        return runCatching { matchFor(song, rules())?.name }.getOrNull()
    }

    private fun canUseReplacement(song: SongItem): Boolean =
        Settings.shared.localUncensorEnabled &&
            supports(song) &&
            !isExcluded(song.id) &&
            !isSessionOriginal(song.id)

    fun shouldAttemptReplacement(
        song: SongItem,
        allowStream: Boolean,
    ): Boolean {
        if (!canUseReplacement(song)) return false
        val overrides = rules()
        if (runCatching { matchFor(song, overrides) != null }.getOrDefault(false)) return true
        return allowStream && Settings.shared.localUncensorAutoStream &&
            !hasBlockingOverride(song, overrides) && listed(song)
    }

    fun isReplacement(resource: PlaybackResource?): Boolean =
        resource?.profileId == PROFILE_ID || resource?.profileId == SoundCloudStreamResolver.PROFILE_ID

    private fun parseLocalLoudnessIdentity(identity: String?): Pair<Long, Long>? {
        val raw = identity ?: return null
        val separator = raw.indexOf(':')
        if (separator <= 0) return null
        val size = raw.substring(0, separator).toLongOrNull() ?: return null
        val modified = raw.substring(separator + 1).toLongOrNull() ?: return null
        return size to modified
    }

    private fun parseSoundCloudLoudnessIdentity(identity: String?): Long? =
        identity
            ?.takeIf { it.startsWith("track:") }
            ?.removePrefix("track:")
            ?.toLongOrNull()

    private fun loudnessStoreLocked(): UncensorLoudnessStore =
        loudnessStore ?: UncensorLoudnessStore().also { store ->
            store.load(readTextFile(loudnessPath))
            loudnessStore = store
        }

    private fun loudnessFor(
        key: String,
        size: Long,
        modified: Long,
    ): Double? =
        synchronized(loudnessLock) {
            loudnessStoreLocked().get(key, size, modified)
        }

    private fun updateLoudness(update: (UncensorLoudnessStore) -> Boolean): Boolean =
        synchronized(loudnessLock) {
            val store = loudnessStoreLocked()
            if (!update(store)) return@synchronized false
            val path = loudnessPath
            if (path == null) {
                Logger.w(TAG, "Could not persist uncensor loudness cache: no storage path")
                return@synchronized false
            }
            val written = writeTextFile(path, store.serialize())
            if (!written) Logger.w(TAG, "Could not persist uncensor loudness cache")
            written
        }

    suspend fun recordMeasuredLoudness(
        resource: PlaybackResource,
        lufs: Double,
    ) {
        withContext(Dispatchers.IO) {
            when (resource.profileId) {
                PROFILE_ID -> {
                    val (size, modified) = parseLocalLoudnessIdentity(resource.loudnessIdentity) ?: return@withContext
                    val path = NSURL.URLWithString(resource.url)?.path ?: return@withContext
                    updateLoudness { store -> store.put("file:$path", size, modified, lufs) }
                }

                SoundCloudStreamResolver.PROFILE_ID -> {
                    val trackId = parseSoundCloudLoudnessIdentity(resource.loudnessIdentity) ?: return@withContext
                    updateLoudness { store -> store.put("sc:$trackId", 0L, 0L, lufs) }
                }
            }
        }
    }

    private fun localResource(
        song: SongItem,
        match: Match,
    ): PlaybackResource? {
        val url = NSURL.fileURLWithPath(match.path).absoluteString ?: return null
        val attributes = fileAttributes(match.path)
        val size = (attributes?.get(NSFileSize) as? NSNumber)?.longLongValue?.takeIf { it > 0L }
        val modified = attributes?.let(::modifiedMillis) ?: 0L
        val loudness = loudnessFor("file:${match.path}", size ?: 0L, modified)
        val loudnessIdentity = if (size != null && modified > 0L) "$size:$modified" else null
        return PlaybackResource(
            videoId = song.id,
            url = url,
            headers = emptyMap(),
            loudnessDb = null,
            expiresAt = null,
            perceptualLoudnessDb = loudness,
            loudnessIdentity = loudnessIdentity,
            contentLengthBytes = size,
            mimeType = mimeTypeFromName(match.name),
            durationSeconds = match.seconds ?: song.duration,
            clientName = "local",
            profileId = PROFILE_ID,
            requireBoundedRange = false,
            allowPlaybackTrackingFallback = true,
        )
    }

    private fun findMatch(
        song: SongItem,
        overrides: Map<String, String?>,
    ): Match? =
        try {
            matchFor(song, overrides)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }

    suspend fun resource(
        song: SongItem,
        allowStream: Boolean = true,
    ): PlaybackResource? {
        if (!canUseReplacement(song)) return null
        val overrides = rules()
        val match = findMatch(song, overrides)
        if (match != null) {
            if (!canUseReplacement(song)) return null
            Logger.d(TAG, "Using local replacement for ${song.id}: ${match.name}")
            return localResource(song, match)
        }
        if (!allowStream || !Settings.shared.localUncensorAutoStream || hasBlockingOverride(song, overrides) || !listed(song)) {
            return null
        }
        val streamed = SoundCloudStreamResolver.streamResource(song) ?: return null
        // Exclusion, session-original, settings and rules can change while the stream resolves.
        if (!canUseReplacement(song)) return null
        val latestOverrides = rules()
        val latestMatch = findMatch(song, latestOverrides)
        if (latestMatch != null) {
            Logger.d(TAG, "Using local replacement for ${song.id}: ${latestMatch.name}")
            return localResource(song, latestMatch)
        }
        if (hasBlockingOverride(song, latestOverrides) ||
            !Settings.shared.localUncensorAutoStream ||
            !listed(song)
        ) {
            return null
        }
        val trackId = parseSoundCloudLoudnessIdentity(streamed.loudnessIdentity)
        val loudness = trackId?.let { loudnessFor("sc:$it", 0L, 0L) }
        return if (loudness != null) streamed.copy(perceptualLoudnessDb = loudness) else streamed
    }

    suspend fun downloadFromSoundCloud(song: SongItem): Boolean =
        withContext(Dispatchers.IO) {
            val folder = ensureFolder() ?: return@withContext false
            val rulesBefore = rules()
            if (requiresResetBeforeDownload(song.id, song.id in rulesBefore, rulesBefore[song.id])) {
                return@withContext false
            }
            val stem = fileStem(song)
            val managedStem = managedSongStem(stem, song.id)
            existingManagedDownload(song.id, rulesBefore)?.let { existing ->
                synchronized(excludedLock) { excludedSongIds.remove(song.id) }
                Logger.d(TAG, "Reusing managed download for ${song.id}: $existing")
                signalRescan()
                return@withContext true
            }
            val resolved =
                try {
                    SoundCloudStreamResolver.resolve(song)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.w(TAG, "Could not resolve SoundCloud track for ${song.id}", error)
                    null
                } ?: return@withContext false
            val isHls = resolved.isHls || resolved.mimeType.orEmpty().contains("mpegurl", ignoreCase = true)
            val progressiveExtension = soundCloudExtension(resolved.mimeType)
            if (!isHls && progressiveExtension == null) return@withContext false
            val temporaryPath = "$folder/.$stem-${NSUUID().UUIDString}.part"
            val fileManager = NSFileManager.defaultManager
            try {
                fileManager.removeItemAtPath(temporaryPath, error = null)
                check(fileManager.createFileAtPath(temporaryPath, contents = null, attributes = null)) {
                    "Could not create audio file"
                }
                val file = NSFileHandle.fileHandleForWritingAtPath(temporaryPath) ?: error("Could not open audio file")
                val ok =
                    try {
                        if (isHls) {
                            downloadHls(resolved.streamUrl, resolved.headers, file)
                        } else {
                            SoundCloudStreamResolver.downloadProgressive(song) { bytes -> writeChunk(file, bytes) }
                        }
                    } finally {
                        runCatching { file.closeFile() }
                    }
                if (!ok) return@withContext false
                val size = fileSize(temporaryPath)
                check(size in MIN_AUDIO_BYTES..MAX_AUDIO_BYTES) { "Audio download has an invalid size" }
                val extension =
                    checkNotNull(sniffAudioExtension(temporaryPath)) {
                        if (isHls) {
                            "SoundCloud HLS container is not supported"
                        } else {
                            "SoundCloud audio container is not supported"
                        }
                    }
                check(extension in extensionSet) { "Unsupported audio extension" }
                val destination =
                    publishUniqueFile(temporaryPath, folder, managedStem, extension)
                        ?: error("Could not publish audio file")
                val destinationName = destination.substringAfterLast('/')
                if (!isAudioFile(destination, destinationName)) {
                    fileManager.removeItemAtPath(destination, error = null)
                    error("Downloaded audio file is not readable")
                }
                if (!bindDownloadedFile(song.id, destinationName, rulesBefore)) return@withContext false
                synchronized(excludedLock) { excludedSongIds.remove(song.id) }
                signalRescan()
                true
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w(TAG, "SoundCloud download failed for ${song.id}", error)
                false
            } finally {
                if (fileManager.fileExistsAtPath(temporaryPath)) {
                    fileManager.removeItemAtPath(temporaryPath, error = null)
                }
            }
        }

    private fun managedSongStem(
        stem: String,
        songId: String,
    ): String = "$stem [${managedSongTag(songId)}]"

    private fun managedSongTag(songId: String): String {
        val bytes = songId.encodeToByteArray()
        return buildString {
            for (index in 0 until minOf(bytes.size, MAX_MANAGED_SONG_ID_BYTES)) {
                append((bytes[index].toInt() and 0xFF).toString(16).padStart(2, '0'))
            }
        }
    }

    private fun isManagedRuleName(
        relativeName: String?,
        songId: String,
    ): Boolean {
        val name = relativeName?.trim()?.takeIf(String::isNotEmpty) ?: return false
        if ('/' in name) return false
        if (name.substringAfterLast('.', "").lowercase() !in extensionSet) return false
        val base = name.substringBeforeLast('.', "")
        val marker = " [${managedSongTag(songId)}]"
        val markerIndex = base.lastIndexOf(marker)
        if (markerIndex <= 0) return false
        val suffix = base.substring(markerIndex + marker.length)
        if (suffix.isEmpty()) return true
        if (!suffix.startsWith(" (") || !suffix.endsWith(")")) return false
        val digits = suffix.substring(2, suffix.length - 1)
        return digits.isNotEmpty() && digits.all(Char::isDigit)
    }

    private fun isUsableManagedFile(
        path: String,
        name: String,
    ): Boolean {
        if (!isAudioFile(path, name)) return false
        if (fileSize(path) !in MIN_AUDIO_BYTES..MAX_AUDIO_BYTES) return false
        val extension = name.substringAfterLast('.', "").lowercase()
        return sniffAudioExtension(path) == extension
    }

    private fun isMissingManagedRule(
        songId: String,
        raw: String?,
    ): Boolean {
        if (!isManagedRuleName(raw, songId)) return false
        val name = raw?.trim() ?: return true
        val path = resolveRelative(name) ?: return true
        return !isUsableManagedFile(path, name)
    }

    private fun hasBlockingOverride(
        song: SongItem,
        overrides: Map<String, String?>,
    ): Boolean {
        if (song.id !in overrides) return false
        val raw = overrides[song.id] ?: return true
        return !isMissingManagedRule(song.id, raw)
    }

    fun requiresResetBeforeDownload(
        songId: String,
        rulePresent: Boolean,
        relativeName: String?,
    ): Boolean {
        if (!rulePresent) return false
        val name = relativeName ?: return true
        return !isManagedRuleName(name, songId)
    }

    private fun existingManagedDownload(
        songId: String,
        rulesBefore: Map<String, String?>,
    ): String? {
        val name = rulesBefore[songId]?.trim()?.takeIf(String::isNotEmpty) ?: return null
        if (!isManagedRuleName(name, songId)) return null
        val path = resolveRelative(name) ?: return null
        return name.takeIf { isUsableManagedFile(path, name) }
    }

    private fun bindDownloadedFile(
        songId: String,
        fileName: String,
        rulesBefore: Map<String, String?>,
    ): Boolean {
        val previous = rulesBefore[songId]
        if (songId in rulesBefore && !isManagedRuleName(previous, songId)) return false
        return updateRules { current ->
            val unchanged =
                if (songId in rulesBefore) {
                    songId in current && current[songId] == previous
                } else {
                    songId !in current
                }
            if (!unchanged) return@updateRules null
            if (songId in current && !isManagedRuleName(current[songId], songId)) return@updateRules null
            // Preserve manual bindings and exclusions; only a stale managed rule is replaced.
            current + (songId to fileName)
        }
    }

    suspend fun importPickedFile(url: NSURL): String? =
        withContext(Dispatchers.IO) {
            val originalName = url.lastPathComponent ?: return@withContext null
            val extension = originalName.substringAfterLast('.', "").lowercase()
            if (extension !in extensionSet) return@withContext null
            val folder = ensureFolder() ?: return@withContext null
            var temporaryPath: String? = null
            try {
                val copied = IosNativeFiles.copyPickedFile(url, MAX_AUDIO_BYTES)
                temporaryPath = copied
                val size = fileSize(copied)
                if (size < MIN_AUDIO_BYTES || size > MAX_AUDIO_BYTES) return@withContext null
                val stem = sanitizeStem(originalName.substringBeforeLast('.', originalName)).ifBlank { "track" }
                val destination = publishUniqueFile(copied, folder, stem, extension) ?: return@withContext null
                temporaryPath = null
                destination.substringAfterLast('/')
            } finally {
                temporaryPath?.let { NSFileManager.defaultManager.removeItemAtPath(it, error = null) }
            }
        }

    private fun publishUniqueFile(
        sourcePath: String,
        folder: String,
        stem: String,
        extension: String,
    ): String? {
        val fileManager = NSFileManager.defaultManager
        var index = 0
        while (true) {
            val suffix = if (index == 0) "" else " ($index)"
            val destination = "$folder/$stem$suffix.$extension"
            if (!fileManager.fileExistsAtPath(destination)) {
                if (fileManager.moveItemAtPath(sourcePath, toPath = destination, error = null)) return destination
                if (!fileManager.fileExistsAtPath(sourcePath) || !fileManager.fileExistsAtPath(destination)) return null
            }
            index++
        }
    }

    private fun fileStem(song: SongItem): String {
        val artist = (song.canonicalArtists ?: song.artists).joinToString(", ") { it.name.trim() }.trim()
        val title = (song.canonicalTitle ?: song.title).trim()
        val raw = if (artist.isBlank()) title else "$artist - $title"
        return sanitizeStem(raw).ifBlank { "track" }
    }

    private fun sanitizeStem(raw: String): String {
        val cleaned =
            buildString {
                var previousSpace = false
                for (char in raw) {
                    if (char.isISOControl() || char in "<>:\"/\\|?*") {
                        if (!previousSpace && isNotEmpty()) {
                            append(' ')
                            previousSpace = true
                        }
                    } else if (char.isWhitespace()) {
                        if (!previousSpace && isNotEmpty()) {
                            append(' ')
                            previousSpace = true
                        }
                    } else {
                        append(char)
                        previousSpace = false
                    }
                }
            }
        var result = cleaned.trim().trimEnd('.', ' ')
        while (result.encodeToByteArray().size > 180) {
            result = result.dropLast(if (result.length >= 2 && result[result.length - 2].isHighSurrogate()) 2 else 1)
        }
        return result.trimEnd('.', ' ')
    }

    // Conservative HLS support: an unencrypted media playlist or the first master-playlist variant,
    // a single EXT-X-MAP init segment, and shared playlist bounds. The assembled container is sniffed
    // and saved as .mp3, .m4a or .wav; other containers are rejected.
    private suspend fun downloadHls(
        manifestUrl: String,
        headers: Map<String, String>,
        file: NSFileHandle,
    ): Boolean {
        val first = fetchHlsPlaylist(manifestUrl, headers) ?: return false
        if (hasHlsEncryption(first)) return false
        val (effectiveUrl, manifest) =
            if (!first.contains("#EXTINF:") && first.contains("#EXT-X-STREAM-INF")) {
                val variant = firstHlsVariantUrl(first, manifestUrl) ?: return false
                val variantManifest = fetchHlsPlaylist(variant, headers) ?: return false
                if (hasHlsEncryption(variantManifest)) return false
                variant to variantManifest
            } else {
                manifestUrl to first
            }
        if (!manifest.trimStart().startsWith("#EXTM3U")) return false
        var initUrl: String? = null
        for (rawLine in manifest.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("#EXT-X-MAP:", ignoreCase = true)) continue
            if (initUrl != null || line.contains("BYTERANGE=", ignoreCase = true)) return false
            initUrl = extractHlsUriAttribute(line) ?: return false
        }
        val segments =
            try {
                parseHlsPlaylist(effectiveUrl, manifest)
            } catch (_: IllegalArgumentException) {
                return false
            }
        var totalBytes = 0L
        initUrl?.let { init ->
            val written =
                downloadHlsSegment(
                    resolveRelativeUrl(effectiveUrl, init),
                    headers,
                    file,
                    MAX_AUDIO_BYTES - totalBytes,
                )
            if (written <= 0L) return false
            totalBytes += written
        }
        for (segment in segments) {
            currentCoroutineContext().ensureActive()
            if (totalBytes >= MAX_AUDIO_BYTES) return false
            val written = downloadHlsSegment(segment, headers, file, MAX_AUDIO_BYTES - totalBytes)
            if (written <= 0L) return false
            totalBytes += written
        }
        return totalBytes > 0L
    }

    private suspend fun fetchHlsPlaylist(
        url: String,
        headers: Map<String, String>,
    ): String? =
        httpClient
            .prepareGet(url) {
                headers.forEach { (name, value) -> header(name, value) }
            }.execute { response ->
                if (response.status.value !in 200..299) return@execute null
                if (isHtmlContentType(response.headers[HttpHeaders.ContentType])) return@execute null
                response.bodyAsTextLimited(MAX_HLS_PLAYLIST_BYTES)
            }

    private suspend fun downloadHlsSegment(
        url: String,
        headers: Map<String, String>,
        file: NSFileHandle,
        maxBytes: Long,
    ): Long =
        httpClient
            .prepareGet(url) {
                headers.forEach { (name, value) -> header(name, value) }
            }.execute { response ->
                if (response.status.value !in 200..299) return@execute -1L
                val contentType = response.headers[HttpHeaders.ContentType]
                if (isHtmlContentType(contentType)) return@execute -1L
                val declaredLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                if (declaredLength != null && declaredLength > maxBytes) return@execute -1L
                val channel = response.bodyAsChannel()
                var written = 0L
                try {
                    val buffer = ByteArray(64 * 1024)
                    var sniffed = false
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = channel.readAvailable(buffer, 0, buffer.size)
                        if (count < 0) break
                        if (count == 0) continue
                        if (!sniffed) {
                            val firstByte = firstSignificantByte(buffer, count)
                            if (firstByte != null) {
                                if (firstByte == '<'.code || firstByte == '#'.code) return@execute -1L
                                sniffed = true
                            }
                        }
                        written += count
                        if (written > maxBytes) return@execute -1L
                        writeChunk(file, if (count == buffer.size) buffer.copyOf() else buffer.copyOf(count))
                    }
                    if (!validateDownloaded(declaredLength, written, contentType)) return@execute -1L
                    written
                } finally {
                    channel.cancel(null)
                }
            }

    private fun isHtmlContentType(value: String?): Boolean =
        value?.substringBefore(';')?.trim()?.equals("text/html", ignoreCase = true) == true

    private fun firstSignificantByte(
        bytes: ByteArray,
        length: Int,
    ): Int? {
        for (index in 0 until length) {
            val value = bytes[index].toInt() and 0xFF
            if (value == ' '.code || value == '\t'.code || value == '\r'.code || value == '\n'.code) continue
            return value
        }
        return null
    }

    private fun sniffAudioExtension(path: String): String? {
        val file = NSFileHandle.fileHandleForReadingAtPath(path) ?: return null
        val header =
            try {
                val data = file.readDataUpToLength(AUDIO_SNIFF_BYTES.toULong(), error = null)
                data?.let { loaded -> loaded.bytes?.readBytes(loaded.length.toInt()) }
            } finally {
                file.closeFile()
            } ?: return null

        fun ascii(
            offset: Int,
            text: String,
        ): Boolean =
            header.size >= offset + text.length &&
                text.indices.all { header[offset + it] == text[it].code.toByte() }
        if (ascii(0, "ID3")) return "mp3"
        if (ascii(4, "ftyp")) return "m4a"
        if (ascii(0, "RIFF") && ascii(8, "WAVE")) return "wav"
        if (header.size >= 2) {
            val first = header[0].toInt() and 0xFF
            val second = header[1].toInt() and 0xFF
            if (first == 0xFF && (second and 0xE0) == 0xE0) return "mp3"
        }
        return null
    }

    private fun hasHlsEncryption(manifest: String): Boolean =
        manifest.lineSequence().any { it.trim().startsWith("#EXT-X-KEY", ignoreCase = true) }

    private fun firstHlsVariantUrl(
        manifest: String,
        baseUrl: String,
    ): String? {
        val lines = manifest.lineSequence().map(String::trim).toList()
        val index = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
        if (index < 0) return null
        return lines
            .drop(index + 1)
            .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            ?.let { resolveRelativeUrl(baseUrl, it) }
    }

    private fun extractHlsUriAttribute(line: String): String? {
        val start = line.indexOf("URI=\"")
        if (start < 0) return null
        val rest = line.substring(start + 5)
        val end = rest.indexOf('"')
        if (end < 0) return null
        return rest.substring(0, end).takeIf(String::isNotBlank)
    }

    private fun soundCloudExtension(mimeType: String?): String? {
        val mime =
            mimeType
                .orEmpty()
                .substringBefore(';')
                .trim()
                .lowercase()
        return when (mime) {
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/mp4", "audio/aac", "audio/x-m4a" -> "m4a"
            "audio/wav", "audio/x-wav" -> "wav"
            else -> null
        }
    }

    private fun writeChunk(
        file: NSFileHandle,
        bytes: ByteArray,
    ) {
        if (bytes.isEmpty()) return
        val data = bytes.usePinned { pinned -> NSData.create(pinned.addressOf(0), bytes.size.toULong()) }
        check(file.writeData(data, error = null)) { "Could not write audio file" }
    }

    private fun readTextFile(path: String?): String? {
        if (path == null) return null
        return runCatching {
            val data = NSData.dataWithContentsOfFile(path) ?: return@runCatching null
            val length = data.length.toInt()
            if (length == 0) return@runCatching ""
            val bytes = data.bytes?.readBytes(length) ?: return@runCatching null
            bytes.decodeToString()
        }.getOrNull()
    }

    private fun writeTextFile(
        path: String,
        text: String,
    ): Boolean =
        runCatching {
            val directory = path.substringBeforeLast('/')
            val fileManager = NSFileManager.defaultManager
            if (!fileManager.fileExistsAtPath(directory)) {
                check(
                    fileManager.createDirectoryAtPath(
                        directory,
                        withIntermediateDirectories = true,
                        attributes = null,
                        error = null,
                    ),
                )
            }
            val bytes = text.encodeToByteArray()
            if (bytes.isEmpty()) return@runCatching false
            val written =
                bytes.usePinned { pinned ->
                    NSData.create(pinned.addressOf(0), bytes.size.toULong()).writeToFile(path, atomically = true)
                }
            written
        }.getOrDefault(false)
}
