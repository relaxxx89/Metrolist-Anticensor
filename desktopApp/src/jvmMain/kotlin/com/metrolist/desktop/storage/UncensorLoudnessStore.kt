package com.metrolist.desktop.storage

import com.metrolist.desktop.utils.AppLogger
import com.metrolist.shared.utils.replaceText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files

internal class UncensorLoudnessStore(
    private val file: File,
) {
    @Serializable
    data class Entry(
        val key: String,
        val size: Long,
        val modified: Long,
        val lufs: Double,
        val authoritative: Boolean = false,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private var loaded = false
    private val entries = LinkedHashMap<String, Entry>()

    fun get(
        key: String,
        size: Long,
        modified: Long,
    ): Double? = getEntry(key, size, modified)?.lufs

    fun getEntry(
        key: String,
        size: Long,
        modified: Long,
    ): Entry? =
        synchronized(lock) {
            ensureLoadedLocked()
            entries[key]?.takeIf { it.size == size && it.modified == modified }
        }

    fun put(
        key: String,
        size: Long,
        modified: Long,
        lufs: Double,
        authoritative: Boolean = false,
    ) {
        if (!lufs.isFinite() || lufs < MIN_LUFS || lufs > MAX_LUFS) return
        synchronized(lock) {
            ensureLoadedLocked()
            val existing = entries[key]
            if (existing != null) {
                // An authoritative measurement (tags or ffmpeg) is never replaced by a live estimate.
                if (existing.authoritative && !authoritative) return
                // Skip identical rewrites so repeated scans do not rewrite the cache file.
                if (existing.size == size && existing.modified == modified &&
                    existing.lufs == lufs && existing.authoritative == authoritative
                ) {
                    return
                }
            }
            // Re-insert so an updated entry becomes the most recent for the insertion-order eviction below.
            entries.remove(key)
            entries[key] = Entry(key, size, modified, lufs, authoritative)
            while (entries.size > MAX_ENTRIES) {
                entries.remove(entries.keys.first())
            }
            saveLocked()
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (!file.isFile) return
        val decoded =
            runCatching {
                json.decodeFromString<List<Entry>>(Files.readString(file.toPath()))
            }.onFailure { error ->
                AppLogger.warning("UncensorLoudnessStore", "Could not read the uncensor loudness cache", error)
            }.getOrNull() ?: return
        for (entry in decoded) {
            if (!entry.lufs.isFinite() || entry.lufs < MIN_LUFS || entry.lufs > MAX_LUFS) continue
            entries[entry.key] = entry
            while (entries.size > MAX_ENTRIES) {
                entries.remove(entries.keys.first())
            }
        }
    }

    private fun saveLocked() {
        val saved =
            runCatching {
                file.parentFile?.mkdirs()
                file.replaceText(json.encodeToString(entries.values.toList()))
            }
        saved.onFailure { error ->
            AppLogger.warning("UncensorLoudnessStore", "Could not save the uncensor loudness cache", error)
        }
    }

    private companion object {
        const val MAX_ENTRIES = 1024
        const val MIN_LUFS = -70.0
        const val MAX_LUFS = 0.0
    }
}
