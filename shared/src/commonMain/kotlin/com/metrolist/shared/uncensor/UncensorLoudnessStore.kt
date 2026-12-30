package com.metrolist.shared.uncensor

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Pure loudness cache for uncensored replacements whose files carry no loudness tags.
 * Callers own persistence: load a JSON text once, then write [serialize] after a [put] returns true.
 */
class UncensorLoudnessStore(
    private val strictStampMatch: Boolean = false,
) {
    @Serializable
    data class Entry(
        val key: String,
        val size: Long,
        val modified: Long,
        val lufs: Double,
        val authoritative: Boolean = false,
    )

    private val entries = mutableListOf<Entry>()

    val size: Int get() = entries.size

    /**
     * Returns the measurement for [key] when its stamp still matches.
     *
     * A stored `modified` of 0 means the provider did not expose a timestamp: the entry then
     * matches on [size] when the stored size is positive, and on any size when the stored size
     * is 0 (remote streams). Known stamps require both size and modification time to match.
     * With [strictStampMatch], even a stored zero stamp matches only an exact zero stamp.
     */
    fun get(
        key: String,
        size: Long,
        modified: Long,
    ): Double? = entry(key, size, modified)?.lufs

    fun entry(
        key: String,
        size: Long,
        modified: Long,
    ): Entry? = entries.firstOrNull { it.key == key && it.matches(size, modified) }

    /** Returns true when the cache changed and the caller should persist [serialize]. */
    fun put(
        key: String,
        size: Long,
        modified: Long,
        lufs: Double,
        authoritative: Boolean = false,
    ): Boolean {
        if (!isValidLufs(lufs)) return false
        val existing = entries.firstOrNull { it.key == key }
        if (existing != null) {
            if (existing.authoritative && !authoritative) return false
            if (existing.size == size && existing.modified == modified &&
                existing.lufs == lufs && existing.authoritative == authoritative
            ) {
                return false
            }
        }
        entries.removeAll { it.key == key }
        entries.add(Entry(key, size, modified, lufs, authoritative))
        while (entries.size > MAX_ENTRIES) entries.removeAt(0)
        return true
    }

    fun load(text: String?) {
        entries.clear()
        if (text.isNullOrBlank()) return
        val decoded = parse(text)
        for (entry in decoded) {
            entries.add(entry)
            while (entries.size > MAX_ENTRIES) entries.removeAt(0)
        }
    }

    fun serialize(): String = json.encodeToString(entries.toList())

    fun snapshot(): List<Entry> = entries.toList()

    private fun Entry.matches(
        size: Long,
        modified: Long,
    ): Boolean {
        if (strictStampMatch) return this.size == size && this.modified == modified
        if (this.modified == 0L) return this.size == 0L || this.size == size
        if (this.modified != modified) return false
        return this.size == 0L || this.size == size
    }

    companion object {
        const val MAX_ENTRIES = 1024
        const val MIN_LUFS = -70.0
        const val MAX_LUFS = 0.0
        private val json = Json { ignoreUnknownKeys = true }

        internal fun isValidLufs(lufs: Double): Boolean = lufs.isFinite() && lufs in MIN_LUFS..MAX_LUFS

        internal fun parse(text: String): List<Entry> =
            runCatching { json.decodeFromString<List<Entry>>(text) }
                .getOrDefault(emptyList())
                .filter { isValidLufs(it.lufs) }
    }
}
