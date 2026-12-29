/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * Catalog reload model adapted from spicetify-uncensor (MIT, see UncensorMatcher.kt).
 */

package com.metrolist.android.uncensor

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.runtime.snapshotFlow
import androidx.core.net.toUri
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isLive
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.model.isVideoSong
import com.metrolist.shared.network.sharedOkHttpClient
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.Request
import timber.log.Timber
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal object AndroidLocalUncensor {
    const val PROFILE_ID = "local-uncensor"
    private const val CATALOG_URL = "https://raw.githubusercontent.com/Hazzz895/FckCensorData/main/README.md"
    private const val MAX_CATALOG_BYTES = 5_000_000
    private val headings = Regex("(?m)^## +")
    private val trackLink = Regex("""<a href="https://music\.yandex\.ru/track/\d+">(.*?)</a>""")
    private val artistLink = Regex("""<a href="https://music\.yandex\.ru/artist/\d+">(.*?)</a>""")
    val extensions = listOf("mp3", "flac", "ogg", "opus", "wav", "m4a", "aac", "webm")
    private val extensionSet = extensions.toSet()
    private const val MAX_SCAN_DEPTH = 16
    private const val MAX_SCAN_FILES = 20_000
    private val scanInterval = 30.seconds

    private val started = AtomicBoolean(false)

    @Volatile private var appContext: Context? = null
    private val rescanSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    data class Library(
        val folderLabel: String,
        val byTitle: Map<String, List<UncensorMatcher.Recording>>,
    ) {
        val count = byTitle.values.sumOf { it.size }
    }

    private data class ScanEntry(
        val stamp: String,
        val name: String,
        val recording: UncensorMatcher.Recording?,
    )

    private val scanCache = mutableMapOf<String, ScanEntry>()
    private val emptyLibrary = Library("", emptyMap())
    private val _library = MutableStateFlow(emptyLibrary)
    val library = _library.asStateFlow()

    fun start(
        context: Context,
        scope: CoroutineScope,
    ) {
        appContext = context.applicationContext
        if (!started.compareAndSet(false, true)) return
        Timber.tag("AndroidLocalUncensor").d("Starting local uncensor service")
        val app = context.applicationContext
        scope.launch(Dispatchers.IO) {
            snapshotFlow { Settings.shared.localUncensorEnabled }.collectLatest { enabled ->
                if (!enabled) return@collectLatest
                while (true) {
                    val interval =
                        try {
                            refreshCatalog(force = false)
                            Timber.tag("AndroidLocalUncensor").d(
                                "Catalog refreshed: %d songs",
                                Settings.shared.localUncensorCatalog
                                    .lineSequence()
                                    .count { it.isNotBlank() },
                            )
                            6.hours
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Timber.tag("AndroidLocalUncensor").w(error, "Could not refresh local uncensor catalog")
                            15.minutes
                        }
                    delay(interval)
                }
            }
        }
        scope.launch(Dispatchers.IO) {
            snapshotFlow { if (Settings.shared.localUncensorEnabled) Settings.shared.localUncensorFolder else null }
                .collectLatest { folder ->
                    _library.value = emptyLibrary
                    if (folder == null) return@collectLatest
                    while (currentCoroutineContext().isActive) {
                        try {
                            val scanned = scanAll(app, folder)
                            _library.value = scanned
                            Timber.tag("AndroidLocalUncensor").d(
                                "Scanned library folder=%s recordings=%d titles=%d",
                                scanned.folderLabel,
                                scanned.count,
                                scanned.byTitle.size,
                            )
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Timber.tag("AndroidLocalUncensor").w(error, "Could not scan local recordings")
                        }
                        withTimeoutOrNull(scanInterval) { rescanSignal.first() }
                    }
                }
        }
    }

    fun requestRescan() {
        rescanSignal.tryEmit(Unit)
    }

    fun defaultMusicDirectory(context: Context): File =
        context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: File(context.filesDir, "Music")

    fun downloadDirectory(context: Context): File = File(defaultMusicDirectory(context), "Metrolist Uncensor")

    fun folderLabel(
        context: Context,
        folder: String = Settings.shared.localUncensorFolder,
    ): String {
        if (folder.isBlank()) return defaultMusicDirectory(context).absolutePath
        if (!folder.startsWith("content://")) return folder
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(folder.toUri())
            if (docId.contains(":")) docId.substringAfter(':').ifBlank { docId } else docId
        }.getOrDefault(folder)
    }

    fun folderLabel(): String = appContext?.let { folderLabel(it) }.orEmpty()

    private fun scanAll(
        context: Context,
        folder: String,
    ): Library {
        val recordings = mutableMapOf<String, UncensorMatcher.Recording>()
        val seenUris = mutableSetOf<String>()
        val defaultDir = defaultMusicDirectory(context)
        scanFileTree(defaultDir, context, recordings, seenUris)
        if (folder.isNotBlank()) {
            if (folder.startsWith("content://")) {
                scanDocumentTree(context, folder.toUri(), recordings, seenUris)
            } else {
                val file = File(folder)
                if (file.isDirectory) scanFileTree(file, context, recordings, seenUris)
            }
        }
        val byTitle =
            recordings.values
                .groupBy { it.identity.lookup }
        return Library(folderLabel(context, folder), byTitle)
    }

    private fun scanFileTree(
        root: File,
        context: Context,
        recordings: MutableMap<String, UncensorMatcher.Recording>,
        seenUris: MutableSet<String>,
    ) {
        if (!root.isDirectory) return
        val pending = ArrayDeque<Pair<File, Int>>()
        pending.add(root to 0)
        var files = 0
        while (pending.isNotEmpty() && files < MAX_SCAN_FILES) {
            val (dir, depth) = pending.removeLast()
            if (depth > MAX_SCAN_DEPTH) continue
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (file in children) {
                if (files >= MAX_SCAN_FILES) break
                if (file.isDirectory) {
                    pending.add(file to depth + 1)
                    continue
                }
                if (!file.isFile || file.name.startsWith(".")) continue
                val ext = file.extension.lowercase()
                if (ext !in extensionSet || file.length() < 1024) continue
                files++
                val uri = Uri.fromFile(file)
                val key = uri.toString()
                if (!seenUris.add(key)) continue
                val stamp = "${file.length()}:${file.lastModified()}"
                val cached = scanCache[key]?.takeIf { it.stamp == stamp }
                val recording =
                    if (cached != null) {
                        cached.recording
                    } else {
                        val tags = readAudioTags(context, uri, file)
                        UncensorMatcher.recording(uri, file.name, tags).also {
                            scanCache[key] = ScanEntry(stamp, file.name, it)
                        }
                    }
                if (recording != null) recordings[key] = recording
            }
        }
    }

    private fun scanDocumentTree(
        context: Context,
        treeUri: Uri,
        recordings: MutableMap<String, UncensorMatcher.Recording>,
        seenUris: MutableSet<String>,
    ) {
        val rootDocId =
            runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return
        val pending = ArrayDeque<Pair<String, Int>>()
        pending.add(rootDocId to 0)
        val projection =
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            )
        var files = 0
        while (pending.isNotEmpty() && files < MAX_SCAN_FILES) {
            val (parentId, depth) = pending.removeLast()
            if (depth > MAX_SCAN_DEPTH) continue
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
            val cursor =
                try {
                    context.contentResolver.query(childrenUri, projection, null, null, null)
                } catch (_: Exception) {
                    null
                } ?: continue
            cursor.use {
                val idCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modCol = it.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                if (idCol < 0 || nameCol < 0) return
                while (it.moveToNext() && files < MAX_SCAN_FILES) {
                    val docId = it.getString(idCol) ?: continue
                    val name = it.getString(nameCol) ?: continue
                    val mime = if (mimeCol >= 0) it.getString(mimeCol) else null
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        pending.add(docId to depth + 1)
                        continue
                    }
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (ext !in extensionSet) continue
                    val size = if (sizeCol >= 0 && !it.isNull(sizeCol)) it.getLong(sizeCol) else null
                    if (size != null && size < 1024) continue
                    val modified = if (modCol >= 0 && !it.isNull(modCol)) it.getLong(modCol) else 0L
                    files++
                    val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    val key = uri.toString()
                    if (!seenUris.add(key)) continue
                    val stamp = "${size ?: -1}:$modified"
                    val cached = scanCache[key]?.takeIf { it.stamp == stamp }
                    val recording =
                        if (cached != null) {
                            cached.recording
                        } else {
                            val tags = readAudioTags(context, uri, null)
                            UncensorMatcher.recording(uri, name, tags).also {
                                scanCache[key] = ScanEntry(stamp, name, it)
                            }
                        }
                    if (recording != null) recordings[key] = recording
                }
            }
        }
    }

    private fun readAudioTags(
        context: Context,
        uri: Uri,
        file: File?,
    ): AndroidAudioTags? {
        val retriever = MediaMetadataRetriever()
        return try {
            if (file != null) {
                retriever.setDataSource(file.absolutePath)
            } else {
                retriever.setDataSource(context, uri)
            }
            val artist =
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
            val seconds =
                retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.takeIf { it > 0 }
                    ?.div(1000L)
            AndroidAudioTags(artist?.trim()?.takeIf(String::isNotEmpty), title?.trim()?.takeIf(String::isNotEmpty), seconds)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun queryDocumentMeta(
        context: Context,
        uri: Uri,
    ): Triple<String?, Long?, String?> {
        var name: String? = null
        var size: Long? = null
        var mime: String? = null
        runCatching {
            context.contentResolver
                .query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_MIME_TYPE),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        name = cursor.getString(0)?.takeIf(String::isNotBlank)
                        if (!cursor.isNull(1)) size = cursor.getLong(1)
                        mime = cursor.getString(2)?.takeIf(String::isNotBlank)
                    }
                }
        }
        return Triple(name, size, mime)
    }

    fun displayName(
        context: Context,
        uriString: String,
    ): String {
        if (uriString.isBlank()) return ""
        if (!uriString.startsWith("content://")) return File(uriString).name
        val uri = uriString.toUri()
        return queryDocumentMeta(context, uri).first ?: uri.lastPathSegment ?: uriString
    }

    private fun isAudioUri(
        context: Context,
        uri: Uri,
        name: String? = null,
    ): Boolean {
        val resolvedName = name ?: queryDocumentMeta(context, uri).first ?: uri.lastPathSegment ?: return false
        val ext = resolvedName.substringAfterLast('.', "").lowercase()
        if (ext !in extensionSet) return false
        if (uri.scheme == "file") {
            val file = File(uri.path ?: return false)
            return file.isFile && file.length() >= 1024 && file.canRead()
        }
        val meta = queryDocumentMeta(context, uri)
        val size = meta.second
        if (size != null && size < 1024) return false
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { descriptor ->
                descriptor.length < 0 || descriptor.length >= 1024
            } == true
        }.getOrDefault(false)
    }

    private fun mimeTypeFromName(name: String): String? =
        when (name.substringAfterLast('.', "").lowercase()) {
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "ogg" -> "audio/ogg"
            "opus" -> "audio/opus"
            "wav" -> "audio/wav"
            "m4a", "aac" -> "audio/mp4"
            "webm" -> "audio/webm"
            else -> null
        }

    internal fun isAudioFile(file: File): Boolean =
        file.isFile && file.length() >= 1024 && file.canRead() &&
            file.extension.lowercase() in extensionSet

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
        synchronized(rulesLock) {
            val updated = transform(parseRulesLocked(Settings.shared.localUncensorRules))
            val encoded = Json.encodeToString(updated)
            Settings.shared.localUncensorRules = encoded
            rulesCache = encoded to updated
        }
    }

    fun setRule(
        context: Context,
        id: String,
        uri: Uri?,
    ) {
        if (uri != null) require(isAudioUri(context, uri))
        updateRules { it + (id to uri?.toString()) }
    }

    fun reset(id: String) {
        updateRules { it - id }
    }

    fun supports(song: SongItem): Boolean =
        !song.isLocal && !song.isUploaded && !song.isLive && !song.isPodcast && !song.isVideoSong && !song.id.startsWith("local_")

    private data class Match(
        val uri: Uri,
        val name: String,
        val seconds: Long?,
    )

    private fun matchFor(
        context: Context,
        song: SongItem,
        overrides: Map<String, String?>,
    ): Match? {
        if (song.id in overrides) {
            val raw = overrides[song.id] ?: return null
            val uri = raw.toUri()
            val name = queryDocumentMeta(context, uri).first ?: uri.lastPathSegment ?: return null
            if (!isAudioUri(context, uri, name)) return null
            return Match(uri, name, null)
        }
        val local = _library.value
        if (!listed(song)) return null
        val target = UncensorMatcher.song(song)
        val best =
            UncensorMatcher.best(target, song.duration, local.byTitle[target.lookup].orEmpty()) { recording ->
                isAudioUri(context, recording.uri, recording.name)
            }
        return best?.let { Match(it.uri, it.name, it.seconds) }
    }

    fun hasLocalMatch(
        context: Context,
        song: SongItem,
    ): Boolean {
        if (!Settings.shared.localUncensorEnabled || !supports(song)) return false
        return runCatching { matchFor(context, song, rules()) != null }.getOrDefault(false)
    }

    fun shouldAttemptReplacement(
        context: Context,
        song: SongItem,
        allowStream: Boolean,
    ): Boolean {
        if (!Settings.shared.localUncensorEnabled || !supports(song)) return false
        val overrides = rules()
        if (runCatching { matchFor(context, song, overrides) != null }.getOrDefault(false)) return true
        return allowStream && Settings.shared.localUncensorAutoStream &&
            song.id !in overrides && listed(song)
    }

    fun shouldAttemptReplacement(
        song: SongItem,
        allowStream: Boolean,
    ): Boolean = appContext?.let { shouldAttemptReplacement(it, song, allowStream) } ?: false

    fun localMatchName(
        context: Context,
        song: SongItem,
    ): String? {
        if (!Settings.shared.localUncensorEnabled || !supports(song)) return null
        return runCatching { matchFor(context, song, rules())?.name }.getOrNull()
    }

    private fun localResource(
        context: Context,
        song: SongItem,
        match: Match,
    ): PlaybackResource {
        val meta = queryDocumentMeta(context, match.uri)
        val mime =
            context.contentResolver.getType(match.uri)?.takeIf(String::isNotBlank)
                ?: meta.third
                ?: mimeTypeFromName(match.name)
        val size =
            meta.second
                ?: if (match.uri.scheme == "file") File(match.uri.path.orEmpty()).length().takeIf { it > 0 } else null
        return PlaybackResource(
            videoId = song.id,
            url = match.uri.toString(),
            headers = emptyMap(),
            loudnessDb = null,
            expiresAt = null,
            contentLengthBytes = size,
            mimeType = mime,
            durationSeconds = match.seconds ?: song.duration,
            clientName = "local",
            profileId = PROFILE_ID,
            requireBoundedRange = false,
            allowPlaybackTrackingFallback = true,
        )
    }

    fun isReplacement(resource: PlaybackResource?): Boolean =
        resource?.profileId == PROFILE_ID || resource?.profileId == SoundCloudUncensor.PROFILE_ID

    suspend fun resource(
        context: Context,
        song: SongItem,
        allowStream: Boolean = true,
    ): PlaybackResource? {
        if (!Settings.shared.localUncensorEnabled || !supports(song)) return null
        val overrides = rules()
        val match =
            try {
                matchFor(context, song, overrides)
            } catch (_: Exception) {
                null
            }
        if (match != null) {
            Timber.tag("AndroidLocalUncensor").d("Using local replacement for %s: %s", song.id, match.name)
            return localResource(context, song, match)
        }
        if (!allowStream || !Settings.shared.localUncensorAutoStream || song.id in overrides || !listed(song)) {
            Timber.tag("AndroidLocalUncensor").d(
                "No replacement candidate for %s listed=%s allowStream=%s autoStream=%s excluded=%s",
                song.id,
                listed(song),
                allowStream,
                Settings.shared.localUncensorAutoStream,
                song.id in overrides,
            )
            return null
        }
        val streamed = SoundCloudUncensor.streamResource(song)
        Timber.tag("AndroidLocalUncensor").d("SoundCloud replacement for %s: %s", song.id, streamed != null)
        return streamed
    }
}
