package com.metrolist.shared.settings

import com.metrolist.shared.equalizer.PlaybackEffectConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement

@Serializable
data class TempoPitchPreset(
    val id: String,
    val name: String,
    val speed: Float,
    val pitch: Float,
    val reverbWet: Float = 0f,
    val reverbRoom: Float = 0.8f,
    val lowpassHz: Float = 0f,
    val chopEnabled: Boolean = false,
    val chopIntervalMs: Int = 4000,
    val chopSliceMs: Int = 120,
    val chopRepeatCount: Int = 2,
    val chopSmart: Boolean = false,
    val makeupGainDb: Float = 0f,
) {
    internal val isValid: Boolean
        get() =
            id.isNotBlank() && name.isNotBlank() && speed in 0.5f..2f && pitch in 0.5f..2f &&
                reverbWet in 0f..0.6f && reverbRoom in 0f..1f &&
                (lowpassHz == 0f || lowpassHz in 800f..16000f) &&
                chopIntervalMs in 1000..12000 && chopSliceMs in 40..300 && chopRepeatCount in 1..4 &&
                makeupGainDb in -6f..9f

    fun toConfig(): PlaybackEffectConfig =
        PlaybackEffectConfig(
            reverbWet = reverbWet,
            reverbRoom = reverbRoom,
            lowpassHz = lowpassHz,
            chopEnabled = chopEnabled,
            chopIntervalMs = chopIntervalMs,
            chopSliceMs = chopSliceMs,
            chopRepeatCount = chopRepeatCount,
            chopSmart = chopSmart,
            makeupGainDb = makeupGainDb,
        )

    fun canApply(
        speedEnabled: Boolean,
        varispeed: Boolean,
        pitchEnabled: Boolean = true,
    ): Boolean = isValid && speedEnabled && (!varispeed || speed == pitch) && (pitchEnabled || pitch == 1f)

    fun apply(
        speedEnabled: Boolean,
        varispeed: Boolean,
        onSpeedChange: (Float) -> Unit,
        onPitchChange: ((Float) -> Unit)?,
        onEffectChange: ((PlaybackEffectConfig) -> Unit)? = null,
    ) {
        if (!canApply(speedEnabled, varispeed, onPitchChange != null)) return
        onSpeedChange(speed)
        onPitchChange?.invoke(pitch)
        onEffectChange?.invoke(toConfig())
    }

    companion object {
        internal fun decode(value: String): List<TempoPitchPreset> {
            val entries = runCatching { Json.parseToJsonElement(value) as? JsonArray }.getOrNull() ?: return emptyList()
            return entries
                .mapNotNull { entry ->
                    runCatching { Json.decodeFromJsonElement<TempoPitchPreset>(entry) }.getOrNull()?.takeIf { it.isValid }
                }.distinctBy { it.id }
        }
    }
}
