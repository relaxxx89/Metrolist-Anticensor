package com.metrolist.shared.vkimport

import com.metrolist.shared.api.YouTubeRepository.PlaybackTrackingSession
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playlistimport.PlaylistImportManager.CsvTrack
import com.metrolist.shared.playlistimport.PlaylistImportManager.TrackResolution
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import kotlin.time.Clock

internal const val VK_MATCH_CHECKPOINT_SCHEMA_VERSION = 1
internal const val VK_MATCH_CHECKPOINT_TTL_MS = 24L * 60 * 60 * 1000

private const val VK_CHECKPOINT_FILE_BASE_PREFIX = "vk-match-v"
private const val VK_CHECKPOINT_FILE_SUFFIX = ".log"
private const val MAX_CHECKPOINT_BYTES = 64L * 1024 * 1024
private const val MAX_CHECKPOINT_ROW_BYTES = 512 * 1024
private const val MAX_HEADER_BYTES = 4096
private const val MAX_CHECKPOINT_FILES = 8
private const val MAX_CHECKPOINT_CANDIDATES = 3
private const val MAX_CHECKPOINT_SONG_ID_CHARS = 256
private const val MAX_THUMBNAIL_CHARS = 2048
private const val MAX_MEMORY_SLOTS = 2
private const val MAX_MEMORY_RECORDS = 16_384
private const val FLUSH_EVERY_RECORDS = 16
private const val FLUSH_INTERVAL_MS = 750L
private const val CLOCK_SKEW_MS = 5L * 60 * 1000

private val checkpointJson =
    Json {
        ignoreUnknownKeys = true
    }

@Serializable
internal enum class VkCheckpointOutcome {
    Matched,
    Unmatched,
}

internal data class VkCheckpointRecord(
    val index: Int,
    val outcome: VkCheckpointOutcome,
    val song: SongItem? = null,
    val candidates: List<SongItem> = emptyList(),
)

@Serializable
private data class VkCheckpointHeader(
    val version: Int,
    val key: String,
    val trackCount: Int,
    val createdAtMs: Long,
)

@Serializable
private data class VkCheckpointRow(
    val index: Int,
    val outcome: VkCheckpointOutcome,
    val song: SongItem? = null,
    val candidates: List<SongItem> = emptyList(),
)

internal expect fun vkCheckpointDirectory(): File

internal fun vkMatchCheckpointKey(
    accountScope: String,
    locale: String,
    region: String,
    tracks: List<CsvTrack>,
    filterSalt: Int,
): String {
    val builder = StringBuilder()
    builder.appendField("vk-match-checkpoint")
    builder.appendField(VK_MATCH_CHECKPOINT_SCHEMA_VERSION.toString())
    builder.appendField(accountScope)
    builder.appendField(locale)
    builder.appendField(region)
    builder.appendField(filterSalt.toString())
    builder.append(tracks.size).append(':')
    tracks.forEach { builder.appendCsvTrackFingerprint(it) }
    return builder.toString().sha256Hex()
}

internal fun vkMatchMemoryCheckpointKey(
    session: PlaybackTrackingSession,
    accountScope: String?,
    locale: String,
    region: String,
    tracks: List<CsvTrack>,
    filterSalt: Int,
): String {
    val snapshot = session.snapshot
    val builder = StringBuilder()
    builder.appendField("vk-match-checkpoint-memory")
    builder.appendField(VK_MATCH_CHECKPOINT_SCHEMA_VERSION.toString())
    if (accountScope != null) {
        builder.appendField(accountScope)
    } else {
        // No stable account id exists. Keep reuse inside this process/session without touching credentials or disk.
        builder.appendField("anonymous")
        builder.appendField(snapshot.generation.toString())
        builder.appendField(snapshot.authUser)
        builder.appendField(snapshot.useLoginForBrowse.toString())
        builder.appendField(snapshot.regionOverrideActive.toString())
    }
    if (accountScope != null) builder.appendField(snapshot.generation.toString())
    builder.appendField(locale)
    builder.appendField(region)
    builder.appendField(filterSalt.toString())
    builder.append(tracks.size).append(':')
    tracks.forEach { builder.appendCsvTrackFingerprint(it) }
    return builder.toString().sha256Hex()
}

