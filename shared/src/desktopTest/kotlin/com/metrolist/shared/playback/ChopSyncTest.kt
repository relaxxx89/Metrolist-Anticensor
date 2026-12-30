package com.metrolist.shared.playback

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChopSyncTest {
    @Test
    fun chopSourceMsMapsBeforeDuringAndAfterWindow() {
        val event = MediaChopEvent(triggerMs = 1_000L, sliceStartMs = 200L, sliceDurationMs = 120L, totalDurationMs = 360L)
        assertNull(chopSourceMs(event, 999L))
        assertEquals(200L, chopSourceMs(event, 1_000L))
        assertEquals(259L, chopSourceMs(event, 1_059L))
        assertEquals(319L, chopSourceMs(event, 1_359L))
        assertNull(chopSourceMs(event, 1_360L))
    }

    @Test
    fun chopSourceMsWrapsAtSliceBoundary() {
        val event = MediaChopEvent(triggerMs = 500L, sliceStartMs = 100L, sliceDurationMs = 120L, totalDurationMs = 360L)
        assertEquals(100L, chopSourceMs(event, 500L))
        assertEquals(219L, chopSourceMs(event, 619L))
        assertEquals(100L, chopSourceMs(event, 620L))
        assertEquals(219L, chopSourceMs(event, 739L))
        assertEquals(100L, chopSourceMs(event, 740L))
        assertEquals(219L, chopSourceMs(event, 859L))
        assertNull(chopSourceMs(event, 860L))
    }

    @Test
    fun chopSourceMsRejectsZeroSliceDuration() {
        val event = MediaChopEvent(triggerMs = 0L, sliceStartMs = 50L, sliceDurationMs = 0L, totalDurationMs = 200L)
        assertNull(chopSourceMs(event, 0L))
        assertNull(chopSourceMs(event, 100L))
    }

    @Test
    fun ringEvictsOldestFramesByCount() {
        val ring = TimestampedFrameRing<String>(maxFrames = 2, maxBytes = 1_000L, sizeOf = { 1L })
        ring.put(10L, "a")
        ring.put(20L, "b")
        ring.put(30L, "c")
        assertEquals(listOf(20L, 30L), ring.timestamps())
        assertEquals(2, ring.size())
        assertEquals(2L, ring.totalBytes())
        assertNull(ring.nearestAtOrBefore(10L))
        assertEquals("b", ring.nearestAtOrBefore(20L))
    }

    @Test
    fun ringEvictsOldestFramesByBytes() {
        val ring = TimestampedFrameRing<String>(maxFrames = 10, maxBytes = 100L, sizeOf = { 40L })
        ring.put(0L, "a")
        ring.put(10L, "b")
        assertEquals(listOf(0L, 10L), ring.timestamps())
        assertEquals(80L, ring.totalBytes())
        ring.put(20L, "c")
        assertEquals(listOf(10L, 20L), ring.timestamps())
        assertEquals(80L, ring.totalBytes())
    }

    @Test
    fun ringNearestAtOrBeforeReturnsLatestQualifyingFrame() {
        val ring = TimestampedFrameRing<String>(maxFrames = 10, maxBytes = 1_000L, sizeOf = { 1L })
        ring.put(0L, "a")
        ring.put(33L, "b")
        ring.put(66L, "c")
        ring.put(100L, "d")
        assertNull(ring.nearestAtOrBefore(-1L))
        assertEquals("a", ring.nearestAtOrBefore(0L))
        assertEquals("b", ring.nearestAtOrBefore(50L))
        assertEquals("c", ring.nearestAtOrBefore(66L))
        assertEquals("c", ring.nearestAtOrBefore(99L))
        assertEquals("d", ring.nearestAtOrBefore(150L))
    }

    @Test
    fun ringClearDropsAllFramesAndBytes() {
        val ring = TimestampedFrameRing<String>(maxFrames = 10, maxBytes = 1_000L, sizeOf = { 10L })
        ring.put(10L, "a")
        ring.put(20L, "b")
        ring.clear()
        assertEquals(0, ring.size())
        assertEquals(0L, ring.totalBytes())
        assertEquals(emptyList<Long>(), ring.timestamps())
        assertNull(ring.nearestAtOrBefore(20L))
        ring.put(30L, "c")
        assertEquals("c", ring.nearestAtOrBefore(30L))
    }

    @Test
    fun mediaTimeConversionUsesEachChunksMediaStartAndSpeed() {
        val sampleRate = 48_000
        // Chunk 1 plays 4_800 output frames at 1.5x from media frame 0.
        assertEquals(75L, mediaMsForOutFrame(0L, 0L, 2_400L, 1.5f, sampleRate))
        assertEquals(150L, mediaDurationMsForOutFrames(4_800, 1.5f, sampleRate))
        // Chunk 2 starts at the media frame reached above and runs at 0.5x despite the earlier speed.
        val chunk2MediaStart = 7_200L
        val chunk2OutStart = 4_800L
        assertEquals(150L, mediaMsForOutFrame(chunk2MediaStart, chunk2OutStart, 4_800L, 0.5f, sampleRate))
        assertEquals(160L, mediaMsForOutFrame(chunk2MediaStart, chunk2OutStart, 5_760L, 0.5f, sampleRate))
        assertEquals(10L, mediaDurationMsForOutFrames(960, 0.5f, sampleRate))
        assertEquals(20L, mediaDurationMsForOutFrames(480, 2.0f, sampleRate))
    }

    @Test
    fun ringEvictsUnpinnedFramesBeforePinnedRange() {
        val evicted = mutableListOf<String>()
        val ring =
            TimestampedFrameRing<String>(maxFrames = 2, maxBytes = 10_000L, sizeOf = { 1L }, onEvict = { evicted += it })
        ring.put(0L, "a")
        ring.put(10L, "b")
        ring.pinnedRange = 0L..0L
        ring.put(20L, "c")
        assertEquals(listOf(0L, 20L), ring.timestamps())
        assertEquals(listOf("b"), evicted)
        ring.put(30L, "d")
        assertEquals(listOf(0L, 30L), ring.timestamps())
        assertEquals(listOf("b", "c"), evicted)
    }

    @Test
    fun ringEvictsOldestPinnedFrameWhenAllPinned() {
        val evicted = mutableListOf<String>()
        val ring =
            TimestampedFrameRing<String>(maxFrames = 2, maxBytes = 10_000L, sizeOf = { 1L }, onEvict = { evicted += it })
        ring.pinnedRange = 0L..30L
        ring.put(0L, "a")
        ring.put(10L, "b")
        ring.put(20L, "c")
        assertEquals(listOf(10L, 20L), ring.timestamps())
        assertEquals(listOf("a"), evicted)
    }

    @Test
    fun ringClearNotifiesEvictedFrames() {
        val evicted = mutableListOf<String>()
        val ring =
            TimestampedFrameRing<String>(maxFrames = 10, maxBytes = 1_000L, sizeOf = { 10L }, onEvict = { evicted += it })
        ring.put(10L, "a")
        ring.put(20L, "b")
        ring.clear()
        assertEquals(listOf("a", "b"), evicted)
        assertNull(ring.pinnedRange)
    }
}
