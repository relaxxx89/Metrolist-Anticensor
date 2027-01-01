/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.desktop.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.metrolist.desktop.state.playback.PlayerState
import com.metrolist.desktop.storage.LocalUncensor
import com.metrolist.desktop.storage.SoundCloudUncensor
import com.metrolist.desktop.storage.UncensorMatcher
import com.metrolist.desktop.utils.pickDesktopFile
import com.metrolist.desktop.utils.saveDesktopFile
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.local_uncensor_error
import com.metrolist.shared.generated.resources.uncensor_desktop_rules_export
import com.metrolist.shared.generated.resources.uncensor_desktop_rules_export_desc
import com.metrolist.shared.generated.resources.uncensor_desktop_rules_export_error
import com.metrolist.shared.generated.resources.uncensor_desktop_rules_import
import com.metrolist.shared.generated.resources.uncensor_desktop_rules_import_desc
import com.metrolist.shared.generated.resources.uncensor_desktop_rules_import_error
import com.metrolist.shared.generated.resources.uncensor_desktop_virtual_count
import com.metrolist.shared.generated.resources.uncensor_desktop_virtual_download_all
import com.metrolist.shared.generated.resources.uncensor_desktop_virtual_download_all_desc
import com.metrolist.shared.generated.resources.uncensor_desktop_virtual_download_progress
import com.metrolist.shared.generated.resources.uncensor_desktop_virtual_download_summary
import com.metrolist.shared.generated.resources.uncensor_desktop_virtual_empty
import com.metrolist.shared.generated.resources.uncensor_desktop_virtual_title
import com.metrolist.shared.generated.resources.uncensor_desktop_virtual_unavailable
import com.metrolist.shared.generated.resources.uncensor_manager_duration
import com.metrolist.shared.generated.resources.uncensor_manager_excluded
import com.metrolist.shared.generated.resources.uncensor_manager_journal_empty
import com.metrolist.shared.generated.resources.uncensor_manager_journal_local
import com.metrolist.shared.generated.resources.uncensor_manager_journal_title
import com.metrolist.shared.generated.resources.uncensor_manager_matches_title
import com.metrolist.shared.generated.resources.uncensor_manager_no_matches
import com.metrolist.shared.generated.resources.uncensor_manager_preview
import com.metrolist.shared.generated.resources.uncensor_manager_preview_local_only
import com.metrolist.shared.generated.resources.uncensor_manager_preview_paused_only
import com.metrolist.shared.generated.resources.uncensor_manager_preview_unavailable
import com.metrolist.shared.generated.resources.uncensor_manager_reset_action
import com.metrolist.shared.generated.resources.uncensor_manager_rules_empty
import com.metrolist.shared.generated.resources.uncensor_manager_rules_title
import com.metrolist.shared.generated.resources.uncensor_manager_search_hint
import com.metrolist.shared.generated.resources.uncensor_manager_selected
import com.metrolist.shared.generated.resources.uncensor_manager_stop_preview
import com.metrolist.shared.generated.resources.uncensor_manager_use
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.settings.StorageSettingRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs

private data class CloseMatch(
    val file: File,
    val artists: String,
    val seconds: Long?,
)

private data class DownloadAllProgress(
    val index: Int,
    val total: Int,
    val title: String,
)

private const val DOWNLOAD_BIND_BATCH_SIZE = 32

