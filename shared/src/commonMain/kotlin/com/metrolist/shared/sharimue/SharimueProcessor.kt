/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.sharimue

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh
import kotlin.random.Random

private const val DEFAULT_SAMPLE_RATE = 44100
private const val DEFAULT_CHANNELS = 2
private const val MAX_REPLAY_SECONDS = 10

// The oldest source frame must survive until the end of a shuffled replay.
private const val RING_SECONDS = MAX_REPLAY_SECONDS * 2 + 1
private const val FALLBACK_START_SECONDS = 10
private const val FALLBACK_BEAT_SECONDS = 0.6f
private const val SAMPLE_COOLDOWN_SECONDS = 20
private const val NEVER_FRAME = -1_000_000_000_000L
private const val MAX_VOICES = 16
private const val MAX_VOICE_MIX_REPLACEMENTS = 2
private const val MAX_DELAYED_LAUNCHES = 16
private const val MAX_SLICE_COUNT = 64
private const val OVERLAY_FADE_SECONDS = 0.004f
private const val EDGE_RAMP_SECONDS = 0.005f
private const val DUCK_ATTACK_SECONDS = 0.06f
private const val DUCK_RELEASE_SECONDS = 0.15f
private const val SIREN_STUTTER_CYCLE_SECONDS = 0.16f
private const val SIREN_STUTTER_ON_SECONDS = 0.08f
private const val SIREN_STUTTER_EDGE_SECONDS = 0.002f
private const val SUB_TRIM_WINDOW_SECONDS = 0.5f
private const val SUB_TRIM_UPDATE_SECONDS = 2L
private const val SUB_TRIM_MAX_SLEW_DB_PER_SECOND = 0.5f
private const val SUB_TRIM_MID_HP_HZ = 250f
private const val SUB_HISTOGRAM_BINS = 120
private const val SUB_HISTORY_WINDOWS = 120
private const val SUB_HISTOGRAM_MIN_DB = -10f
private const val SUB_HISTOGRAM_RANGE_DB = 35f
private const val SUB_TRIM_TARGET_RATIO_DB = 9f
private const val SUB_TRIM_MIN_DB = -6f
private const val RINGMOD_HZ = 25f
private const val FREEZE_TREMOLO_HZ = 5f
private const val SUB_CROSSOVER_HZ = 110f
private const val TELEPHONE_LOW_HZ = 350f
private const val TELEPHONE_HIGH_HZ = 3200f
private const val LP_DARKEN_START_HZ = 12000f
private const val LP_DARKEN_END_HZ = 700f
private const val BASS_DROP_RAMP_SECONDS = 0.01f
private const val TELEPHONE_RAMP_SECONDS = 0.04f
private const val LP_DARKEN_RAMP_SECONDS = 0.03f
private const val BITCRUSH_RAMP_SECONDS = 0.005f
private const val RINGMOD_RAMP_SECONDS = 0.01f
private const val WHOLE_FX_RAMP_SECONDS = 0.015f
private const val FAKE_ENDING_RAMP_SECONDS = 0.02f
private const val HIT_PEAK_CAP = 0.89f
private const val DRY_MIX = 0.7f
private const val WET_MIX = 1f - DRY_MIX
private const val TRACK_ENV_ATTACK_SECONDS = 0.02f
private const val TRACK_ENV_RELEASE_SECONDS = 0.25f
private const val OVERLAY_ENV_ATTACK_SECONDS = 0.005f
private const val OVERLAY_ENV_RELEASE_SECONDS = 0.15f
private const val OVERLAY_LIMIT_RELEASE_SECONDS = 0.20f
private const val OVERLAY_TRACK_RATIO = 1.1f
private const val OVERLAY_TRACK_RATIO_SQ = OVERLAY_TRACK_RATIO * OVERLAY_TRACK_RATIO
private val MIN_TRACK_ENERGY = dbToLinear(-50f).let { it * it }
private const val ENERGY_EPS = 1e-12f
private const val LOW_STATE_LOG_DB = -120f
private const val TWO_PI = 6.2831855f
private const val SOFT_LIMIT_THRESHOLD = 0.9f
private const val SOFT_LIMIT_CEILING = 0.99f
private const val REPLAY_NONE = 0
private const val REPLAY_LINEAR = 1
private const val REPLAY_REVERSE = 2
private const val REPLAY_LOOP = 3
private const val REPLAY_SLICES = 4
private const val CHANNEL_TRICK_LEFT_ONLY = 0
private const val CHANNEL_TRICK_SWAP = 1
private const val FREEZE_SLICE_SECONDS = 0.08f
private const val WORD_LOOP_SLICE_SECONDS = 0.4f
private const val MICRO_GLITCH_SPAN_SECONDS = 0.6f
private const val MICRO_GLITCH_SLICE_SECONDS = 0.08f
private const val SLICE_SHUFFLE_SECONDS = 0.3f
private const val REVERSE_SNIPPET_SECONDS = 1.5f
private const val VARISPEED_SPAN_SECONDS = 2f
private const val MIN_REPLAY_SPAN_SECONDS = 0.1f
private const val HOP_MS = 5L
private const val TRACK_LOW_BAND_HZ = 180f
private const val TRACK_HIGH_BAND_HZ = 1200f
private const val TRACK_REFRACTORY_MS = 120L
private const val TRACK_ONSET_HISTORY = 24
private const val TRACK_BEAT_INTERVALS = 12
private const val TRACK_FLUX_EMA = 0.05f
private const val TRACK_FLUX_K = 3f
private const val TRACK_MIN_BEAT_SECONDS = 0.30f
private const val TRACK_MAX_BEAT_SECONDS = 1.20f
private const val TRACK_BEAT_MAD_RATIO = 0.18f
private const val TRACK_MIN_BEAT_INTERVALS = 6
private const val TRACK_ONSET_FLOOR_DB = -50f
private const val FX_BASS_DROP = 0
private const val FX_TELEPHONE = 1
private const val FX_LP_DARKEN = 2
private const val FX_BITCRUSH = 3
private const val FX_RINGMOD = 4
private const val FX_WHISPER_BLAST = 5
private const val FX_FAKE_ENDING = 6
private const val FX_CHANNEL_TRICK = 7
private const val FX_SILENCE_CUT = 8
private const val FX_STUTTER = 9
private const val FX_FREEZE = 10
private const val FX_WORD_LOOP = 11
private const val FX_GLITCH = 12
private const val FX_VARISPEED = 13
private const val FX_REVERSE = 14
private const val FX_JUMP_BACK = 15
private const val FX_SLICE_SHUFFLE = 16
private const val FX_KIND_COUNT = 17

private fun dbToLinear(db: Float): Float = 10.0.pow(db / 20.0).toFloat()

private val BASS_DROP_GAIN = dbToLinear(-60f)
private val TELEPHONE_SUB_GAIN = dbToLinear(-10f)
private val WHISPER_GAIN = dbToLinear(-22f)
private val BLAST_GAIN = dbToLinear(6f)
private val FX_COOLDOWN_BARS = intArrayOf(4, 4, 6, 6, 6, 6, 10, 6, 8, 4, 6, 6, 6, 6, 6, 8, 8)

/**
 * Live "Sharimue" remix engine: adaptive sub trim, beat-aligned chaotic overlays, replay-based
 * stutters and music FX. Pure Kotlin and deterministic given the seed chosen in [onTrackStarted].
 *
 * Threading: one audio pipeline owns the processor. [processPcm16] and [processPcmFloat] must be
 * called from that audio thread only, along with [update], [configure] and [resetForSeek].
 * [onTrackStarted] publishes a new identity even when repeating the same track.
 */
class SharimueProcessor {
    private var appliedConfig = SharimueDefaults.DEFAULT_CONFIG
    private var runningConfig: SharimueConfig? = null
    private val emptyCategoryIndices = Array(SharimueSampleCategory.entries.size) { IntArray(0) }
    private var bank = BankState(emptyArray(), LongArray(0), emptyCategoryIndices)

    private var sampleRate = DEFAULT_SAMPLE_RATE
    private var channelCount = DEFAULT_CHANNELS
    private var configured = false
    private var seed = 0L
    private var rng = SharimueRng(0L)
    private var activeProfile = SharimueLevel.L2_SHARIMUE.profile

    private class TrackStart(
        val key: String?,
        val playIntro: Boolean = true,
    )

    @Volatile
    private var trackStart = TrackStart(null)
    private var runningTrack: TrackStart? = null

    private var framesProcessed = 0L
    private var ringCapacity = 0
    private var pendingRing: ReplayBuffer? = null
    private var ringL = FloatArray(0)
    private var ringR = FloatArray(0)
    private var ringWriteIndex = 0
    private var ringFilled = 0

    private var subLpA = Biquad.identity()
    private var subLpB = Biquad.identity()
    private var phoneHighpass = Biquad.identity()
    private var phoneLowpass = Biquad.identity()

    private var sampleCooldownFrames = 0L
    private var fallbackBeatFrames = 0L
    private var fallbackBarFrames = 0L
    private var fallbackStartFrame = 0L
    private var maxReplayFrames = 0L
    private var overlayFadeFrames = 0
    private var stutterCycleFrames = 0
    private var stutterOnFrames = 0
    private var stutterEdgeFrames = 0
    private var duckAttackCoeff = 1f
    private var duckReleaseCoeff = 1f
    private var trackEnvAttackCoeff = 1f
    private var trackEnvReleaseCoeff = 1f
    private var overlayEnvAttackCoeff = 1f
    private var overlayEnvReleaseCoeff = 1f
    private var overlayLimitReleaseCoeff = 1f
    private var subWindowFrames = 1
    private var subTrimUpdateFrames = 1L
    private var subTrimMaxSlewDbPerFrame = 0f
    private var hp250Coeff = 0f
    private var ringmodPhaseIncrement = 0f
    private var replayTremoloIncrement = 0f
    private var bassDropRampFrames = 1
    private var telephoneRampFrames = 1
    private var lpDarkenRampFrames = 1
    private var bitcrushRampFrames = 1
    private var ringmodRampFrames = 1
    private var wholeFxRampFrames = 1
    private var fakeEndingRampFrames = 1
    private var edgeRampFrames = 1
    private var bitCrushHoldLength = 1

    private var beatTracker = SharimueBeatTracker(DEFAULT_SAMPLE_RATE)
    private var gridLocked = false
    private var gridUsingFallback = false
    private var nextBarFrame = Long.MAX_VALUE
    private var barIndex = 0L
    private var schedulerStartFrame = 0L
    private var nextSceneAtFrame = NEVER_FRAME
    private var nextPhraseAtFrame = NEVER_FRAME
    private var nextMemeAtFrame = NEVER_FRAME
    private var nextPackAtFrame = NEVER_FRAME
    private var pendingPhrase = false

    private var subWindowAccum = 0
    private var subWindowSubEnergy = 0f
    private var subWindowMidEnergy = 0f
    private var hp250State = 0f
    private val subWindowHistory = FloatArray(SUB_HISTORY_WINDOWS)
    private val subHistogram = IntArray(SUB_HISTOGRAM_BINS)
    private var subHistogramCount = 0
    private var subHistogramWrite = 0
    private var subTrimDb = 0f
    private var subTrimTargetDb = 0f
    private var subTrimLinear = 1f
    private var nextSubTrimUpdateFrame = 0L

    private var bassDropStart = -1L
    private var bassDropEnd = -1L
    private var telephoneStart = -1L
    private var telephoneEnd = -1L
    private var lpDarkenStart = -1L
    private var lpDarkenEnd = -1L
    private var bitcrushStart = -1L
    private var bitcrushEnd = -1L
    private var ringmodStart = -1L
    private var ringmodEnd = -1L
    private var whisperStart = -1L
    private var whisperEnd = -1L
    private var blastStart = -1L
    private var blastEnd = -1L
    private var fakeEndingStart = -1L
    private var fakeEndingEnd = -1L
    private var silenceCutStart = -1L
    private var silenceCutEnd = -1L
    private var channelTrickStart = -1L
    private var channelTrickEnd = -1L
    private var channelTrickMode = CHANNEL_TRICK_LEFT_ONLY

