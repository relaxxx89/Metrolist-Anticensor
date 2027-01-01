@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.android.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.metrolist.android.ui.component.AdaptiveModalBottomSheet
import com.metrolist.android.update.GitHubRelease
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.close
import com.metrolist.shared.generated.resources.updates_open_release_page
import com.metrolist.shared.generated.resources.updates_release_notes_title
import com.metrolist.shared.ui.components.SheetHeader
import com.metrolist.shared.ui.update.GitHubMarkdown
import com.metrolist.shared.ui.update.rememberReleaseNotesState
import com.metrolist.shared.update.forkReleaseNotes
import com.metrolist.shared.utils.openUrl
import com.mikepenz.markdown.model.State
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReleaseNotesSheet(
    release: GitHubRelease,
    onDismiss: () -> Unit,
) {
    val markdownState = rememberReleaseNotesState(forkReleaseNotes(release.body.orEmpty()))
    if (markdownState is State.Loading) return

    AdaptiveModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                SheetHeader(stringResource(Res.string.updates_release_notes_title, release.version))
            }
            item { GitHubMarkdown(markdownState) }
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss, modifier = Modifier.weight(1f), shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(Res.string.close))
                    }
                    TextButton(
                        onClick = { openUrl(release.htmlUrl) },
                        modifier = Modifier.weight(1f),
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(Res.string.updates_open_release_page))
                    }
                }
            }
        }
    }
}