@Composable
private fun LocalUncensorVirtualLibrary(
    busy: Boolean,
    onDownloading: (Boolean) -> Unit,
) {
    val settings = Settings.shared
    val library by LocalUncensor.library.collectAsState()
    val catalog = settings.localUncensorCatalog
    var revision by remember { mutableIntStateOf(0) }
    val report by
        produceState<LocalUncensor.LibraryReport?>(
            null,
            catalog,
            settings.localUncensorRules,
            settings.localUncensorFolder,
            library,
            revision,
        ) {
            value = withContext(Dispatchers.IO) { LocalUncensor.libraryReport() }
        }
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<DownloadAllProgress?>(null) }
    var summary by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val currentReport = report
    if (currentReport == null) {
        StorageSettingRow(
            title = stringResource(Res.string.uncensor_desktop_virtual_title),
            subtitle = stringResource(Res.string.uncensor_desktop_virtual_unavailable),
            isLast = false,
        )
        return
    }
    val missing = currentReport.missing
    StorageSettingRow(
        title = stringResource(Res.string.uncensor_desktop_virtual_title),
        subtitle =
            if (missing.isEmpty()) {
                stringResource(Res.string.uncensor_desktop_virtual_empty)
            } else {
                stringResource(Res.string.uncensor_desktop_virtual_count, missing.size)
            },
        isLast = false,
    )
    if (missing.isEmpty()) return
    val activeProgress = progress
    StorageSettingRow(
        title = stringResource(Res.string.uncensor_desktop_virtual_download_all),
        subtitle =
            if (activeProgress != null) {
                stringResource(
                    Res.string.uncensor_desktop_virtual_download_progress,
                    activeProgress.index + 1,
                    activeProgress.total,
                    activeProgress.title,
                )
            } else {
                stringResource(
                    Res.string.uncensor_desktop_virtual_download_all_desc,
                    missing.size,
                    LocalUncensor.downloadDir.absolutePath,
                )
            },
        enabled = !busy && activeProgress == null,
        onClick = {
            if (!busy && activeProgress == null) {
                summary = null
                scope.launch {
                    onDownloading(true)
                    var done = 0
                    var failed = 0
                    val pending = mutableListOf<Pair<SongItem, File>>()
                    try {
                        for ((index, song) in missing.withIndex()) {
                            progress = DownloadAllProgress(index, missing.size, song.title)
                            val file =
                                try {
                                    SoundCloudUncensor.download(song, LocalUncensor.downloadDir)
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    null
                                }
                            if (file == null) {
                                failed++
                                continue
                            }
                            pending += song to file
                            if (pending.size >= DOWNLOAD_BIND_BATCH_SIZE) {
                                val usable = withContext(Dispatchers.IO) { LocalUncensor.bindDownloadedRecordings(pending) }
                                done += usable
                                failed += pending.size - usable
                                pending.clear()
                            }
                        }
                    } finally {
                        if (pending.isNotEmpty()) {
                            val batch = pending.toList()
                            pending.clear()
                            withContext(NonCancellable + Dispatchers.IO) {
                                val usable = LocalUncensor.bindDownloadedRecordings(batch)
                                done += usable
                                failed += batch.size - usable
                            }
                        }
                        progress = null
                        onDownloading(false)
                    }
                    summary = done to failed
                    revision++
                }
            }
        },
        isLast = false,
    )
    activeProgress?.let {
        Text(
            text =
                stringResource(
                    Res.string.uncensor_desktop_virtual_download_progress,
                    it.index + 1,
                    it.total,
                    it.title,
                ),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    summary?.let { (done, failed) ->
        StorageSettingRow(
            title = stringResource(Res.string.uncensor_desktop_virtual_download_summary, done, failed),
            isLast = false,
        )
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
        items(missing, key = { it.id }) { song ->
            StorageSettingRow(
                title = song.title,
                subtitle = song.artists.joinToString { it.name }.takeIf(String::isNotBlank),
            )
        }
    }
}

@Composable
internal fun LocalUncensorManager(
    song: SongItem?,
    busy: Boolean,
    perform: (StringResource, suspend () -> Unit) -> Unit,
    onDownloading: (Boolean) -> Unit,
) {
    val settings = Settings.shared
    val rules = remember(settings.localUncensorRules) { LocalUncensor.rules() }

    var query by remember { mutableStateOf("") }
    val visibleRules =
        remember(rules, query) {
            val needle = query.trim().lowercase()
            rules.entries
                .filter { (id, path) ->
                    needle.isEmpty() || id.lowercase().contains(needle) ||
                        path
                            ?.substringAfterLast('/')
                            .orEmpty()
                            .lowercase()
                            .contains(needle) ||
                        path
                            ?.substringAfterLast('\\')
                            .orEmpty()
                            .lowercase()
                            .contains(needle)
                }.sortedBy { it.key }
        }
    StorageSettingRow(
        title = stringResource(Res.string.uncensor_manager_rules_title),
        isLast = false,
    )
    val exportTitle = stringResource(Res.string.uncensor_desktop_rules_export)
    val importTitle = stringResource(Res.string.uncensor_desktop_rules_import)
    StorageSettingRow(
        title = exportTitle,
        subtitle = stringResource(Res.string.uncensor_desktop_rules_export_desc),
        enabled = !busy,
        onClick = {
            perform(Res.string.uncensor_desktop_rules_export_error) {
                val target = saveDesktopFile(exportTitle, "metrolist-uncensor-rules", "json") ?: return@perform
                withContext(Dispatchers.IO) { target.writeText(LocalUncensor.exportRulesJson()) }
            }
        },
    )
    StorageSettingRow(
        title = importTitle,
        subtitle = stringResource(Res.string.uncensor_desktop_rules_import_desc),
        enabled = !busy,
        onClick = {
            perform(Res.string.uncensor_desktop_rules_import_error) {
                val source = pickDesktopFile(importTitle, listOf("json")) ?: return@perform
                withContext(Dispatchers.IO) {
                    require(source.isFile && source.length() <= 10L * 1024 * 1024)
                    LocalUncensor.importRules(source.readText())
                }
            }
        },
    )
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        placeholder = { Text(stringResource(Res.string.uncensor_manager_search_hint)) },
        singleLine = true,
        enabled = !busy,
        modifier = Modifier.fillMaxWidth(),
    )
    if (visibleRules.isEmpty()) {
        StorageSettingRow(
            title = stringResource(Res.string.uncensor_manager_rules_empty),
            isLast = false,
        )
    } else {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 264.dp)) {
            items(visibleRules, key = { it.key }) { (id, path) ->
                val fileName = path?.let { File(it).name }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (id == song?.id) song.title else id,
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            text = fileName ?: stringResource(Res.string.uncensor_manager_excluded),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(
                        onClick = { LocalUncensor.reset(id) },
                        enabled = !busy,
                    ) {
                        Text(stringResource(Res.string.uncensor_manager_reset_action))
                    }
                }
            }
        }
    }

    LocalUncensorVirtualLibrary(busy, onDownloading)

    val journal by LocalUncensorJournal.entries.collectAsState()
    StorageSettingRow(
        title = stringResource(Res.string.uncensor_manager_journal_title),
        subtitle =
            journal.firstOrNull()?.let {
                "${it.title} · ${stringResource(Res.string.uncensor_manager_journal_local)}"
            } ?: stringResource(Res.string.uncensor_manager_journal_empty),
        isLast = journal.size <= 1,
    )
    if (journal.size > 1) {
        val formatter =
            remember {
                DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withLocale(Locale.getDefault())
            }
        val entries = journal.drop(1).take(4)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 180.dp)) {
            items(entries.size) { index ->
                val entry = entries[index]
                val time = formatter.format(Instant.ofEpochMilli(entry.playedAtMs).atZone(ZoneId.systemDefault()))
                StorageSettingRow(title = entry.title, subtitle = time, isLast = index == entries.lastIndex)
            }
        }
    }
}