    private var lpDarkenStateL = 0f
    private var lpDarkenStateR = 0f
    private var lpDarkenCoeff = 0f
    private var bitCrushHoldL = 0f
    private var bitCrushHoldR = 0f
    private var bitCrushCounter = 0
    private var ringmodPhase = 0f

    private var replayKind = REPLAY_NONE
    private var replayStartFrame = -1L
    private var replayEndFrame = -1L
    private var replaySourceStartAbs = 0L
    private var replaySourceLength = 0
    private var replayRate = 1f
    private var replaySliceFrames = 0
    private var replaySliceCount = 0
    private val replaySliceOrder = IntArray(MAX_SLICE_COUNT)
    private var replayTremolo = false
    private var replayTremoloPhase = 0f
    private var replayOutL = 0f
    private var replayOutR = 0f

    private val voices = Array(MAX_VOICES) { Voice() }
    private val delayedDue = LongArray(MAX_DELAYED_LAUNCHES) { -1L }
    private val delayedSamples = arrayOfNulls<SharimueLoadedSample>(MAX_DELAYED_LAUNCHES)
    private val delayedGain = FloatArray(MAX_DELAYED_LAUNCHES)
    private val delayedRate = FloatArray(MAX_DELAYED_LAUNCHES)
    private val delayedStutter = BooleanArray(MAX_DELAYED_LAUNCHES)
    private val delayedForeground = BooleanArray(MAX_DELAYED_LAUNCHES)
    private var delayedCount = 0
    private val lastCategoryLaunchFrame = LongArray(SharimueSampleCategory.entries.size) { NEVER_FRAME }
    private val lastFxFrame = LongArray(FX_KIND_COUNT) { NEVER_FRAME }
    private var voiceMixVoiceLaunches = 0
    private var voiceMixOtherLaunches = 0

    private var introGateEndFrame = 0L
    private var introLaunchCount = 0
    private val introLaunchDue = LongArray(2) { -1L }
    private val introLaunchDone = BooleanArray(2)
    private val introLaunchCategory = arrayOf(SharimueSampleCategory.SIREN, SharimueSampleCategory.SIREN)

    private var activeVoiceCount = 0
    private var trackEnvelopePrimed = false
    private var trackEnergyEnv = 0f
    private var overlayEnergyEnv = 0f
    private var overlayLimitGain = 1f
    private var duckEnv = 1f
    private var lastDuckTargetDb = 0f
    private var lastDuckTargetLinear = 1f
    private var duckTargetDb = 0f
    private var overlayOutL = 0f
    private var overlayOutR = 0f
    private var frameOutL = 0f
    private var frameOutR = 0f

    fun update(config: SharimueConfig) {
        if (!config.enabled) runningTrack = trackStart
        if (config == appliedConfig) return
        appliedConfig = config
        if (!config.enabled) {
            runningConfig = null
        } else {
            SharimueBankHolder.ensureLoaded(config.level)
        }
    }

