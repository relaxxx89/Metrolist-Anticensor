/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.desktop.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.metrolist.desktop.state.playback.PlayerState
import com.metrolist.desktop.storage.LocalUncensor
import com.metrolist.desktop.storage.SoundCloudUncensor
import com.metrolist.desktop.utils.pickDesktopDirectory
import com.metrolist.desktop.utils.pickDesktopFile
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.error_title
import com.metrolist.shared.generated.resources.error_unknown
import com.metrolist.shared.generated.resources.local_uncensor
import com.metrolist.shared.generated.resources.local_uncensor_auto_folder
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
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_catalog_summary
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_check_catalog
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_check_folder
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_check_index
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_checklist_title
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_coverage
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_coverage_matched
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_index_summary
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_library_unavailable
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_never
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_status_empty
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_status_missing
import com.metrolist.shared.generated.resources.uncensor_desktop_diag_status_ok
import com.metrolist.shared.generated.resources.uncensor_manager_now_playing_local
import com.metrolist.shared.generated.resources.uncensor_manager_now_playing_stream
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.PopupContent
import com.metrolist.shared.ui.settings.StorageConfirmationDialog
import com.metrolist.shared.ui.settings.StorageSettingRow
import com.metrolist.shared.ui.utils.verticalScrollWithDrag
import com.metrolist.shared.uncensor.UncensorCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
internal fun LocalUncensorSettingsScreen(colorScheme: ColorScheme) {
    val scope = rememberCoroutineScope()
    var failureMessage by remember { mutableStateOf<StringResource?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun perform(
        errorMessage: StringResource = Res.string.error_unknown,
        action: suspend () -> Unit,
    ) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failureMessage = errorMessage
            } finally {
                busy = false
            }
        }
    }

    MaterialTheme(colorScheme = colorScheme) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScrollWithDrag(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (busy) LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            LocalUncensorSettings(busy, ::perform)
        }
        PopupContent(failureMessage) { message ->
            StorageConfirmationDialog(
                stringResource(Res.string.error_title),
                stringResource(message),
                onDismiss = { failureMessage = null },
                onConfirm = { failureMessage = null },
                confirmLabel = stringResource(Res.string.ok),
            )
        }
    }
}