internal fun StringBuilder.appendCsvTrackFingerprint(track: CsvTrack): StringBuilder =
    appendField(track.title)
        .appendField(track.artist)
        .appendField(track.videoId)
        .appendField(track.directReference)
        .appendField(track.isResolvedLocalReference.toString())
        .appendField(track.album)
        .appendField(track.durationSeconds?.toString())
        .appendField(track.isExplicit?.toString())
        .appendField(track.customTitle)
        .appendField(track.searchAllowed.toString())

internal fun StringBuilder.appendField(value: String?): StringBuilder {
    if (value == null) {
        append("-1:")
    } else {
        append(value.length).append(':').append(value)
    }
    return append('|')
}

internal fun String.sha256Hex(): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(encodeToByteArray())
        .joinToString("") { byte ->
            (byte.toInt() and 0xff).toString(16).padStart(2, '0')
        }

internal fun checkpointRecord(
    index: Int,
    outcome: TrackResolution,
    candidates: List<SongItem>,
): VkCheckpointRecord? =
    when (outcome) {
        is TrackResolution.Matched -> {
            val song = outcome.song
            if (!isCheckpointableSong(song)) {
                null
            } else {
                VkCheckpointRecord(index, VkCheckpointOutcome.Matched, song = sanitizeCheckpointSong(song))
            }
        }

        is TrackResolution.Unmatched -> {
            val safeCandidates =
                candidates
                    .filter(::isCheckpointableSong)
                    .map(::sanitizeCheckpointSong)
                    .distinctBy(SongItem::id)
                    .take(MAX_CHECKPOINT_CANDIDATES)
            VkCheckpointRecord(index, VkCheckpointOutcome.Unmatched, candidates = safeCandidates)
        }

        is TrackResolution.Failed -> {
            null
        }
    }

internal class VkMatchCheckpointJournal(
    private val memoryKey: String,
    private val diskKey: String?,
    private val trackCount: Int,
    private val store: VkMatchCheckpointStore?,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val ttlMs: Long = VK_MATCH_CHECKPOINT_TTL_MS,
) {
    private val lock = Any()
    private var writer: VkMatchCheckpointWriter? = null
    private var writerAttempted = false

    fun restore(): Map<Int, VkCheckpointRecord> {
        val now = nowMs()
        val records = LinkedHashMap<Int, VkCheckpointRecord>()
        val key = diskKey
        val activeStore = store
        if (key != null && activeStore != null) {
            runCatching { activeStore.load(key, trackCount, now, ttlMs) }
                .getOrNull()
                ?.let(records::putAll)
        }
        runCatching { VkMatchCheckpointMemory.load(memoryKey, trackCount, now, ttlMs) }
            .getOrNull()
            ?.let(records::putAll)
        return records
    }

    fun record(
        index: Int,
        outcome: TrackResolution,
        candidates: List<SongItem>,
    ) {
        if (index !in 0 until trackCount) return
        val record = checkpointRecord(index, outcome, candidates) ?: return
        val now = nowMs()
        runCatching { VkMatchCheckpointMemory.record(memoryKey, trackCount, record, now, ttlMs) }
        val key = diskKey
        val activeStore = store
        if (key == null || activeStore == null) return
        synchronized(lock) {
            if (!writerAttempted) {
                writerAttempted = true
                writer = runCatching { activeStore.openWriter(key, trackCount, now, ttlMs) }.getOrNull()
            }
            if (writer != null) runCatching { writer?.append(record, now) }
        }
    }

    fun close() {
        synchronized(lock) {
            val active = writer
            writer = null
            if (active != null) runCatching { active.close() }
        }
    }
}

