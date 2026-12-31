@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.shared.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.metrolist.shared.equalizer.PlaybackEffectConfig
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.delete
import com.metrolist.shared.generated.resources.done
import com.metrolist.shared.generated.resources.percent_symbol
import com.metrolist.shared.generated.resources.playback_effect_chop_repeats
import com.metrolist.shared.generated.resources.playback_effect_chop_repeats_value
import com.metrolist.shared.generated.resources.playback_effect_chopped_repeat
import com.metrolist.shared.generated.resources.playback_effect_chopped_repeat_hint
import com.metrolist.shared.generated.resources.playback_effect_darkness
import com.metrolist.shared.generated.resources.playback_effect_darkness_value
import com.metrolist.shared.generated.resources.playback_effect_purple_grade
import com.metrolist.shared.generated.resources.playback_effect_purple_grade_hint
import com.metrolist.shared.generated.resources.playback_effect_reverb
import com.metrolist.shared.generated.resources.playback_effect_reverb_value
import com.metrolist.shared.generated.resources.playback_effect_room
import com.metrolist.shared.generated.resources.playback_effect_smart_chop
import com.metrolist.shared.generated.resources.playback_effect_smart_chop_hint
import com.metrolist.shared.generated.resources.playback_pitch
import com.metrolist.shared.generated.resources.playback_speed
import com.metrolist.shared.generated.resources.playback_speed_value
import com.metrolist.shared.generated.resources.reset
import com.metrolist.shared.generated.resources.save
import com.metrolist.shared.generated.resources.tempo_pitch_decrease
import com.metrolist.shared.generated.resources.tempo_pitch_delete_preset
import com.metrolist.shared.generated.resources.tempo_pitch_increase
import com.metrolist.shared.generated.resources.tempo_pitch_input_range
import com.metrolist.shared.generated.resources.tempo_pitch_mode_applied
import com.metrolist.shared.generated.resources.tempo_pitch_mode_chopped_screwed
import com.metrolist.shared.generated.resources.tempo_pitch_mode_slowed_reverb
import com.metrolist.shared.generated.resources.tempo_pitch_mode_undo
import com.metrolist.shared.generated.resources.tempo_pitch_modes
import com.metrolist.shared.generated.resources.tempo_pitch_preset_name
import com.metrolist.shared.generated.resources.tempo_pitch_presets
import com.metrolist.shared.generated.resources.tempo_pitch_save_preset
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.haptics.HapticEvent
import com.metrolist.shared.ui.haptics.SliderDetents
import com.metrolist.shared.ui.haptics.rememberMetrolistHaptics
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.navigation.navigationPopupSource
import com.metrolist.shared.ui.playback.retainPlaybackKeyFocus
import com.metrolist.shared.utils.formatPlaybackPitch
import com.metrolist.shared.utils.formatPlaybackSpeed
import com.metrolist.shared.utils.parseTempoPitchInput
import com.metrolist.shared.utils.playbackPitchToSemitones
import com.metrolist.shared.utils.semitonesToPlaybackPitch
import com.metrolist.shared.utils.stepTempoPitchValue
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

private const val SLOWED_REVERB_SPEED = 0.85f
private const val CHOPPED_SCREWED_SPEED = 0.78f
private const val REVERB_WET_MAX_PERCENT = 60f
private const val DARKNESS_MAX_HZ = 16000f
private const val DARKNESS_MIN_HZ = 800f
private val slowedReverbPitch = SLOWED_REVERB_SPEED
private val choppedScrewedPitch = CHOPPED_SCREWED_SPEED
private val slowedReverbEffects =
    PlaybackEffectConfig(
        reverbWet = 0.32f,
        reverbRoom = 0.85f,
        lowpassHz = 6000f,
    )
private val choppedScrewedEffects =
    PlaybackEffectConfig(
        reverbWet = 0.04f,
        reverbRoom = 0.6f,
        chopEnabled = true,
        chopIntervalMs = 8000,
        chopRepeatCount = 1,
        chopSmart = true,
    )

private const val APPLIED_MODE_VISIBILITY_MS = 6_000L

private enum class TempoPitchMode {
    SLOWED_REVERB,
    CHOPPED_SCREWED,
}

private data class TempoPitchSnapshot(
    val speed: Float,
    val pitch: Float,
    val effects: PlaybackEffectConfig,
)

