package com.metrolist.android.uncensor

import java.io.File
import com.metrolist.shared.uncensor.UncensorLoudnessStore as SharedUncensorLoudnessStore

/**
 * Persisted loudness measurements for uncensored replacements whose files carry no loudness tags.
 * Entries are stamp-checked so an edited or replaced file is measured again.
 */
internal class UncensorLoudnessStore(
    private val file: File,
) {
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
        store ?: SharedUncensorLoudnessStore().also { loaded ->
            loaded.load(runCatching { if (file.exists()) file.readText() else null }.getOrNull())
            store = loaded
        }

    private fun saveLocked(encoded: String) {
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
}
