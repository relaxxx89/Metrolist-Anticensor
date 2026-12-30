/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.ui.screens.settings

import androidx.compose.runtime.Composable
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.local_uncensor
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun UncensorSettingsScreen(onNavigateBack: () -> Unit) {
    SettingsSubScreen(
        title = stringResource(Res.string.local_uncensor),
        onNavigateBack = onNavigateBack,
    ) {
        UncensorSettingsSection()
    }
}
