package com.metrolist.shared.playback

import kotlin.math.roundToLong

/** A chop in media-timeline milliseconds, shared from the audio renderer to video playback. */
data class MediaChopEvent(
    val triggerMs: Long,
    val sliceStartMs: Long,
    val sliceDurationMs: Long,
    val totalDurationMs: Long,
)

/** Holds the most recent chopped-&-screwed chop for the video path; written on the audio thread. */
class ChopSyncState {
    @Volatile
    var current: MediaChopEvent? = null
        private set

    fun publish(event: MediaChopEvent) {
        current = event
    }

    fun clear() {
        current = null
    }
}

/**
 * Maps the media clock to the source position repeated by [event], or null outside the chop window.
 * Positions wrap within the slice so the repeated segment stays in sync across plays.
 */
fun chopSourceMs(
    event: MediaChopEvent,
    clockMs: Long,
): Long? =
    if (clockMs in event.triggerMs until event.triggerMs + event.totalDurationMs && event.sliceDurationMs > 0) {
        event.sliceStartMs + (clockMs - event.triggerMs) % event.sliceDurationMs
    } else {
        null
    }

/**
 * Converts a post-tempo processor frame within a chunk to media-timeline milliseconds.
 * Anchoring to the chunk start keeps speed changes and skipped silence from displacing later chunks.
 */
fun mediaMsForOutFrame(
    chunkMediaStartFrame: Long,
    chunkOutStartFrame: Long,
    outFrame: Long,
    speed: Float,
    sampleRate: Int,
): Long = ((chunkMediaStartFrame + (outFrame - chunkOutStartFrame).toDouble() * speed) * 1000.0 / sampleRate).roundToLong()

/** Media-timeline milliseconds spanned by [frames] post-tempo processor frames at [speed]. */
fun mediaDurationMsForOutFrames(
    frames: Int,
    speed: Float,
    sampleRate: Int,
): Long = (frames.toDouble() * speed * 1000.0 / sampleRate).roundToLong()

/** Bounded, timestamp-ordered frame cache; evictions keep decoded history small while providing slice frames. */
internal class TimestampedFrameRing<T>(
    private val maxFrames: Int,
    private val maxBytes: Long,
    private val sizeOf: (T) -> Long,
    private val onEvict: (T) -> Unit = {},
) {
    /** Timestamps kept while eviction pressure prefers unprotected frames; null when nothing is pinned. */
    var pinnedRange: LongRange? = null

    private data class Entry<T>(
        val timestampMs: Long,
        val frame: T,
        val bytes: Long,
    )

    private val entries = ArrayDeque<Entry<T>>()
    private var totalBytes = 0L

    @Synchronized
    fun put(
        timestampMs: Long,
        frame: T,
    ) {
        val bytes = sizeOf(frame).coerceAtLeast(0L)
        entries.addLast(Entry(timestampMs, frame, bytes))
        totalBytes += bytes
        while (entries.isNotEmpty() && (entries.size > maxFrames || totalBytes > maxBytes)) {
            evictOne()
        }
    }

    private fun evictOne() {
        if (entries.isEmpty()) return
        var index = -1
        for (i in entries.indices) {
            if (!isPinned(entries[i].timestampMs)) {
                index = i
                break
            }
        }
        if (index < 0) index = 0
        val removed = entries.removeAt(index)
        totalBytes -= removed.bytes
        onEvict(removed.frame)
    }

    private fun isPinned(timestampMs: Long): Boolean {
        val range = pinnedRange ?: return false
        return timestampMs in range
    }

    @Synchronized
    fun clear() {
        val removed = entries.map { it.frame }
        entries.clear()
        totalBytes = 0L
        pinnedRange = null
        removed.forEach(onEvict)
    }

    /** Latest cached frame at or before [timestampMs]; null when the cache has no qualifying frame. */
    @Synchronized
    fun nearestAtOrBefore(timestampMs: Long): T? {
        var best: Entry<T>? = null
        for (entry in entries) {
            if (entry.timestampMs <= timestampMs && (best == null || entry.timestampMs >= best.timestampMs)) {
                best = entry
            }
        }
        return best?.frame
    }

    @Synchronized
    fun timestamps(): List<Long> = entries.map { it.timestampMs }

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun totalBytes(): Long = totalBytes
}
