/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.ui.screens.settings

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.uncensor.AndroidLocalUncensor
import com.metrolist.android.uncensor.SoundCloudUncensor
import com.metrolist.android.uncensor.UncensorMatcher
import com.metrolist.android.uncensor.UncensorReplacementHistory
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.advanced
import com.metrolist.shared.generated.resources.fix3_clear_history
import com.metrolist.shared.generated.resources.loading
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
import com.metrolist.shared.generated.resources.uncensor_android_diag_catalog
import com.metrolist.shared.generated.resources.uncensor_android_diag_coverage
import com.metrolist.shared.generated.resources.uncensor_android_diag_coverage_pending
import com.metrolist.shared.generated.resources.uncensor_android_diag_coverage_unavailable
import com.metrolist.shared.generated.resources.uncensor_android_diag_indexed
import com.metrolist.shared.generated.resources.uncensor_android_diag_title
import com.metrolist.shared.generated.resources.uncensor_android_history_empty
import com.metrolist.shared.generated.resources.uncensor_android_history_local
import com.metrolist.shared.generated.resources.uncensor_android_history_stream
import com.metrolist.shared.generated.resources.uncensor_android_history_title
import com.metrolist.shared.generated.resources.uncensor_android_rules_export
import com.metrolist.shared.generated.resources.uncensor_android_rules_export_error
import com.metrolist.shared.generated.resources.uncensor_android_rules_exported
import com.metrolist.shared.generated.resources.uncensor_android_rules_filename
import com.metrolist.shared.generated.resources.uncensor_android_rules_import
import com.metrolist.shared.generated.resources.uncensor_android_rules_import_error
import com.metrolist.shared.generated.resources.uncensor_android_rules_imported
import com.metrolist.shared.generated.resources.uncensor_android_setup_catalog_missing
import com.metrolist.shared.generated.resources.uncensor_android_setup_catalog_ok
import com.metrolist.shared.generated.resources.uncensor_android_setup_folder_missing
import com.metrolist.shared.generated.resources.uncensor_android_setup_folder_ok
import com.metrolist.shared.generated.resources.uncensor_android_setup_indexed_missing
import com.metrolist.shared.generated.resources.uncensor_android_setup_indexed_ok
import com.metrolist.shared.generated.resources.uncensor_android_setup_title
import com.metrolist.shared.generated.resources.uncensor_android_virtual_count
import com.metrolist.shared.generated.resources.uncensor_android_virtual_done
import com.metrolist.shared.generated.resources.uncensor_android_virtual_download_all
import com.metrolist.shared.generated.resources.uncensor_android_virtual_empty
import com.metrolist.shared.generated.resources.uncensor_android_virtual_progress
import com.metrolist.shared.generated.resources.uncensor_android_virtual_title
import com.metrolist.shared.generated.resources.uncensor_diag_sources
import com.metrolist.shared.generated.resources.uncensor_manager_duration
import com.metrolist.shared.generated.resources.uncensor_manager_excluded
import com.metrolist.shared.generated.resources.uncensor_manager_matches_title
import com.metrolist.shared.generated.resources.uncensor_manager_no_matches
import com.metrolist.shared.generated.resources.uncensor_manager_reset_action
import com.metrolist.shared.generated.resources.uncensor_manager_rules_empty
import com.metrolist.shared.generated.resources.uncensor_manager_rules_title
import com.metrolist.shared.generated.resources.uncensor_manager_search_hint
import com.metrolist.shared.generated.resources.uncensor_manager_selected
import com.metrolist.shared.generated.resources.uncensor_manager_stats
import com.metrolist.shared.generated.resources.uncensor_manager_stats_rules
import com.metrolist.shared.generated.resources.uncensor_manager_use
import com.metrolist.shared.generated.resources.uncensor_rules_failed
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.settings.uncensorPlaybackLabel
import com.metrolist.shared.uncensor.UncensorCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs

private const val MAX_RULES_IMPORT_BYTES = 10 * 1024 * 1024
private const val DOWNLOAD_BIND_BATCH_SIZE = 32

private class RulesFileTooLargeException : Exception()

private fun readBoundedRulesText(input: InputStream): String? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0
    while (true) {
        val remaining = MAX_RULES_IMPORT_BYTES + 1 - total
        if (remaining <= 0) return null
        val read = input.read(buffer, 0, minOf(buffer.size, remaining))
        if (read < 0) break
        total += read
        if (total > MAX_RULES_IMPORT_BYTES) return null
        output.write(buffer, 0, read)
    }
    return output.toString(Charsets.UTF_8.name())
}

