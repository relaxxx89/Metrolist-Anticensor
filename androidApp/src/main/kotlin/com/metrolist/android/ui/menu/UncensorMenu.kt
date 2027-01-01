/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.ui.menu

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.uncensor.AndroidLocalUncensor
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.uncensor_android_next_play
import com.metrolist.shared.generated.resources.uncensor_android_play_original
import com.metrolist.shared.generated.resources.uncensor_android_play_uncensored
import com.metrolist.shared.generated.resources.uncensor_android_session_only
import com.metrolist.shared.generated.resources.uncensor_menu_bind
import com.metrolist.shared.generated.resources.uncensor_menu_error
import com.metrolist.shared.generated.resources.uncensor_menu_exclude
import com.metrolist.shared.generated.resources.uncensor_menu_found
import com.metrolist.shared.generated.resources.uncensor_menu_reset
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.PlayerMenuAction
import com.metrolist.shared.ui.icons.MetrolistIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

private data class UncensorMenuState(
    val localName: String?,
    val listed: Boolean,
)

@Composable
internal fun rememberUncensorMenuActions(
    song: SongItem,
    onDismiss: () -> Unit,
    onChooseFile: () -> Unit,
): List<PlayerMenuAction> {
    val settings = Settings.shared
    val enabled = settings.localUncensorEnabled
    if (!enabled || !AndroidLocalUncensor.supports(song)) return emptyList()
    val context = LocalContext.current
    val appContext = context.applicationContext
    val applicationScope: CoroutineScope = koinInject()
    val playerConnection: PlayerConnection = koinInject()
    val rules = remember(settings.localUncensorRules) { AndroidLocalUncensor.rules() }
    val hasRule = song.id in rules
    val excluded = hasRule && rules[song.id] == null
    var sessionExcluded by remember(song.id) { mutableStateOf(AndroidLocalUncensor.isExcludedForSession(song.id)) }
    val library by AndroidLocalUncensor.library.collectAsState()
    val state by
        produceState<UncensorMenuState?>(
            null,
            song.id,
            settings.localUncensorRules,
            library,
            settings.localUncensorCatalog,
            settings.localUncensorAutoStream,
        ) {
            value =
                withContext(Dispatchers.IO) {
                    UncensorMenuState(
                        localName = AndroidLocalUncensor.localMatchName(appContext, song),
                        listed = runCatching { AndroidLocalUncensor.listed(song) }.getOrDefault(false),
                    )
                }
        }
    val menuState = state
    val resolvedName = menuState?.localName
    val replacementAvailable =
        !excluded && menuState != null &&
            (
                menuState.localName != null ||
                    (!AndroidLocalUncensor.hasBlockingOverride(song.id, rules) && settings.localUncensorAutoStream && menuState.listed)
            )
    val errorText = stringResource(Res.string.uncensor_menu_error)
    val nextPlayText = stringResource(Res.string.uncensor_android_next_play)

    suspend fun applySessionChoice(playOriginal: Boolean): Boolean {
        onDismiss()
        if (playOriginal) {
            if (!playerConnection.isOriginalAvailableForPlayback(song)) return false
            AndroidLocalUncensor.excludeForSession(song.id)
        } else {
            AndroidLocalUncensor.clearSessionExclusion(song.id)
        }
        sessionExcluded = playOriginal
        val resource = playerConnection.currentPlaybackResource.value
        val current = playerConnection.currentSong.value?.id == song.id
        val needsRestart =
            current &&
                if (playOriginal) {
                    AndroidLocalUncensor.isReplacement(resource)
                } else {
                    !AndroidLocalUncensor.isReplacement(resource)
                }
        if (needsRestart && !playerConnection.restartCurrentSongAtPosition()) {
            Toast.makeText(appContext, nextPlayText, Toast.LENGTH_SHORT).show()
        }
        playerConnection.invalidatePreloadedNextForUncensorChange()
        return true
    }

    fun launchSessionChoice(playOriginal: Boolean) {
        applicationScope.launch(Dispatchers.Main.immediate) {
            try {
                applySessionChoice(playOriginal)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(appContext, errorText, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun action(block: suspend () -> Unit): () -> Unit =
        {
            onDismiss()
            applicationScope.launch(Dispatchers.Main.immediate) {
                try {
                    block()
                    playerConnection.invalidatePreloadedNextForUncensorChange()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Toast.makeText(appContext, errorText, Toast.LENGTH_SHORT).show()
                }
            }
        }
    return listOfNotNull(
        PlayerMenuAction(
            icon = MetrolistIcons.Outlined.Link,
            title = stringResource(Res.string.uncensor_menu_bind),
            description = resolvedName?.let { stringResource(Res.string.uncensor_menu_found, it) },
            onClick = onChooseFile,
        ),
        if (replacementAvailable && !sessionExcluded) {
            PlayerMenuAction(
                icon = MetrolistIcons.Outlined.MusicNote,
                title = stringResource(Res.string.uncensor_android_play_original),
                description = stringResource(Res.string.uncensor_android_session_only),
                onClick = { launchSessionChoice(playOriginal = true) },
            )
        } else if (replacementAvailable && sessionExcluded) {
            PlayerMenuAction(
                icon = MetrolistIcons.Outlined.PlayArrow,
                title = stringResource(Res.string.uncensor_android_play_uncensored),
                description = stringResource(Res.string.uncensor_android_session_only),
                onClick = { launchSessionChoice(playOriginal = false) },
            )
        } else {
            null
        },
        if (!excluded) {
            PlayerMenuAction(
                icon = MetrolistIcons.Outlined.Block,
                title = stringResource(Res.string.uncensor_menu_exclude),
                onClick =
                    action {
                        withContext(Dispatchers.IO) { AndroidLocalUncensor.setRule(appContext, song.id, null) }
                    },
            )
        } else {
            null
        },
        if (hasRule) {
            PlayerMenuAction(
                icon = MetrolistIcons.Outlined.SettingsBackupRestore,
                title = stringResource(Res.string.uncensor_menu_reset),
                onClick =
                    action {
                        withContext(Dispatchers.IO) {
                            AndroidLocalUncensor.reset(song.id)
                            AndroidLocalUncensor.requestRescan()
                        }
                    },
            )
        } else {
            null
        },
    )
}