internal class VkMatchCheckpointStore(
    private val directory: File = vkCheckpointDirectory(),
    private val maxBytes: Long = MAX_CHECKPOINT_BYTES,
) {
    fun load(
        key: String,
        trackCount: Int,
        nowMs: Long,
        ttlMs: Long = VK_MATCH_CHECKPOINT_TTL_MS,
    ): Map<Int, VkCheckpointRecord> {
        val file = fileFor(key) ?: return emptyMap()
        return try {
            if (!file.isFile) return emptyMap()
            if (file.length() > maxBytes) {
                deleteQuietly(file)
                return emptyMap()
            }
            var headerValid = false
            val records = LinkedHashMap<Int, VkCheckpointRecord>()
            val completed =
                readLinesBounded(file, maxBytes) { lineNumber, line ->
                    if (lineNumber == 1) {
                        val header = runCatching { checkpointJson.decodeFromString<VkCheckpointHeader>(line) }.getOrNull()
                        headerValid = header != null && isValidHeader(header, key, trackCount, nowMs, ttlMs)
                    } else if (headerValid) {
                        val row = runCatching { checkpointJson.decodeFromString<VkCheckpointRow>(line) }.getOrNull()
                        val record = row?.toRecord()?.let { validateRecord(it, trackCount) } ?: return@readLinesBounded
                        records[record.index] = record
                    }
                }
            if (!completed || !headerValid) {
                deleteQuietly(file)
                return emptyMap()
            }
            records
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun openWriter(
        key: String,
        trackCount: Int,
        nowMs: Long,
        ttlMs: Long = VK_MATCH_CHECKPOINT_TTL_MS,
    ): VkMatchCheckpointWriter? {
        val file = fileFor(key) ?: return null
        return try {
            val directory = file.parentFile ?: return null
            if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) return null
            if (!directory.isDirectory) return null
            restrictDirectory(directory)
            val header = readHeader(file)
            val validHeader = header != null && isValidHeader(header, key, trackCount, nowMs, ttlMs)
            if (!validHeader) {
                if (file.exists() && !file.delete()) return null
                pruneFiles(directory, file, nowMs, ttlMs)
                writeHeaderAtomically(file, VkCheckpointHeader(VK_MATCH_CHECKPOINT_SCHEMA_VERSION, key, trackCount, nowMs))
            } else {
                pruneFiles(directory, file, nowMs, ttlMs)
                ensureTrailingNewline(file)
                if (file.length() > maxBytes) return null
            }
            restrictFile(file)
            VkMatchCheckpointWriter.open(file, maxBytes, nowMs)
        } catch (_: Exception) {
            null
        }
    }

    fun delete(key: String) {
        val file = fileFor(key) ?: return
        try {
            if (file.exists()) deleteQuietly(file)
        } catch (_: Exception) {
            // Best effort cleanup.
        }
    }

    private fun fileFor(key: String): File? {
        if (key.isEmpty() || key.length > 128) return null
        if (key.any { !it.isLetterOrDigit() && it != '-' && it != '_' }) return null
        return File(directory, "$VK_CHECKPOINT_FILE_BASE_PREFIX$VK_MATCH_CHECKPOINT_SCHEMA_VERSION-$key$VK_CHECKPOINT_FILE_SUFFIX")
    }

    private fun readHeader(file: File): VkCheckpointHeader? {
        if (!file.isFile || file.length() == 0L || file.length() > maxBytes) return null
        val line = readFirstLine(file) ?: return null
        return runCatching { checkpointJson.decodeFromString<VkCheckpointHeader>(line) }.getOrNull()
    }

    private fun readFirstLine(file: File): String? =
        try {
            BufferedInputStream(FileInputStream(file)).use { input ->
                val line = ByteArrayOutputStream(256)
                var done = false
                var result: String? = null
                while (!done) {
                    val next = input.read()
                    when {
                        next < 0 -> {
                            done = true
                        }

                        next == '\n'.code -> {
                            result = line.toByteArray().toString(Charsets.UTF_8).removeSuffix("\r")
                            done = true
                        }

                        line.size() >= MAX_HEADER_BYTES -> {
                            done = true
                        }

                        else -> {
                            line.write(next)
                        }
                    }
                }
                result
            }
        } catch (_: Exception) {
            null
        }

    private fun readLinesBounded(
        file: File,
        maxFileBytes: Long,
        onLine: (lineNumber: Int, line: String) -> Unit,
    ): Boolean =
        try {
            BufferedInputStream(FileInputStream(file), 8192).use { input ->
                val buffer = ByteArray(8192)
                val line = ByteArrayOutputStream(256)
                var lineNumber = 0
                var total = 0L
                var overflow = false
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxFileBytes) return false
                    for (index in 0 until read) {
                        val byte = buffer[index].toInt() and 0xff
                        if (byte == '\n'.code) {
                            lineNumber++
                            if (!overflow) {
                                onLine(lineNumber, line.toByteArray().toString(Charsets.UTF_8).removeSuffix("\r"))
                            }
                            line.reset()
                            overflow = false
                        } else if (!overflow) {
                            if (line.size() >= MAX_CHECKPOINT_ROW_BYTES) {
                                overflow = true
                            } else {
                                line.write(byte)
                            }
                        }
                    }
                }
            }
            true
        } catch (_: Exception) {
            false
        }

    private fun validateRecord(
        record: VkCheckpointRecord,
        trackCount: Int,
    ): VkCheckpointRecord? {
        if (record.index !in 0 until trackCount) return null
        return when (record.outcome) {
            VkCheckpointOutcome.Matched -> {
                if (record.candidates.isNotEmpty()) return null
                val song = record.song?.let(::normalizeLoadedSong) ?: return null
                record.copy(song = song)
            }

            VkCheckpointOutcome.Unmatched -> {
                if (record.song != null || record.candidates.size > MAX_CHECKPOINT_CANDIDATES) return null
                val candidates = ArrayList<SongItem>(record.candidates.size)
                for (candidate in record.candidates) {
                    candidates += normalizeLoadedSong(candidate) ?: return null
                }
                record.copy(candidates = candidates.distinctBy(SongItem::id))
            }
        }
    }

    private fun isValidHeader(
        header: VkCheckpointHeader,
        key: String,
        trackCount: Int,
        nowMs: Long,
        ttlMs: Long,
    ): Boolean {
        if (header.version != VK_MATCH_CHECKPOINT_SCHEMA_VERSION) return false
        if (header.key != key || header.trackCount != trackCount) return false
        if (header.createdAtMs <= 0L) return false
        val age = nowMs - header.createdAtMs
        return age in -CLOCK_SKEW_MS..ttlMs
    }

    private fun ensureTrailingNewline(file: File) {
        if (file.length() <= 0L) return
        val last =
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(raf.length() - 1)
                raf.read()
            }
        if (last != '\n'.code) {
            FileOutputStream(file, true).use { it.write('\n'.code) }
        }
    }

    private fun writeHeaderAtomically(
        file: File,
        header: VkCheckpointHeader,
    ) {
        val bytes = (checkpointJson.encodeToString(header) + "\n").toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_HEADER_BYTES) error("Checkpoint header is too large")
        val directory = file.parentFile ?: error("Checkpoint directory is missing")
        val temporary = File(directory, ".${file.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temporary).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
            }
            restrictFile(temporary)
            if (!temporary.renameTo(file)) {
                if (file.exists() && !file.delete()) error("Could not replace checkpoint")
                if (!temporary.renameTo(file)) error("Could not publish checkpoint")
            }
        } finally {
            if (temporary.exists()) deleteQuietly(temporary)
        }
    }

    private fun pruneFiles(
        directory: File,
        current: File,
        nowMs: Long,
        ttlMs: Long,
    ) {
        runCatching {
            val files =
                directory.listFiles { file ->
                    file.isFile &&
                        file.name.startsWith(VK_CHECKPOINT_FILE_BASE_PREFIX) &&
                        file.name.endsWith(VK_CHECKPOINT_FILE_SUFFIX)
                } ?: return
            val sorted = files.sortedBy { it.lastModified() }
            var remaining = sorted.size
            for (file in sorted) {
                if (file == current) continue
                val lastModified = file.lastModified()
                val expired = nowMs - lastModified > ttlMs || lastModified - nowMs > CLOCK_SKEW_MS
                if (expired || remaining > MAX_CHECKPOINT_FILES) {
                    if (deleteQuietly(file)) remaining--
                }
            }
        }
    }

    private fun deleteQuietly(file: File): Boolean =
        try {
            !file.exists() || file.delete()
        } catch (_: Exception) {
            false
        }
}