@Composable
internal fun UncensorSettingsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = Settings.shared
    val database: MusicDatabase = koinInject()
    val playerConnection: PlayerConnection = koinInject()
    val currentSong by playerConnection.currentSong.collectAsState()
    val currentResource by playerConnection.currentPlaybackResource.collectAsState()
    val library by AndroidLocalUncensor.library.collectAsState()
    val enabled = settings.localUncensorEnabled
    val autoStream = settings.localUncensorAutoStream
    val folder = settings.localUncensorFolder
    val folderLabel by
        produceState("", folder, context) {
            value = withContext(Dispatchers.IO) { AndroidLocalUncensor.folderLabel(context, folder) }
        }
    val rules = remember(settings.localUncensorRules) { AndroidLocalUncensor.rules() }
    val manualCount = rules.values.count { it != null }
    val excludedCount = rules.values.count { it == null }
    val catalog = settings.localUncensorCatalog
    val catalogCount = remember(catalog) { catalog.lineSequence().count { it.isNotBlank() } }
    val errorText = stringResource(Res.string.local_uncensor_error)
    val updateErrorText = stringResource(Res.string.local_uncensor_update_error)
    val exportErrorText = stringResource(Res.string.uncensor_android_rules_export_error)
    val importErrorText = stringResource(Res.string.uncensor_android_rules_import_error)
    val rulesFailedText = stringResource(Res.string.uncensor_rules_failed)
    val exportedText = stringResource(Res.string.uncensor_android_rules_exported)
    val rulesFilename = stringResource(Res.string.uncensor_android_rules_filename)

    fun showError(message: String = errorText) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    var pendingRuleSong by remember { mutableStateOf<SongItem?>(null) }
    var pendingRuleSelection by remember { mutableStateOf<Long?>(null) }
    val singleFilePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val target = pendingRuleSong
            val selection = pendingRuleSelection
            pendingRuleSong = null
            pendingRuleSelection = null
            if (target == null || selection == null) {
                if (uri != null) showError()
                return@rememberLauncherForActivityResult
            }
            if (uri == null) {
                AndroidLocalUncensor.cancelRuleSelection(target.id, selection)
                return@rememberLauncherForActivityResult
            }
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            scope.launch {
                val ok =
                    runCatching {
                        withContext(Dispatchers.IO) {
                            AndroidLocalUncensor.setRule(
                                context,
                                target.id,
                                uri,
                                expectedSelection = selection,
                            )
                        }
                    }.getOrDefault(false)
                if (ok) {
                    AndroidLocalUncensor.requestRescan()
                    playerConnection.invalidatePreloadedNextForUncensorChange()
                } else {
                    AndroidLocalUncensor.cancelRuleSelection(target.id, selection)
                    showError()
                }
            }
        }
    val folderPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }.onSuccess {
                    settings.localUncensorFolder = uri.toString()
                    AndroidLocalUncensor.requestRescan()
                    playerConnection.invalidatePreloadedNextForUncensorChange()
                }.onFailure { showError() }
            }
        }
    val exportRulesLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                scope.launch {
                    val ok =
                        runCatching {
                            withContext(Dispatchers.IO) {
                                val json = AndroidLocalUncensor.exportRulesJson()
                                context.contentResolver.openOutputStream(uri, "wt")?.use { output ->
                                    output.write(json.toByteArray(Charsets.UTF_8))
                                } ?: error("No output stream")
                            }
                        }.isSuccess
                    if (ok) {
                        Toast.makeText(context, exportedText, Toast.LENGTH_SHORT).show()
                    } else {
                        showError(exportErrorText)
                    }
                }
            }
        }
    val importRulesLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                scope.launch {
                    val result =
                        runCatching {
                            withContext(Dispatchers.IO) {
                                val raw =
                                    context.contentResolver.openInputStream(uri)?.use { input ->
                                        readBoundedRulesText(input) ?: throw RulesFileTooLargeException()
                                    } ?: error("No input stream")
                                AndroidLocalUncensor.importRulesJson(raw)
                            }
                        }
                    result
                        .onSuccess { imported ->
                            AndroidLocalUncensor.requestRescan()
                            playerConnection.invalidatePreloadedNextForUncensorChange()
                            Toast
                                .makeText(
                                    context,
                                    getString(Res.string.uncensor_android_rules_imported, imported),
                                    Toast.LENGTH_SHORT,
                                ).show()
                        }.onFailure { error ->
                            showError(if (error is RulesFileTooLargeException) rulesFailedText else importErrorText)
                        }
                }
            }
        }
    var boundBusy by remember { mutableStateOf(false) }
    var advancedExpanded by remember { mutableStateOf(false) }
    var downloading by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }

    SettingsSubScreenGroup(title = stringResource(Res.string.local_uncensor)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val enableItem =
                switchSettingsItem(
                    title = stringResource(Res.string.local_uncensor_enable),
                    description = stringResource(Res.string.local_uncensor_description),
                    checked = enabled,
                    onCheckedChange = {
                        settings.localUncensorEnabled = it
                        playerConnection.invalidatePreloadedNextForUncensorChange()
                    },
                )
            SettingsSubScreenItemRow(item = enableItem, isFirst = true, isLast = !enabled)
            if (enabled) {
                val source = uncensorPlaybackLabel(currentResource, currentSong?.id, AndroidLocalUncensor.PROFILE_ID)
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = source ?: stringResource(Res.string.uncensor_manager_stats, library.count, library.byTitle.size),
                            description =
                                if (source !=
                                    null
                                ) {
                                    currentSong?.title
                                } else {
                                    stringResource(Res.string.uncensor_manager_stats_rules, manualCount, excludedCount)
                                },
                            wrapTitle = true,
                        ),
                    isFirst = false,
                    isLast = true,
                )
            }
        }
    }

    if (!enabled) return

    SettingsSubScreenGroup(title = stringResource(Res.string.uncensor_diag_sources)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsSubScreenItemRow(
                item =
                    switchSettingsItem(
                        title = stringResource(Res.string.local_uncensor_auto_stream),
                        description = stringResource(Res.string.local_uncensor_auto_stream_desc),
                        checked = autoStream,
                        onCheckedChange = {
                            settings.localUncensorAutoStream = it
                            playerConnection.invalidatePreloadedNextForUncensorChange()
                        },
                    ),
                isFirst = true,
                isLast = false,
            )
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title = stringResource(Res.string.local_uncensor_folder),
                        description =
                            stringResource(
                                Res.string.local_uncensor_folder_hint,
                                folderLabel,
                                library.count,
                            ),
                        onClick = { folderPicker.launch(null) },
                    ),
                isFirst = false,
                isLast = false,
            )
            if (folder.isNotBlank()) {
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = stringResource(Res.string.local_uncensor_auto_folder),
                            onClick = {
                                settings.localUncensorFolder = ""
                                AndroidLocalUncensor.requestRescan()
                                playerConnection.invalidatePreloadedNextForUncensorChange()
                            },
                        ),
                    isFirst = false,
                    isLast = false,
                )
            }
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title = stringResource(if (refreshing) Res.string.loading else Res.string.local_uncensor_update),
                        enabled = !refreshing,
                        description =
                            if (catalogCount == 0) {
                                stringResource(Res.string.local_uncensor_empty)
                            } else {
                                stringResource(Res.string.local_uncensor_count, catalogCount)
                            },
                        onClick = {
                            refreshing = true
                            scope.launch {
                                try {
                                    UncensorCatalog.refresh()
                                    AndroidLocalUncensor.requestRescan()
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    showError(updateErrorText)
                                } finally {
                                    refreshing = false
                                }
                            }
                        },
                    ),
                isFirst = false,
                isLast = false,
            )
            SettingsSubScreenItemRow(
                item =
                    switchSettingsItem(
                        title = stringResource(Res.string.local_uncensor_extended),
                        description = stringResource(Res.string.local_uncensor_extended_desc),
                        checked = settings.localUncensorExtended,
                        onCheckedChange = {
                            settings.localUncensorExtended = it
                            playerConnection.invalidatePreloadedNextForUncensorChange()
                        },
                    ),
                isFirst = false,
                isLast = true,
            )
        }
    }

    currentSong?.let { song ->
        val rulePath = rules[song.id]
        val excluded = song.id in rules && rulePath == null
        val match by
            produceState<Pair<Boolean, String?>?>(null, song.id, catalog, library, rules) {
                value =
                    withContext(Dispatchers.IO) {
                        val listed = runCatching { AndroidLocalUncensor.listed(song) }.getOrDefault(false)
                        val matchedName = AndroidLocalUncensor.localMatchName(context, song)
                        listed to matchedName
                    }
            }
        val ruleLabel by
            produceState<String?>(null, rulePath, context) {
                value =
                    rulePath?.let { path ->
                        withContext(Dispatchers.IO) {
                            runCatching { AndroidLocalUncensor.displayName(context, path) }.getOrNull() ?: path
                        }
                    }
            }
        val ruleLabelText = ruleLabel
        SettingsSubScreenGroup(title = stringResource(Res.string.now_playing)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = stringResource(Res.string.local_uncensor_bind, song.title),
                            description =
                                when {
                                    ruleLabelText != null -> {
                                        stringResource(Res.string.local_uncensor_found, ruleLabelText)
                                    }

                                    match?.second != null -> {
                                        stringResource(Res.string.local_uncensor_found, match!!.second!!)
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
                                        song.artists.joinToString { it.name }
                                    }
                                },
                            enabled = !boundBusy,
                            onClick = {
                                pendingRuleSong?.let { previous ->
                                    pendingRuleSelection?.let { previousSelection ->
                                        AndroidLocalUncensor.cancelRuleSelection(previous.id, previousSelection)
                                    }
                                }
                                val selection = AndroidLocalUncensor.beginRuleSelection(song.id)
                                pendingRuleSong = song
                                pendingRuleSelection = selection
                                runCatching { singleFilePicker.launch(arrayOf("audio/*")) }.onFailure {
                                    pendingRuleSong = null
                                    pendingRuleSelection = null
                                    AndroidLocalUncensor.cancelRuleSelection(song.id, selection)
                                    showError()
                                }
                            },
                        ),
                    isFirst = true,
                    isLast = false,
                )
                if (!excluded) {
                    SettingsSubScreenItemRow(
                        item =
                            SettingsSubScreenItem(
                                title = stringResource(Res.string.local_uncensor_download),
                                description = AndroidLocalUncensor.downloadDirectory(context).absolutePath,
                                enabled = !boundBusy,
                                onClick = {
                                    boundBusy = true
                                    scope.launch {
                                        try {
                                            val bound =
                                                withContext(Dispatchers.IO) {
                                                    val file =
                                                        SoundCloudUncensor.download(song, AndroidLocalUncensor.downloadDirectory(context))
                                                            ?: return@withContext false
                                                    AndroidLocalUncensor.bindDownloadedRecording(context, song, file)
                                                }
                                            if (bound) {
                                                AndroidLocalUncensor.requestRescan()
                                                playerConnection.invalidatePreloadedNextForUncensorChange()
                                            } else {
                                                showError()
                                            }
                                        } catch (error: CancellationException) {
                                            throw error
                                        } catch (_: Exception) {
                                            showError()
                                        } finally {
                                            boundBusy = false
                                        }
                                    }
                                },
                            ),
                        isFirst = false,
                        isLast = false,
                    )
                    SettingsSubScreenItemRow(
                        item =
                            SettingsSubScreenItem(
                                title = stringResource(Res.string.local_uncensor_exclude),
                                enabled = !boundBusy,
                                onClick = {
                                    scope.launch {
                                        val excluded =
                                            runCatching {
                                                withContext(Dispatchers.IO) {
                                                    AndroidLocalUncensor.setRule(context, song.id, null)
                                                }
                                            }.getOrDefault(false)
                                        if (excluded) {
                                            playerConnection.invalidatePreloadedNextForUncensorChange()
                                        } else {
                                            showError()
                                        }
                                    }
                                },
                            ),
                        isFirst = false,
                        isLast = song.id !in rules,
                    )
                }
                if (song.id in rules) {
                    SettingsSubScreenItemRow(
                        item =
                            SettingsSubScreenItem(
                                title = stringResource(Res.string.local_uncensor_reset),
                                description = if (excluded) stringResource(Res.string.local_uncensor_exclude) else null,
                                onClick = {
                                    scope.launch {
                                        val reset =
                                            runCatching {
                                                withContext(Dispatchers.IO) { AndroidLocalUncensor.reset(song.id) }
                                            }.isSuccess
                                        if (reset) {
                                            playerConnection.invalidatePreloadedNextForUncensorChange()
                                        } else {
                                            showError()
                                        }
                                    }
                                },
                            ),
                        isFirst = false,
                        isLast = true,
                    )
                }
            }
        }
        CloseMatchesSection(song, library, rules, boundBusy) {
            AndroidLocalUncensor.requestRescan()
            playerConnection.invalidatePreloadedNextForUncensorChange()
        }
    }

    SettingsSubScreenGroup {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title = stringResource(Res.string.advanced),
                        description = stringResource(Res.string.uncensor_manager_rules_title),
                        enabled = !downloading,
                        icon =
                            if (advancedExpanded) {
                                MetrolistIcons.Outlined.KeyboardArrowUp
                            } else {
                                MetrolistIcons.Outlined.KeyboardArrowDown
                            },
                        onClick = { advancedExpanded = !advancedExpanded },
                    ),
                isFirst = true,
                isLast = true,
            )
        }
    }

    if (!advancedExpanded) return

    SettingsSubScreenGroup(title = stringResource(Res.string.uncensor_android_setup_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val folderReady = folder.isNotBlank() || library.count > 0
            val catalogReady = catalogCount > 0
            val indexedReady = library.count > 0
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title =
                            if (folderReady) {
                                stringResource(Res.string.uncensor_android_setup_folder_ok, folderLabel)
                            } else {
                                stringResource(Res.string.uncensor_android_setup_folder_missing)
                            },
                        icon = if (folderReady) MetrolistIcons.Outlined.CheckCircle else MetrolistIcons.Outlined.Warning,
                    ),
                isFirst = true,
                isLast = false,
            )
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title =
                            if (catalogReady) {
                                stringResource(Res.string.uncensor_android_setup_catalog_ok, catalogCount)
                            } else {
                                stringResource(Res.string.uncensor_android_setup_catalog_missing)
                            },
                        icon = if (catalogReady) MetrolistIcons.Outlined.CheckCircle else MetrolistIcons.Outlined.Warning,
                    ),
                isFirst = false,
                isLast = false,
            )
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title =
                            if (indexedReady) {
                                stringResource(Res.string.uncensor_android_setup_indexed_ok, library.count)
                            } else {
                                stringResource(Res.string.uncensor_android_setup_indexed_missing)
                            },
                        icon = if (indexedReady) MetrolistIcons.Outlined.CheckCircle else MetrolistIcons.Outlined.Warning,
                    ),
                isFirst = false,
                isLast = true,
            )
        }
    }

    val coverageState by
        produceState<CoverageUiState>(
            CoverageUiState(),
            catalog,
            folder,
            library.snapshotHash,
            rules,
            downloading,
        ) {
            if (downloading) return@produceState
            value =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val songs =
                            database
                                .dao()
                                .songsByRowIdAsc()
                                .first()
                                .map { it.toSongItem() }
                        AndroidLocalUncensor.coverage(context, songs)
                    }.fold(
                        onSuccess = { CoverageUiState(loaded = true, coverage = it) },
                        onFailure = { CoverageUiState(loaded = true, coverage = null) },
                    )
                }
        }
    val historyRevision by UncensorReplacementHistory.revision.collectAsState()
    val history by
        produceState<List<UncensorReplacementHistory.Entry>>(emptyList(), historyRevision) {
            value = withContext(Dispatchers.IO) { UncensorReplacementHistory.entries(context) }
        }

    DiagnosticsSection(
        coverageState = coverageState,
        catalogCount = catalogCount,
        library = library,
        manualCount = manualCount,
        excludedCount = excludedCount,
    )
    RulesSection(
        rules = rules,
        currentSongId = currentSong?.id,
        currentSongTitle = currentSong?.title,
        onReset = { id ->
            scope.launch {
                val reset =
                    runCatching {
                        withContext(Dispatchers.IO) { AndroidLocalUncensor.reset(id) }
                    }.isSuccess
                if (reset) {
                    AndroidLocalUncensor.requestRescan()
                    playerConnection.invalidatePreloadedNextForUncensorChange()
                } else {
                    showError()
                }
            }
        },
        onExport = { exportRulesLauncher.launch(rulesFilename) },
        onImport = { importRulesLauncher.launch(arrayOf("application/json", "text/plain")) },
    )
    coverageState.coverage?.let { coverage ->
        VirtualCensoredSection(
            coverage = coverage,
            onDownloading = { downloading = it },
            onRulesChanged = { playerConnection.invalidatePreloadedNextForUncensorChange() },
        )
    }
    ReplacementHistorySection(history)
}

