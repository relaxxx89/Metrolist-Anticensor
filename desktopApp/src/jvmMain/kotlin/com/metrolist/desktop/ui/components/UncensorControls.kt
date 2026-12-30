/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.desktop.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import com.metrolist.desktop.state.app.AppState
import com.metrolist.desktop.state.app.UiState
import com.metrolist.desktop.storage.LocalUncensor
import com.metrolist.desktop.utils.pickDesktopFile
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.uncensor_menu_bind
import com.metrolist.shared.generated.resources.uncensor_menu_choose_for
import com.metrolist.shared.generated.resources.uncensor_menu_error
import com.metrolist.shared.generated.resources.uncensor_menu_exclude
import com.metrolist.shared.generated.resources.uncensor_menu_found
import com.metrolist.shared.generated.resources.uncensor_menu_reset
import com.metrolist.shared.generated.resources.uncensor_page_setup_action
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.PlayerMenuAction
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.settings.SettingsPageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

internal data class LocalUncensorUiState(
    val resolvedFileName: String? = null,
    val hasRule: Boolean = false,
    val excluded: Boolean = false,
) {
    val resolved: Boolean get() = resolvedFileName != null
}

private fun resolveOnIo(song: SongItem): LocalUncensorUiState {
    val rules = LocalUncensor.rules()
    val hasRule = song.id in rules
    return LocalUncensorUiState(LocalUncensor.fileFor(song)?.name, hasRule, hasRule && rules[song.id] == null)
}

@Composable
internal fun rememberLocalUncensorState(song: SongItem): State<LocalUncensorUiState> {
    val settings = Settings.shared
    val enabled = settings.localUncensorEnabled
    val library by LocalUncensor.library.collectAsState()
    // key() disposes the remembered produceState when any key changes, so its
    // empty initial value replaces a stale result when resolution is skipped.
    return key(
        song,
        enabled,
        settings.localUncensorFolder,
        settings.localUncensorRules,
        settings.localUncensorCatalog,
        System.identityHashCode(library),
    ) {
        produceState(LocalUncensorUiState()) {
            value =
                withContext(Dispatchers.IO) {
                    if (enabled && LocalUncensor.supports(song)) resolveOnIo(song) else LocalUncensorUiState()
                }
        }
    }
}

@Composable
internal fun rememberLocalUncensorResolvedIds(songs: List<SongItem>): State<Set<String>> {
    val settings = Settings.shared
    val enabled = settings.localUncensorEnabled
    val library by LocalUncensor.library.collectAsState()
    return key(
        songs,
        enabled,
        settings.localUncensorFolder,
        settings.localUncensorRules,
        settings.localUncensorCatalog,
        System.identityHashCode(library),
    ) {
        produceState(emptySet<String>()) {
            value =
                withContext(Dispatchers.IO) {
                    val resolvedIds = mutableSetOf<String>()
                    if (enabled) {
                        for (song in songs.filter(LocalUncensor::supports).distinctBy(SongItem::id)) {
                            ensureActive()
                            if (resolveOnIo(song).resolved) resolvedIds += song.id
                        }
                    }
                    resolvedIds
                }
        }
    }
}

@Composable
internal fun uncensorMenuActions(
    song: SongItem,
    onDismiss: () -> Unit,
): List<PlayerMenuAction> {
    if (!LocalUncensor.supports(song)) return emptyList()
    if (!Settings.shared.localUncensorEnabled) {
        return listOf(
            PlayerMenuAction(
                icon = MetrolistIcons.Outlined.Tune,
                title = stringResource(Res.string.uncensor_page_setup_action),
                onClick = {
                    onDismiss()
                    UiState.selectedSettingsPage = SettingsPageId.UNCENSOR
                    UiState.showSettings = true
                },
            ),
        )
    }
    val state by rememberLocalUncensorState(song)
    val chooseTitle = stringResource(Res.string.uncensor_menu_choose_for, song.title)

    fun action(block: suspend () -> Unit): () -> Unit =
        {
            onDismiss()
            AppState.scope.launch {
                try {
                    block()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    AppState.snackbarHostState.showSnackbar(getString(Res.string.uncensor_menu_error))
                }
            }
        }
    return listOfNotNull(
        PlayerMenuAction(
            icon = MetrolistIcons.Outlined.Link,
            title = stringResource(Res.string.uncensor_menu_bind),
            description = state.resolvedFileName?.let { stringResource(Res.string.uncensor_menu_found, it) },
            onClick =
                action {
                    pickDesktopFile(chooseTitle, LocalUncensor.extensions)?.let { file ->
                        withContext(Dispatchers.IO) { LocalUncensor.setRule(song.id, file) }
                    }
                },
        ),
        if (!state.excluded) {
            PlayerMenuAction(
                icon = MetrolistIcons.Outlined.Block,
                title = stringResource(Res.string.uncensor_menu_exclude),
                onClick = action { withContext(Dispatchers.IO) { LocalUncensor.setRule(song.id, null) } },
            )
        } else {
            null
        },
        if (state.hasRule) {
            PlayerMenuAction(
                icon = MetrolistIcons.Outlined.SettingsBackupRestore,
                title = stringResource(Res.string.uncensor_menu_reset),
                onClick = action { withContext(Dispatchers.IO) { LocalUncensor.reset(song.id) } },
            )
        } else {
            null
        },
    )
}
