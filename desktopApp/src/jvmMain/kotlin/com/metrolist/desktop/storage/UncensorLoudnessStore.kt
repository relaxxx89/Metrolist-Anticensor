package com.metrolist.desktop.storage

import com.metrolist.desktop.utils.AppLogger
import com.metrolist.shared.utils.replaceText
import java.io.File
import java.nio.file.Files
import com.metrolist.shared.uncensor.UncensorLoudnessStore as SharedUncensorLoudnessStore

internal class UncensorLoudnessStore(
    private val file: File,
) {
    data class Entry(
        val key: String,
        val size: Long,
        val modified: Long,
        val lufs: Double,
        val authoritative: Boolean = false,
    )

    private val lock = Any()
    private var store: SharedUncensorLoudnessStore? = null

    fun get(
        key: String,
        size: Long,
        modified: Long,
    ): Double? =
        synchronized(lock) {
            storeLocked().get(key, size, modified)
        }

    fun getEntry(
        key: String,
        size: Long,
        modified: Long,
    ): Entry? =
        synchronized(lock) {
            storeLocked().entry(key, size, modified)?.let { entry ->
                Entry(entry.key, entry.size, entry.modified, entry.lufs, entry.authoritative)
            }
        }

    fun put(
        key: String,
        size: Long,
        modified: Long,
        lufs: Double,
        authoritative: Boolean = false,
    ) {
        synchronized(lock) {
            val store = storeLocked()
            if (!store.put(key, size, modified, lufs, authoritative)) return
            saveLocked(store.serialize())
        }
    }

    private fun storeLocked(): SharedUncensorLoudnessStore =
        store ?: SharedUncensorLoudnessStore(strictStampMatch = true).also { loaded ->
            loaded.load(readTextLocked())
            store = loaded
        }

    private fun readTextLocked(): String? {
        if (!file.isFile) return null
        return runCatching {
            Files.readString(file.toPath())
        }.onFailure { error ->
            AppLogger.warning("UncensorLoudnessStore", "Could not read the uncensor loudness cache", error)
        }.getOrNull()
    }

    private fun saveLocked(encoded: String) {
        runCatching {
            file.parentFile?.mkdirs()
            file.replaceText(encoded)
        }.onFailure { error ->
            AppLogger.warning("UncensorLoudnessStore", "Could not save the uncensor loudness cache", error)
        }
    }
}
