package com.metrolist.shared.ui.menu

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.done
import com.metrolist.shared.generated.resources.integration_off
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.percent_symbol
import com.metrolist.shared.generated.resources.sharimue_bank_incomplete
import com.metrolist.shared.generated.resources.sharimue_enabled
import com.metrolist.shared.generated.resources.sharimue_enabled_description
import com.metrolist.shared.generated.resources.sharimue_frequency_description
import com.metrolist.shared.generated.resources.sharimue_frequency_frequent
import com.metrolist.shared.generated.resources.sharimue_frequency_normal
import com.metrolist.shared.generated.resources.sharimue_frequency_sparse
import com.metrolist.shared.generated.resources.sharimue_frequency_title
import com.metrolist.shared.generated.resources.sharimue_level_1
import com.metrolist.shared.generated.resources.sharimue_level_1_hint
import com.metrolist.shared.generated.resources.sharimue_level_2
import com.metrolist.shared.generated.resources.sharimue_level_2_hint
import com.metrolist.shared.generated.resources.sharimue_level_3
import com.metrolist.shared.generated.resources.sharimue_level_3_hint
import com.metrolist.shared.generated.resources.sharimue_level_4
import com.metrolist.shared.generated.resources.sharimue_level_4_hint
import com.metrolist.shared.generated.resources.sharimue_level_5
import com.metrolist.shared.generated.resources.sharimue_level_5_hint
import com.metrolist.shared.generated.resources.sharimue_level_title
import com.metrolist.shared.generated.resources.sharimue_memes_voices_hits_hint
import com.metrolist.shared.generated.resources.sharimue_memes_voices_hits_title
import com.metrolist.shared.generated.resources.sharimue_reset_sound_controls
import com.metrolist.shared.generated.resources.sharimue_seed_per_track
import com.metrolist.shared.generated.resources.sharimue_seed_random
import com.metrolist.shared.generated.resources.sharimue_sirens_hint
import com.metrolist.shared.generated.resources.sharimue_sirens_title
import com.metrolist.shared.generated.resources.sharimue_sound_groups_title
import com.metrolist.shared.generated.resources.sharimue_unavailable
import com.metrolist.shared.generated.resources.unavailable
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.sharimue.SharimueBankHolder
import com.metrolist.shared.sharimue.SharimueDefaults
import com.metrolist.shared.sharimue.SharimueFrequencyPreset
import com.metrolist.shared.sharimue.SharimueLevel
import com.metrolist.shared.sharimue.SharimueSeedMode
import com.metrolist.shared.ui.components.AlertDialog
import com.metrolist.shared.ui.components.ExpressiveFilterChip
import com.metrolist.shared.ui.components.ExpressiveSwitch
import com.metrolist.shared.ui.components.PlayerMenuAction
import com.metrolist.shared.ui.components.PopupVisibility
import com.metrolist.shared.ui.icons.MetrolistIcons
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

private val SHARIMUE_FREQUENCY_RANGE =
    SharimueDefaults.FREQUENCY_MIN_PERCENT.toFloat()..SharimueDefaults.FREQUENCY_MAX_PERCENT.toFloat()
private val SHARIMUE_FREQUENCY_STEPS =
    (SharimueDefaults.FREQUENCY_MAX_PERCENT - SharimueDefaults.FREQUENCY_MIN_PERCENT) /
        SharimueDefaults.FREQUENCY_STEP_PERCENT - 1

@Composable
fun rememberSharimueAction(available: Boolean = true): PlayerMenuAction {
    var open by remember { mutableStateOf(false) }
    val title = stringResource(Res.string.sharimue_enabled)
    val config = Settings.shared.sharimueConfig
    PopupVisibility(visible = open) {
        SharimueDialog(available, onDismiss = { open = false })
    }
    return PlayerMenuAction(
        icon = MetrolistIcons.Outlined.Equalizer,
        title = title,
        description =
            when {
                !available -> stringResource(Res.string.unavailable)
                !config.enabled -> stringResource(Res.string.integration_off)
                else -> levelTitle(config.level)
            },
        onClick = { open = true },
    )
}