private data class CoverageUiState(
    val loaded: Boolean = false,
    val coverage: AndroidLocalUncensor.LibraryCoverage? = null,
)

private data class VirtualDownloadState(
    val current: Int,
    val total: Int,
    val title: String,
)

@Composable
private fun DiagnosticsSection(
    coverageState: CoverageUiState,
    catalogCount: Int,
    library: AndroidLocalUncensor.Library,
    manualCount: Int,
    excludedCount: Int,
) {
    val coverage = coverageState.coverage
    val coverageText =
        when {
            coverage != null -> {
                stringResource(
                    Res.string.uncensor_android_diag_coverage,
                    coverage.catalogSongCount,
                    coverage.withoutLocalMatch,
                )
            }

            !coverageState.loaded -> {
                stringResource(Res.string.uncensor_android_diag_coverage_pending)
            }

            else -> {
                stringResource(Res.string.uncensor_android_diag_coverage_unavailable)
            }
        }
    SettingsSubScreenGroup(title = stringResource(Res.string.uncensor_android_diag_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title = stringResource(Res.string.uncensor_android_diag_catalog, catalogCount),
                        icon = MetrolistIcons.Outlined.LibraryMusic,
                    ),
                isFirst = true,
                isLast = false,
            )
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title = stringResource(Res.string.uncensor_android_diag_indexed, library.count, library.byTitle.size),
                        icon = MetrolistIcons.Outlined.MusicNote,
                    ),
                isFirst = false,
                isLast = false,
            )
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title = stringResource(Res.string.uncensor_manager_stats_rules, manualCount, excludedCount),
                        icon = MetrolistIcons.Outlined.Tune,
                    ),
                isFirst = false,
                isLast = false,
            )
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title = coverageText,
                        icon = MetrolistIcons.Outlined.Info,
                        wrapTitle = true,
                    ),
                isFirst = false,
                isLast = true,
            )
        }
    }
}

