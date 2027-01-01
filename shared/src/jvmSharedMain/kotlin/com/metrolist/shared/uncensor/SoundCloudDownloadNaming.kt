/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.uncensor

import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.hasIntactStoredAudio
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale

private const val MAX_FILENAME_BYTES = 255

// AudioDownloadTranscoder nests one more hidden temp name around its target suffix.
private const val MAX_TEMP_SUFFIX_BYTES = 64
private const val COLLISION_MARGIN_BYTES = 8
private const val MAX_STEM_BYTES = MAX_FILENAME_BYTES - MAX_TEMP_SUFFIX_BYTES - COLLISION_MARGIN_BYTES
private const val MAX_COLLISION_ATTEMPTS = 1_000
private const val ID_TOKEN_HEX_DIGITS = 16
private const val MIN_MANAGED_AUDIO_BYTES = 8L * 1024L
private val MANAGED_AUDIO_EXTENSIONS = setOf("m4a", "opus", "mp3", "ogg", "flac", "wav", "webm", "aac")
private const val HEX = "0123456789abcdef"

fun managedUncensorDownloadStem(
    song: SongItem,
    collisionIndex: Int = 0,
): String =
    managedUncensorDownloadStem(
        songId = song.id,
        artist = (song.canonicalArtists ?: song.artists).joinToString(", ") { it.name.trim() }.trim(),
        title = (song.canonicalTitle ?: song.title).trim(),
        collisionIndex = collisionIndex,
    )

fun managedUncensorDownloadStem(
    songId: String,
    artist: String,
    title: String,
    collisionIndex: Int = 0,
): String {
    require(collisionIndex >= 0) { "collisionIndex must not be negative" }
    val token = songIdToken(songId)
    val collisionSuffix = if (collisionIndex == 0) "" else "-$collisionIndex"
    val tag = " [$token$collisionSuffix]"
    val readableBudget = MAX_STEM_BYTES - tag.length
    val raw = if (artist.isBlank()) title else "$artist - $title"
    val readable = truncateUtf8(sanitizeReadable(raw).ifBlank { "track" }, readableBudget).ifBlank { "track" }
    return "$readable$tag"
}

fun isManagedUncensorDownload(
    songId: String,
    fileName: String,
): Boolean = matchesManagedUncensorDownload(songIdToken(songId), fileName)

private fun matchesManagedUncensorDownload(
    token: String,
    fileName: String,
): Boolean = managedUncensorDownloadToken(fileName) == token

private fun managedUncensorDownloadToken(fileName: String): String? {
    if (fileName.isEmpty() || fileName.startsWith('.') || '/' in fileName || '\\' in fileName) return null
    val dot = fileName.lastIndexOf('.')
    if (dot <= 0 || dot == fileName.lastIndex) return null
    if (fileName.substring(dot + 1).lowercase(Locale.ROOT) !in MANAGED_AUDIO_EXTENSIONS) return null
    val stem = fileName.substring(0, dot)
    if (!stem.endsWith("]")) return null
    val start = stem.lastIndexOf(" [")
    if (start <= 0) return null
    if (stem.substring(0, start).isBlank()) return null
    val suffix = stem.substring(start + 2, stem.length - 1)
    if (suffix.length < ID_TOKEN_HEX_DIGITS) return null
    val token = suffix.substring(0, ID_TOKEN_HEX_DIGITS)
    if (!token.all { it in HEX }) return null
    if (suffix.length == ID_TOKEN_HEX_DIGITS) return token
    if (suffix[ID_TOKEN_HEX_DIGITS] != '-') return null
    val attempt = suffix.substring(ID_TOKEN_HEX_DIGITS + 1)
    if (attempt.isEmpty() || attempt.length > 3 || !attempt.all(Char::isDigit)) return null
    if (attempt.toIntOrNull()?.let { it in 1 until MAX_COLLISION_ATTEMPTS } != true) return null
    return token
}

fun managedUncensorDownloadFiles(
    outputDir: File,
    songId: String,
): List<File> {
    val token = songIdToken(songId)
    return outputDir
        .listFiles()
        ?.filter { it.isFile && matchesManagedUncensorDownload(token, it.name) }
        ?.sortedBy { it.name }
        .orEmpty()
}

/**
 * Directory listing shared by repeated managed download lookups. The directory timestamp is
 * revalidated on every use and this process's own publishes are added incrementally, so retries
 * and bulk downloads do not rescan the folder per track.
 */
class ManagedUncensorDownloadIndex(
    val directory: File,
) {
    private val lock = Any()
    private var present = false
    private var stamp = 0L
    private val filesByToken = mutableMapOf<String, List<File>>()

    init {
        synchronized(lock) { rebuildLocked() }
    }

    fun isStale(): Boolean =
        synchronized(lock) {
            val exists = directory.isDirectory
            if (exists != present) return true
            if (!exists) return false
            stamp != directory.lastModified()
        }

    fun files(songId: String): List<File> = synchronized(lock) { filesByToken[songIdToken(songId)].orEmpty() }

    fun recordPublished(
        songId: String,
        file: File,
    ) {
        synchronized(lock) {
            val token = songIdToken(songId)
            if (managedUncensorDownloadToken(file.name) != token) return
            val existing = filesByToken[token].orEmpty()
            if (existing.none { it.name == file.name }) {
                filesByToken[token] = (existing + file).sortedBy { it.name }
            }
            present = directory.isDirectory
            if (present) stamp = directory.lastModified()
        }
    }

    private fun rebuildLocked() {
        present = directory.isDirectory
        // Read the timestamp before listing so a concurrent change forces another rebuild instead of
        // hiding behind a newer timestamp.
        stamp = if (present) directory.lastModified() else 0L
        filesByToken.clear()
        if (!present) return
        val grouped = mutableMapOf<String, MutableList<File>>()
        directory.listFiles()?.forEach { file ->
            val token = managedUncensorDownloadToken(file.name) ?: return@forEach
            grouped.getOrPut(token) { mutableListOf() } += file
        }
        for ((token, files) in grouped) filesByToken[token] = files.sortedBy { it.name }
    }
}

