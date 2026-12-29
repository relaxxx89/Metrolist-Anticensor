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
import com.metrolist.shared.generated.resources.Res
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
import com.metrolist.shared.generated.resources.uncensor_manager_duration
import com.metrolist.shared.generated.resources.uncensor_manager_excluded
import com.metrolist.shared.generated.resources.uncensor_manager_matches_title
import com.metrolist.shared.generated.resources.uncensor_manager_no_matches
import com.metrolist.shared.generated.resources.uncensor_manager_now_playing_local
import com.metrolist.shared.generated.resources.uncensor_manager_now_playing_stream
import com.metrolist.shared.generated.resources.uncensor_manager_reset_action
import com.metrolist.shared.generated.resources.uncensor_manager_rules_empty
import com.metrolist.shared.generated.resources.uncensor_manager_rules_title
import com.metrolist.shared.generated.resources.uncensor_manager_search_hint
import com.metrolist.shared.generated.resources.uncensor_manager_selected
import com.metrolist.shared.generated.resources.uncensor_manager_stats
import com.metrolist.shared.generated.resources.uncensor_manager_stats_rules
import com.metrolist.shared.generated.resources.uncensor_manager_use
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.uncensor.UncensorCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlin.math.abs

@Composable
internal fun UncensorSettingsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = Settings.shared
    val playerConnection: PlayerConnection = koinInject()
    val currentSong by playerConnection.currentSong.collectAsState()
    val currentResource by playerConnection.currentPlaybackResource.collectAsState()
    val library by AndroidLocalUncensor.library.collectAsState()
    val enabled = settings.localUncensorEnabled
    val autoStream = settings.localUncensorAutoStream
    val folder = settings.localUncensorFolder
    val folderLabel = remember(folder) { AndroidLocalUncensor.folderLabel(context, folder) }
    val rules = remember(settings.localUncensorRules) { AndroidLocalUncensor.rules() }
    val manualCount = rules.values.count { it != null }
    val excludedCount = rules.values.count { it == null }
    val catalog = settings.localUncensorCatalog
    val catalogCount = remember(catalog) { catalog.lineSequence().count { it.isNotBlank() } }
    val errorText = stringResource(Res.string.local_uncensor_error)
    val updateErrorText = stringResource(Res.string.local_uncensor_update_error)

    fun showError(message: String = errorText) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    var pendingRuleSong by remember { mutableStateOf<SongItem?>(null) }
    val singleFilePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val target = pendingRuleSong
            pendingRuleSong = null
            if (uri != null && target != null) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                scope.launch {
                    val ok =
                        runCatching {
                            withContext(Dispatchers.IO) { AndroidLocalUncensor.setRule(context, target.id, uri) }
                        }.isSuccess
                    if (ok) {
                        AndroidLocalUncensor.requestRescan()
                    } else {
                        showError()
                    }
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
                }.onFailure { showError() }
            }
        }
    var boundBusy by remember { mutableStateOf(false) }

    SettingsSubScreenGroup(title = stringResource(Res.string.local_uncensor)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val enableItem =
                switchSettingsItem(
                    title = stringResource(Res.string.local_uncensor_enable),
                    description = stringResource(Res.string.local_uncensor_description),
                    checked = enabled,
                    onCheckedChange = { settings.localUncensorEnabled = it },
                )
            SettingsSubScreenItemRow(item = enableItem, isFirst = true, isLast = !enabled)
            if (enabled) {
                val streamItem =
                    switchSettingsItem(
                        title = stringResource(Res.string.local_uncensor_auto_stream),
                        description = stringResource(Res.string.local_uncensor_auto_stream_desc),
                        checked = autoStream,
                        onCheckedChange = { settings.localUncensorAutoStream = it },
                    )
                SettingsSubScreenItemRow(item = streamItem, isFirst = false, isLast = false)
                SettingsSubScreenItemRow(
                    item =
                        switchSettingsItem(
                            title = stringResource(Res.string.local_uncensor_extended),
                            description = stringResource(Res.string.local_uncensor_extended_desc),
                            checked = settings.localUncensorExtended,
                            onCheckedChange = { settings.localUncensorExtended = it },
                        ),
                    isFirst = false,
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
                    isLast = folder.isBlank(),
                )
                if (folder.isNotBlank()) {
                    SettingsSubScreenItemRow(
                        item =
                            SettingsSubScreenItem(
                                title = stringResource(Res.string.local_uncensor_auto_folder),
                                onClick = {
                                    settings.localUncensorFolder = ""
                                    AndroidLocalUncensor.requestRescan()
                                },
                            ),
                        isFirst = false,
                        isLast = false,
                    )
                }
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = stringResource(Res.string.local_uncensor_update),
                            description =
                                if (catalogCount == 0) {
                                    stringResource(Res.string.local_uncensor_empty)
                                } else {
                                    stringResource(Res.string.local_uncensor_count, catalogCount)
                                },
                            onClick = {
                                scope.launch {
                                    try {
                                        UncensorCatalog.refresh()
                                        AndroidLocalUncensor.requestRescan()
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (_: Exception) {
                                        showError(updateErrorText)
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
                            title = stringResource(Res.string.uncensor_manager_stats, library.count, library.byTitle.size),
                            description =
                                stringResource(
                                    Res.string.uncensor_manager_stats_rules,
                                    manualCount,
                                    excludedCount,
                                ),
                        ),
                    isFirst = false,
                    isLast = currentSong == null,
                )
            }
        }
    }

    if (!enabled) return

    currentSong?.let { song ->
        val isReplacement = currentResource?.let { AndroidLocalUncensor.isReplacement(it) && it.videoId == song.id } == true
        if (isReplacement) {
            SettingsSubScreenGroup {
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = stringResource(Res.string.now_playing),
                            description =
                                stringResource(
                                    if (currentResource?.profileId == AndroidLocalUncensor.PROFILE_ID) {
                                        Res.string.uncensor_manager_now_playing_local
                                    } else {
                                        Res.string.uncensor_manager_now_playing_stream
                                    },
                                ),
                        ),
                    isFirst = true,
                    isLast = true,
                )
            }
        }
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
        val ruleLabel =
            remember(rulePath, context) {
                rulePath?.let { runCatching { AndroidLocalUncensor.displayName(context, it) }.getOrNull() ?: it }
            }
        SettingsSubScreenGroup(title = stringResource(Res.string.local_uncensor)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SettingsSubScreenItemRow(
                    item =
                        SettingsSubScreenItem(
                            title = stringResource(Res.string.local_uncensor_bind, song.title),
                            description =
                                when {
                                    ruleLabel != null -> {
                                        stringResource(Res.string.local_uncensor_found, ruleLabel)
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
                                pendingRuleSong = song
                                singleFilePicker.launch(arrayOf("audio/*"))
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
                                            val file =
                                                withContext(Dispatchers.IO) {
                                                    SoundCloudUncensor.download(song, AndroidLocalUncensor.downloadDirectory(context))
                                                }
                                            if (file == null) showError() else AndroidLocalUncensor.requestRescan()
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
                                    AndroidLocalUncensor.setRule(context, song.id, null)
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
                                onClick = { AndroidLocalUncensor.reset(song.id) },
                            ),
                        isFirst = false,
                        isLast = true,
                    )
                }
            }
        }
        CloseMatchesSection(song, library, rules, boundBusy)
    }

    RulesSection(rules, currentSong?.id, currentSong?.title) { id ->
        AndroidLocalUncensor.reset(id)
        AndroidLocalUncensor.requestRescan()
    }
}

@Composable
private fun CloseMatchesSection(
    song: SongItem,
    library: AndroidLocalUncensor.Library,
    rules: Map<String, String?>,
    busy: Boolean,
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
                                        scope.launch {
                                            runCatching {
                                                withContext(Dispatchers.IO) {
                                                    AndroidLocalUncensor.setRule(context, song.id, match.uri)
                                                }
                                            }.onSuccess {
                                                AndroidLocalUncensor.requestRescan()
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
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val visible =
        remember(rules, query, context) {
            val needle = query.trim().lowercase()
            rules.entries
                .filter { (id, path) ->
                    needle.isEmpty() || id.lowercase().contains(needle) ||
                        path?.let { AndroidLocalUncensor.displayName(context, it) }?.lowercase()?.contains(needle) == true
                }.sortedBy { it.key }
        }
    SettingsSubScreenGroup(title = stringResource(Res.string.uncensor_manager_rules_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(Res.string.uncensor_manager_search_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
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
                        path?.let {
                            runCatching { AndroidLocalUncensor.displayName(context, it) }.getOrNull()
                                ?: it.substringAfterLast('/')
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