@Composable
private fun VirtualCensoredSection(
    coverage: AndroidLocalUncensor.LibraryCoverage,
    onDownloading: (Boolean) -> Unit,
    onRulesChanged: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val missing = coverage.missingSongs
    var expanded by remember { mutableStateOf(false) }
    var downloadState by remember { mutableStateOf<VirtualDownloadState?>(null) }
    SettingsSubScreenGroup(title = stringResource(Res.string.uncensor_android_virtual_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (missing.isEmpty()) {
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = stringResource(Res.string.uncensor_android_virtual_empty),
                            icon = MetrolistIcons.Outlined.CheckCircle,
                            wrapTitle = true,
                        ),
                    isFirst = true,
                    isLast = true,
                )
            } else {
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = stringResource(Res.string.uncensor_android_virtual_count, missing.size),
                            icon =
                                if (expanded) {
                                    MetrolistIcons.Outlined.KeyboardArrowUp
                                } else {
                                    MetrolistIcons.Outlined.KeyboardArrowDown
                                },
                            enabled = downloadState == null,
                            onClick = { expanded = !expanded },
                            wrapTitle = true,
                        ),
                    isFirst = true,
                    isLast = !expanded,
                )
                if (expanded) {
                    val progress = downloadState
                    SettingsSubScreenItemRow(
                        item =
                            SettingsSubScreenItem(
                                title =
                                    if (progress != null) {
                                        stringResource(
                                            Res.string.uncensor_android_virtual_progress,
                                            progress.current,
                                            progress.total,
                                            progress.title,
                                        )
                                    } else {
                                        stringResource(Res.string.uncensor_android_virtual_download_all)
                                    },
                                icon = if (progress != null) null else MetrolistIcons.Outlined.Download,
                                enabled = progress == null,
                                wrapTitle = true,
                                onClick = {
                                    if (downloadState == null && missing.isNotEmpty()) {
                                        val targets = missing
                                        downloadState = VirtualDownloadState(1, targets.size, targets.first().title)
                                        scope.launch {
                                            onDownloading(true)
                                            var succeeded = 0
                                            val pending = mutableListOf<Pair<SongItem, File>>()
                                            try {
                                                for ((index, song) in targets.withIndex()) {
                                                    downloadState = VirtualDownloadState(index + 1, targets.size, song.title)
                                                    val file =
                                                        withContext(Dispatchers.IO) {
                                                            try {
                                                                SoundCloudUncensor.download(
                                                                    song,
                                                                    AndroidLocalUncensor.downloadDirectory(context),
                                                                )
                                                            } catch (error: CancellationException) {
                                                                throw error
                                                            } catch (_: Exception) {
                                                                null
                                                            }
                                                        }
                                                    if (file != null) {
                                                        pending += song to file
                                                        if (pending.size >= DOWNLOAD_BIND_BATCH_SIZE) {
                                                            succeeded +=
                                                                withContext(Dispatchers.IO) {
                                                                    AndroidLocalUncensor.bindDownloadedRecordings(context, pending)
                                                                }
                                                            pending.clear()
                                                        }
                                                    }
                                                }
                                            } finally {
                                                if (pending.isNotEmpty()) {
                                                    val batch = pending.toList()
                                                    pending.clear()
                                                    succeeded +=
                                                        withContext(NonCancellable + Dispatchers.IO) {
                                                            AndroidLocalUncensor.bindDownloadedRecordings(context, batch)
                                                        }
                                                }
                                                downloadState = null
                                                onDownloading(false)
                                            }
                                            AndroidLocalUncensor.requestRescan()
                                            onRulesChanged()
                                            Toast
                                                .makeText(
                                                    context,
                                                    getString(
                                                        Res.string.uncensor_android_virtual_done,
                                                        succeeded,
                                                        targets.size,
                                                    ),
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                        }
                                    }
                                },
                            ),
                        isFirst = false,
                        isLast = false,
                    )
                    missing.forEachIndexed { index, song ->
                        SettingsSubScreenItemRow(
                            item =
                                SettingsSubScreenItem(
                                    title = song.title,
                                    description = song.artists.joinToString { it.name },
                                    icon = MetrolistIcons.Outlined.MusicNote,
                                    wrapTitle = true,
                                ),
                            isFirst = false,
                            isLast = index == missing.lastIndex,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplacementHistorySection(history: List<UncensorReplacementHistory.Entry>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val timeFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    SettingsSubScreenGroup(title = stringResource(Res.string.uncensor_android_history_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (history.isEmpty()) {
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = stringResource(Res.string.uncensor_android_history_empty),
                            icon = MetrolistIcons.Outlined.History,
                        ),
                    isFirst = true,
                    isLast = true,
                )
            } else {
                history.forEachIndexed { index, entry ->
                    val source =
                        if (entry.source == UncensorReplacementHistory.SOURCE_LOCAL) {
                            stringResource(Res.string.uncensor_android_history_local)
                        } else {
                            stringResource(Res.string.uncensor_android_history_stream)
                        }
                    val time = timeFormat.format(Date(entry.timeMs))
                    SettingsSubScreenItemRow(
                        item =
                            SettingsSubScreenItem(
                                title = entry.title,
                                description = "$source · $time",
                                icon = MetrolistIcons.Outlined.History,
                                wrapTitle = true,
                            ),
                        isFirst = index == 0,
                        isLast = false,
                    )
                }
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = stringResource(Res.string.fix3_clear_history),
                            icon = MetrolistIcons.Outlined.Delete,
                            onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { UncensorReplacementHistory.clear(context) }
                                }
                            },
                        ),
                    isFirst = false,
                    isLast = true,
                )
            }
        }
    }
}

