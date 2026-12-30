package com.metrolist.android.uncensor

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Persisted loudness measurements for uncensored replacements whose files carry no loudness tags.
 * Entries are stamp-checked so an edited or replaced file is measured again.
 */
internal class UncensorLoudnessStore(
    private val file: File,
) {
    @Serializable
    private data class Entry(
        val key: String,
        val size: Long,
        val modified: Long,
        val lufs: Double,
        val authoritative: Boolean = false,
    )

    private val lock = Any()
    private var entries: MutableList<Entry>? = null

    /**
     * Returns the measurement for [key] when its stamp still matches.
     *
     * A stored `modified` of 0 means the provider did not expose a timestamp: the entry then
     * matches on [size] when the stored size is positive, and on any size when the stored size
     * is 0 (remote streams). Known stamps require both size and modification time to match.
     */
    fun get(
        key: String,
        size: Long,
        modified: Long,
    ): Double? =
        synchronized(lock) {
            val entry = loadLocked().firstOrNull { it.key == key && it.matches(size, modified) }
            entry?.lufs
        }

    fun put(
        key: String,
        size: Long,
        modified: Long,
        lufs: Double,
        authoritative: Boolean = false,
    ) {
        if (!lufs.isFinite() || lufs !in MIN_LUFS..MAX_LUFS) return
        synchronized(lock) {
            val list = loadLocked()
            val existing = list.firstOrNull { it.key == key }
            if (existing != null) {
                if (existing.authoritative && !authoritative) return
                if (existing.size == size && existing.modified == modified &&
                    existing.lufs == lufs && existing.authoritative == authoritative
                ) {
                    return
                }
            }
            list.removeAll { it.key == key }
            list.add(Entry(key, size, modified, lufs, authoritative))
            while (list.size > MAX_ENTRIES) list.removeAt(0)
            saveLocked(list)
        }
    }

    private fun Entry.matches(
        size: Long,
        modified: Long,
    ): Boolean {
        if (this.modified == 0L) return this.size == 0L || this.size == size
        if (this.modified != modified) return false
        return this.size == 0L || this.size == size
    }

    private fun loadLocked(): MutableList<Entry> {
        entries?.let { return it }
        val loaded =
            runCatching {
                if (!file.exists()) {
                    mutableListOf()
                } else {
                    json
                        .decodeFromString<List<Entry>>(file.readText())
                        .filter { it.lufs.isFinite() && it.lufs in MIN_LUFS..MAX_LUFS }
                        .toMutableList()
                }
            }.getOrDefault(mutableListOf())
        entries = loaded
        return loaded
    }

    private fun saveLocked(list: List<Entry>) {
        val encoded = json.encodeToString(list)
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(encoded)
            if (!temp.renameTo(file)) {
                file.writeText(encoded)
                temp.delete()
            }
        }
    }

    private companion object {
        const val MAX_ENTRIES = 1024
        const val MIN_LUFS = -70.0
        const val MAX_LUFS = 0.0
        val json = Json { ignoreUnknownKeys = true }
    }
}