/**
 * Checks that a managed download is a real audio file with an intact container, cached by the shared
 * stored-audio check. Managed downloads are full tracks, so tiny snippets are rejected as well.
 */
fun isIntactManagedUncensorDownload(file: File): Boolean =
    file.length() >= MIN_MANAGED_AUDIO_BYTES && hasIntactStoredAudio(file, expectedSize = null)

fun publishManagedUncensorDownload(
    source: File,
    outputDir: File,
    song: SongItem,
    extension: String,
): File {
    val artist = (song.canonicalArtists ?: song.artists).joinToString(", ") { it.name.trim() }.trim()
    val title = (song.canonicalTitle ?: song.title).trim()
    return publishManagedUncensorDownload(source, outputDir, song.id, artist, title, extension)
}

fun publishManagedUncensorDownload(
    source: File,
    outputDir: File,
    songId: String,
    artist: String,
    title: String,
    extension: String,
): File {
    val ext = extension.trim().lowercase(Locale.ROOT).removePrefix(".")
    if (ext.isEmpty() || !ext.all(Char::isLetterOrDigit)) throw IOException("Invalid SoundCloud audio extension")
    if (!source.isFile) throw IOException("SoundCloud audio file is unavailable")
    outputDir.mkdirs()
    for (attempt in 0 until MAX_COLLISION_ATTEMPTS) {
        val destination = File(outputDir, "${managedUncensorDownloadStem(songId, artist, title, attempt)}.$ext")
        if (destination.exists()) continue
        if (moveOrCopyNew(source, destination)) return destination
        if (destination.exists()) continue
        throw IOException("Could not publish the SoundCloud audio file")
    }
    throw IOException("Could not find a free SoundCloud audio filename")
}

private fun moveOrCopyNew(
    source: File,
    destination: File,
): Boolean {
    if (!source.isFile || source.length() <= 0L) return false
    try {
        Files.move(source.toPath(), destination.toPath())
        return true
    } catch (_: FileAlreadyExistsException) {
        return false
    } catch (_: IOException) {
        // Fall back to a hidden sibling copy and publish it without replacing anything.
    }
    if (destination.exists()) return false
    val temp = createExclusiveTempFile(destination) ?: return false
    var published = false
    try {
        source.inputStream().use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        }
        if (!temp.isFile || temp.length() != source.length()) return false
        Files.move(temp.toPath(), destination.toPath())
        published = true
        source.delete()
        return true
    } catch (_: FileAlreadyExistsException) {
        return false
    } catch (_: IOException) {
        return false
    } finally {
        if (!published) temp.delete()
    }
}

private fun createExclusiveTempFile(destination: File): File? {
    val directory = destination.parentFile ?: return null
    val prefix = ".soundcloud-download-${System.nanoTime()}-"
    for (attempt in 0 until 64) {
        val candidate = File(directory, "$prefix$attempt.tmp")
        try {
            if (candidate.createNewFile()) return candidate
        } catch (_: IOException) {
            return null
        }
    }
    return null
}

private fun songIdToken(songId: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(songId.toByteArray(Charsets.UTF_8))
    val chars = CharArray(ID_TOKEN_HEX_DIGITS)
    for (index in 0 until ID_TOKEN_HEX_DIGITS / 2) {
        val value = digest[index].toInt() and 0xFF
        chars[index * 2] = HEX[value ushr 4]
        chars[index * 2 + 1] = HEX[value and 0x0F]
    }
    return String(chars)
}

private fun sanitizeReadable(value: String): String {
    val output = StringBuilder(value.length)
    var index = 0
    var pendingSpace = false
    var started = false
    while (index < value.length) {
        val codePoint = value.codePointAt(index)
        index += Character.charCount(codePoint)
        if (codePoint in 0xD800..0xDFFF) continue
        val unsafe =
            Character.isISOControl(codePoint) ||
                codePoint == '<'.code || codePoint == '>'.code || codePoint == ':'.code ||
                codePoint == '"'.code || codePoint == '/'.code || codePoint == '\\'.code ||
                codePoint == '|'.code || codePoint == '?'.code || codePoint == '*'.code
        if (unsafe || Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)) {
            if (started) pendingSpace = true
            continue
        }
        if (pendingSpace) {
            output.append(' ')
            pendingSpace = false
        }
        output.appendCodePoint(codePoint)
        started = true
    }
    return output
        .toString()
        .trimEnd('.', ' ')
        .trimStart('.', ' ')
}

private fun truncateUtf8(
    value: String,
    maxBytes: Int,
): String {
    if (maxBytes <= 0) return ""
    var bytes = 0
    var index = 0
    while (index < value.length) {
        val codePoint = value.codePointAt(index)
        val count = Character.charCount(codePoint)
        val size = utf8Bytes(codePoint)
        if (bytes + size > maxBytes) break
        bytes += size
        index += count
    }
    return value.substring(0, index).trimEnd('.', ' ')
}

private fun utf8Bytes(codePoint: Int): Int =
    when {
        codePoint <= 0x7F -> 1
        codePoint <= 0x7FF -> 2
        codePoint <= 0xFFFF -> 3
        else -> 4
    }