@Composable
private fun CloseMatchesSection(
    song: SongItem,
    library: AndroidLocalUncensor.Library,
    rules: Map<String, String?>,
    busy: Boolean,
    onRuleApplied: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val matches by
        produceState<List<UncensorMatcher.Recording>>(emptyList(), song.id, library) {
            value =
                withContext(Dispatchers.IO) {
                    val target = UncensorMatcher.song(song)
                    val songDuration = song.duration
                    library.byTitle[target.lookup]
                        .orEmpty()
                        .sortedWith(
                            compareByDescending<UncensorMatcher.Recording> { target.matches(it.identity) }
                                .thenByDescending { it.explicit }
                                .thenBy {
                                    val seconds = it.seconds
                                    if (seconds == null || songDuration == null) Long.MAX_VALUE else abs(seconds - songDuration)
                                },
                        ).take(10)
                }
        }
    if (matches.isEmpty()) return
    val selectedUri = rules[song.id]
    SettingsSubScreenGroup(title = stringResource(Res.string.uncensor_manager_matches_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            matches.forEachIndexed { index, match ->
                val selected = selectedUri == match.uri.toString()
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = match.name,
                            description =
                                listOfNotNull(
                                    match.identity.artists
                                        .joinToString(", ")
                                        .takeIf(String::isNotBlank),
                                    match.seconds?.let {
                                        stringResource(
                                            Res.string.uncensor_manager_duration,
                                            it / 60,
                                            (it % 60).toString().padStart(2, '0'),
                                        )
                                    },
                                    if (selected) stringResource(Res.string.uncensor_manager_selected) else null,
                                ).joinToString(" · "),
                            enabled = !busy && !selected,
                            trailingContent = {
                                TextButton(
                                    onClick = {
                                        val selection = AndroidLocalUncensor.beginRuleSelection(song.id)
                                        scope.launch {
                                            val applied =
                                                runCatching {
                                                    withContext(Dispatchers.IO) {
                                                        AndroidLocalUncensor.setRule(
                                                            context,
                                                            song.id,
                                                            match.uri,
                                                            expectedSelection = selection,
                                                        )
                                                    }
                                                }.getOrDefault(false)
                                            if (applied) {
                                                onRuleApplied()
                                            } else {
                                                AndroidLocalUncensor.cancelRuleSelection(song.id, selection)
                                            }
                                        }
                                    },
                                    enabled = !busy && !selected,
                                ) {
                                    Text(stringResource(Res.string.uncensor_manager_use))
                                }
                            },
                        ),
                    isFirst = index == 0,
                    isLast = index == matches.lastIndex,
                )
            }
        }
    }
}