@Composable
internal fun LocalUncensorMatches(
    song: SongItem,
    library: LocalUncensor.Library,
    rules: Map<String, String?>,
    busy: Boolean,
    perform: (StringResource, suspend () -> Unit) -> Unit,
) {
    // Switching songs or leaving settings always releases any preview output.
    DisposableEffect(song.id) {
        onDispose { LocalUncensorPreviewPlayer.stop() }
    }
    // Preview may only sound while the main player is paused.
    LaunchedEffect(PlayerState.isPlaying) {
        if (PlayerState.isPlaying) LocalUncensorPreviewPlayer.stop()
    }
    val songDuration = song.duration
    val matches by produceState<List<CloseMatch>>(emptyList(), song.id, library) {
        value =
            withContext(Dispatchers.IO) {
                val target = UncensorMatcher.song(song)
                library.byTitle[target.lookup]
                    .orEmpty()
                    .filter { LocalUncensor.isAudio(it.file) }
                    .sortedWith(
                        compareByDescending<UncensorMatcher.Recording> { target.matches(it.identity) }
                            .thenByDescending { it.explicit }
                            .thenBy {
                                val seconds = it.seconds
                                val target = songDuration
                                if (seconds == null || target == null) {
                                    Long.MAX_VALUE
                                } else {
                                    abs(seconds - target)
                                }
                            },
                    ).take(25)
                    .map { recording ->
                        CloseMatch(
                            file = recording.file,
                            artists = recording.identity.artists.joinToString(", "),
                            seconds = recording.seconds,
                        )
                    }
            }
    }
    val previewingFile by LocalUncensorPreviewPlayer.previewingFile.collectAsState()
    val previewFailed by LocalUncensorPreviewPlayer.failed.collectAsState()
    val mainPlaying = PlayerState.isPlaying
    val scope = rememberCoroutineScope()
    val selectedPath = rules[song.id]

    StorageSettingRow(
        title = stringResource(Res.string.uncensor_manager_matches_title),
        subtitle =
            stringResource(
                if (mainPlaying) {
                    Res.string.uncensor_manager_preview_paused_only
                } else {
                    Res.string.uncensor_manager_preview_local_only
                },
            ),
        isLast = false,
    )
    if (previewFailed) {
        StorageSettingRow(title = stringResource(Res.string.uncensor_manager_preview_unavailable))
    }
    if (matches.isEmpty()) {
        StorageSettingRow(title = stringResource(Res.string.uncensor_manager_no_matches), isLast = true)
        return
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
        items(matches, key = { it.file.absolutePath }) { match ->
            val isPreviewing = previewingFile == match.file.absoluteFile
            val isSelected = selectedPath != null && File(selectedPath) == match.file.absoluteFile
            Column(Modifier.fillMaxWidth()) {
                StorageSettingRow(
                    title = match.file.name,
                    subtitle =
                        listOfNotNull(
                            match.artists.takeIf(String::isNotBlank),
                            match.seconds?.let {
                                stringResource(Res.string.uncensor_manager_duration, it / 60, (it % 60).toString().padStart(2, '0'))
                            },
                            if (isSelected) stringResource(Res.string.uncensor_manager_selected) else null,
                        ).joinToString(" · "),
                )
                Row {
                    TextButton(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    if (LocalUncensorPreviewPlayer.isPreviewing(match.file)) {
                                        LocalUncensorPreviewPlayer.stop()
                                    } else if (!PlayerState.isPlaying) {
                                        LocalUncensorPreviewPlayer.play(match.file)
                                    }
                                }
                            }
                        },
                        enabled = !busy && (!mainPlaying || isPreviewing),
                    ) {
                        Text(
                            stringResource(
                                if (isPreviewing) {
                                    Res.string.uncensor_manager_stop_preview
                                } else {
                                    Res.string.uncensor_manager_preview
                                },
                            ),
                        )
                    }
                    TextButton(
                        onClick = {
                            perform(Res.string.local_uncensor_error) {
                                withContext(Dispatchers.IO) { LocalUncensor.setRule(song.id, match.file) }
                            }
                        },
                        enabled = !busy && !isSelected,
                    ) {
                        Text(stringResource(Res.string.uncensor_manager_use))
                    }
                }
            }
        }
    }
}
