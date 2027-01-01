package com.metrolist.shared.ui.settings

import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.uikit.LocalUIViewController
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.device_connect_rescan
import com.metrolist.shared.generated.resources.error_title
import com.metrolist.shared.generated.resources.local_uncensor
import com.metrolist.shared.generated.resources.local_uncensor_auto_stream
import com.metrolist.shared.generated.resources.local_uncensor_auto_stream_desc
import com.metrolist.shared.generated.resources.local_uncensor_bind
import com.metrolist.shared.generated.resources.local_uncensor_count
import com.metrolist.shared.generated.resources.local_uncensor_description
import com.metrolist.shared.generated.resources.local_uncensor_download
import com.metrolist.shared.generated.resources.local_uncensor_empty
import com.metrolist.shared.generated.resources.local_uncensor_enable
import com.metrolist.shared.generated.resources.local_uncensor_error
import com.metrolist.shared.generated.resources.local_uncensor_exclude
import com.metrolist.shared.generated.resources.local_uncensor_extended
import com.metrolist.shared.generated.resources.local_uncensor_extended_desc
import com.metrolist.shared.generated.resources.local_uncensor_folder
import com.metrolist.shared.generated.resources.local_uncensor_folder_hint
import com.metrolist.shared.generated.resources.local_uncensor_found
import com.metrolist.shared.generated.resources.local_uncensor_missing
import com.metrolist.shared.generated.resources.local_uncensor_missing_stream
import com.metrolist.shared.generated.resources.local_uncensor_reset
import com.metrolist.shared.generated.resources.local_uncensor_update
import com.metrolist.shared.generated.resources.local_uncensor_update_error
import com.metrolist.shared.generated.resources.now_playing
import com.metrolist.shared.generated.resources.ok
import com.metrolist.shared.generated.resources.uncensor_diag_sources
import com.metrolist.shared.generated.resources.uncensor_ios_session_original
import com.metrolist.shared.generated.resources.uncensor_ios_session_original_desc
import com.metrolist.shared.generated.resources.uncensor_manager_stats
import com.metrolist.shared.generated.resources.uncensor_manager_stats_rules
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.playback.PlaybackController
import com.metrolist.shared.uncensor.IosLocalUncensor
import com.metrolist.shared.uncensor.UncensorCatalog
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalForeignApi::class)
@Composable
fun IosUncensorSettingsPage(
    playbackController: PlaybackController,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val presenter = LocalUIViewController.current
    val currentSong by
        remember(playbackController) {
            playbackController.presentationState.map { it.currentSong }.distinctUntilChanged()
        }.collectAsState(initial = playbackController.state.value.currentSong)
    val playing by remember(playbackController) {
        playbackController.presentationState.map { it.currentPlaybackResource }.distinctUntilChanged()
    }.collectAsState(initial = playbackController.state.value.currentPlaybackResource)
    val library by IosLocalUncensor.library.collectAsState()
    var uncensorEnabled by remember { mutableStateOf(Settings.shared.localUncensorEnabled) }
    var uncensorAutoStream by remember { mutableStateOf(Settings.shared.localUncensorAutoStream) }
    var uncensorExtended by remember { mutableStateOf(Settings.shared.localUncensorExtended) }
    var uncensorRevision by remember { mutableIntStateOf(0) }
    var sessionOriginalRevision by remember { mutableIntStateOf(0) }
    var uncensorBusy by remember { mutableStateOf(false) }
    var uncensorError by remember { mutableStateOf<String?>(null) }
    val rules = remember(uncensorRevision) { IosLocalUncensor.rules() }
    val manualCount = rules.values.count { it != null }
    val excludedCount = rules.values.count { it == null }
    val catalog = Settings.shared.localUncensorCatalog
    var lastCatalogCount by remember { mutableIntStateOf(0) }
    val catalogCount by
        produceState(lastCatalogCount, catalog, uncensorRevision) {
            val count =
                withContext(Dispatchers.IO) {
                    catalog.lineSequence().count { it.isNotBlank() }
                }
            lastCatalogCount = count
            value = count
        }
    val uncensorErrorText = stringResource(Res.string.local_uncensor_error)
    val uncensorUpdateErrorText = stringResource(Res.string.local_uncensor_update_error)
    val currentMatch by
        produceState<Pair<Boolean, String?>?>(null, currentSong?.id, catalog, library, uncensorEnabled, uncensorRevision) {
            val song = currentSong
            if (song == null || !Settings.shared.localUncensorEnabled || !IosLocalUncensor.supports(song)) {
                value = null
                return@produceState
            }
            value =
                withContext(Dispatchers.IO) {
                    val listed = runCatching { IosLocalUncensor.listed(song) }.getOrDefault(false)
                    val matchedName = runCatching { IosLocalUncensor.localMatchName(song) }.getOrNull()
                    listed to matchedName
                }
        }
    val sessionOriginal =
        remember(currentSong?.id, uncensorRevision, sessionOriginalRevision) {
            currentSong?.id?.let { IosLocalUncensor.isSessionOriginal(it) } == true
        }

    StorageContent(modifier) {
        StorageSection(stringResource(Res.string.local_uncensor)) {
            StorageSettingRow(
                stringResource(Res.string.local_uncensor_enable),
                stringResource(Res.string.local_uncensor_description),
                isFirst = true,
                isLast = !uncensorEnabled,
                checked = uncensorEnabled,
                onClick = {
                    uncensorEnabled = !uncensorEnabled
                    Settings.shared.localUncensorEnabled = uncensorEnabled
                    if (uncensorEnabled) IosLocalUncensor.requestRescan()
                },
                trailingContent = { Switch(uncensorEnabled, onCheckedChange = null) },
            )
            if (uncensorEnabled) {
                val source = uncensorPlaybackLabel(playing, currentSong?.id, IosLocalUncensor.PROFILE_ID)
                StorageSettingRow(
                    source ?: stringResource(Res.string.uncensor_manager_stats, library.count, library.byTitle.size),
                    if (source !=
                        null
                    ) {
                        currentSong?.title
                    } else {
                        stringResource(Res.string.uncensor_manager_stats_rules, manualCount, excludedCount)
                    },
                    isFirst = false,
                    isLast = true,
                )
            }
        }
        if (uncensorEnabled) {
            StorageSection(stringResource(Res.string.uncensor_diag_sources)) {
                StorageSettingRow(
                    stringResource(Res.string.local_uncensor_auto_stream),
                    stringResource(Res.string.local_uncensor_auto_stream_desc),
                    isFirst = true,
                    checked = uncensorAutoStream,
                    onClick = {
                        uncensorAutoStream = !uncensorAutoStream
                        Settings.shared.localUncensorAutoStream = uncensorAutoStream
                    },
                    trailingContent = { Switch(uncensorAutoStream, onCheckedChange = null) },
                )
                StorageSettingRow(
                    stringResource(Res.string.local_uncensor_folder),
                    stringResource(Res.string.local_uncensor_folder_hint, IosLocalUncensor.folderPath, library.count),
                    trailingContent = {
                        TextButton(
                            onClick = {
                                IosLocalUncensor.requestRescan()
                                uncensorRevision++
                            },
                            enabled = !uncensorBusy,
                        ) {
                            Text(stringResource(Res.string.device_connect_rescan))
                        }
                    },
                )
                StorageSettingRow(
                    stringResource(Res.string.local_uncensor_update),
                    if (catalogCount == 0) {
                        stringResource(Res.string.local_uncensor_empty)
                    } else {
                        stringResource(Res.string.local_uncensor_count, catalogCount)
                    },
                    isFirst = false,
                    isLast = false,
                    enabled = !uncensorBusy,
                    onClick = {
                        uncensorBusy = true
                        scope.launch {
                            try {
                                UncensorCatalog.refresh()
                                IosLocalUncensor.requestRescan()
                                uncensorRevision++
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                uncensorError = uncensorUpdateErrorText
                            } finally {
                                uncensorBusy = false
                            }
                        }
                    },
                )
                StorageSettingRow(
                    stringResource(Res.string.local_uncensor_extended),
                    stringResource(Res.string.local_uncensor_extended_desc),
                    isLast = true,
                    checked = uncensorExtended,
                    onClick = {
                        uncensorExtended = !uncensorExtended
                        Settings.shared.localUncensorExtended = uncensorExtended
                        uncensorRevision++
                    },
                    trailingContent = { Switch(uncensorExtended, onCheckedChange = null) },
                )
            }
            currentSong?.let { song ->
                if (IosLocalUncensor.supports(song)) {
                    val rulePath = rules[song.id]
                    val excluded = song.id in rules && rulePath == null
                    val resetBeforeDownload =
                        IosLocalUncensor.requiresResetBeforeDownload(song.id, song.id in rules, rulePath)
                    val ruleLabel = rulePath?.let { IosLocalUncensor.displayName(it) }
                    val matchedName = currentMatch?.second
                    val listed = currentMatch?.first == true
                    val artistNames = song.artists.joinToString { it.name }
                    StorageSection(stringResource(Res.string.now_playing)) {
                        StorageSettingRow(
                            stringResource(Res.string.local_uncensor_bind, song.title),
                            when {
                                ruleLabel != null -> {
                                    stringResource(Res.string.local_uncensor_found, ruleLabel)
                                }

                                matchedName != null -> {
                                    stringResource(Res.string.local_uncensor_found, matchedName)
                                }

                                listed && !excluded && song.id !in rules -> {
                                    stringResource(
                                        if (uncensorAutoStream) {
                                            Res.string.local_uncensor_missing_stream
                                        } else {
                                            Res.string.local_uncensor_missing
                                        },
                                    )
                                }

                                else -> {
                                    artistNames
                                }
                            },
                            isFirst = true,
                            enabled = !uncensorBusy,
                            onClick = {
                                IosNativeFiles.pickDocument(presenter, listOf("public.audio")) { url ->
                                    if (url != null) {
                                        scope.launch {
                                            uncensorBusy = true
                                            try {
                                                val name =
                                                    withContext(Dispatchers.IO) {
                                                        IosLocalUncensor.importPickedFile(url)
                                                    }
                                                if (name == null) {
                                                    uncensorError = uncensorErrorText
                                                } else {
                                                    runCatching { IosLocalUncensor.setRule(song.id, name) }
                                                        .onSuccess {
                                                            IosLocalUncensor.requestRescan()
                                                            uncensorRevision++
                                                        }.onFailure { uncensorError = uncensorErrorText }
                                                }
                                            } catch (error: CancellationException) {
                                                throw error
                                            } catch (_: Exception) {
                                                uncensorError = uncensorErrorText
                                            } finally {
                                                uncensorBusy = false
                                            }
                                        }
                                    }
                                }
                            },
                        )
                        if (!excluded) {
                            StorageSettingRow(
                                stringResource(Res.string.local_uncensor_download),
                                IosLocalUncensor.folderPath,
                                enabled = !uncensorBusy && !resetBeforeDownload,
                                onClick = {
                                    uncensorBusy = true
                                    scope.launch {
                                        try {
                                            val ok =
                                                withContext(Dispatchers.IO) {
                                                    IosLocalUncensor.downloadFromSoundCloud(song)
                                                }
                                            if (!ok) uncensorError = uncensorErrorText
                                            uncensorRevision++
                                        } catch (error: CancellationException) {
                                            throw error
                                        } catch (_: Exception) {
                                            uncensorError = uncensorErrorText
                                        } finally {
                                            uncensorBusy = false
                                        }
                                    }
                                },
                            )
                            StorageSettingRow(
                                stringResource(Res.string.local_uncensor_exclude),
                                isLast = false,
                                enabled = !uncensorBusy,
                                onClick = {
                                    IosLocalUncensor.setRule(song.id, null)
                                    uncensorRevision++
                                },
                            )
                            StorageSettingRow(
                                stringResource(Res.string.uncensor_ios_session_original),
                                stringResource(Res.string.uncensor_ios_session_original_desc),
                                isLast = song.id !in rules,
                                checked = sessionOriginal,
                                enabled = !uncensorBusy,
                                onClick = {
                                    IosLocalUncensor.setSessionOriginal(song.id, !sessionOriginal)
                                    sessionOriginalRevision++
                                },
                                trailingContent = { Switch(sessionOriginal, onCheckedChange = null) },
                            )
                        }
                        if (song.id in rules) {
                            StorageSettingRow(
                                stringResource(Res.string.local_uncensor_reset),
                                if (excluded) stringResource(Res.string.local_uncensor_exclude) else null,
                                isLast = true,
                                enabled = !uncensorBusy,
                                onClick = {
                                    IosLocalUncensor.reset(song.id)
                                    uncensorRevision++
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    uncensorError?.let { message ->
        StorageConfirmationDialog(
            stringResource(Res.string.error_title),
            message,
            onDismiss = { uncensorError = null },
            onConfirm = { uncensorError = null },
            confirmLabel = stringResource(Res.string.ok),
        )
    }
}
