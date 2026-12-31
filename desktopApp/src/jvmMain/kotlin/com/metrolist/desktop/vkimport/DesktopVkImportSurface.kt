package com.metrolist.desktop.vkimport

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.metrolist.desktop.utils.pickDesktopFile
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.import_provider_vk
import com.metrolist.shared.playlistimport.ImportErrorKey
import com.metrolist.shared.playlistimport.ImportException
import com.metrolist.shared.playlistimport.PlaylistImportManager
import com.metrolist.shared.ui.components.Dialog
import com.metrolist.shared.vkimport.VkArchive
import com.metrolist.shared.vkimport.VkCollection
import com.metrolist.shared.vkimport.VkImportContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

private val VK_ARCHIVE_EXTENSIONS = listOf("zip", "html", "htm")

@Composable
internal fun DesktopVkImportSurface(
    manager: PlaylistImportManager,
    signedIn: Boolean,
    onDismiss: () -> Unit,
    onImported: () -> Unit,
) {
    val source = stringResource(Res.string.import_provider_vk)
    var activeTasks by remember { mutableIntStateOf(0) }
    val busy = activeTasks > 0

    val readArchive: suspend (String) -> List<VkCollection>? = loadArchive@{ libraryName ->
        activeTasks++
        try {
            val file =
                try {
                    pickDesktopFile(source, VK_ARCHIVE_EXTENSIONS)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    throw ImportException(ImportErrorKey.FileReadFailed)
                } ?: return@loadArchive null
            withContext(Dispatchers.IO) { VkArchive.read(file, libraryName) }
        } finally {
            activeTasks--
        }
    }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnClickOutside = false,
                dismissOnBackPress = !busy,
            ),
    ) {
        Surface(
            modifier =
                Modifier
                    .widthIn(max = 1080.dp)
                    .fillMaxWidth()
                    .heightIn(max = 800.dp)
                    .fillMaxSize(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            VkImportContent(
                manager = manager,
                desktop = true,
                signedIn = signedIn,
                readArchive = readArchive,
                signIn = { onLoaded, onBack ->
                    DesktopVkWebSignIn(onLoaded = onLoaded, onBack = onBack)
                },
                onDismiss = onDismiss,
                onImported = onImported,
                runTask = { _, operation ->
                    activeTasks++
                    try {
                        operation { _, _ -> }
                    } finally {
                        activeTasks--
                    }
                },
            )
        }
    }
}