private data class AppliedTempoPitchMode(
    val mode: TempoPitchMode,
    val snapshot: TempoPitchSnapshot,
    val generation: Int,
)

private fun darknessToLowpassHz(percent: Float): Float {
    if (percent < 1f) return 0f
    val ratio = (percent / 100f).coerceIn(0f, 1f)
    return exp(ln(DARKNESS_MAX_HZ) + ratio * (ln(DARKNESS_MIN_HZ) - ln(DARKNESS_MAX_HZ)))
}

private fun lowpassHzToDarkness(hz: Float): Int {
    if (!hz.isFinite() || hz <= 0f || hz >= DARKNESS_MAX_HZ) return 0
    val ratio =
        (ln(hz) - ln(DARKNESS_MAX_HZ)) /
            (ln(DARKNESS_MIN_HZ) - ln(DARKNESS_MAX_HZ))
    return (ratio * 100f).roundToInt().coerceIn(1, 100)
}

@Composable
fun TempoPitchControls(
    speed: Float,
    pitch: Float,
    onSpeedChange: (Float) -> Unit,
    onPitchChange: ((Float) -> Unit)?,
    speedEnabled: Boolean = true,
    varispeed: Boolean = false,
    effectsEnabled: Boolean = true,
    onDone: () -> Unit,
) {
    val speedLabel = stringResource(Res.string.playback_speed)
    val pitchLabel = stringResource(Res.string.playback_pitch)
    val semitones = playbackPitchToSemitones(pitch)
    val linkPitchToSpeed = varispeed && speedEnabled && onPitchChange != null
    val applySpeed: (Float) -> Unit = { value ->
        onSpeedChange(value)
        if (linkPitchToSpeed) onPitchChange(value)
    }
    val currentSpeed by rememberUpdatedState(speed)
    LaunchedEffect(linkPitchToSpeed) {
        if (linkPitchToSpeed) onPitchChange(currentSpeed)
    }
    val presets = Settings.shared.tempoPitchPresets
    val effectConfig = Settings.shared.playbackEffectConfig
    val purpleGradeEnabled = Settings.shared.purpleGradeEnabled
    val canApplyMode = speedEnabled && !varispeed && onPitchChange != null
    var savingPreset by rememberSaveable { mutableStateOf(false) }
    val presetName = rememberTextFieldState()
    var deletingPresetId by rememberSaveable { mutableStateOf<String?>(null) }
    var appliedMode by remember { mutableStateOf<AppliedTempoPitchMode?>(null) }
    var appliedGeneration by remember { mutableIntStateOf(0) }
    LaunchedEffect(appliedMode?.generation) {
        val current = appliedMode ?: return@LaunchedEffect
        delay(APPLIED_MODE_VISIBILITY_MS)
        if (appliedMode?.generation == current.generation) appliedMode = null
    }
    val applyMode: (TempoPitchMode, Float, Float, PlaybackEffectConfig) -> Unit = { mode, modeSpeed, modePitch, modeEffects ->
        val snapshot =
            TempoPitchSnapshot(
                speed = speed,
                pitch = pitch,
                effects = Settings.shared.playbackEffectConfig,
            )
        onSpeedChange(modeSpeed)
        onPitchChange?.invoke(modePitch)
        Settings.shared.applyPlaybackEffectConfig(modeEffects)
        val generation = appliedGeneration + 1
        appliedGeneration = generation
        appliedMode = AppliedTempoPitchMode(mode, snapshot, generation)
    }
    PopupVisibility(visible = savingPreset) {
        AlertDialog(
            onDismissRequest = { savingPreset = false },
            title = { Text(stringResource(Res.string.tempo_pitch_save_preset)) },
            text = {
                OutlinedTextField(
                    state = presetName,
                    label = { Text(stringResource(Res.string.tempo_pitch_preset_name)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = presetName.text.isNotBlank(),
                    onClick = {
                        Settings.shared.saveTempoPitchPreset(
                            presetName.text.toString(),
                            speed,
                            pitch,
                            Settings.shared.playbackEffectConfig,
                        )
                        savingPreset = false
                    },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { savingPreset = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(Res.string.cancel)) }
            },
        )
    }
    presets.firstOrNull { it.id == deletingPresetId }?.let { preset ->
        AlertDialog(
            onDismissRequest = { deletingPresetId = null },
            text = { Text(stringResource(Res.string.tempo_pitch_delete_preset, preset.name)) },
            confirmButton = {
                TextButton(onClick = {
                    Settings.shared.deleteTempoPitchPreset(preset.id)
                    deletingPresetId = null
                }, shapes = ButtonDefaults.shapes()) { Text(stringResource(Res.string.delete)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { deletingPresetId = null },
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.cancel)) }
            },
        )
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        TempoPitchSlider(
            label = speedLabel,
            value = speed,
            defaultValue = 1f,
            valueText = stringResource(Res.string.playback_speed_value, formatPlaybackSpeed(speed)),
            range = 0.5f..2f,
            steps = 29,
            enabled = speedEnabled,
            onValueChange = applySpeed,
        )
        if (!varispeed && onPitchChange != null) {
            Spacer(Modifier.height(16.dp))
            TempoPitchSlider(
                label = pitchLabel,
                value = semitones,
                defaultValue = 0f,
                valueText = formatPlaybackPitch(semitones),
                range = -12f..12f,
                steps = 479,
                showTicks = false,
                onValueChange = { onPitchChange(semitonesToPlaybackPitch(it)) },
            )
        }
        Spacer(Modifier.height(16.dp))
        PlaybackEffectSlider(
            label = stringResource(Res.string.playback_effect_reverb),
            valueText =
                stringResource(
                    Res.string.playback_effect_reverb_value,
                    (effectConfig.reverbWet * 100f).roundToInt().coerceIn(0, REVERB_WET_MAX_PERCENT.toInt()),
                    stringResource(Res.string.percent_symbol),
                ),
            value = (effectConfig.reverbWet * 100f).coerceIn(0f, REVERB_WET_MAX_PERCENT),
            range = 0f..REVERB_WET_MAX_PERCENT,
            steps = 59,
            enabled = effectsEnabled,
            onValueChange = { percent ->
                Settings.shared.applyPlaybackEffectConfig(
                    Settings.shared.playbackEffectConfig.copy(reverbWet = percent / 100f),
                )
            },
        )
        Spacer(Modifier.height(12.dp))
        PlaybackEffectSlider(
            label = stringResource(Res.string.playback_effect_room),
            valueText =
                stringResource(
                    Res.string.playback_effect_reverb_value,
                    (effectConfig.reverbRoom * 100f).roundToInt().coerceIn(0, 100),
                    stringResource(Res.string.percent_symbol),
                ),
            value = (effectConfig.reverbRoom * 100f).coerceIn(0f, 100f),
            range = 0f..100f,
            steps = 99,
            enabled = effectsEnabled,
            onValueChange = { percent ->
                Settings.shared.applyPlaybackEffectConfig(
                    Settings.shared.playbackEffectConfig.copy(reverbRoom = percent / 100f),
                )
            },
        )
        Spacer(Modifier.height(12.dp))
        PlaybackEffectSlider(
            label = stringResource(Res.string.playback_effect_darkness),
            valueText =
                stringResource(
                    Res.string.playback_effect_darkness_value,
                    lowpassHzToDarkness(effectConfig.lowpassHz),
                    stringResource(Res.string.percent_symbol),
                ),
            value = lowpassHzToDarkness(effectConfig.lowpassHz).toFloat(),
            range = 0f..100f,
            steps = 99,
            enabled = effectsEnabled,
            onValueChange = { percent ->
                Settings.shared.applyPlaybackEffectConfig(
                    Settings.shared.playbackEffectConfig.copy(lowpassHz = darknessToLowpassHz(percent)),
                )
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(Res.string.playback_effect_chopped_repeat))
                Text(
                    stringResource(Res.string.playback_effect_chopped_repeat_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            ExpressiveSwitch(
                checked = effectConfig.chopEnabled,
                onCheckedChange = { enabled ->
                    Settings.shared.applyPlaybackEffectConfig(
                        Settings.shared.playbackEffectConfig.copy(chopEnabled = enabled),
                    )
                },
                enabled = effectsEnabled,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(Res.string.playback_effect_smart_chop))
                Text(
                    stringResource(Res.string.playback_effect_smart_chop_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            ExpressiveSwitch(
                checked = effectConfig.chopSmart,
                onCheckedChange = { smart ->
                    Settings.shared.applyPlaybackEffectConfig(
                        Settings.shared.playbackEffectConfig.copy(chopSmart = smart),
                    )
                },
                enabled = effectsEnabled && effectConfig.chopEnabled,
            )
        }
        Spacer(Modifier.height(12.dp))
        PlaybackEffectSlider(
            label = stringResource(Res.string.playback_effect_chop_repeats),
            valueText =
                stringResource(
                    Res.string.playback_effect_chop_repeats_value,
                    effectConfig.chopRepeatCount.coerceIn(1, 4),
                ),
            value = effectConfig.chopRepeatCount.toFloat(),
            range = 1f..4f,
            steps = 2,
            enabled = effectsEnabled,
            onValueChange = { count ->
                Settings.shared.applyPlaybackEffectConfig(
                    Settings.shared.playbackEffectConfig.copy(chopRepeatCount = count.roundToInt().coerceIn(1, 4)),
                )
            },
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(Res.string.playback_effect_purple_grade))
                Text(
                    stringResource(Res.string.playback_effect_purple_grade_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            ExpressiveSwitch(
                checked = purpleGradeEnabled,
                onCheckedChange = { enabled -> Settings.shared.purpleGradeEnabled = enabled },
                enabled = effectsEnabled,
            )
        }
        TextButton(modifier = Modifier.navigationPopupSource(), onClick = {
            presetName.setTextAndPlaceCursorAtEnd("")
            savingPreset = true
        }, shapes = ButtonDefaults.shapes()) { Text(stringResource(Res.string.tempo_pitch_save_preset)) }
        Text(stringResource(Res.string.tempo_pitch_modes))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = { applyMode(TempoPitchMode.SLOWED_REVERB, SLOWED_REVERB_SPEED, slowedReverbPitch, slowedReverbEffects) },
                enabled = canApplyMode,
                modifier = Modifier.weight(1f),
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(Res.string.tempo_pitch_mode_slowed_reverb)) }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = { applyMode(TempoPitchMode.CHOPPED_SCREWED, CHOPPED_SCREWED_SPEED, choppedScrewedPitch, choppedScrewedEffects) },
                enabled = canApplyMode,
                modifier = Modifier.weight(1f),
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(Res.string.tempo_pitch_mode_chopped_screwed)) }
        }
        appliedMode?.let { applied ->
            val modeLabel =
                stringResource(
                    when (applied.mode) {
                        TempoPitchMode.SLOWED_REVERB -> Res.string.tempo_pitch_mode_slowed_reverb
                        TempoPitchMode.CHOPPED_SCREWED -> Res.string.tempo_pitch_mode_chopped_screwed
                    },
                )
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.tempo_pitch_mode_applied, modeLabel),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = {
                                val snapshot = applied.snapshot
                                onSpeedChange(snapshot.speed)
                                onPitchChange?.invoke(snapshot.pitch)
                                Settings.shared.applyPlaybackEffectConfig(snapshot.effects)
                                appliedMode = null
                            },
                            shapes = ButtonDefaults.shapes(),
                        ) { Text(stringResource(Res.string.tempo_pitch_mode_undo)) }
                        TextButton(
                            onClick = {
                                presetName.setTextAndPlaceCursorAtEnd("")
                                savingPreset = true
                            },
                            shapes = ButtonDefaults.shapes(),
                        ) { Text(stringResource(Res.string.tempo_pitch_save_preset)) }
                    }
                }
            }
        }
        if (presets.isNotEmpty()) {
            Text(stringResource(Res.string.tempo_pitch_presets))
            presets.forEach { preset ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = {
                            preset.apply(speedEnabled, varispeed, onSpeedChange, onPitchChange) {
                                Settings.shared.applyPlaybackEffectConfig(it)
                            }
                        },
                        enabled = preset.canApply(speedEnabled, varispeed, onPitchChange != null),
                        modifier = Modifier.weight(1f),
                        shapes = ButtonDefaults.shapes(),
                    ) { Text(preset.name) }
                    TextButton(
                        onClick = { deletingPresetId = preset.id },
                        shapes = ButtonDefaults.shapes(),
                    ) { Text(stringResource(Res.string.delete)) }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = {
                    if (speedEnabled) applySpeed(1f)
                    if (!varispeed) onPitchChange?.invoke(1f)
                    Settings.shared.applyPlaybackEffectConfig(PlaybackEffectConfig.IDENTITY)
                },
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(Res.string.reset)) }
            Spacer(Modifier.width(8.dp))
            Button(onClick = onDone, shapes = ButtonDefaults.shapes()) { Text(stringResource(Res.string.done)) }
        }
    }
}

