package com.metrolist.shared.ui.components.lyrics.words

import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class LyricsAnimationFramesTest {
    @Test
    fun lyricsKeepDisplayClockWithoutAddingATimer() =
        runTest {
            val clock =
                object : MonotonicFrameClock {
                    var time = 0L

                    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
                        time += 1_000_000_000L / 180
                        return onFrame(time)
                    }
                }
            withContext(clock) {
                withLyricsMotion {
                    assertSame(clock, coroutineContext[MonotonicFrameClock])
                    repeat(10) { withFrameNanos { } }
                }
            }
            assertEquals(0L, testScheduler.currentTime)
        }
}