@Composable
internal fun LocalUncensorSettings(
    busy: Boolean,
    perform: (StringResource, suspend () -> Unit) -> Unit,
) {
    val settings = Settings.shared
    val enabled = settings.localUncensorEnabled
    DesktopStorageSection(stringResource(Res.string.local_uncensor), listOf("FckCensorData", "uncensor")) {
        StorageSettingRow(
            title = stringResource(Res.string.local_uncensor_enable),
            subtitle = stringResource(Res.string.local_uncensor_description),
            isFirst = true,
            isLast = !enabled,
            checked = enabled,
            onClick = { settings.localUncensorEnabled = !enabled },
            trailingContent = { Switch(enabled, onCheckedChange = null) },
        )
        if (!enabled) return@DesktopStorageSection
        val autoStream = settings.localUncensorAutoStream
        StorageSettingRow(
            title = stringResource(Res.string.local_uncensor_auto_stream),
            subtitle = stringResource(Res.string.local_uncensor_auto_stream_desc),
            checked = autoStream,
            onClick = { settings.localUncensorAutoStream = !autoStream },
            trailingContent = { Switch(autoStream, onCheckedChange = null) },
        )
        val extended = settings.localUncensorExtended
        StorageSettingRow(
            title = stringResource(Res.string.local_uncensor_extended),
            subtitle = stringResource(Res.string.local_uncensor_extended_desc),
            checked = extended,
            onClick = { settings.localUncensorExtended = !extended },
            trailingContent = { Switch(extended, onCheckedChange = null) },
        )
        val song = PlayerState.currentTrack?.takeIf(LocalUncensor::supports)
        val folderTitle = stringResource(Res.string.local_uncensor_folder)
        val folder = LocalUncensor.folder
        val library by LocalUncensor.library.collectAsState()
        StorageSettingRow(
            title = folderTitle,
            subtitle = stringResource(Res.string.local_uncensor_folder_hint, folder.absolutePath, library.count),
            enabled = !busy,
            onClick = {
                perform(Res.string.local_uncensor_error) {
                    pickDesktopDirectory(folderTitle, folder)?.let { selected ->
                        require(withContext(Dispatchers.IO) { selected.isDirectory && selected.canRead() })
                        settings.localUncensorFolder = selected.absolutePath
                    }
                }
            },
        )
        if (settings.localUncensorFolder.isNotBlank()) {
            StorageSettingRow(
                title = stringResource(Res.string.local_uncensor_auto_folder),
                enabled = !busy,
                onClick = { settings.localUncensorFolder = "" },
            )
        }
        val catalog = settings.localUncensorCatalog
        val count = remember(catalog) { catalog.lineSequence().count { it.isNotBlank() } }
        StorageSettingRow(
            title = stringResource(Res.string.local_uncensor_update),
            subtitle =
                if (count == 0) {
                    stringResource(Res.string.local_uncensor_empty)
                } else {
                    stringResource(Res.string.local_uncensor_count, count)
                },
            isLast = false,
            enabled = !busy,
            onClick = {
                perform(Res.string.local_uncensor_update_error) {
                    UncensorCatalog.refresh()
                }
            },
        )
        val rulesSnapshot = remember(settings.localUncensorRules) { LocalUncensor.rules() }
        val manualCount = rulesSnapshot.values.count { it != null }
        val excludedCount = rulesSnapshot.values.count { it == null }
        val catalogUpdatedAt by LocalUncensor.catalogUpdatedAtMs.collectAsState()
        val formatter =
            remember {
                DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(Locale.getDefault())
            }
        val updatedLabel =
            catalogUpdatedAt?.let {
                formatter.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
            } ?: stringResource(Res.string.uncensor_desktop_diag_never)
        val folderReady = folder.isDirectory && folder.canRead()
        val catalogReady = count > 0
        val indexReady = library.count > 0
        val checklist =
            listOf(
                if (folderReady) {
                    stringResource(
                        Res.string.uncensor_desktop_diag_status_ok,
                        stringResource(Res.string.uncensor_desktop_diag_check_folder),
                    )
                } else {
                    stringResource(
                        Res.string.uncensor_desktop_diag_status_missing,
                        stringResource(Res.string.uncensor_desktop_diag_check_folder),
                    )
                },
                if (catalogReady) {
                    stringResource(
                        Res.string.uncensor_desktop_diag_status_ok,
                        stringResource(Res.string.uncensor_desktop_diag_check_catalog),
                    )
                } else {
                    stringResource(
                        Res.string.uncensor_desktop_diag_status_empty,
                        stringResource(Res.string.uncensor_desktop_diag_check_catalog),
                    )
                },
                if (indexReady) {
                    stringResource(Res.string.uncensor_desktop_diag_status_ok, stringResource(Res.string.uncensor_desktop_diag_check_index))
                } else {
                    stringResource(
                        Res.string.uncensor_desktop_diag_status_empty,
                        stringResource(Res.string.uncensor_desktop_diag_check_index),
                    )
                },
            ).joinToString(" · ")
        val report by
            produceState<LocalUncensor.LibraryReport?>(
                null,
                catalog,
                settings.localUncensorRules,
                settings.localUncensorFolder,
                library,
            ) {
                value = withContext(Dispatchers.IO) { LocalUncensor.libraryReport() }
            }
        StorageSettingRow(
            title = stringResource(Res.string.uncensor_desktop_diag_checklist_title),
            subtitle = checklist,
            isLast = false,
        )
        val libraryReport = report
        val coverageText =
            if (libraryReport != null) {
                stringResource(Res.string.uncensor_desktop_diag_coverage, libraryReport.inCatalog, libraryReport.supported)
            } else {
                stringResource(Res.string.uncensor_desktop_diag_library_unavailable)
            }
        val matchedText =
            libraryReport?.let {
                stringResource(Res.string.uncensor_desktop_diag_coverage_matched, it.matched, it.missing.size)
            }
        StorageSettingRow(
            title = stringResource(Res.string.uncensor_desktop_diag_catalog_summary, count, updatedLabel),
            subtitle = coverageText,
            isLast = false,
        )
        StorageSettingRow(
            title =
                stringResource(
                    Res.string.uncensor_desktop_diag_index_summary,
                    library.count,
                    library.byTitle.size,
                    manualCount,
                    excludedCount,
                ),
            subtitle = matchedText,
            isLast = false,
        )
        LocalUncensorManager(song, busy, perform)
        if (song == null) return@DesktopStorageSection
        val playing by PlayerState.player.currentPlaybackResource.collectAsState()
        playing?.takeIf { LocalUncensor.isReplacement(it) && it.videoId == song.id }?.let {
            // Never show the signed playback URL; a local file and a stream look identical here.
            StorageSettingRow(
                stringResource(Res.string.now_playing),
                stringResource(
                    if (it.profileId == LocalUncensor.PROFILE_ID) {
                        Res.string.uncensor_manager_now_playing_local
                    } else {
                        Res.string.uncensor_manager_now_playing_stream
                    },
                ),
            )
        }
        val rules = remember(settings.localUncensorRules) { LocalUncensor.rules() }
        val excluded = song.id in rules && rules[song.id] == null
        val match by produceState<Pair<Boolean, String?>?>(null, song, catalog, library, rules) {
            value =
                withContext(Dispatchers.IO) {
                    LocalUncensor.listed(song) to LocalUncensor.fileFor(song)?.name
                }
        }
        val path = match?.second
        val pickTitle = stringResource(Res.string.local_uncensor_bind, song.title)
        StorageSettingRow(
            title = pickTitle,
            subtitle =
                when {
                    path != null -> {
                        stringResource(Res.string.local_uncensor_found, path)
                    }

                    match?.first == true && !excluded && song.id !in rules -> {
                        stringResource(
                            if (settings.localUncensorAutoStream) {
                                Res.string.local_uncensor_missing_stream
                            } else {
                                Res.string.local_uncensor_missing
                            },
                        )
                    }

                    else -> {
                        rules[song.id] ?: song.artists.joinToString { it.name }
                    }
                },
            enabled = !busy,
            onClick = {
                perform(Res.string.local_uncensor_error) {
                    pickDesktopFile(pickTitle, LocalUncensor.extensions)?.let { file ->
                        withContext(Dispatchers.IO) { LocalUncensor.setRule(song.id, file) }
                    }
                }
            },
        )
        if (!excluded) {
            StorageSettingRow(
                title = stringResource(Res.string.local_uncensor_download),
                subtitle = LocalUncensor.downloadDir.absolutePath,
                enabled = !busy,
                onClick = {
                    perform(Res.string.local_uncensor_error) {
                        val file =
                            withContext(Dispatchers.IO) {
                                SoundCloudUncensor.download(song, LocalUncensor.downloadDir)
                            }
                        require(file != null)
                    }
                },
            )
            StorageSettingRow(
                title = stringResource(Res.string.local_uncensor_exclude),
                isLast = song.id !in rules,
                enabled = !busy,
                onClick = { LocalUncensor.setRule(song.id, null) },
            )
        }
        if (song.id in rules) {
            StorageSettingRow(
                title = stringResource(Res.string.local_uncensor_reset),
                subtitle = if (excluded) stringResource(Res.string.local_uncensor_exclude) else null,
                isLast = true,
                enabled = !busy,
                onClick = { LocalUncensor.reset(song.id) },
            )
        }
    }
}