@Composable
private fun RulesSection(
    rules: Map<String, String?>,
    currentSongId: String?,
    currentSongTitle: String?,
    onReset: (String) -> Unit,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val labels by
        produceState<Map<String, String>>(emptyMap(), rules, context) {
            value =
                withContext(Dispatchers.IO) {
                    rules
                        .mapNotNull { (id, path) ->
                            path?.let { rulePath ->
                                val label = runCatching { AndroidLocalUncensor.displayName(context, rulePath) }.getOrNull()
                                id to (label ?: rulePath)
                            }
                        }.toMap()
                }
        }
    val visible =
        remember(rules, query, labels) {
            val needle = query.trim().lowercase()
            rules.entries
                .filter { (id, path) ->
                    needle.isEmpty() || id.lowercase().contains(needle) ||
                        path?.let { labels[id] ?: it }?.lowercase()?.contains(needle) == true
                }.sortedBy { it.key }
        }
    SettingsSubScreenGroup(title = stringResource(Res.string.uncensor_manager_rules_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title = stringResource(Res.string.uncensor_android_rules_export),
                        icon = MetrolistIcons.Outlined.Download,
                        onClick = onExport,
                    ),
                isFirst = true,
                isLast = false,
            )
            SettingsSubScreenItemRow(
                item =
                    SettingsSubScreenItem(
                        title = stringResource(Res.string.uncensor_android_rules_import),
                        icon = MetrolistIcons.Outlined.CloudUpload,
                        onClick = onImport,
                    ),
                isFirst = false,
                isLast = true,
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(Res.string.uncensor_manager_search_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (visible.isEmpty()) {
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = stringResource(Res.string.uncensor_manager_rules_empty),
                        ),
                    isFirst = true,
                    isLast = true,
                )
            } else {
                visible.forEachIndexed { index, (id, path) ->
                    val label =
                        path?.let { rulePath ->
                            (labels[id] ?: rulePath).substringAfterLast('/')
                        } ?: stringResource(Res.string.uncensor_manager_excluded)
                    SettingsSubScreenItemRow(
                        item =
                            SettingsSubScreenItem(
                                title = if (id == currentSongId && currentSongTitle != null) currentSongTitle else id,
                                description = label,
                                trailingContent = {
                                    TextButton(onClick = { onReset(id) }) {
                                        Text(stringResource(Res.string.uncensor_manager_reset_action))
                                    }
                                },
                            ),
                        isFirst = index == 0,
                        isLast = index == visible.lastIndex,
                    )
                }
            }
        }
    }
}