internal class VkMatchCheckpointWriter private constructor(
    private val output: BufferedOutputStream,
    private var sizeBytes: Long,
    private val maxBytes: Long,
    private var lastFlushAtMs: Long,
) {
    private var pending = 0
    private var closed = false

    @Synchronized
    fun append(
        record: VkCheckpointRecord,
        nowMs: Long,
    ) {
        if (closed) return
        val line =
            try {
                checkpointJson.encodeToString(record.toRow())
            } catch (_: Exception) {
                return
            }
        val bytes = line.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_CHECKPOINT_ROW_BYTES) return
        if (sizeBytes + bytes.size + 1 > maxBytes) {
            closeLocked()
            return
        }
        try {
            output.write(bytes)
            output.write('\n'.code)
            sizeBytes += bytes.size + 1
            pending++
            if (pending >= FLUSH_EVERY_RECORDS || nowMs - lastFlushAtMs >= FLUSH_INTERVAL_MS) {
                flushLocked(nowMs)
            }
        } catch (_: Exception) {
            closeLocked()
        }
    }

    @Synchronized
    fun close() {
        closeLocked()
    }

    private fun flushLocked(nowMs: Long) {
        if (closed) return
        try {
            output.flush()
            pending = 0
            lastFlushAtMs = nowMs
        } catch (_: Exception) {
            closeLocked()
        }
    }

    private fun closeLocked() {
        if (closed) return
        closed = true
        try {
            output.flush()
        } catch (_: Exception) {
            // Best effort flush before closing.
        }
        try {
            output.close()
        } catch (_: Exception) {
            // Best effort close.
        }
    }

    companion object {
        fun open(
            file: File,
            maxBytes: Long,
            nowMs: Long,
        ): VkMatchCheckpointWriter =
            VkMatchCheckpointWriter(
                output = BufferedOutputStream(FileOutputStream(file, true), 8192),
                sizeBytes = file.length(),
                maxBytes = maxBytes,
                lastFlushAtMs = nowMs,
            )
    }
}