@Composable
private fun PlaybackEffectSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean = true,
    onValueChange: (Float) -> Unit,
) {
    val sliderState = rememberSliderState(value = value.coerceIn(range), trackRange = range, steps = steps)
    sliderState.shouldAutoSnap = false
    sliderState.value = value.coerceIn(range)
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label)
            Spacer(Modifier.weight(1f))
            Text(valueText)
        }
        Slider(
            state = sliderState,
            onValueChange = onValueChange,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        )
    }
}

@Composable
private fun TempoPitchSlider(
    label: String,
    value: Float,
    defaultValue: Float,
    valueText: String,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    showTicks: Boolean = true,
    enabled: Boolean = true,
    onValueChange: (Float) -> Unit,
) {
    val haptics = rememberMetrolistHaptics()
    val detents = remember(range, steps) { SliderDetents(range, steps, value) }
    detents.reset(value)
    var editing by rememberSaveable { mutableStateOf(false) }
    Text(label)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { editing = true }, enabled = enabled, shapes = ButtonDefaults.shapes()) { Text(valueText) }
        Spacer(Modifier.weight(1f))
        TextButton(
            onClick = { onValueChange(defaultValue) },
            enabled = enabled && value != defaultValue,
            shapes = ButtonDefaults.shapes(),
        ) {
            Text(stringResource(Res.string.reset))
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = { onValueChange(stepTempoPitchValue(value, -0.05f, range)) },
            enabled = enabled && value > range.start,
            shapes = IconButtonDefaults.shapes(),
        ) {
            Icon(MetrolistIcons.Filled.Remove, stringResource(Res.string.tempo_pitch_decrease, label))
        }
        val sliderState = rememberSliderState(value = value.coerceIn(range), trackRange = range, steps = steps)
        sliderState.shouldAutoSnap = false
        sliderState.value = value.coerceIn(range)
        Slider(
            state = sliderState,
            onValueChange = {
                val snapped = (it * 20).roundToInt() / 20f
                if (detents.moved(snapped)) haptics.perform(HapticEvent.SEGMENT_TICK)
                onValueChange(snapped)
            },
            enabled = enabled,
            modifier = Modifier.retainPlaybackKeyFocus().weight(1f).semantics { contentDescription = label },
            colors =
                if (showTicks) {
                    SliderDefaults.colors()
                } else {
                    SliderDefaults.colors(activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent)
                },
        )
        IconButton(
            onClick = { onValueChange(stepTempoPitchValue(value, 0.05f, range)) },
            enabled = enabled && value < range.endInclusive,
            shapes = IconButtonDefaults.shapes(),
        ) {
            Icon(MetrolistIcons.Filled.Add, stringResource(Res.string.tempo_pitch_increase, label))
        }
    }
    if (editing && enabled) {
        val initialText = remember { formatPlaybackSpeed(value) }
        val input = rememberTextFieldState(initialText, TextRange(0, initialText.length))
        val parsed = parseTempoPitchInput(input.text.toString(), range)
        val focusRequester = remember { FocusRequester() }
        val confirm = {
            if (parsed != null) {
                onValueChange(parsed)
                editing = false
            }
        }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(label) },
            text = {
                OutlinedTextField(
                    state = input,
                    label = { Text(label) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    isError = parsed == null,
                    supportingText = {
                        if (parsed == null) {
                            Text(
                                stringResource(
                                    Res.string.tempo_pitch_input_range,
                                    formatPlaybackSpeed(range.start),
                                    formatPlaybackSpeed(range.endInclusive),
                                ),
                            )
                        }
                    },
                    keyboardOptions =
                        KeyboardOptions(
                            // Some decimal keyboards omit the minus key needed for pitch.
                            keyboardType = if (range.start < 0) KeyboardType.Text else KeyboardType.Decimal,
                            imeAction = ImeAction.Done,
                        ),
                    onKeyboardAction = { confirm() },
                    modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
                )
                LaunchedEffect(Unit) { focusRequester.requestFocus() }
            },
            confirmButton = {
                TextButton(
                    onClick = confirm,
                    enabled = parsed != null,
                    shapes = ButtonDefaults.shapes(),
                ) { Text(stringResource(Res.string.done)) }
            },
            dismissButton = {
                TextButton(onClick = { editing = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(Res.string.cancel)) }
            },
        )
    }
}