    fun configure(
        sampleRate: Int,
        channels: Int,
    ) {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(channels > 0) { "channel count must be positive" }
        if (configured && this.sampleRate == sampleRate && channelCount == channels) return
        this.sampleRate = sampleRate
        channelCount = channels
        ringCapacity = sampleRate * RING_SECONDS
        pendingRing = null
        ringL = FloatArray(0)
        ringR = FloatArray(0)
        ringWriteIndex = 0
        ringFilled = 0
        subLpA = Biquad.lowpass(sampleRate, SUB_CROSSOVER_HZ, 0.54119610f)
        subLpB = Biquad.lowpass(sampleRate, SUB_CROSSOVER_HZ, 1.30656296f)
        phoneHighpass = Biquad.highpass(sampleRate, TELEPHONE_LOW_HZ, 0.70710678f)
        phoneLowpass = Biquad.lowpass(sampleRate, TELEPHONE_HIGH_HZ, 0.70710678f)
        beatTracker = SharimueBeatTracker(sampleRate)
        sampleCooldownFrames = SAMPLE_COOLDOWN_SECONDS * sampleRate.toLong()
        fallbackBeatFrames = (FALLBACK_BEAT_SECONDS * sampleRate).roundToInt().coerceAtLeast(1).toLong()
        fallbackBarFrames = fallbackBeatFrames * 4L
        fallbackStartFrame = FALLBACK_START_SECONDS * sampleRate.toLong()
        maxReplayFrames = MAX_REPLAY_SECONDS * sampleRate.toLong()
        overlayFadeFrames = (OVERLAY_FADE_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
        stutterCycleFrames = (SIREN_STUTTER_CYCLE_SECONDS * sampleRate).roundToInt().coerceAtLeast(4)
        stutterOnFrames = (SIREN_STUTTER_ON_SECONDS * sampleRate).roundToInt().coerceAtLeast(2)
        stutterEdgeFrames = (SIREN_STUTTER_EDGE_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
        duckAttackCoeff = 1f - exp(-1f / (DUCK_ATTACK_SECONDS * sampleRate))
        duckReleaseCoeff = 1f - exp(-1f / (DUCK_RELEASE_SECONDS * sampleRate))
        trackEnvAttackCoeff = 1f - exp(-1f / (TRACK_ENV_ATTACK_SECONDS * sampleRate))
        trackEnvReleaseCoeff = 1f - exp(-1f / (TRACK_ENV_RELEASE_SECONDS * sampleRate))
        overlayEnvAttackCoeff = 1f - exp(-1f / (OVERLAY_ENV_ATTACK_SECONDS * sampleRate))
        overlayEnvReleaseCoeff = 1f - exp(-1f / (OVERLAY_ENV_RELEASE_SECONDS * sampleRate))
        overlayLimitReleaseCoeff = 1f - exp(-1f / (OVERLAY_LIMIT_RELEASE_SECONDS * sampleRate))
        subWindowFrames = (SUB_TRIM_WINDOW_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
        subTrimUpdateFrames = SUB_TRIM_UPDATE_SECONDS * sampleRate.toLong()
        subTrimMaxSlewDbPerFrame = SUB_TRIM_MAX_SLEW_DB_PER_SECOND / sampleRate
        hp250Coeff = 1f - exp(-2f * PI.toFloat() * SUB_TRIM_MID_HP_HZ / sampleRate)
        ringmodPhaseIncrement = RINGMOD_HZ / sampleRate
        replayTremoloIncrement = TWO_PI * FREEZE_TREMOLO_HZ / sampleRate
        bassDropRampFrames = (BASS_DROP_RAMP_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
        telephoneRampFrames = (TELEPHONE_RAMP_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
        lpDarkenRampFrames = (LP_DARKEN_RAMP_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
        bitcrushRampFrames = (BITCRUSH_RAMP_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
        ringmodRampFrames = (RINGMOD_RAMP_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
        wholeFxRampFrames = (WHOLE_FX_RAMP_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
        fakeEndingRampFrames = (FAKE_ENDING_RAMP_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
        edgeRampFrames = (EDGE_RAMP_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
        bitCrushHoldLength = (sampleRate / 8000f).roundToInt().coerceAtLeast(1)
        configured = true
        runningConfig = null
    }

    fun onTrackStarted(
        seedKey: String?,
        playIntro: Boolean = true,
    ) {
        trackStart = TrackStart(seedKey, playIntro)
    }

    private fun prepareBlock(): Boolean {
        val config = appliedConfig
        if (!configured || !config.enabled) return false
        // Levels 1 and 2 have no replay effects and do not need a history buffer.
        if (config.level >= SharimueLevel.L3_BREDYATINA && ringL.isEmpty()) ensureRing()
        // Never spend scheduled events while the active level's WAVs are still loading.
        val status = SharimueBankHolder.status.value
        if (!status.canStart(config.level)) return false
        if (bank.samples !== status.samples) adoptBank(status)
        if (bank.samples.isEmpty()) return false
        val track = trackStart
        val running = runningConfig
        val scheduleChanged =
            running == null ||
                running.level != config.level ||
                running.seedMode != config.seedMode
        if (runningTrack !== track || scheduleChanged) {
            val key = track.key
            seed =
                if (config.seedMode == SharimueSeedMode.PER_TRACK && key != null) {
                    seedFromKey(key)
                } else {
                    Random.Default.nextLong()
                }
            resetMusicalState(playIntro = runningTrack === track || track.playIntro)
            runningTrack = track
        } else {
            val previousFrequency = frequencyScale(running)
            val currentFrequency = frequencyScale(config)
            if (previousFrequency != currentFrequency) {
                rescalePendingSchedules(framesProcessed, previousFrequency / currentFrequency)
            }
        }
        // Frequency and sound-group controls apply live without restarting the schedule or reseeding.
        runningConfig = config
        return true
    }

    /** Drops audio history and active effects after a seek while keeping the seed, RNG and configuration. */
    fun resetForSeek(resuming: Boolean = false) {
        if (!configured) return
        val track = trackStart
        if (resuming && runningTrack !== track) trackStart = TrackStart(track.key, playIntro = false)
        // Replay reads use absolute frame numbers. Keep the write cursor on the same timeline.
        ringWriteIndex = (framesProcessed % ringCapacity).toInt()
        introLaunchCount = 0
        introGateEndFrame = 0L
        schedulerStartFrame = 0L
        ringFilled = 0
        beatTracker.reset()
        gridLocked = false
        gridUsingFallback = false
        nextBarFrame = Long.MAX_VALUE
        barIndex = 0L

        subLpA.reset()
        subLpB.reset()
        phoneHighpass.reset()
        phoneLowpass.reset()
        subWindowAccum = 0
        subWindowSubEnergy = 0f
        subWindowMidEnergy = 0f
        hp250State = 0f
        subWindowHistory.fill(0f)
        subHistogram.fill(0)
        subHistogramCount = 0
        subHistogramWrite = 0
        subTrimDb = 0f
        subTrimTargetDb = 0f
        subTrimLinear = 1f
        nextSubTrimUpdateFrame = framesProcessed + subTrimUpdateFrames

        bassDropStart = -1L
        bassDropEnd = -1L
        telephoneStart = -1L
        telephoneEnd = -1L
        lpDarkenStart = -1L
        lpDarkenEnd = -1L
        bitcrushStart = -1L
        bitcrushEnd = -1L
        ringmodStart = -1L
        ringmodEnd = -1L
        whisperStart = -1L
        whisperEnd = -1L
        blastStart = -1L
        blastEnd = -1L
        fakeEndingStart = -1L
        fakeEndingEnd = -1L
        silenceCutStart = -1L
        silenceCutEnd = -1L
        channelTrickStart = -1L
        channelTrickEnd = -1L
        channelTrickMode = CHANNEL_TRICK_LEFT_ONLY
        lpDarkenStateL = 0f
        lpDarkenStateR = 0f
        lpDarkenCoeff = 0f
        bitCrushHoldL = 0f
        bitCrushHoldR = 0f
        bitCrushCounter = 0
        ringmodPhase = 0f

        replayKind = REPLAY_NONE
        replayStartFrame = -1L
        replayEndFrame = -1L
        replaySourceStartAbs = 0L
        replaySourceLength = 0
        replayRate = 1f
        replaySliceFrames = 0
        replaySliceCount = 0
        replaySliceOrder.fill(0)
        replayTremolo = false
        replayTremoloPhase = 0f
        replayOutL = 0f
        replayOutR = 0f

        activeVoiceCount = 0
        for (voice in voices) {
            voice.active = false
            voice.sample = null
            voice.elapsedFrames = 0
            voice.totalOutputFrames = 0
        }
        delayedDue.fill(-1L)
        for (index in delayedSamples.indices) delayedSamples[index] = null
        delayedCount = 0
        pendingPhrase = false
        trackEnvelopePrimed = false
        trackEnergyEnv = 0f
        overlayEnergyEnv = 0f
        overlayLimitGain = 1f
        duckEnv = 1f
        lastDuckTargetDb = 0f
        lastDuckTargetLinear = 1f
        duckTargetDb = 0f
        overlayOutL = 0f
        overlayOutR = 0f
        frameOutL = 0f
        frameOutR = 0f
    }

    private fun adoptBank(status: SharimueBankStatus) {
        val oldStamps = bank.lastPlayedFrame
        val stamps = LongArray(status.samples.size) { NEVER_FRAME }
        val keep = minOf(oldStamps.size, stamps.size)
        if (keep > 0) oldStamps.copyInto(stamps, 0, 0, keep)
        bank = BankState(status.samples, stamps, status.categoryIndices)
    }

    private fun ensureRing() {
        val pending = pendingRing ?: ReplayBuffer(ringCapacity).also { pendingRing = it }
        val channels = pending.channels ?: return
        ringL = channels.first
        ringR = channels.second
        ringWriteIndex = (framesProcessed % ringCapacity).toInt()
        ringFilled = 0
        pendingRing = null
    }

    // Allocate the multi-megabyte history off the render thread. A format change drops
    // the pending object, so a late allocation cannot replace a newer format's buffers.
    private class ReplayBuffer(
        capacity: Int,
    ) {
        @Volatile
        var channels: Pair<FloatArray, FloatArray>? = null
            private set

        init {
            CoroutineScope(Dispatchers.Default).launch {
                channels = FloatArray(capacity) to FloatArray(capacity)
            }
        }
    }

    fun processPcm16(
        samples: ShortArray,
        count: Int = samples.size,
    ) {
        if (count <= 0 || !prepareBlock()) return
        processFrames(
            sampleCount = count,
            read = { index -> samples[index] / 32768f },
            write = { index, value ->
                samples[index] =
                    (value * 32768f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            },
        )
    }

    fun processPcmFloat(
        samples: FloatArray,
        count: Int = samples.size,
    ) {
        if (count <= 0 || !prepareBlock()) return
        processFrames(
            sampleCount = count,
            read = { index -> samples[index] },
            write = { index, value -> samples[index] = value },
        )
    }

    private inline fun processFrames(
        sampleCount: Int,
        read: (Int) -> Float,
        write: (Int, Float) -> Unit,
    ) {
        val frames = sampleCount / channelCount
        for (frame in 0 until frames) {
            val base = frame * channelCount
            val inL: Float
            val inR: Float
            if (channelCount == 1) {
                val mono = read(base)
                inL = mono
                inR = mono
            } else {
                inL = read(base)
                inR = read(base + 1)
            }
            renderFrame(inL, inR)
            if (channelCount == 1) {
                write(base, 0.5f * (frameOutL + frameOutR))
            } else {
                write(base, frameOutL)
                write(base + 1, frameOutR)
            }
        }
    }

    private fun frequencyScale(config: SharimueConfig = appliedConfig): Float =
        config.frequencyPercent.coerceIn(
            SharimueDefaults.FREQUENCY_MIN_PERCENT,
            SharimueDefaults.FREQUENCY_MAX_PERCENT,
        ) / 100f

    private fun rescalePendingSchedules(
        currentFrame: Long,
        ratio: Float,
    ) {
        nextSceneAtFrame = rescalePendingFrame(nextSceneAtFrame, currentFrame, ratio)
        nextPhraseAtFrame = rescalePendingFrame(nextPhraseAtFrame, currentFrame, ratio)
        nextMemeAtFrame = rescalePendingFrame(nextMemeAtFrame, currentFrame, ratio)
        nextPackAtFrame = rescalePendingFrame(nextPackAtFrame, currentFrame, ratio)
    }

    private fun rescalePendingFrame(
        scheduledFrame: Long,
        currentFrame: Long,
        ratio: Float,
    ): Long {
        if (scheduledFrame == NEVER_FRAME || scheduledFrame <= currentFrame) return scheduledFrame
        val remaining = ((scheduledFrame - currentFrame) * ratio).roundToLong().coerceAtLeast(1L)
        return currentFrame + remaining
    }

    private fun scaledSeconds(
        seconds: Float,
        scale: Float,
    ): Float = if (scale == 1f) seconds else seconds / scale

    private fun scaledChance(
        probability: Float,
        scale: Float,
    ): Boolean = rng.chance(if (scale == 1f) probability else (probability * scale).coerceIn(0f, 1f))

    private fun categoryEnabled(category: SharimueSampleCategory): Boolean =
        when (category) {
            SharimueSampleCategory.SIREN,
            SharimueSampleCategory.HORN,
            SharimueSampleCategory.SIGNAL,
            -> appliedConfig.sirensEnabled

            SharimueSampleCategory.VOICE,
            SharimueSampleCategory.PHRASE,
            SharimueSampleCategory.HIT,
            SharimueSampleCategory.MEME,
            SharimueSampleCategory.PACK,
            -> appliedConfig.memesVoicesHitsEnabled
        }

    private fun resetMusicalState(playIntro: Boolean) {
        val profile = appliedConfig.level.profile
        activeProfile = profile
        framesProcessed = 0L
        resetForSeek()
        rng = SharimueRng(seed)
        lastCategoryLaunchFrame.fill(NEVER_FRAME)
        lastFxFrame.fill(NEVER_FRAME)
        voiceMixVoiceLaunches = 0
        voiceMixOtherLaunches = 0
        bank.lastPlayedFrame.fill(NEVER_FRAME)

        val gateFrames = if (playIntro) (profile.introGateSec * sampleRate).roundToInt().toLong() else 0L
        introGateEndFrame = gateFrames
        // Give immediate feedback even on the sparse levels. Subsequent scenes keep their cadence.
        introLaunchCount =
            when {
                !playIntro -> 0
                profile.introGateSec >= 6f -> 2
                else -> 1
            }
        introLaunchDone.fill(false)
        introLaunchDue[0] = secondsFrames(0.35f)
        introLaunchCategory[0] =
            if (profile.voiceProb == 0f || rng.chance(0.55f)) SharimueSampleCategory.SIREN else SharimueSampleCategory.VOICE
        if (introLaunchCount == 2) {
            introLaunchDue[1] = (gateFrames * 0.55f).toLong()
            introLaunchCategory[1] =
                if (introLaunchCategory[0] == SharimueSampleCategory.SIREN) SharimueSampleCategory.VOICE else SharimueSampleCategory.SIREN
        }

        schedulerStartFrame = gateFrames
        val frequency = frequencyScale()
        nextSceneAtFrame = schedulerStartFrame + rangeFrames(profile.sceneIntervalSec, frequency)
        nextPhraseAtFrame =
            if (profile.phraseEverySec > 0f) {
                schedulerStartFrame + secondsFrames(scaledSeconds(profile.phraseEverySec * rngRange(0.8f, 1.2f), frequency))
            } else {
                NEVER_FRAME
            }
        nextMemeAtFrame =
            if (profile.memeEverySec.endInclusive > 0f) {
                schedulerStartFrame + rangeFrames(profile.memeEverySec, frequency)
            } else {
                NEVER_FRAME
            }
        nextPackAtFrame =
            if (profile.packPerMin > 0f) {
                schedulerStartFrame + secondsFrames(scaledSeconds(60f / profile.packPerMin * rngRange(0.7f, 1.3f), frequency))
            } else {
                NEVER_FRAME
            }
    }

    private fun renderFrame(
        inL: Float,
        inR: Float,
    ) {
        val frame = framesProcessed
        beatTracker.feed(0.5f * (inL + inR), frame)
        updateBeatGrid(frame)
        if (gridLocked && frame >= nextBarFrame) {
            val barFrames = if (gridUsingFallback) fallbackBarFrames else barFramesForCurrentBeat()
            nextBarFrame = maxOf(nextBarFrame + barFrames, frame + 1L)
            barIndex++
            if (frame >= schedulerStartFrame) onBarBoundary(frame, activeProfile)
        }
        processIntroLaunches(frame)
        processDelayedLaunches(frame)
        if (nextMemeAtFrame != NEVER_FRAME && frame >= nextMemeAtFrame) {
            val interval = activeProfile.memeEverySec
            val periodic = interval.endInclusive > 0f
            if (categoryEnabled(SharimueSampleCategory.MEME) && (!periodic || rng.chance(activeProfile.memeProb))) {
                launchMeme(frame, activeProfile)
            }
            nextMemeAtFrame = if (periodic) frame + rangeFrames(interval, frequencyScale()) else NEVER_FRAME
        }

        if (ringL.isNotEmpty()) {
            ringL[ringWriteIndex] = inL
            ringR[ringWriteIndex] = inR
            ringWriteIndex++
            if (ringWriteIndex >= ringCapacity) ringWriteIndex = 0
            if (ringFilled < ringCapacity) ringFilled++
        }

        var srcL = inL
        var srcR = inR
        var replayed = false
        if (replayKind != REPLAY_NONE && replayStartFrame >= 0L && frame >= replayStartFrame && frame < replayEndFrame) {
            readReplay(frame)
            srcL = replayOutL
            srcR = replayOutR
            replayed = true
        }

        val subL = subLpB.process(subLpA.process(srcL, 0), 0)
        val subR = subLpB.process(subLpA.process(srcR, 1), 1)
        updateSubTrim(frame, srcL, srcR, subL, subR)

        var restL = srcL - subL
        var restR = srcR - subR
        var subOutL = subL * subTrimLinear
        var subOutR = subR * subTrimLinear
        var restModified = false

        if (bassDropStart >= 0L && frame < bassDropEnd) {
            val mix = segmentMix(bassDropStart, bassDropEnd, frame, bassDropRampFrames)
            val gain = 1f + (BASS_DROP_GAIN - 1f) * mix
            restL *= gain
            restR *= gain
            restModified = true
        }
        if (telephoneStart >= 0L && frame < telephoneEnd) {
            val mix = segmentMix(telephoneStart, telephoneEnd, frame, telephoneRampFrames)
            val bandL = phoneLowpass.process(phoneHighpass.process(restL, 0), 0)
            val bandR = phoneLowpass.process(phoneHighpass.process(restR, 1), 1)
            restL += (bandL - restL) * mix
            restR += (bandR - restR) * mix
            val subGain = 1f + (TELEPHONE_SUB_GAIN - 1f) * mix
            subOutL *= subGain
            subOutR *= subGain
            restModified = true
        }
        if (lpDarkenStart >= 0L && frame < lpDarkenEnd) {
            val elapsed = frame - lpDarkenStart
            if ((elapsed and 15L) == 0L) {
                val total = (lpDarkenEnd - lpDarkenStart).coerceAtLeast(1L).toFloat()
                val progress = (elapsed.toFloat() / total).coerceIn(0f, 1f)
                val cutoff = LP_DARKEN_START_HZ * (LP_DARKEN_END_HZ / LP_DARKEN_START_HZ).pow(progress)
                lpDarkenCoeff = 1f - exp(-2f * PI.toFloat() * cutoff / sampleRate)
            }
            val mix = segmentMix(lpDarkenStart, lpDarkenEnd, frame, lpDarkenRampFrames)
            lpDarkenStateL += lpDarkenCoeff * (restL - lpDarkenStateL)
            lpDarkenStateR += lpDarkenCoeff * (restR - lpDarkenStateR)
            restL += (lpDarkenStateL - restL) * mix
            restR += (lpDarkenStateR - restR) * mix
            restModified = true
        }
        if (bitcrushStart >= 0L && frame < bitcrushEnd) {
            if (bitCrushCounter <= 0) {
                bitCrushHoldL = restL
                bitCrushHoldR = restR
                bitCrushCounter = bitCrushHoldLength
            }
            bitCrushCounter--
            val mix = segmentMix(bitcrushStart, bitcrushEnd, frame, bitcrushRampFrames)
            val crushedL = quantize8(bitCrushHoldL)
            val crushedR = quantize8(bitCrushHoldR)
            restL += (crushedL - restL) * mix
            restR += (crushedR - restR) * mix
            restModified = true
        }
        if (ringmodStart >= 0L && frame < ringmodEnd) {
            ringmodPhase += ringmodPhaseIncrement
            if (ringmodPhase >= 1f) ringmodPhase -= 1f
            val mod = 0.6f + 0.4f * sin(TWO_PI * ringmodPhase)
            val mix = segmentMix(ringmodStart, ringmodEnd, frame, ringmodRampFrames)
            val factor = 1f + (mod - 1f) * mix
            restL *= factor
            restR *= factor
            restModified = true
        }

        if (activeVoiceCount > 0) {
            val inputEnergy = 0.5f * (inL * inL + inR * inR)
            if (!trackEnvelopePrimed) {
                trackEnergyEnv = inputEnergy
                trackEnvelopePrimed = true
            } else {
                val trackCoeff = if (inputEnergy > trackEnergyEnv) trackEnvAttackCoeff else trackEnvReleaseCoeff
                trackEnergyEnv += (inputEnergy - trackEnergyEnv) * trackCoeff
            }
        }

        processOverlays(frame)
        if (overlayOutL != 0f || overlayOutR != 0f) applyOverlayLimit()
        if (duckTargetDb != lastDuckTargetDb) {
            lastDuckTargetDb = duckTargetDb
            lastDuckTargetLinear = if (duckTargetDb >= 0f) 1f else dbToLinear(duckTargetDb)
        }
        if (duckEnv != lastDuckTargetLinear) {
            val coeff = if (lastDuckTargetLinear < duckEnv) duckAttackCoeff else duckReleaseCoeff
            duckEnv += (lastDuckTargetLinear - duckEnv) * coeff
            if (abs(duckEnv - lastDuckTargetLinear) < 1e-4f) duckEnv = lastDuckTargetLinear
        }

        var mainModified = restModified || subTrimLinear != 1f || replayed
        var musicL: Float
        var musicR: Float
        if (restModified || subTrimLinear != 1f) {
            musicL = subOutL + restL
            musicR = subOutR + restR
        } else {
            musicL = srcL
            musicR = srcR
        }

        var musicGain = duckEnv
        if (duckEnv != 1f) mainModified = true
        if (whisperStart >= 0L && frame < whisperEnd) {
            val mix = segmentMix(whisperStart, whisperEnd, frame, wholeFxRampFrames)
            musicGain *= 1f + (WHISPER_GAIN - 1f) * mix
            mainModified = true
        }
        if (blastStart >= 0L && frame < blastEnd) {
            val mix = segmentMix(blastStart, blastEnd, frame, wholeFxRampFrames)
            musicGain *= 1f + (BLAST_GAIN - 1f) * mix
            mainModified = true
        }
        if (fakeEndingStart >= 0L && frame < fakeEndingEnd) {
            val mix = segmentMix(fakeEndingStart, fakeEndingEnd, frame, fakeEndingRampFrames)
            musicGain *= 1f - mix
            mainModified = true
        }
        if (silenceCutStart >= 0L && frame < silenceCutEnd) {
            musicGain *= 1f - edgeMix(silenceCutStart, silenceCutEnd, frame)
            mainModified = true
        }
        musicL *= musicGain
        musicR *= musicGain

        if (channelTrickStart >= 0L && frame < channelTrickEnd) {
            val mix = edgeMix(channelTrickStart, channelTrickEnd, frame)
            val trickL: Float
            val trickR: Float
            if (channelTrickMode == CHANNEL_TRICK_LEFT_ONLY) {
                trickL = musicL
                trickR = 0f
            } else {
                trickL = musicR
                trickR = musicL
            }
            musicL += (trickL - musicL) * mix
            musicR += (trickR - musicR) * mix
            mainModified = true
        }

        // Keep an unprocessed dry layer of the main track at every point, including intro gating,
        // whisper/blast, fake endings, channel tricks, replays and destructive FX.
        if (mainModified) {
            musicL = musicL * WET_MIX + inL * DRY_MIX
            musicR = musicR * WET_MIX + inR * DRY_MIX
        } else {
            musicL = inL
            musicR = inR
        }
        var outL = musicL + overlayOutL
        var outR = musicR + overlayOutR
        if (outL > SOFT_LIMIT_THRESHOLD || outL < -SOFT_LIMIT_THRESHOLD) outL = softLimit(outL)
        if (outR > SOFT_LIMIT_THRESHOLD || outR < -SOFT_LIMIT_THRESHOLD) outR = softLimit(outR)
        frameOutL = outL
        frameOutR = outR
        framesProcessed = frame + 1L
    }

    private fun updateBeatGrid(frame: Long) {
        if (!gridLocked) {
            if (beatTracker.locked) {
                gridLocked = true
                gridUsingFallback = false
                nextBarFrame = frame + barFramesForCurrentBeat()
            } else if (frame >= fallbackStartFrame) {
                gridLocked = true
                gridUsingFallback = true
                nextBarFrame = frame
            }
        } else if (gridUsingFallback && beatTracker.locked) {
            gridUsingFallback = false
            nextBarFrame = frame + barFramesForCurrentBeat()
        }
    }

    private fun barFramesForCurrentBeat(): Long {
        val period = beatTracker.beatPeriodFrames
        return if (period > 0f) (period * 4f).roundToInt().coerceAtLeast(4).toLong() else fallbackBarFrames
    }

    private fun currentBeatFrames(): Long {
        val period = beatTracker.beatPeriodFrames
        return if (period > 0f) period.roundToInt().coerceAtLeast(1).toLong() else fallbackBeatFrames
    }

    private fun currentBarFrames(): Long = currentBeatFrames() * 4L

    private fun beatsToFrames(beats: Float): Long = (currentBeatFrames().toFloat() * beats).roundToInt().toLong().coerceAtLeast(1L)

    private fun secondsFrames(seconds: Float): Long = (seconds * sampleRate).roundToInt().toLong().coerceAtLeast(1L)

    private fun rangeFrames(
        range: ClosedFloatingPointRange<Float>,
        frequencyScale: Float = 1f,
    ): Long {
        val seconds = rngRange(range.start, range.endInclusive)
        return secondsFrames(scaledSeconds(seconds, frequencyScale))
    }

    private fun rngRange(
        min: Float,
        max: Float,
    ): Float = min + (max - min) * rng.nextFloat()

    private fun onBarBoundary(
        frame: Long,
        profile: SharimueLevelProfile,
    ) {
        val frequency = frequencyScale()
        if (pendingPhrase) {
            pendingPhrase = false
            launchSingle(SharimueSampleCategory.PHRASE, frame, foreground = true, ignoreCooldown = false)
        } else if (categoryEnabled(SharimueSampleCategory.PHRASE) && profile.phraseEverySec > 0f && frame >= nextPhraseAtFrame) {
            pendingPhrase = true
            startBassDrop(frame, currentBarFrames().coerceAtLeast(1L))
            lastFxFrame[FX_BASS_DROP] = frame
            nextPhraseAtFrame =
                frame + secondsFrames(scaledSeconds(profile.phraseEverySec * rngRange(0.8f, 1.2f), frequency))
        }
        if (frame >= nextSceneAtFrame) {
            launchScene(frame, profile)
            nextSceneAtFrame = frame + rangeFrames(profile.sceneIntervalSec, frequency)
        }

        if (categoryEnabled(SharimueSampleCategory.PACK) && profile.packPerMin > 0f && frame >= nextPackAtFrame) {
            val foreground = rng.chance(profile.packForegroundProb)
            launchPack(frame, foreground)
            nextPackAtFrame =
                frame + secondsFrames(scaledSeconds(60f / profile.packPerMin * rngRange(0.7f, 1.3f), frequency))
        }
        rollManipulations(frame, profile, frequency)
    }

    private fun launchScene(
        frame: Long,
        profile: SharimueLevelProfile,
    ) {
        // Memes are an additional lane, not a replacement for up to 90% of the regular scenes.
        val sirensEnabled = appliedConfig.sirensEnabled
        val otherSoundsEnabled = appliedConfig.memesVoicesHitsEnabled
        if (otherSoundsEnabled && profile.memeEverySec.endInclusive == 0f && rng.chance(profile.memeProb)) {
            nextMemeAtFrame = frame + beatsToFrames(2f)
        }
        val sirenWeight = if (sirensEnabled) profile.sirenProb else 0f
        val hornWeight = if (sirensEnabled) profile.hornProb else 0f
        val signalWeight = if (sirensEnabled) profile.signalProb else 0f
        val hitWeight = if (otherSoundsEnabled) profile.hitProb else 0f
        val voiceWeight = if (otherSoundsEnabled) profile.voiceProb else 0f
        val total = sirenWeight + hornWeight + signalWeight + hitWeight + voiceWeight
        if (total <= 0f) return
        var pick = rng.nextFloat() * total
        if (pick < sirenWeight) {
            launchSirenBurst(frame, profile)
            return
        }
        pick -= sirenWeight
        if (pick < hornWeight) {
            launchSingle(SharimueSampleCategory.HORN, frame, foreground = true, ignoreCooldown = false)
            return
        }
        pick -= hornWeight
        if (pick < signalWeight) {
            launchSingle(SharimueSampleCategory.SIGNAL, frame, foreground = true, ignoreCooldown = false)
            return
        }
        pick -= signalWeight
        if (pick < hitWeight) {
            launchSingle(SharimueSampleCategory.HIT, frame, foreground = true, ignoreCooldown = false)
            return
        }
        launchVoice(frame, profile)
    }

    private fun launchSingle(
        category: SharimueSampleCategory,
        frame: Long,
        foreground: Boolean,
        ignoreCooldown: Boolean,
    ): Boolean {
        if (!categoryEnabled(category)) return false
        if (!ignoreCooldown && !categoryCooldownPassed(category, frame)) return false
        val sample = pickSample(category, frame) ?: return false
        val activated = activateVoice(sample, overlayGain(sample, category, foreground), rateFor(sample, 1f), false, foreground)
        if (activated) lastCategoryLaunchFrame[category.ordinal] = frame
        return activated
    }

    private fun launchVoice(
        frame: Long,
        profile: SharimueLevelProfile,
    ): Boolean {
        if (!categoryEnabled(SharimueSampleCategory.VOICE)) return false
        if (!categoryCooldownPassed(SharimueSampleCategory.VOICE, frame)) return false
        val count = if (rng.chance(profile.voiceOverlapProb)) 2 else 1
        var launched = false
        for (index in 0 until count) {
            val sample = pickSample(SharimueSampleCategory.VOICE, frame) ?: break
            val pitchMultiplier =
                if (rng.chance(profile.voicePitchProb)) semitoneMultiplier(rngRange(-6f, 6f)) else 1f
            val gain = overlayGain(sample, SharimueSampleCategory.VOICE, true)
            if (activateVoice(sample, gain, rateFor(sample, pitchMultiplier), false, true)) launched = true
        }
        if (launched) lastCategoryLaunchFrame[SharimueSampleCategory.VOICE.ordinal] = frame
        return launched
    }

    private fun launchSirenBurst(
        frame: Long,
        profile: SharimueLevelProfile,
    ): Boolean {
        if (!categoryEnabled(SharimueSampleCategory.SIREN)) return false
        if (!categoryCooldownPassed(SharimueSampleCategory.SIREN, frame)) return false
        val total =
            when {
                rng.chance(profile.sirenOrchestraProb) -> 4 + rng.nextInt(2)
                rng.chance(profile.clusterProb) -> 2 + rng.nextInt(2)
                else -> 1
            }
        var launched = false
        for (index in 0 until total) {
            val sample = pickSample(SharimueSampleCategory.SIREN, frame) ?: break
            val stutter = rng.chance(profile.sirenStutterProb)
            val gain = overlayGain(sample, SharimueSampleCategory.SIREN, true)
            val rate = rateFor(sample, 1f)
            if (index == 0) {
                if (!activateVoice(sample, gain, rate, stutter, true)) break
                launched = true
            } else {
                val offsetSeconds =
                    if (total >= 4) {
                        0.25f + 1.1f * (index - 1) / (total - 1)
                    } else {
                        0.08f + 0.14f * (index - 1)
                    }
                val due = frame + (offsetSeconds * sampleRate).roundToInt().toLong().coerceAtLeast(1L)
                if (enqueueDelayed(due, sample, gain, rate, stutter, true)) launched = true
            }
        }
        if (launched) lastCategoryLaunchFrame[SharimueSampleCategory.SIREN.ordinal] = frame
        return launched
    }

    private fun launchMeme(
        frame: Long,
        profile: SharimueLevelProfile,
    ) {
        if (!categoryEnabled(SharimueSampleCategory.MEME)) return
        if (!categoryCooldownPassed(SharimueSampleCategory.MEME, frame)) return
        val foreground = rng.chance(profile.memeForegroundProb)
        if (launchVoiceMixReplacement(frame, profile, SharimueSampleCategory.MEME, foreground)) {
            // Keep the original lane's pacing so rebalancing does not raise the overlay tempo.
            lastCategoryLaunchFrame[SharimueSampleCategory.MEME.ordinal] = frame
            return
        }
        val sample = pickSample(SharimueSampleCategory.MEME, frame) ?: return
        val gain = overlayGain(sample, SharimueSampleCategory.MEME, foreground)
        if (activateVoice(sample, gain, rateFor(sample, 1f), false, foreground)) {
            lastCategoryLaunchFrame[SharimueSampleCategory.MEME.ordinal] = frame
        }
    }

    private fun launchPack(
        frame: Long,
        foreground: Boolean,
    ) {
        if (!categoryEnabled(SharimueSampleCategory.PACK)) return
        if (!categoryCooldownPassed(SharimueSampleCategory.PACK, frame)) return
        val profile = activeProfile
        if (launchVoiceMixReplacement(frame, profile, SharimueSampleCategory.PACK, foreground)) {
            // Keep the original lane's pacing so rebalancing does not raise the overlay tempo.
            lastCategoryLaunchFrame[SharimueSampleCategory.PACK.ordinal] = frame
            return
        }
        val sample = pickSample(SharimueSampleCategory.PACK, frame) ?: return
        val gain = overlayGain(sample, SharimueSampleCategory.PACK, foreground)
        if (activateVoice(sample, gain, rateFor(sample, 1f), false, foreground)) {
            lastCategoryLaunchFrame[SharimueSampleCategory.PACK.ordinal] = frame
        }
    }

    /** Replaces one MEME/PACK slot with one VOICE sample, keeping the slot's gain and background flag. */
    private fun launchVoiceMixReplacement(
        frame: Long,
        profile: SharimueLevelProfile,
        slotCategory: SharimueSampleCategory,
        foreground: Boolean,
    ): Boolean {
        if (!categoryEnabled(slotCategory) || !categoryEnabled(SharimueSampleCategory.VOICE)) return false
        if (!voiceMixNeedsVoice(profile)) return false
        if (voiceMixReplacementCount() >= MAX_VOICE_MIX_REPLACEMENTS) return false
        val sample = pickSample(SharimueSampleCategory.VOICE, frame) ?: return false
        val pitchMultiplier =
            if (rng.chance(profile.voicePitchProb)) semitoneMultiplier(rngRange(-6f, 6f)) else 1f
        val gain = overlayGain(sample, slotCategory, foreground)
        val activated =
            activateVoice(
                sample = sample,
                gain = gain,
                rate = rateFor(sample, pitchMultiplier),
                stutter = false,
                foreground = foreground,
                slotCategory = slotCategory,
            )
        return activated
    }

    private fun voiceMixReplacementCount(): Int {
        var count = 0
        for (voice in voices) {
            if (!voice.active) continue
            val sample = voice.sample ?: continue
            if (voice.category != sample.def.category) count++
        }
        return count
    }

    private fun voiceMixNeedsVoice(profile: SharimueLevelProfile): Boolean {
        val target = profile.voiceMixShare
        if (target <= 0f || target >= 1f) return false
        return (1f - target) * voiceMixVoiceLaunches <= target * voiceMixOtherLaunches
    }

    private fun categoryCooldownPassed(
        category: SharimueSampleCategory,
        frame: Long,
    ): Boolean {
        val last = lastCategoryLaunchFrame[category.ordinal]
        if (last == NEVER_FRAME) return true
        return frame - last >= currentBarFrames()
    }

    private fun fxCooldownPassed(
        kind: Int,
        frame: Long,
        barFrames: Long,
    ): Boolean {
        val last = lastFxFrame[kind]
        if (last == NEVER_FRAME) return true
        return frame - last >= FX_COOLDOWN_BARS[kind].toLong() * barFrames
    }

    private fun pickSample(
        category: SharimueSampleCategory,
        frame: Long,
    ): SharimueLoadedSample? {
        val state = bank
        val slots = state.categoryIndices[category.ordinal]
        if (slots.isEmpty()) return null
        val samples = state.samples
        val stamps = state.lastPlayedFrame
        val cooldown = if (category == SharimueSampleCategory.PHRASE) 0L else sampleCooldownFrames
        var eligible = 0
        for (slot in slots) {
            if (samples[slot].samples.isEmpty()) continue
            if (cooldown > 0L && stamps[slot] != NEVER_FRAME && frame - stamps[slot] < cooldown) continue
            eligible++
        }
        if (eligible == 0) return null
        var target = rng.nextInt(eligible)
        for (slot in slots) {
            val sample = samples[slot]
            if (sample.samples.isEmpty()) continue
            if (cooldown > 0L && stamps[slot] != NEVER_FRAME && frame - stamps[slot] < cooldown) continue
            if (target == 0) {
                stamps[slot] = frame
                return sample
            }
            target--
        }
        return null
    }

    private fun overlayGain(
        sample: SharimueLoadedSample,
        category: SharimueSampleCategory,
        foreground: Boolean,
    ): Float {
        val profile = activeProfile
        val targetDb =
            when (category) {
                SharimueSampleCategory.SIREN -> profile.sirenTargetDb
                SharimueSampleCategory.HORN -> profile.hornSignalTargetDb
                SharimueSampleCategory.SIGNAL -> profile.hornSignalTargetDb
                SharimueSampleCategory.PHRASE -> profile.phraseTargetDb
                SharimueSampleCategory.VOICE -> profile.voiceTargetDb
                SharimueSampleCategory.HIT -> profile.hitTargetDb
                SharimueSampleCategory.MEME -> if (foreground) profile.memeForegroundTargetDb else profile.memeBackgroundTargetDb
                SharimueSampleCategory.PACK -> if (foreground) profile.packForegroundTargetDb else profile.packBackgroundTargetDb
            }
        val rmsDb = sample.def.rmsDb
        var gain = if (rmsDb.isFinite()) dbToLinear(targetDb - rmsDb) else 1f
        if (!gain.isFinite()) gain = 1f
        gain = gain.coerceIn(0.01f, 8f)
        if (category == SharimueSampleCategory.HIT) {
            val peak = sample.peak
            if (peak > 0.01f) {
                val capped = HIT_PEAK_CAP / peak
                if (gain > capped) gain = capped
            }
        }
        return gain
    }

    private fun rateFor(
        sample: SharimueLoadedSample,
        pitchMultiplier: Float,
    ): Float = (sample.sampleRate.toFloat() / sampleRate.toFloat()) * pitchMultiplier

    private fun semitoneMultiplier(semitones: Float): Float = 2.0.pow(semitones / 12.0).toFloat()

    private fun activateVoice(
        sample: SharimueLoadedSample,
        gain: Float,
        rate: Float,
        stutter: Boolean,
        foreground: Boolean,
        slotCategory: SharimueSampleCategory = sample.def.category,
    ): Boolean {
        if (rate <= 0f || sample.samples.isEmpty()) return false
        if (!categoryEnabled(slotCategory)) return false
        var slot: Voice? = null
        for (voice in voices) {
            if (!voice.active) {
                slot = voice
                break
            }
        }
        val voice = slot ?: return false
        voice.active = true
        voice.sample = sample
        voice.pos = 0.0
        voice.rate = rate
        voice.gain = gain
        voice.category = slotCategory
        voice.foreground = foreground
        voice.stutter = stutter
        voice.duckDb = duckDbFor(slotCategory, foreground)
        voice.elapsedFrames = 0
        activeVoiceCount++
        voice.totalOutputFrames = (sample.samples.size / rate).toInt().coerceAtLeast(1)
        when (sample.def.category) {
            SharimueSampleCategory.VOICE -> voiceMixVoiceLaunches++

            SharimueSampleCategory.MEME,
            SharimueSampleCategory.PACK,
            -> voiceMixOtherLaunches++

            else -> Unit
        }
        return true
    }

    private fun enqueueDelayed(
        dueFrame: Long,
        sample: SharimueLoadedSample,
        gain: Float,
        rate: Float,
        stutter: Boolean,
        foreground: Boolean,
    ): Boolean {
        for (index in 0 until MAX_DELAYED_LAUNCHES) {
            if (delayedDue[index] < 0L) {
                delayedDue[index] = dueFrame
                delayedSamples[index] = sample
                delayedGain[index] = gain
                delayedRate[index] = rate
                delayedStutter[index] = stutter
                delayedForeground[index] = foreground
                delayedCount++
                return true
            }
        }
        return false
    }

    private fun processIntroLaunches(frame: Long) {
        if (introLaunchCount == 0) return
        for (index in 0 until introLaunchCount) {
            if (!introLaunchDone[index] && frame >= introLaunchDue[index]) {
                introLaunchDone[index] = true
                launchSingle(introLaunchCategory[index], frame, foreground = true, ignoreCooldown = true)
            }
        }
    }

    private fun processDelayedLaunches(frame: Long) {
        if (delayedCount == 0) return
        for (index in 0 until MAX_DELAYED_LAUNCHES) {
            val due = delayedDue[index]
            if (due >= 0L && frame >= due) {
                val sample = delayedSamples[index]
                if (sample != null && categoryEnabled(sample.def.category)) {
                    activateVoice(
                        sample,
                        delayedGain[index],
                        delayedRate[index],
                        delayedStutter[index],
                        delayedForeground[index],
                    )
                }
                delayedDue[index] = -1L
                delayedSamples[index] = null
                delayedCount--
            }
        }
    }

    private fun processOverlays(frame: Long) {
        if (activeVoiceCount == 0) {
            overlayOutL = 0f
            overlayOutR = 0f
            duckTargetDb = 0f
            trackEnvelopePrimed = false
            overlayEnergyEnv = 0f
            overlayLimitGain = 1f
            return
        }
        var outL = 0f
        var outR = 0f
        var minDuck = 0f
        for (index in voices.indices) {
            val voice = voices[index]
            if (!voice.active) continue
            val sample = voice.sample
            if (sample == null || voice.rate <= 0f) {
                voice.active = false
                activeVoiceCount--
                continue
            }
            val data = sample.samples
            val position = voice.pos
            val sampleIndex = position.toInt()
            val elapsed = voice.elapsedFrames
            if (sampleIndex >= data.size || elapsed >= voice.totalOutputFrames) {
                voice.active = false
                activeVoiceCount--
                continue
            }
            val fraction = (position - sampleIndex).toFloat()
            val first = data[sampleIndex]
            val second = if (sampleIndex + 1 < data.size) data[sampleIndex + 1] else first
            var output = first + (second - first) * fraction
            voice.pos = position + voice.rate
            voice.elapsedFrames = elapsed + 1
            var gain = voice.gain
            val remaining = voice.totalOutputFrames - elapsed
            val edge = minOf(elapsed, remaining)
            if (edge < overlayFadeFrames) gain *= edge.toFloat() / overlayFadeFrames
            if (voice.stutter) {
                val cycle = elapsed % stutterCycleFrames
                gain *=
                    when {
                        cycle < stutterEdgeFrames -> cycle.toFloat() / stutterEdgeFrames
                        cycle < stutterOnFrames - stutterEdgeFrames -> 1f
                        cycle < stutterOnFrames -> (stutterOnFrames - cycle).toFloat() / stutterEdgeFrames
                        else -> 0f
                    }
            }
            output *= gain
            outL += output
            outR += output
            if (voice.duckDb < minDuck) minDuck = voice.duckDb
            if (voice.elapsedFrames >= voice.totalOutputFrames) {
                voice.active = false
                activeVoiceCount--
            }
        }
        overlayOutL = outL
        overlayOutR = outR
        // The intro is a stronger duck under a sample, not several seconds of near-silence between samples.
        duckTargetDb = if (frame < introGateEndFrame && minDuck < 0f) minOf(minDuck, activeProfile.introGateDb) else minDuck
    }

    private fun applyOverlayLimit() {
        val overlayEnergy = 0.5f * (overlayOutL * overlayOutL + overlayOutR * overlayOutR)
        val envCoeff = if (overlayEnergy > overlayEnergyEnv) overlayEnvAttackCoeff else overlayEnvReleaseCoeff
        overlayEnergyEnv += (overlayEnergy - overlayEnergyEnv) * envCoeff
        val ceilingEnergy = maxOf(trackEnergyEnv, MIN_TRACK_ENERGY) * OVERLAY_TRACK_RATIO_SQ
        val controlEnergy = maxOf(overlayEnergyEnv, overlayEnergy)
        val targetGain = if (controlEnergy > ceilingEnergy) sqrt(ceilingEnergy / controlEnergy) else 1f
        if (targetGain < overlayLimitGain) {
            overlayLimitGain = targetGain
        } else {
            overlayLimitGain += (targetGain - overlayLimitGain) * overlayLimitReleaseCoeff
            if (abs(1f - overlayLimitGain) < 1e-4f) overlayLimitGain = 1f
        }
        overlayOutL *= overlayLimitGain
        overlayOutR *= overlayLimitGain
    }

    private fun duckDbFor(
        category: SharimueSampleCategory,
        foreground: Boolean,
    ): Float =
        when (category) {
            SharimueSampleCategory.SIREN,
            SharimueSampleCategory.HORN,
            SharimueSampleCategory.SIGNAL,
            -> activeProfile.duckSirenDb

            SharimueSampleCategory.VOICE -> activeProfile.duckVoiceDb

            SharimueSampleCategory.PHRASE -> activeProfile.duckPhraseDb

            SharimueSampleCategory.MEME -> if (foreground) activeProfile.duckMemeDb else activeProfile.duckMemeDb * 0.5f

            SharimueSampleCategory.PACK -> if (foreground) activeProfile.duckPackDb else activeProfile.duckPackDb * 0.5f

            SharimueSampleCategory.HIT -> activeProfile.duckHitDb
        }

    private fun rollManipulations(
        frame: Long,
        profile: SharimueLevelProfile,
        frequency: Float,
    ) {
        val barFrames = currentBarFrames().coerceAtLeast(1L)
        val maxStarts = if (profile.allowStackedFx) 2 else 1
        var started = 0
        if (started < maxStarts && fxCooldownPassed(FX_BASS_DROP, frame, barFrames) && scaledChance(profile.bassDropProb, frequency)) {
            startBassDrop(frame, beatsToFrames(2f + rng.nextInt(3).toFloat()))
            lastFxFrame[FX_BASS_DROP] = frame
            started++
        }
        if (started < maxStarts && fxCooldownPassed(FX_TELEPHONE, frame, barFrames) && scaledChance(profile.telephoneProb, frequency)) {
            startTelephone(frame, beatsToFrames(2f + rng.nextInt(3).toFloat()))
            lastFxFrame[FX_TELEPHONE] = frame
            started++
        }
        if (started < maxStarts && fxCooldownPassed(FX_LP_DARKEN, frame, barFrames) && scaledChance(profile.lpDarkenProb, frequency)) {
            startLpDarken(frame, beatsToFrames(8f))
            lastFxFrame[FX_LP_DARKEN] = frame
            started++
        }
        if (started < maxStarts && fxCooldownPassed(FX_BITCRUSH, frame, barFrames) && scaledChance(profile.bitcrushProb, frequency)) {
            startBitcrush(frame, beatsToFrames(2f + rng.nextInt(2).toFloat()))
            lastFxFrame[FX_BITCRUSH] = frame
            started++
        }
        if (started < maxStarts && fxCooldownPassed(FX_RINGMOD, frame, barFrames) && scaledChance(profile.ringmodProb, frequency)) {
            startRingmod(frame, beatsToFrames(4f))
            lastFxFrame[FX_RINGMOD] = frame
            started++
        }
        if (
            started < maxStarts &&
            fxCooldownPassed(FX_WHISPER_BLAST, frame, barFrames) &&
            scaledChance(profile.whisperBlastProb, frequency)
        ) {
            if (rng.chance(0.5f)) {
                startWhisper(frame, beatsToFrames(8f))
            } else {
                startBlast(frame, beatsToFrames(4f))
            }
            lastFxFrame[FX_WHISPER_BLAST] = frame
            started++
        }
        if (started < maxStarts && fxCooldownPassed(FX_FAKE_ENDING, frame, barFrames) && scaledChance(profile.fakeEndingProb, frequency)) {
            startFakeEnding(frame, secondsFrames(rngRange(2f, 3.5f)))
            lastFxFrame[FX_FAKE_ENDING] = frame
            started++
        }
        if (
            started < maxStarts &&
            fxCooldownPassed(FX_CHANNEL_TRICK, frame, barFrames) &&
            scaledChance(profile.channelTrickProb, frequency)
        ) {
            startChannelTrick(frame, beatsToFrames(2f))
            lastFxFrame[FX_CHANNEL_TRICK] = frame
            started++
        }
        if (started < maxStarts && fxCooldownPassed(FX_SILENCE_CUT, frame, barFrames) && scaledChance(profile.silenceCutProb, frequency)) {
            startSilenceCut(frame, secondsFrames(rngRange(0.6f, 1.5f)))
            lastFxFrame[FX_SILENCE_CUT] = frame
            started++
        }
        if (
            started < maxStarts && !replayActiveAt(frame) &&
            fxCooldownPassed(FX_STUTTER, frame, barFrames) && scaledChance(profile.stutterProb, frequency)
        ) {
            if (startBeatStutter(frame)) {
                lastFxFrame[FX_STUTTER] = frame
                started++
            }
        }
        if (
            started < maxStarts && !replayActiveAt(frame) &&
            fxCooldownPassed(FX_FREEZE, frame, barFrames) && scaledChance(profile.freezeProb, frequency)
        ) {
            if (startFreezeDrone(frame)) {
                lastFxFrame[FX_FREEZE] = frame
                started++
            }
        }
        if (
            started < maxStarts && !replayActiveAt(frame) &&
            fxCooldownPassed(FX_WORD_LOOP, frame, barFrames) && scaledChance(profile.wordLoopProb, frequency)
        ) {
            if (startWordLoop(frame)) {
                lastFxFrame[FX_WORD_LOOP] = frame
                started++
            }
        }
        if (
            started < maxStarts && !replayActiveAt(frame) &&
            fxCooldownPassed(FX_GLITCH, frame, barFrames) && scaledChance(profile.glitchProb, frequency)
        ) {
            if (startMicroGlitch(frame)) {
                lastFxFrame[FX_GLITCH] = frame
                started++
            }
        }
        if (
            started < maxStarts && !replayActiveAt(frame) &&
            fxCooldownPassed(FX_VARISPEED, frame, barFrames) && scaledChance(profile.varispeedBurstProb, frequency)
        ) {
            if (startVarispeedBurst(frame)) {
                lastFxFrame[FX_VARISPEED] = frame
                started++
            }
        }
        if (
            started < maxStarts && !replayActiveAt(frame) &&
            fxCooldownPassed(FX_REVERSE, frame, barFrames) && scaledChance(profile.reverseSnippetProb, frequency)
        ) {
            if (startReverseSnippet(frame)) {
                lastFxFrame[FX_REVERSE] = frame
                started++
            }
        }
        if (
            started < maxStarts && !replayActiveAt(frame) &&
            fxCooldownPassed(FX_JUMP_BACK, frame, barFrames) && scaledChance(profile.jumpBackProb, frequency)
        ) {
            if (startJumpBack(frame)) {
                lastFxFrame[FX_JUMP_BACK] = frame
                started++
            }
        }
        if (
            started < maxStarts && !replayActiveAt(frame) &&
            fxCooldownPassed(FX_SLICE_SHUFFLE, frame, barFrames) && scaledChance(profile.sliceShuffleProb, frequency)
        ) {
            if (startSliceShuffle(frame)) {
                lastFxFrame[FX_SLICE_SHUFFLE] = frame
                started++
            }
        }
    }

    private fun startBassDrop(
        frame: Long,
        durationFrames: Long,
    ) {
        bassDropStart = frame
        bassDropEnd = frame + durationFrames.coerceAtLeast(1L)
    }

    private fun startTelephone(
        frame: Long,
        durationFrames: Long,
    ) {
        telephoneStart = frame
        telephoneEnd = frame + durationFrames.coerceAtLeast(1L)
        phoneHighpass.reset()
        phoneLowpass.reset()
    }

    private fun startLpDarken(
        frame: Long,
        durationFrames: Long,
    ) {
        lpDarkenStart = frame
        lpDarkenEnd = frame + durationFrames.coerceAtLeast(1L)
        lpDarkenStateL = 0f
        lpDarkenStateR = 0f
        lpDarkenCoeff = 1f - exp(-2f * PI.toFloat() * LP_DARKEN_START_HZ / sampleRate)
    }

    private fun startBitcrush(
        frame: Long,
        durationFrames: Long,
    ) {
        bitcrushStart = frame
        bitcrushEnd = frame + durationFrames.coerceAtLeast(1L)
        bitCrushCounter = 0
    }

    private fun startRingmod(
        frame: Long,
        durationFrames: Long,
    ) {
        ringmodStart = frame
        ringmodEnd = frame + durationFrames.coerceAtLeast(1L)
        ringmodPhase = 0f
    }

    private fun startWhisper(
        frame: Long,
        durationFrames: Long,
    ) {
        whisperStart = frame
        whisperEnd = frame + durationFrames.coerceAtLeast(1L)
    }

    private fun startBlast(
        frame: Long,
        durationFrames: Long,
    ) {
        blastStart = frame
        blastEnd = frame + durationFrames.coerceAtLeast(1L)
    }

    private fun startFakeEnding(
        frame: Long,
        durationFrames: Long,
    ) {
        fakeEndingStart = frame
        fakeEndingEnd = frame + durationFrames.coerceAtLeast(1L)
    }

    private fun startSilenceCut(
        frame: Long,
        durationFrames: Long,
    ) {
        silenceCutStart = frame
        silenceCutEnd = frame + durationFrames.coerceAtLeast(1L)
    }

    private fun startChannelTrick(
        frame: Long,
        durationFrames: Long,
    ) {
        channelTrickStart = frame
        channelTrickEnd = frame + durationFrames.coerceAtLeast(1L)
        channelTrickMode = if (rng.chance(0.5f)) CHANNEL_TRICK_LEFT_ONLY else CHANNEL_TRICK_SWAP
    }

    private fun replayActiveAt(frame: Long): Boolean = replayStartFrame >= 0L && frame >= replayStartFrame && frame < replayEndFrame

    private fun beginReplay(
        kind: Int,
        frame: Long,
        sourceStartAbs: Long,
        sourceLength: Int,
        rate: Float,
        durationFrames: Long,
        tremolo: Boolean,
    ) {
        replayKind = kind
        replayStartFrame = frame
        replayEndFrame = frame + durationFrames.coerceAtLeast(1L)
        replaySourceStartAbs = sourceStartAbs
        replaySourceLength = sourceLength
        replayRate = rate
        replaySliceFrames = 0
        replaySliceCount = 0
        replayTremolo = tremolo
        replayTremoloPhase = 0f
    }

    private fun startBeatStutter(frame: Long): Boolean {
        if (replayActiveAt(frame)) return false
        val beatLength = currentBeatFrames().coerceAtLeast(1L).coerceAtMost(maxReplayFrames)
        if (ringFilled.toLong() < beatLength) return false
        val sourceLength = beatLength.toInt()
        val duration = (sourceLength.toLong() * 3L).coerceAtMost(maxReplayFrames)
        beginReplay(REPLAY_LOOP, frame, frame - beatLength, sourceLength, 1f, duration, tremolo = false)
        return true
    }

    private fun startFreezeDrone(frame: Long): Boolean {
        if (replayActiveAt(frame)) return false
        val sliceLength = (FREEZE_SLICE_SECONDS * sampleRate).roundToInt().coerceAtLeast(1).toLong()
        if (ringFilled.toLong() < sliceLength) return false
        val duration = secondsFrames(rngRange(2f, 3f)).coerceAtMost(maxReplayFrames)
        beginReplay(REPLAY_LOOP, frame, frame - sliceLength, sliceLength.toInt(), 1f, duration, tremolo = true)
        return true
    }

    private fun startWordLoop(frame: Long): Boolean {
        if (replayActiveAt(frame)) return false
        val sliceLength = (WORD_LOOP_SLICE_SECONDS * sampleRate).roundToInt().coerceAtLeast(1).toLong()
        if (ringFilled.toLong() < sliceLength) return false
        val repeats = 6 + rng.nextInt(7)
        val duration = (sliceLength * repeats).coerceAtMost(maxReplayFrames)
        beginReplay(REPLAY_LOOP, frame, frame - sliceLength, sliceLength.toInt(), 1f, duration, tremolo = false)
        return true
    }

    private fun startMicroGlitch(frame: Long): Boolean {
        if (replayActiveAt(frame)) return false
        val sliceFrames = (MICRO_GLITCH_SLICE_SECONDS * sampleRate).roundToInt().coerceAtLeast(1).toLong()
        val requestedSpan = (MICRO_GLITCH_SPAN_SECONDS * sampleRate).roundToInt().coerceAtLeast(1).toLong()
        val count = (requestedSpan / sliceFrames).toInt().coerceIn(1, MAX_SLICE_COUNT)
        val span = sliceFrames * count
        if (ringFilled.toLong() < span) return false
        fillShuffledSlices(count)
        beginReplay(REPLAY_SLICES, frame, frame - span, span.toInt(), 1f, span, tremolo = false)
        replaySliceFrames = sliceFrames.toInt()
        replaySliceCount = count
        return true
    }

    private fun startVarispeedBurst(frame: Long): Boolean {
        if (replayActiveAt(frame)) return false
        val requested = (VARISPEED_SPAN_SECONDS * sampleRate).roundToInt().toLong().coerceAtMost(maxReplayFrames)
        val available = minOf(requested, ringFilled.toLong())
        val minSpan = (MIN_REPLAY_SPAN_SECONDS * sampleRate).roundToInt().coerceAtLeast(1).toLong()
        if (available < minSpan) return false
        val rate = if (rng.chance(0.5f)) 0.8f else 1.25f
        val duration = (available.toDouble() / rate).toLong().coerceAtLeast(1L).coerceAtMost(maxReplayFrames)
        beginReplay(REPLAY_LINEAR, frame, frame - available, available.toInt(), rate, duration, tremolo = false)
        return true
    }

    private fun startReverseSnippet(frame: Long): Boolean {
        if (replayActiveAt(frame)) return false
        val requested = (REVERSE_SNIPPET_SECONDS * sampleRate).roundToInt().toLong().coerceAtMost(maxReplayFrames)
        val available = minOf(requested, ringFilled.toLong())
        val minSpan = (MIN_REPLAY_SPAN_SECONDS * sampleRate).roundToInt().coerceAtLeast(1).toLong()
        if (available < minSpan) return false
        beginReplay(REPLAY_REVERSE, frame, frame - available, available.toInt(), 1f, available, tremolo = false)
        return true
    }

    private fun startJumpBack(frame: Long): Boolean {
        if (replayActiveAt(frame)) return false
        val requested = (currentBarFrames() * 4L).coerceAtMost(maxReplayFrames)
        val available = minOf(requested, ringFilled.toLong())
        val minSpan = (MIN_REPLAY_SPAN_SECONDS * sampleRate).roundToInt().coerceAtLeast(1).toLong()
        if (available < minSpan) return false
        beginReplay(REPLAY_LINEAR, frame, frame - available, available.toInt(), 1f, available, tremolo = false)
        return true
    }

    private fun startSliceShuffle(frame: Long): Boolean {
        if (replayActiveAt(frame)) return false
        val sliceFrames = (SLICE_SHUFFLE_SECONDS * sampleRate).roundToInt().coerceAtLeast(1).toLong()
        val requestedSpan = (currentBarFrames() * 4L).coerceAtMost(maxReplayFrames)
        if (requestedSpan < sliceFrames) return false
        val count = (requestedSpan / sliceFrames).toInt().coerceIn(1, MAX_SLICE_COUNT)
        val span = sliceFrames * count
        if (ringFilled.toLong() < span) return false
        fillShuffledSlices(count)
        beginReplay(REPLAY_SLICES, frame, frame - span, span.toInt(), 1f, span, tremolo = false)
        replaySliceFrames = sliceFrames.toInt()
        replaySliceCount = count
        return true
    }

    private fun fillShuffledSlices(count: Int) {
        for (index in 0 until count) replaySliceOrder[index] = index
        for (index in count - 1 downTo 1) {
            val swapIndex = rng.nextInt(index + 1)
            val held = replaySliceOrder[index]
            replaySliceOrder[index] = replaySliceOrder[swapIndex]
            replaySliceOrder[swapIndex] = held
        }
    }

    private fun readReplay(frame: Long) {
        val elapsed = (frame - replayStartFrame).toDouble()
        val sourceLength = replaySourceLength.coerceAtLeast(1)
        var index0Abs = replaySourceStartAbs
        var index1Abs = replaySourceStartAbs
        var fraction = 0f
        when (replayKind) {
            REPLAY_LINEAR -> {
                val limit = (sourceLength - 1).toDouble().coerceAtLeast(0.0)
                val offset = (elapsed * replayRate).coerceIn(0.0, limit)
                val base = offset.toLong()
                fraction = (offset - base).toFloat()
                index0Abs = replaySourceStartAbs + base
                index1Abs = minOf(index0Abs + 1L, replaySourceStartAbs + sourceLength - 1L)
            }

            REPLAY_REVERSE -> {
                val limit = (sourceLength - 1).toDouble().coerceAtLeast(0.0)
                val offset = (limit - elapsed * replayRate).coerceIn(0.0, limit)
                val base = offset.toLong()
                fraction = (offset - base).toFloat()
                index0Abs = replaySourceStartAbs + base
                index1Abs = minOf(index0Abs + 1L, replaySourceStartAbs + sourceLength - 1L)
            }

            REPLAY_LOOP -> {
                val raw = elapsed * replayRate
                val offset = raw - (raw / sourceLength).toLong().toDouble() * sourceLength
                val base = offset.toInt().coerceIn(0, sourceLength - 1)
                fraction = (offset - base).toFloat()
                index0Abs = replaySourceStartAbs + base
                index1Abs = replaySourceStartAbs + ((base + 1) % sourceLength)
            }

            REPLAY_SLICES -> {
                val sliceFrames = replaySliceFrames.coerceAtLeast(1)
                val sliceCount = replaySliceCount.coerceAtLeast(1)
                val sliceIndex = (elapsed / sliceFrames).toInt().coerceIn(0, sliceCount - 1)
                val within = (elapsed - sliceIndex.toDouble() * sliceFrames).coerceIn(0.0, (sliceFrames - 1).toDouble())
                val actualSlice = replaySliceOrder[sliceIndex]
                val withinBase = within.toInt()
                fraction = (within - withinBase).toFloat()
                val sliceStart = replaySourceStartAbs + actualSlice.toLong() * sliceFrames
                index0Abs = sliceStart + withinBase
                index1Abs = sliceStart + minOf(withinBase + 1, sliceFrames - 1)
            }

            else -> {
                replayOutL = 0f
                replayOutR = 0f
                return
            }
        }
        val index0 = (index0Abs % ringCapacity).toInt()
        val index1 = (index1Abs % ringCapacity).toInt()
        var left = ringL[index0] + (ringL[index1] - ringL[index0]) * fraction
        var right = ringR[index0] + (ringR[index1] - ringR[index0]) * fraction
        if (replayTremolo) {
            replayTremoloPhase += replayTremoloIncrement
            if (replayTremoloPhase >= TWO_PI) replayTremoloPhase -= TWO_PI
            val tremolo = 0.55f + 0.45f * sin(replayTremoloPhase)
            left *= tremolo
            right *= tremolo
        }
        replayOutL = left
        replayOutR = right
    }

    private fun updateSubTrim(
        frame: Long,
        srcL: Float,
        srcR: Float,
        subL: Float,
        subR: Float,
    ) {
        val mono = 0.5f * (srcL + srcR)
        hp250State += hp250Coeff * (mono - hp250State)
        val mid = mono - hp250State
        val subMono = 0.5f * (subL + subR)
        subWindowSubEnergy += subMono * subMono
        subWindowMidEnergy += mid * mid
        subWindowAccum++
        if (subWindowAccum >= subWindowFrames) {
            val subEnergy = subWindowSubEnergy / subWindowFrames
            val midEnergy = subWindowMidEnergy / subWindowFrames
            if (subEnergy + midEnergy > 1e-10f) {
                val ratioDb = 10f * log10(subEnergy + ENERGY_EPS) - 10f * log10(midEnergy + ENERGY_EPS)
                if (subHistogramCount >= SUB_HISTORY_WINDOWS) {
                    val oldBin = ratioBin(subWindowHistory[subHistogramWrite])
                    if (subHistogram[oldBin] > 0) subHistogram[oldBin]--
                } else {
                    subHistogramCount++
                }
                subWindowHistory[subHistogramWrite] = ratioDb
                subHistogram[ratioBin(ratioDb)]++
                subHistogramWrite++
                if (subHistogramWrite >= SUB_HISTORY_WINDOWS) subHistogramWrite = 0
            }
            subWindowAccum = 0
            subWindowSubEnergy = 0f
            subWindowMidEnergy = 0f
        }
        if (frame >= nextSubTrimUpdateFrame) {
            nextSubTrimUpdateFrame = frame + subTrimUpdateFrames
            if (subHistogramCount >= 4) {
                val needed = (subHistogramCount * 9 + 9) / 10
                var accumulated = 0
                var p90Bin = SUB_HISTOGRAM_BINS - 1
                for (bin in 0 until SUB_HISTOGRAM_BINS) {
                    accumulated += subHistogram[bin]
                    if (accumulated >= needed) {
                        p90Bin = bin
                        break
                    }
                }
                val p90Db = SUB_HISTOGRAM_MIN_DB + (p90Bin + 0.5f) * (SUB_HISTOGRAM_RANGE_DB / SUB_HISTOGRAM_BINS)
                subTrimTargetDb = (-(p90Db - SUB_TRIM_TARGET_RATIO_DB)).coerceIn(SUB_TRIM_MIN_DB, 0f)
            } else {
                subTrimTargetDb = 0f
            }
        }
        if (subTrimDb != subTrimTargetDb) {
            val diff = subTrimTargetDb - subTrimDb
            val step = subTrimMaxSlewDbPerFrame
            subTrimDb = if (abs(diff) <= step) subTrimTargetDb else subTrimDb + if (diff > 0f) step else -step
            subTrimLinear = dbToLinear(subTrimDb)
        }
    }

    private fun ratioBin(db: Float): Int =
        ((db - SUB_HISTOGRAM_MIN_DB) / SUB_HISTOGRAM_RANGE_DB * SUB_HISTOGRAM_BINS)
            .toInt()
            .coerceIn(0, SUB_HISTOGRAM_BINS - 1)

    private fun quantize8(value: Float): Float {
        val quantized = (value * 128f).roundToInt().coerceIn(-128, 127)
        return quantized / 128f
    }

    private fun segmentMix(
        start: Long,
        end: Long,
        frame: Long,
        rampFrames: Int,
    ): Float {
        if (start < 0L || frame < start || frame >= end) return 0f
        if (rampFrames <= 0) return 1f
        val edge = minOf(frame - start, end - frame)
        if (edge >= rampFrames.toLong()) return 1f
        return (edge.toFloat() / rampFrames).coerceIn(0f, 1f)
    }

    private fun edgeMix(
        start: Long,
        end: Long,
        frame: Long,
    ): Float = segmentMix(start, end, frame, edgeRampFrames)

    private fun softLimit(sample: Float): Float {
        val magnitude = abs(sample)
        if (magnitude <= SOFT_LIMIT_THRESHOLD) return sample
        val width = SOFT_LIMIT_CEILING - SOFT_LIMIT_THRESHOLD
        val bent = SOFT_LIMIT_THRESHOLD + width * tanh((magnitude - SOFT_LIMIT_THRESHOLD) / width)
        return if (sample < 0f) -bent else bent
    }

    private class BankState(
        val samples: Array<SharimueLoadedSample>,
        val lastPlayedFrame: LongArray,
        val categoryIndices: Array<IntArray>,
    )

    private class Voice {
        var active = false
        var sample: SharimueLoadedSample? = null
        var pos = 0.0
        var rate = 1f
        var gain = 1f
        var category = SharimueSampleCategory.SIREN
        var foreground = true
        var stutter = false
        var duckDb = 0f
        var elapsedFrames = 0
        var totalOutputFrames = 0
    }

    private class Biquad(
        private val b0: Float,
        private val b1: Float,
        private val b2: Float,
        private val a1: Float,
        private val a2: Float,
    ) {
        private val state = FloatArray(4)

        fun reset() {
            state.fill(0f)
        }

        fun process(
            input: Float,
            channel: Int,
        ): Float {
            val base = channel * 2
            val output = b0 * input + state[base]
            state[base] = b1 * input - a1 * output + state[base + 1]
            state[base + 1] = b2 * input - a2 * output
            return output
        }

        companion object {
            fun identity(): Biquad = Biquad(1f, 0f, 0f, 0f, 0f)

            fun lowpass(
                sampleRate: Int,
                frequency: Float,
                q: Float,
            ): Biquad {
                val w0 = 2.0 * PI * frequency / sampleRate
                val cosW = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = ((1.0 - cosW) / 2.0 / a0).toFloat(),
                    b1 = ((1.0 - cosW) / a0).toFloat(),
                    b2 = ((1.0 - cosW) / 2.0 / a0).toFloat(),
                    a1 = (-2.0 * cosW / a0).toFloat(),
                    a2 = ((1.0 - alpha) / a0).toFloat(),
                )
            }

            fun highpass(
                sampleRate: Int,
                frequency: Float,
                q: Float,
            ): Biquad {
                val w0 = 2.0 * PI * frequency / sampleRate
                val cosW = cos(w0)
                val alpha = sin(w0) / (2.0 * q)
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = ((1.0 + cosW) / 2.0 / a0).toFloat(),
                    b1 = (-(1.0 + cosW) / a0).toFloat(),
                    b2 = ((1.0 + cosW) / 2.0 / a0).toFloat(),
                    a1 = (-2.0 * cosW / a0).toFloat(),
                    a2 = ((1.0 - alpha) / a0).toFloat(),
                )
            }
        }
    }

    private class SharimueRng(
        seed: Long,
    ) {
        private var state = seed

        fun nextLong(): Long {
            state += GOLDEN_GAMMA
            var value = state
            value = (value xor (value ushr 30)) * MIX_1
            value = (value xor (value ushr 27)) * MIX_2
            return value xor (value ushr 31)
        }

        fun nextFloat(): Float = (nextLong() ushr 40).toFloat() * (1f / 16777216f)

        fun nextInt(bound: Int): Int {
            require(bound > 0)
            if (bound == 1) return 0
            return ((nextLong() ushr 33) % bound.toLong()).toInt()
        }

        fun chance(probability: Float): Boolean {
            if (probability <= 0f) return false
            if (probability >= 1f) return true
            return nextFloat() < probability
        }

        private companion object {
            const val GOLDEN_GAMMA = -7046029254386353131L
            const val MIX_1 = -4658895280553007687L
            const val MIX_2 = -7723592293110705685L
        }
    }

    private class SharimueBeatTracker(
        private val sampleRate: Int,
    ) {
        private val hopFrames = (sampleRate.toLong() * HOP_MS / 1000L).toInt().coerceAtLeast(1)
        private val lowCoeff = 1f - exp(-2f * PI.toFloat() * TRACK_LOW_BAND_HZ / sampleRate)
        private val highCoeff = 1f - exp(-2f * PI.toFloat() * TRACK_HIGH_BAND_HZ / sampleRate)
        private val refractoryFrames = (sampleRate.toLong() * TRACK_REFRACTORY_MS / 1000L).toInt().coerceAtLeast(1)
        private val onsetFrames = LongArray(TRACK_ONSET_HISTORY)
        private val intervalScratch = FloatArray(TRACK_BEAT_INTERVALS)
        private val deviationScratch = FloatArray(TRACK_BEAT_INTERVALS)
        private var lowLp = 0f
        private var highLp = 0f
        private var hopSamples = 0
        private var hopLowSum = 0f
        private var hopHighSum = 0f
        private var hopFullSum = 0f
        private var primed = false
        private var prevLogLow = LOW_STATE_LOG_DB
        private var prevLogHigh = LOW_STATE_LOG_DB
        private var prevFlux = 0f
        private var fluxMean = 0f
        private var fluxDeviation2 = 0f
        private var onsetCount = 0
        private var onsetWritePos = 0
        private var lastOnsetFrame = -1L

        var beatPeriodFrames = 0f
            private set
        var locked = false
            private set

        fun reset() {
            lowLp = 0f
            highLp = 0f
            hopSamples = 0
            hopLowSum = 0f
            hopHighSum = 0f
            hopFullSum = 0f
            primed = false
            prevLogLow = LOW_STATE_LOG_DB
            prevLogHigh = LOW_STATE_LOG_DB
            prevFlux = 0f
            fluxMean = 0f
            fluxDeviation2 = 0f
            onsetCount = 0
            onsetWritePos = 0
            lastOnsetFrame = -1L
            onsetFrames.fill(0L)
            beatPeriodFrames = 0f
            locked = false
        }

        fun feed(
            mono: Float,
            frame: Long,
        ) {
            lowLp += lowCoeff * (mono - lowLp)
            highLp += highCoeff * (mono - highLp)
            val low = lowLp
            val high = mono - highLp
            hopLowSum += low * low
            hopHighSum += high * high
            hopFullSum += mono * mono
            hopSamples++
            if (hopSamples >= hopFrames) processHop(frame)
        }

        private fun processHop(frame: Long) {
            val invHop = 1f / hopFrames
            val lowMean = hopLowSum * invHop
            val highMean = hopHighSum * invHop
            val fullMean = hopFullSum * invHop
            hopLowSum = 0f
            hopHighSum = 0f
            hopFullSum = 0f
            hopSamples = 0
            val lowDb = 10f * log10(lowMean + ENERGY_EPS)
            val highDb = 10f * log10(highMean + ENERGY_EPS)
            val fullDb = 10f * log10(fullMean + ENERGY_EPS)
            val flux =
                if (!primed) {
                    primed = true
                    prevLogLow = lowDb
                    prevLogHigh = highDb
                    0f
                } else {
                    val risingLow = maxOf(0f, lowDb - prevLogLow)
                    val risingHigh = maxOf(0f, highDb - prevLogHigh)
                    prevLogLow = lowDb
                    prevLogHigh = highDb
                    risingLow + risingHigh
                }
            val threshold = fluxMean + TRACK_FLUX_K * sqrt(fluxDeviation2)
            val delta = flux - fluxMean
            fluxMean += TRACK_FLUX_EMA * delta
            fluxDeviation2 += TRACK_FLUX_EMA * (delta * delta - fluxDeviation2)
            val onset =
                flux > threshold && flux > prevFlux &&
                    (lastOnsetFrame < 0L || frame - lastOnsetFrame >= refractoryFrames) &&
                    fullDb > TRACK_ONSET_FLOOR_DB
            prevFlux = flux
            if (onset) recordOnset(frame)
        }

        private fun recordOnset(frame: Long) {
            onsetFrames[onsetWritePos] = frame
            onsetWritePos++
            if (onsetWritePos >= TRACK_ONSET_HISTORY) onsetWritePos = 0
            if (onsetCount < TRACK_ONSET_HISTORY) onsetCount++
            lastOnsetFrame = frame
            updateBeatEstimate()
        }

        private fun onsetAtChronological(offset: Int): Long {
            val start = if (onsetCount < TRACK_ONSET_HISTORY) 0 else onsetWritePos
            var index = start + offset
            if (index >= TRACK_ONSET_HISTORY) index -= TRACK_ONSET_HISTORY
            return onsetFrames[index]
        }

        private fun updateBeatEstimate() {
            val intervalCount = onsetCount - 1
            if (intervalCount <= 0) {
                beatPeriodFrames = 0f
                locked = false
                return
            }
            val used = minOf(intervalCount, TRACK_BEAT_INTERVALS)
            for (index in 0 until used) {
                val newer = onsetAtChronological(onsetCount - 1 - index)
                val older = onsetAtChronological(onsetCount - 2 - index)
                var seconds = (newer - older).toFloat() / sampleRate
                while (seconds < TRACK_MIN_BEAT_SECONDS) seconds *= 2f
                while (seconds > TRACK_MAX_BEAT_SECONDS) seconds *= 0.5f
                intervalScratch[index] = seconds
            }
            sortScratch(intervalScratch, used)
            val median =
                if (used % 2 == 1) {
                    intervalScratch[used / 2]
                } else {
                    (intervalScratch[used / 2 - 1] + intervalScratch[used / 2]) * 0.5f
                }
            for (index in 0 until used) deviationScratch[index] = abs(intervalScratch[index] - median)
            sortScratch(deviationScratch, used)
            val mad =
                if (used % 2 == 1) {
                    deviationScratch[used / 2]
                } else {
                    (deviationScratch[used / 2 - 1] + deviationScratch[used / 2]) * 0.5f
                }
            locked = used >= TRACK_MIN_BEAT_INTERVALS && median > 0f && mad / median < TRACK_BEAT_MAD_RATIO
            if (locked) beatPeriodFrames = median * sampleRate
        }

        private fun sortScratch(
            values: FloatArray,
            count: Int,
        ) {
            for (index in 1 until count) {
                val value = values[index]
                var cursor = index - 1
                while (cursor >= 0 && values[cursor] > value) {
                    values[cursor + 1] = values[cursor]
                    cursor--
                }
                values[cursor + 1] = value
            }
        }
    }
}

private fun seedFromKey(key: String): Long {
    var hash = -3750763034362895579L
    for (character in key) {
        hash = hash xor character.code.toLong()
        hash *= 1099511628211L
    }
    return hash
}