internal object VkMatchCheckpointMemory {
    private class Slot(
        val trackCount: Int,
        val records: LinkedHashMap<Int, VkCheckpointRecord>,
        var updatedAtMs: Long,
    )

    private val slots = LinkedHashMap<String, Slot>(4, 0.75f, true)
    private val lock = Any()

    fun load(
        key: String,
        trackCount: Int,
        nowMs: Long,
        ttlMs: Long = VK_MATCH_CHECKPOINT_TTL_MS,
    ): Map<Int, VkCheckpointRecord> =
        synchronized(lock) {
            val slot = slots[key] ?: return@synchronized emptyMap()
            if (!isFresh(slot, trackCount, nowMs, ttlMs)) {
                slots.remove(key)
                return@synchronized emptyMap()
            }
            LinkedHashMap(slot.records)
        }

    fun record(
        key: String,
        trackCount: Int,
        record: VkCheckpointRecord,
        nowMs: Long,
        ttlMs: Long = VK_MATCH_CHECKPOINT_TTL_MS,
    ) {
        synchronized(lock) {
            var slot = slots[key]
            if (slot == null || !isFresh(slot, trackCount, nowMs, ttlMs)) {
                if (slot != null) slots.remove(key)
                slot = Slot(trackCount, LinkedHashMap(), nowMs)
                slots[key] = slot
            }
            if (slot.records.size < MAX_MEMORY_RECORDS || record.index in slot.records) {
                slot.records[record.index] = record
            }
            slot.updatedAtMs = nowMs
            while (slots.size > MAX_MEMORY_SLOTS) {
                val eldest = slots.entries.iterator().next()
                slots.remove(eldest.key)
            }
        }
    }

