package com.metrolist.shared.sharimue

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class SharimueBankStatus(
    val samples: Array<SharimueLoadedSample>,
    val categoryIndices: Array<IntArray>,
    val completedMask: Int,
    val failedDefs: List<SharimueSampleDef>,
) {
    fun isReady(level: SharimueLevel): Boolean = (completedMask and level.requiredMask) == level.requiredMask

    fun canStart(level: SharimueLevel): Boolean = (completedMask and level.startupMask) == level.startupMask

    fun missingCount(level: SharimueLevel): Int = failedDefs.count { it.category in level.requiredCategories }

    fun loadedCount(level: SharimueLevel): Int = level.requiredCategories.sumOf { categoryIndices[it.ordinal].size }

    fun expectedCount(level: SharimueLevel): Int = SharimueBankManifest.samples.count { it.category in level.requiredCategories }
}

/** Category load order: intro lanes first, then the remaining lanes. */
private val CATEGORY_LOAD_ORDER =
    intArrayOf(
        SharimueSampleCategory.SIREN.ordinal,
        SharimueSampleCategory.VOICE.ordinal,
        SharimueSampleCategory.HORN.ordinal,
        SharimueSampleCategory.SIGNAL.ordinal,
        SharimueSampleCategory.PHRASE.ordinal,
        SharimueSampleCategory.HIT.ordinal,
        SharimueSampleCategory.MEME.ordinal,
        SharimueSampleCategory.PACK.ordinal,
    )

/**
 * Decodes the sample bank once per process, only for the categories the active level can launch.
 * Loaded samples are appended in decode order and published from a background coroutine, so the
 * audio thread never reads or decodes WAV data and cooldown indices stay stable across updates.
 */
internal object SharimueBankHolder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val defs = SharimueBankManifest.samples
    private val loadedSamples = mutableListOf<SharimueLoadedSample>()
    private var completedMask = 0
    private val failedDefs = mutableListOf<SharimueSampleDef>()
    private val statusState =
        MutableStateFlow(
            SharimueBankStatus(
                samples = emptyArray(),
                categoryIndices = Array(SharimueSampleCategory.entries.size) { IntArray(0) },
                completedMask = 0,
                failedDefs = emptyList(),
            ),
        )
    val status = statusState.asStateFlow()

    fun ensureLoaded(level: SharimueLevel) {
        if (statusState.value.isReady(level)) return
        val neededMask = level.requiredMask
        scope.launch {
            mutex.withLock {
                for (categoryOrdinal in CATEGORY_LOAD_ORDER) {
                    val bit = 1 shl categoryOrdinal
                    if (neededMask and bit == 0 || completedMask and bit != 0) continue
                    loadCategory(SharimueSampleCategory.entries[categoryOrdinal])
                    completedMask = completedMask or bit
                    publishStatus()
                }
            }
        }
    }

    private suspend fun loadCategory(category: SharimueSampleCategory) {
        for (def in defs) {
            if (def.category != category) continue
            val sample = loadSharimueSample(def)
            if (sample == null) {
                failedDefs += def
            } else {
                loadedSamples += sample
            }
        }
    }

    private fun publishStatus() {
        val indices = Array(SharimueSampleCategory.entries.size) { ArrayList<Int>() }
        for (index in loadedSamples.indices) {
            indices[loadedSamples[index].def.category.ordinal] += index
        }
        statusState.value =
            SharimueBankStatus(
                samples = loadedSamples.toTypedArray(),
                categoryIndices = Array(indices.size) { indices[it].toIntArray() },
                completedMask = completedMask,
                failedDefs = failedDefs.toList(),
            )
    }
}
