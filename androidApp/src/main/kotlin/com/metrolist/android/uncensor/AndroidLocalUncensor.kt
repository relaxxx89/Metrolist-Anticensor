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
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.uncensor.UncensorCatalog
import com.metrolist.shared.uncensor.isIntactManagedUncensorDownload
import com.metrolist.shared.uncensor.isManagedUncensorDownload
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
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
import timber.log.Timber
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

internal object AndroidLocalUncensor {
    const val PROFILE_ID = "local-uncensor"
    val extensions = listOf("mp3", "flac", "ogg", "opus", "wav", "m4a", "aac", "webm")
    private val extensionSet = extensions.toSet()
    private const val MAX_SCAN_DEPTH = 16
    private const val MAX_SCAN_FILES = 20_000
    private const val MAX_PENDING_SELECTIONS = 64
    private val scanInterval = 30.seconds

    private val started = AtomicBoolean(false)

    @Volatile private var appContext: Context? = null

    @Volatile private var loudnessStore: UncensorLoudnessStore? = null
    private val loudnessStoreLock = Any()
    private val stateLock = Any()
    private val sessionExcludedSongIds = mutableSetOf<String>()
    private val pendingSelections = LinkedHashMap<String, Long>()
    private var nextSelectionId = 0L
    private val rescanSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    data class Library(
        val folderLabel: String,
        val byTitle: Map<String, List<UncensorMatcher.Recording>>,
    ) {
        val count = byTitle.values.sumOf { it.size }
        val snapshotHash = byTitle.hashCode()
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
        UncensorCatalog.start(scope) { error ->
            Timber.tag("AndroidLocalUncensor").w(error, "Could not refresh local uncensor catalog")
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

    fun excludeForSession(songId: String) {
        synchronized(stateLock) {
            sessionExcludedSongIds += songId
            pendingSelections.remove(songId)
        }
    }

    fun clearSessionExclusion(songId: String) {
        synchronized(stateLock) {
            sessionExcludedSongIds -= songId
            pendingSelections.remove(songId)
        }
    }

    fun isExcludedForSession(songId: String): Boolean = synchronized(stateLock) { songId in sessionExcludedSongIds }

    fun beginRuleSelection(songId: String): Long =
        synchronized(stateLock) {
            val selection = ++nextSelectionId
            pendingSelections.remove(songId)
            while (pendingSelections.size >= MAX_PENDING_SELECTIONS) {
                val oldest = pendingSelections.keys.firstOrNull() ?: break
                pendingSelections.remove(oldest)
            }
            pendingSelections[songId] = selection
            selection
        }

    fun cancelRuleSelection(
        songId: String,
        selection: Long,
    ) {
        synchronized(stateLock) {
            if (pendingSelections[songId] == selection) pendingSelections.remove(songId)
        }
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

    private data class DocumentMeta(
        val name: String?,
        val size: Long?,
        val mime: String?,
        val modified: Long,
    )

    private fun queryDocumentMeta(
        context: Context,
        uri: Uri,
    ): DocumentMeta {
        var name: String? = null
        var size: Long? = null
        var mime: String? = null
        var modified = 0L
        runCatching {
            context.contentResolver
                .query(
                    uri,
                    arrayOf(
                        OpenableColumns.DISPLAY_NAME,
                        OpenableColumns.SIZE,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    ),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    val nameCol = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndex(OpenableColumns.SIZE)
                    val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val modifiedCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (cursor.moveToFirst()) {
                        if (nameCol >= 0 && !cursor.isNull(nameCol)) name = cursor.getString(nameCol)?.takeIf(String::isNotBlank)
                        if (sizeCol >= 0 && !cursor.isNull(sizeCol)) size = cursor.getLong(sizeCol)
                        if (mimeCol >= 0 && !cursor.isNull(mimeCol)) mime = cursor.getString(mimeCol)?.takeIf(String::isNotBlank)
                        if (modifiedCol >= 0 && !cursor.isNull(modifiedCol)) modified = cursor.getLong(modifiedCol)
                    }
                }
        }
        if (uri.scheme == "file") {
            val file = File(uri.path.orEmpty())
            if (name == null) name = file.name.takeIf(String::isNotBlank)
            if (size == null) size = file.length().takeIf { it > 0 }
            if (modified == 0L) modified = file.lastModified().takeIf { it > 0 } ?: 0L
        }
        return DocumentMeta(name, size, mime, modified)
    }

    fun displayName(
        context: Context,
        uriString: String,
    ): String {
        if (uriString.isBlank()) return ""
        if (!uriString.startsWith("content://")) return File(uriString).name
        val uri = uriString.toUri()
        return queryDocumentMeta(context, uri).name ?: uri.lastPathSegment ?: uriString
    }

    private fun isAudioUri(
        context: Context,
        uri: Uri,
        name: String? = null,
    ): Boolean {
        val resolvedName = name ?: queryDocumentMeta(context, uri).name ?: uri.lastPathSegment ?: return false
        val ext = resolvedName.substringAfterLast('.', "").lowercase()
        if (ext !in extensionSet) return false
        if (uri.scheme == "file") {
            val file = File(uri.path ?: return false)
            return file.isFile && file.length() >= 1024 && file.canRead()
        }
        val meta = queryDocumentMeta(context, uri)
        val size = meta.size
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

    private fun isUsableDownloadedFile(file: File): Boolean = isAudioFile(file) && isIntactManagedUncensorDownload(file)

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
        return synchronized(stateLock) { parseRulesLocked(Settings.shared.localUncensorRules) }
    }

    private fun updateRules(
        invalidate: Collection<String> = emptyList(),
        transform: (Map<String, String?>) -> Map<String, String?>,
    ): Map<String, String?> =
        synchronized(stateLock) {
            val current = parseRulesLocked(Settings.shared.localUncensorRules)
            val updated = transform(current)
            val encoded = Json.encodeToString(updated)
            Settings.shared.localUncensorRules = encoded
            rulesCache = encoded to updated
            invalidate.forEach { pendingSelections.remove(it) }
            pendingSelections.keys
                .filter { id -> (id in current) != (id in updated) || current[id] != updated[id] }
                .forEach { pendingSelections.remove(it) }
            updated
        }

    private val rulesExportJson = Json { prettyPrint = true }

    fun exportRulesJson(): String = rulesExportJson.encodeToString(rules())

    fun importRulesJson(raw: String): Int {
        val parsed = rulesExportJson.decodeFromString<Map<String, String?>>(raw.trim())
        require(parsed.keys.none { it.isBlank() }) { "Rule song IDs must not be blank" }
        require(parsed.values.none { it != null && it.isBlank() }) { "Rule paths must not be blank" }
        updateRules(invalidate = parsed.keys) { it + parsed }
        return parsed.size
    }

    fun setRule(
        context: Context,
        id: String,
        uri: Uri?,
        expectedRules: Map<String, String?>? = null,
        expectedSelection: Long? = null,
    ): Boolean {
        try {
            if (uri != null) require(isAudioUri(context, uri))
        } catch (error: Throwable) {
            if (expectedSelection != null) cancelRuleSelection(id, expectedSelection)
            throw error
        }
        var applied = false
        synchronized(stateLock) {
            val current = parseRulesLocked(Settings.shared.localUncensorRules)
            val selectionValid = expectedSelection == null || pendingSelections[id] == expectedSelection
            val unchanged =
                expectedRules == null ||
                    ((id in current) == (id in expectedRules) && current[id] == expectedRules[id])
            if (selectionValid && unchanged) {
                val updated = current + (id to uri?.toString())
                val encoded = Json.encodeToString(updated)
                Settings.shared.localUncensorRules = encoded
                rulesCache = encoded to updated
                applied = true
            }
            if (expectedSelection == null || pendingSelections[id] == expectedSelection) {
                pendingSelections.remove(id)
            }
            if (applied) sessionExcludedSongIds -= id
        }
        return applied
    }

    fun reset(id: String) {
        synchronized(stateLock) {
            updateRules(invalidate = listOf(id)) { it - id }
            sessionExcludedSongIds -= id
        }
    }

    fun bindDownloadedRecording(
        context: Context,
        song: SongItem,
        file: File,
    ): Boolean = bindDownloadedRecordings(context, listOf(song to file)) > 0

    /**
     * Validates downloaded files and persists automatic bindings in one atomic settings update.
     * Existing manual bindings, exclusions and session choices win; stale automatic download
     * bindings can be replaced by a successful new download.
     * Returns how many entries resolve to a usable local file.
     */
    fun bindDownloadedRecordings(
        context: Context,
        entries: List<Pair<SongItem, File>>,
    ): Int {
        val candidates = LinkedHashMap<String, String>()
        for ((song, file) in entries) {
            if (!supports(song) || !isUsableDownloadedFile(file)) continue
            if (song.id !in candidates) candidates[song.id] = Uri.fromFile(file).toString()
        }
        if (candidates.isEmpty()) return 0
        val updated =
            updateRules { current ->
                val additions =
                    candidates.filter { (songId, uri) ->
                        if (songId !in current) {
                            true
                        } else {
                            val existing = current[songId]
                            existing != null && isManagedDownloadRule(songId, existing) && existing != uri
                        }
                    }
                if (additions.isEmpty()) current else current + additions
            }
        return candidates.count { (songId, uri) ->
            val rule = updated[songId]
            rule != null && (rule == uri || runCatching { isUsableRule(context, songId, rule) }.getOrDefault(false))
        }
    }

    fun supports(song: SongItem): Boolean =
        !song.isLocal && !song.isUploaded && !song.isLive && !song.isPodcast && !song.isVideoSong && !song.id.startsWith("local_")

    private data class Match(
        val uri: Uri,
        val name: String,
        val seconds: Long?,
    )

    // A missing automatic download binding behaves like an absent rule; manual overrides and exclusions still block.
    private fun isManagedDownloadUri(
        songId: String,
        uri: Uri,
    ): Boolean {
        if (uri.scheme != "file") return false
        val name = File(uri.path.orEmpty()).name
        return name.isNotBlank() && isManagedUncensorDownload(songId, name)
    }

    private fun isManagedDownloadRule(
        songId: String,
        raw: String?,
    ): Boolean = raw != null && isManagedDownloadUri(songId, raw.toUri())

    private fun hasIntactManagedAudio(
        songId: String,
        uri: Uri,
    ): Boolean = !isManagedDownloadUri(songId, uri) || isIntactManagedUncensorDownload(File(uri.path.orEmpty()))

    private fun isUsableRule(
        context: Context,
        songId: String,
        raw: String,
    ): Boolean {
        val uri = raw.toUri()
        val name = queryDocumentMeta(context, uri).name ?: uri.lastPathSegment ?: return false
        return isAudioUri(context, uri, name) && hasIntactManagedAudio(songId, uri)
    }

    internal fun hasBlockingOverride(
        songId: String,
        overrides: Map<String, String?>,
    ): Boolean {
        if (songId !in overrides) return false
        val raw = overrides[songId] ?: return true
        return !isManagedDownloadRule(songId, raw)
    }

    private fun matchFor(
        context: Context,
        song: SongItem,
        overrides: Map<String, String?>,
    ): Match? {
        if (song.id in overrides) {
            val raw = overrides[song.id] ?: return null
            val managed = isManagedDownloadRule(song.id, raw)
            val uri = raw.toUri()
            val name = queryDocumentMeta(context, uri).name ?: uri.lastPathSegment
            if (name != null && isAudioUri(context, uri, name) && hasIntactManagedAudio(song.id, uri)) {
                return Match(uri, name, null)
            }
            if (!managed) return null
        }
        val local = _library.value
        if (!listed(song)) return null
        val target = UncensorMatcher.song(song)
        val best =
            UncensorMatcher.best(target, song.duration, local.byTitle[target.lookup].orEmpty()) { recording ->
                isAudioUri(context, recording.uri, recording.name) &&
                    hasIntactManagedAudio(song.id, recording.uri)
            }
        return best?.let { Match(it.uri, it.name, it.seconds) }
    }

    fun hasLocalMatch(
        context: Context,
        song: SongItem,
    ): Boolean {
        if (!Settings.shared.localUncensorEnabled || !supports(song) || isExcludedForSession(song.id)) return false
        return runCatching { matchFor(context, song, rules()) != null }.getOrDefault(false)
    }

    fun shouldAttemptReplacement(
        context: Context,
        song: SongItem,
        allowStream: Boolean,
    ): Boolean {
        if (!Settings.shared.localUncensorEnabled || !supports(song) || isExcludedForSession(song.id)) return false
        val overrides = rules()
        if (runCatching { matchFor(context, song, overrides) != null }.getOrDefault(false)) return true
        return allowStream && Settings.shared.localUncensorAutoStream &&
            !hasBlockingOverride(song.id, overrides) && listed(song)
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

    private fun storeOrNull(): UncensorLoudnessStore? {
        val context = appContext ?: return null
        loudnessStore?.let { return it }
        return synchronized(loudnessStoreLock) {
            loudnessStore ?: UncensorLoudnessStore(File(context.filesDir, "uncensor-loudness.json"))
                .also { loudnessStore = it }
        }
    }

    /** Stores the live integrated loudness for a replacement resource on the calling thread. */
    fun recordMeasuredLoudness(
        resource: PlaybackResource,
        lufs: Double,
    ) {
        val store = storeOrNull() ?: return
        when (resource.profileId) {
            PROFILE_ID -> {
                val (stampSize, stampModified) = parseLocalLoudnessIdentity(resource.loudnessIdentity) ?: return
                val context = appContext ?: return
                val meta = queryDocumentMeta(context, resource.url.toUri())
                val size = meta.size ?: return
                val modified = meta.modified
                if (stampModified <= 0L) {
                    // SAF providers can omit LAST_MODIFIED; the URI and size still identify the recording.
                    if (stampSize <= 0L || size != stampSize) return
                    store.put("file:${resource.url}", size, 0L, lufs)
                } else {
                    if (modified <= 0L || size != stampSize || modified != stampModified) return
                    store.put("file:${resource.url}", size, modified, lufs)
                }
            }

            SoundCloudUncensor.PROFILE_ID -> {
                val trackId = parseSoundCloudLoudnessIdentity(resource.loudnessIdentity) ?: return
                store.put("sc:$trackId", 0L, 0L, lufs)
            }
        }
    }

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

    internal fun streamLoudness(trackId: Long): Double? = storeOrNull()?.get("sc:$trackId", 0L, 0L)

    private fun localResource(
        context: Context,
        song: SongItem,
        match: Match,
    ): PlaybackResource {
        val meta = queryDocumentMeta(context, match.uri)
        val mime =
            context.contentResolver.getType(match.uri)?.takeIf(String::isNotBlank)
                ?: meta.mime
                ?: mimeTypeFromName(match.name)
        val size =
            meta.size
                ?: if (match.uri.scheme == "file") File(match.uri.path.orEmpty()).length().takeIf { it > 0 } else null
        val loudness = storeOrNull()?.get("file:${match.uri}", size ?: 0L, meta.modified)
        val loudnessIdentity =
            if (size != null && size > 0L) "$size:${meta.modified.coerceAtLeast(0L)}" else null
        return PlaybackResource(
            videoId = song.id,
            url = match.uri.toString(),
            headers = emptyMap(),
            loudnessDb = null,
            expiresAt = null,
            perceptualLoudnessDb = loudness,
            loudnessIdentity = loudnessIdentity,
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

    internal data class LibraryCoverage(
        val catalogSongCount: Int,
        val matchedSongCount: Int,
        val missingSongs: List<SongItem>,
    ) {
        val withoutLocalMatch: Int get() = catalogSongCount - matchedSongCount
    }

    fun coverage(
        context: Context,
        songs: List<SongItem>,
    ): LibraryCoverage {
        val overrides = rules()
        var catalogSongs = 0
        var matchedSongs = 0
        val missing = mutableListOf<SongItem>()
        for (song in songs.filter(::supports).distinctBy(SongItem::id)) {
            if (!listed(song)) continue
            catalogSongs++
            val hasMatch = runCatching { matchFor(context, song, overrides) != null }.getOrDefault(false)
            if (hasMatch) {
                matchedSongs++
            } else if (!hasBlockingOverride(song.id, overrides)) {
                missing += song
            }
        }
        return LibraryCoverage(catalogSongs, matchedSongs, missing)
    }

    suspend fun resource(
        context: Context,
        song: SongItem,
        allowStream: Boolean = true,
    ): PlaybackResource? {
        if (!Settings.shared.localUncensorEnabled || !supports(song) || isExcludedForSession(song.id)) return null
        val overrides = rules()
        val match =
            try {
                matchFor(context, song, overrides)
            } catch (_: Exception) {
                null
            }
        if (match != null) {
            if (isExcludedForSession(song.id)) return null
            Timber.tag("AndroidLocalUncensor").d("Using local replacement for %s: %s", song.id, match.name)
            return localResource(context, song, match)
        }
        val blocked = hasBlockingOverride(song.id, overrides)
        if (!allowStream || !Settings.shared.localUncensorAutoStream || blocked || !listed(song)) {
            Timber.tag("AndroidLocalUncensor").d(
                "No replacement candidate for %s listed=%s allowStream=%s autoStream=%s excluded=%s",
                song.id,
                listed(song),
                allowStream,
                Settings.shared.localUncensorAutoStream,
                blocked,
            )
            return null
        }
        val streamed = SoundCloudUncensor.streamResource(song)
        // Settings, rules, the session exclusion and local matches can change while resolution is in flight.
        if (!Settings.shared.localUncensorEnabled || !supports(song) || isExcludedForSession(song.id)) {
            Timber.tag("AndroidLocalUncensor").d("Discarding SoundCloud replacement for %s: original chosen", song.id)
            return null
        }
        val latestOverrides = rules()
        val latestMatch =
            try {
                matchFor(context, song, latestOverrides)
            } catch (_: Exception) {
                null
            }
        if (latestMatch != null) return localResource(context, song, latestMatch)
        if (hasBlockingOverride(song.id, latestOverrides) || !Settings.shared.localUncensorAutoStream || !listed(song)) {
            Timber.tag("AndroidLocalUncensor").d("Discarding SoundCloud replacement for %s: settings changed", song.id)
            return null
        }
        Timber.tag("AndroidLocalUncensor").d("SoundCloud replacement for %s: %s", song.id, streamed != null)
        return streamed
    }
}