@Composable
private fun levelTitle(level: SharimueLevel): String {
    val name =
        when (level) {
            SharimueLevel.L1_PROBLESKI -> Res.string.sharimue_level_1
            SharimueLevel.L2_SHARIMUE -> Res.string.sharimue_level_2
            SharimueLevel.L3_BREDYATINA -> Res.string.sharimue_level_3
            SharimueLevel.L4_PIZDETS -> Res.string.sharimue_level_4
            SharimueLevel.L5_PIZDOS -> Res.string.sharimue_level_5
        }
    return stringResource(Res.string.sharimue_level_title, level.ordinal + 1, stringResource(name))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SharimueDialog(
    available: Boolean,
    onDismiss: () -> Unit,
) {
    val settings = Settings.shared
    val config = settings.sharimueConfig
    val canToggle = available || config.enabled
    val perTrack = config.seedMode == SharimueSeedMode.PER_TRACK
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier =
                    Modifier.fillMaxWidth().toggleable(config.enabled, enabled = canToggle, role = Role.Switch) {
                        settings.sharimueEnabled = it
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(Res.string.sharimue_enabled), Modifier.weight(1f))
                ExpressiveSwitch(checked = config.enabled, onCheckedChange = null, enabled = canToggle)
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (!available) {
                    Text(stringResource(Res.string.sharimue_unavailable))
                    return@Column
                }
                Text(stringResource(Res.string.sharimue_enabled_description))
                if (config.enabled) {
                    LaunchedEffect(config.level) { SharimueBankHolder.ensureLoaded(config.level) }
                    val status by SharimueBankHolder.status.collectAsState()
                    val missing = status.missingCount(config.level)
                    if (missing > 0) {
                        Text(
                            stringResource(
                                Res.string.sharimue_bank_incomplete,
                                status.loadedCount(config.level),
                                status.expectedCount(config.level),
                            ),
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (!status.isReady(config.level)) {
                        Text(stringResource(Res.string.loading))
                    }
                }
                Column(Modifier.selectableGroup().padding(vertical = 8.dp)) {
                    SharimueLevel.entries.forEach { level ->
                        val selected = config.enabled && config.level == level
                        val hint =
                            when (level) {
                                SharimueLevel.L1_PROBLESKI -> Res.string.sharimue_level_1_hint
                                SharimueLevel.L2_SHARIMUE -> Res.string.sharimue_level_2_hint
                                SharimueLevel.L3_BREDYATINA -> Res.string.sharimue_level_3_hint
                                SharimueLevel.L4_PIZDETS -> Res.string.sharimue_level_4_hint
                                SharimueLevel.L5_PIZDOS -> Res.string.sharimue_level_5_hint
                            }
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).selectable(selected, role = Role.RadioButton) {
                                settings.sharimueLevel = level.ordinal + 1
                                settings.sharimueEnabled = true
                            },
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected, onClick = null)
                            Column(Modifier.padding(vertical = 4.dp)) {
                                Text(
                                    levelTitle(level),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                                Text(stringResource(hint), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                HorizontalDivider()
                Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    val frequencyTitle = stringResource(Res.string.sharimue_frequency_title)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(frequencyTitle, style = MaterialTheme.typography.titleSmall)
                            Text(
                                stringResource(Res.string.sharimue_frequency_description),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Text(
                            "${config.frequencyPercent}${stringResource(Res.string.percent_symbol)}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SharimueFrequencyPreset.entries.forEach { preset ->
                            ExpressiveFilterChip(
                                selected = config.frequencyPercent == preset.percent,
                                onClick = { settings.sharimueFrequencyPercent = preset.percent },
                                label = {
                                    Text(
                                        stringResource(
                                            when (preset) {
                                                SharimueFrequencyPreset.SPARSE -> Res.string.sharimue_frequency_sparse
                                                SharimueFrequencyPreset.NORMAL -> Res.string.sharimue_frequency_normal
                                                SharimueFrequencyPreset.FREQUENT -> Res.string.sharimue_frequency_frequent
                                            },
                                        ),
                                    )
                                },
                            )
                        }
                    }
                    val sliderState =
                        remember {
                            SliderState(
                                value = config.frequencyPercent.toFloat(),
                                trackRange = SHARIMUE_FREQUENCY_RANGE,
                                steps = SHARIMUE_FREQUENCY_STEPS,
                            )
                        }
                    sliderState.value = config.frequencyPercent.toFloat()
                    Slider(
                        state = sliderState,
                        onValueChange = { settings.sharimueFrequencyPercent = normalizeFrequencyPercent(it) },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics { contentDescription = frequencyTitle },
                    )
                }
                HorizontalDivider()
                Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    Text(
                        stringResource(Res.string.sharimue_sound_groups_title),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    SharimueGroupRow(
                        checked = config.sirensEnabled,
                        title = stringResource(Res.string.sharimue_sirens_title),
                        hint = stringResource(Res.string.sharimue_sirens_hint),
                        onCheckedChange = { settings.sharimueSirensEnabled = it },
                    )
                    SharimueGroupRow(
                        checked = config.memesVoicesHitsEnabled,
                        title = stringResource(Res.string.sharimue_memes_voices_hits_title),
                        hint = stringResource(Res.string.sharimue_memes_voices_hits_hint),
                        onCheckedChange = { settings.sharimueMemesVoicesHitsEnabled = it },
                    )
                    TextButton(
                        onClick = {
                            settings.sharimueFrequencyPercent = SharimueDefaults.FREQUENCY_DEFAULT_PERCENT
                            settings.sharimueSirensEnabled = true
                            settings.sharimueMemesVoicesHitsEnabled = true
                        },
                        enabled =
                            config.frequencyPercent != SharimueDefaults.FREQUENCY_DEFAULT_PERCENT ||
                                !config.sirensEnabled ||
                                !config.memesVoicesHitsEnabled,
                        modifier = Modifier.align(Alignment.End),
                    ) { Text(stringResource(Res.string.sharimue_reset_sound_controls)) }
                }
                HorizontalDivider()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(perTrack, role = Role.Checkbox) {
                            settings.sharimueSeedMode =
                                if (it) SharimueSeedMode.PER_TRACK.ordinal else SharimueSeedMode.RANDOM_EACH_PLAY.ordinal
                        }.padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(perTrack, onCheckedChange = null)
                    Column {
                        Text(stringResource(Res.string.sharimue_seed_per_track), style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(Res.string.sharimue_seed_random), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.done)) } },
    )
}

@Composable
private fun SharimueGroupRow(
    checked: Boolean,
    title: String,
    hint: String,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(checked, role = Role.Switch) { onCheckedChange(it) }
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(hint, style = MaterialTheme.typography.bodySmall)
        }
        ExpressiveSwitch(checked = checked, onCheckedChange = null)
    }
}

private fun normalizeFrequencyPercent(value: Float): Int {
    val step = SharimueDefaults.FREQUENCY_STEP_PERCENT
    val snapped = (value / step).roundToInt() * step
    return snapped.coerceIn(SharimueDefaults.FREQUENCY_MIN_PERCENT, SharimueDefaults.FREQUENCY_MAX_PERCENT)
}
