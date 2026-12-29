/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.ui.menu

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.metrolist.android.uncensor.AndroidLocalUncensor
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.uncensor_menu_bind
import com.metrolist.shared.generated.resources.uncensor_menu_error
import com.metrolist.shared.generated.resources.uncensor_menu_exclude
import com.metrolist.shared.generated.resources.uncensor_menu_found
import com.metrolist.shared.generated.resources.uncensor_menu_reset
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.PlayerMenuAction
import com.metrolist.shared.ui.icons.MetrolistIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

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
    val scope = rememberCoroutineScope()
    val rules = remember(settings.localUncensorRules) { AndroidLocalUncensor.rules() }
    val hasRule = song.id in rules
    val excluded = hasRule && rules[song.id] == null
    val library by AndroidLocalUncensor.library.collectAsState()
    val resolvedName by
        produceState<String?>(null, song.id, settings.localUncensorRules, library, settings.localUncensorCatalog) {
            value = withContext(Dispatchers.IO) { AndroidLocalUncensor.localMatchName(context, song) }
        }
    val errorText = stringResource(Res.string.uncensor_menu_error)

    fun action(block: suspend () -> Unit): () -> Unit =
        {
            onDismiss()
            scope.launch {
                try {
                    block()
                } catch (_: Exception) {
                    Toast.makeText(context, errorText, Toast.LENGTH_SHORT).show()
                }
            }
        }
    return listOfNotNull(
        PlayerMenuAction(
            icon = MetrolistIcons.Outlined.Link,
            title = stringResource(Res.string.uncensor_menu_bind),
            description = resolvedName?.let { stringResource(Res.string.uncensor_menu_found, it) },
            onClick = {
                onDismiss()
                onChooseFile()
            },
        ),
        if (!excluded) {
            PlayerMenuAction(
                icon = MetrolistIcons.Outlined.Block,
                title = stringResource(Res.string.uncensor_menu_exclude),
                onClick =
                    action {
                        withContext(Dispatchers.IO) { AndroidLocalUncensor.setRule(context, song.id, null) }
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
