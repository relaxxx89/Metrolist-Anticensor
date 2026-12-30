/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.equalizer

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

/** Predicts one-beat deck cuts from the dry input, not from the already repeated output. */
internal class BeatChopGrid(
    private val hopFrames: Int,
    private val fadeFrames: Int,
) {
    private val highs = FloatArray(4)
    private val lows = FloatArray(4)
    private var lowEnergy = 0f
    private val history = FloatArray(HISTORY_HOPS)
    private val envelope = FloatArray(HISTORY_HOPS)
    private val correlation = FloatArray(MAX_PERIOD * 4 + 2)
    private var cursor = 0
    private var filled = 0
    private var nextAnalysis = 0L
    private var analysisFrame = 0L
    private var analysisSize = 0
    private var power = 0f
    private var nextLag = 0
    private var trigger = Long.MAX_VALUE
    private var periodFrames = 0
    private var phrase = 0

    fun reset() {
        cursor = 0
        filled = 0
        lowEnergy = 0f
        nextLag = 0
        trigger = Long.MAX_VALUE
        periodFrames = 0
        phrase = 0
    }

    /** Returns the delay in frames only on the hop where the crossfade should start. */
    fun advance(
        frame: Long,
        highDb: Float,
        lowMean: Float,
        intervalFrames: Int,
    ): Int {
        if (filled == 0) nextAnalysis = frame - hopFrames + intervalFrames
        // Measure attacks over 20 ms. Smooth bass energy first: the waveform of a sustained
        // sub can otherwise produce a stronger pulse train than the actual drums.
        val index = cursor % highs.size
        lowEnergy += 0.2f * (lowMean - lowEnergy)
        val lowDb = 10f * log10(lowEnergy + 1e-7f)
        val high = highDb.coerceAtLeast(-75f)
        val trebleAttack = (high - highs[index] - 1.5f).coerceIn(0f, 35f)
        val bassAttack = (lowDb - lows[index] - 3f).coerceIn(0f, 25f)
        history[cursor] = if (filled < highs.size) 0f else trebleAttack + 0.6f * bassAttack
        highs[index] = high
        lows[index] = lowDb
        cursor = (cursor + 1) % history.size
        if (filled < history.size) filled++
        if (frame >= trigger) {
            trigger = Long.MAX_VALUE
            // Start-to-start spacing: a double is part of the bar, not extra time added to it.
            val bars = BAR_GAPS[phrase]
            phrase = (phrase + 1) % BAR_GAPS.size
            nextAnalysis = frame + bars * 4 * periodFrames - periodFrames / 2
            return periodFrames
        }
        if (trigger != Long.MAX_VALUE || filled < MIN_HISTORY) return 0
        if (nextLag == 0 && frame >= nextAnalysis) {
            analysisFrame = frame
            nextAnalysis = frame + ANALYSIS_STEP * hopFrames
            snapshotEnvelope()
        }
        if (nextLag != 0) analyzeBatch(frame)
        return 0
    }

    private fun snapshotEnvelope() {
        // Smooth over three hops and remove the DC component before measuring periodicity.
        analysisSize = filled - 2
        var sum = 0f
        var index = (cursor + history.size - 1) % history.size
        var a = history[index]
        index = if (index == 0) history.lastIndex else index - 1
        var b = history[index]
        for (i in 0 until analysisSize) {
            index = if (index == 0) history.lastIndex else index - 1
            val c = history[index]
            envelope[i] = (a + 2f * b + c) * 0.25f
            sum += envelope[i]
            a = b
            b = c
        }
        val mean = sum / analysisSize
        power = 0f
        for (i in 0 until analysisSize) {
            envelope[i] -= mean
            power += envelope[i] * envelope[i]
        }
        if (power >= analysisSize * 0.1f) nextLag = MIN_PERIOD - 1
    }

    private fun analyzeBatch(frame: Long) {
        // Spread the correlation sweep across audio callbacks, keeping the snapshot clock fixed.
        val end = minOf(nextLag + LAGS_PER_HOP, correlation.size)
        for (lag in nextLag until end) {
            var dot = 0f
            for (i in lag until analysisSize) dot += envelope[i] * envelope[i - lag]
            correlation[lag] = dot / power
        }
        nextLag = if (end == correlation.size) 0 else end
        if (nextLag != 0) return
        val period = estimatePeriod()
        if (period == 0f) return
        val phase = findPulse(period) ?: return
        // Compensate for smoothing and attack detection, then switch decks just before the
        // predicted transient. If it's already too close, use the following beat instead.
        periodFrames = (period * hopFrames).roundToInt()
        trigger = analysisFrame + ((period - phase - 3) * hopFrames).roundToInt() - fadeFrames
        if (trigger < frame + hopFrames) trigger += periodFrames
    }

    private fun estimatePeriod(): Float {
        // Offbeat hats and syllables can dominate a single lag. Require support across a bar.
        var best = MIN_SCORE
        var period = 0f
        for (lag in MIN_PERIOD..MAX_PERIOD) {
            val score = correlation[lag] + peak(2 * lag) + peak(3 * lag) + peak(4 * lag)
            if (score > best) {
                best = score
                period = lag.toFloat()
            }
        }
        if (period == 0f) return 0f
        // Refine from the strongest longer lag to avoid accumulating hop rounding over a bar.
        var strongest = 0f
        val coarse = period.toInt()
        for (multiple in 1..4) {
            val center = coarse * multiple
            val radius = multiple / 2
            for (lag in center - radius..minOf(center + radius, correlation.lastIndex)) {
                val weight = multiple * correlation[lag]
                if (weight > strongest) {
                    strongest = weight
                    period = lag.toFloat() / multiple
                }
            }
        }
        return period
    }

    private fun peak(lag: Int): Float = maxOf(correlation[lag - 1], correlation[lag], correlation[lag + 1])

    private fun findPulse(period: Float): Int? {
        var best = 0f
        var phase: Int? = null
        for (offset in 0 until period.roundToInt()) {
            var score = 0f
            var beat = offset.toFloat()
            while (beat < analysisSize - 1) {
                score += envelope[beat.roundToInt()]
                beat += period
            }
            // Prefer the existing bar phase when two subdivisions are similarly accented.
            if (periodFrames > 0 && abs(periodFrames - period * hopFrames) < periodFrames * 0.04f) {
                if (abs(offset - period / 2) < period * 0.15f) score *= 1.5f
            }
            if (score > best) {
                best = score
                phase = offset
            }
        }
        return phase
    }

    private companion object {
        // 5 ms hops. The octave-wide search also covers the faster pre-tempo Android input.
        const val MIN_PERIOD = 68
        const val MAX_PERIOD = 136
        const val MIN_HISTORY = 800
        const val HISTORY_HOPS = 1600
        const val ANALYSIS_STEP = 100
        const val LAGS_PER_HOP = 32
        const val MIN_SCORE = 0.65f

        // Short runs a bar or two apart alternate with long stretches of uninterrupted playback.
        val BAR_GAPS = intArrayOf(2, 2, 6, 1, 16, 2, 5, 21, 2, 1, 10, 4, 32, 3, 8, 12)
    }
}