    fun clear(key: String) {
        synchronized(lock) {
            slots.remove(key)
        }
    }

    private fun isFresh(
        slot: Slot,
        trackCount: Int,
        nowMs: Long,
        ttlMs: Long,
    ): Boolean {
        if (slot.trackCount != trackCount) return false
        val age = nowMs - slot.updatedAtMs
        return age in -CLOCK_SKEW_MS..ttlMs
    }
}

private fun isCheckpointableSong(song: SongItem): Boolean =
    isSaveableSong(song) &&
        isSafeCheckpointId(song.id)

private fun isSafeCheckpointId(id: String): Boolean =
    id.length in 1..MAX_CHECKPOINT_SONG_ID_CHARS &&
        id.none { it.isISOControl() || it.isWhitespace() } &&
        !id.contains("://")

private fun sanitizeCheckpointSong(song: SongItem): SongItem =
    song.copy(
        thumbnail = sanitizePublicThumbnail(song.thumbnail),
        artists = song.artists.map { it.copy(thumbnail = sanitizePublicThumbnail(it.thumbnail)) },
        endpointParams = null,
        libraryAddToken = null,
        libraryRemoveToken = null,
        uploadEntityId = null,
        playlistSetVideoId = null,
        playlistAddedOrder = null,
        queueSourceTitle = null,
        playCountText = null,
        originalQueueItemId = null,
        playlistLocalMappingId = null,
        playlistOccurrenceId = null,
        playbackPositionMs = null,
        playbackProgressPercent = null,
        downloadedAt = null,
        libraryAddedAt = null,
        libraryUpdatedAt = null,
        canonicalArtists = song.canonicalArtists?.map { it.copy(thumbnail = sanitizePublicThumbnail(it.thumbnail)) },
        queuePlaylistId = null,
    )

private fun normalizeLoadedSong(song: SongItem): SongItem? {
    val sanitized = sanitizeCheckpointSong(song)
    return sanitized.takeIf(::isCheckpointableSong)
}

private fun sanitizePublicThumbnail(value: String?): String? {
    if (value.isNullOrBlank()) return null
    val trimmed = value.trim()
    if (trimmed.length > MAX_THUMBNAIL_CHARS) return null
    if (trimmed.any { it.isISOControl() || it.isWhitespace() }) return null
    return try {
        val uri = URI(trimmed)
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        val host = uri.host ?: return null
        if (host.isBlank() || host.startsWith(".") || host.endsWith(".") || ".." in host) return null
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        if (uri.port != -1 && uri.port != 443) return null
        trimmed
    } catch (_: Exception) {
        null
    }
}

private fun VkCheckpointRecord.toRow(): VkCheckpointRow =
    VkCheckpointRow(
        index = index,
        outcome = outcome,
        song = song,
        candidates = candidates,
    )

private fun VkCheckpointRow.toRecord(): VkCheckpointRecord =
    VkCheckpointRecord(
        index = index,
        outcome = outcome,
        song = song,
        candidates = candidates,
    )

private fun restrictDirectory(directory: File) {
    if (File.separatorChar != '/') return
    runCatching {
        directory.setReadable(false, false)
        directory.setWritable(false, false)
        directory.setExecutable(false, false)
        directory.setReadable(true, true)
        directory.setWritable(true, true)
        directory.setExecutable(true, true)
    }
}

private fun restrictFile(file: File) {
    if (File.separatorChar != '/') return
    runCatching {
        file.setReadable(false, false)
        file.setWritable(false, false)
        file.setExecutable(false, false)
        file.setReadable(true, true)
        file.setWritable(true, true)
    }
}
