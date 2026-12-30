/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.uncensor

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal object UncensorReplacementHistory {
    const val MAX_ENTRIES = 50
    const val SOURCE_LOCAL = "local"
    const val SOURCE_STREAM = "stream"
    private const val PREFS_NAME = "metrolist_uncensor"
    private const val KEY_ENTRIES = "replacement_history_v1"

    @Serializable
    internal data class Entry(
        val title: String,
        val source: String,
        val timeMs: Long,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()
    private val _revision = MutableStateFlow(0L)
    val revision = _revision.asStateFlow()

    fun record(
        context: Context,
        title: String,
        source: String,
        timeMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            val preferences = preferences(context)
            val existing = parse(preferences.getString(KEY_ENTRIES, null))
            val updated = (listOf(Entry(title.ifBlank { "—" }, source, timeMs)) + existing).take(MAX_ENTRIES)
            preferences
                .edit()
                .putString(KEY_ENTRIES, json.encodeToString(updated))
                .apply()
            _revision.value += 1L
        }
    }

    fun entries(context: Context): List<Entry> =
        synchronized(lock) {
            parse(preferences(context).getString(KEY_ENTRIES, null))
        }

    fun clear(context: Context) {
        synchronized(lock) {
            preferences(context).edit().remove(KEY_ENTRIES).apply()
            _revision.value += 1L
        }
    }

    internal fun parse(raw: String?): List<Entry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<Entry>>(raw) }
            .getOrDefault(emptyList())
            .take(MAX_ENTRIES)
    }

    private fun preferences(context: Context) = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
