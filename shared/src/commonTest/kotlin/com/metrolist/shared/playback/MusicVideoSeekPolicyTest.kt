package com.metrolist.shared.playback

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MusicVideoSeekPolicyTest {
    @Test
    fun seekLifecycleTracksForegroundAndGeneration() {
        val lifecycle = MusicVideoSeekLifecycle()
        assertFalse(lifecycle.positionSynchronized)
        assertNull(lifecycle.beginSeek())

        lifecycle.setForeground(true)
        val generation = requireNotNull(lifecycle.beginSeek())
        assertTrue(generation > 0L)
        assertTrue(lifecycle.seekInFlight)
        assertFalse(lifecycle.positionSynchronized)

        assertTrue(lifecycle.completeSeek(generation, finished = true, synchronized = true))
        assertTrue(lifecycle.positionSynchronized)
        assertFalse(lifecycle.seekInFlight)

        val cancelledGeneration = lifecycle.beginSeek()
        lifecycle.cancelSeek()
        assertFalse(lifecycle.seekInFlight)
        assertFalse(lifecycle.completeSeek(requireNotNull(cancelledGeneration), finished = true, synchronized = true))
        assertFalse(lifecycle.positionSynchronized)
    }

    @Test
    fun driftPolicyAllowsUserSeekAfterExhaustion() {
        val policy = MusicVideoDriftRetryPolicy(slowSeekThresholdMs = 1_500L, maximumSlowSeeks = 2)
        policy.recordSeek(durationMs = 2_000L)
        assertFalse(policy.exhausted)
        assertTrue(policy.shouldRetry(isUserSeek = false))
        policy.recordSeek(durationMs = 2_000L)
        assertTrue(policy.exhausted)
        assertFalse(policy.shouldRetry(isUserSeek = false))
        assertTrue(policy.shouldRetry(isUserSeek = true))
        policy.reset()
        assertFalse(policy.exhausted)
    }

    @Test
    fun materialTargetChangeAccountsForPlaybackAdvance() {
        assertFalse(isMaterialMusicVideoTargetChange(1_000L, 900L, 1_500L))
        assertTrue(isMaterialMusicVideoTargetChange(4_000L, 250L, 1_500L))
    }

    @Test
    fun firstFrameTimeoutOnlyFiresWhileFrameIsMissing() {
        assertFalse(isMusicVideoFirstFrameTimedOut(0L, firstFrameRendered = false, timeoutMs = 10_000L))
        assertFalse(isMusicVideoFirstFrameTimedOut(9_999L, firstFrameRendered = false, timeoutMs = 10_000L))
        assertTrue(isMusicVideoFirstFrameTimedOut(10_000L, firstFrameRendered = false, timeoutMs = 10_000L))
        assertTrue(isMusicVideoFirstFrameTimedOut(10_000L + 5_000L, firstFrameRendered = false, timeoutMs = 10_000L))
        assertFalse(isMusicVideoFirstFrameTimedOut(10_000L + 5_000L, firstFrameRendered = true, timeoutMs = 10_000L))
    }
}
