@file:OptIn(ExperimentalMaterial3Api::class)

package com.metrolist.android.vkimport

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.SecureFlagPolicy
import com.metrolist.android.playlistimport.AndroidPlaylistImportTransfer
import com.metrolist.android.ui.component.AdaptiveModalBottomSheet
import com.metrolist.android.utils.displayName
import com.metrolist.android.utils.launchSafely
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.import_provider_vk
import com.metrolist.shared.playlistimport.ImportErrorKey
import com.metrolist.shared.playlistimport.ImportException
import com.metrolist.shared.playlistimport.ImportProgressState
import com.metrolist.shared.playlistimport.PlaylistImportManager
import com.metrolist.shared.playlistimport.PlaylistImportStatusManager
import com.metrolist.shared.ui.LocalIsTv
import com.metrolist.shared.ui.components.ModalBottomSheet
import com.metrolist.shared.ui.components.rememberModalSheetState
import com.metrolist.shared.vkimport.VkArchive
import com.metrolist.shared.vkimport.VkCollection
import com.metrolist.shared.vkimport.VkImportContent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource
import java.io.File

private const val MAX_VK_ARCHIVE_BYTES = 64L * 1024L * 1024L
private const val COPY_BUFFER_BYTES = 64 * 1024

private val VK_ARCHIVE_MIME_TYPES =
    arrayOf(
        "application/zip",
        "application/x-zip-compressed",
        "text/html",
        "application/xhtml+xml",
        "application/octet-stream",
        "*/*",
    )

private val VK_ARCHIVE_EXTENSIONS = setOf("zip", "html", "htm")

@Composable
internal fun AndroidVkImportSurface(
    manager: PlaylistImportManager,
    signedIn: Boolean,
    onDismiss: () -> Unit,
    onImported: () -> Unit,
) {
    val context = LocalContext.current
    val source = stringResource(Res.string.import_provider_vk)
    var activeTasks by remember { mutableIntStateOf(0) }
    val busy = activeTasks > 0

    val pickerState = remember { VkArchivePickerState() }
    val archivePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            pickerState.onResult(uri)
        }

    val readArchive: suspend (String) -> List<VkCollection>? = loadArchive@{ libraryName ->
        activeTasks++
        try {
            val uri =
                pickerState.awaitUri { onUnavailable ->
                    archivePicker.launchSafely(context, VK_ARCHIVE_MIME_TYPES, onUnavailable = onUnavailable)
                } ?: return@loadArchive null
            readVkArchiveFromUri(context, uri, libraryName)
        } finally {
            activeTasks--
        }
    }

    val sheetState =
        rememberModalSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ) { value -> value != SheetValue.Hidden || !busy }

    val content: @Composable () -> Unit = {
        VkImportContent(
            manager = manager,
            desktop = false,
            signedIn = signedIn,
            readArchive = readArchive,
            signIn = { onLoaded, onBack ->
                AndroidVkWebSignIn(onLoaded = onLoaded, onBack = onBack)
            },
            onDismiss = onDismiss,
            onImported = onImported,
            runTask = { saving, operation ->
                activeTasks++
                try {
                    AndroidPlaylistImportTransfer
                        .runForeground(
                            context = context,
                            playlistTitle = source,
                            source = source,
                        ) { update ->
                            operation { done, total ->
                                update(
                                    if (saving) {
                                        ImportProgressState.SavingToLibrary(saved = done, total = total)
                                    } else {
                                        ImportProgressState.ResolvingTracks(
                                            resolved = done,
                                            total = total,
                                            currentTrackTitle = "",
                                            currentTrackArtist = "",
                                        )
                                    },
                                )
                            }
                        }.getOrThrow()
                } catch (error: CancellationException) {
                    PlaylistImportStatusManager.activeImport.value
                        ?.takeIf { it.isRunning && it.playlistTitle == source && it.source == source }
                        ?.let { PlaylistImportStatusManager.cancel(it.id) }
                    throw error
                } finally {
                    activeTasks--
                }
            },
        )
    }

    if (LocalIsTv.current) {
        AdaptiveModalBottomSheet(
            onDismissRequest = { if (!busy) onDismiss() },
            sheetState = sheetState,
            dragHandle = null,
            gesturesEnabled = false,
        ) {
            Box(Modifier.fillMaxWidth().fillMaxHeight()) { content() }
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = { if (!busy) onDismiss() },
            sheetState = sheetState,
            // The sheet is a separate dialog window, so keep VK sign-in out of screen recordings there too.
            properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
            dragHandle = null,
            gesturesEnabled = false,
        ) {
            Column(Modifier.fillMaxWidth().fillMaxHeight().imePadding()) {
                content()
            }
        }
    }
}

private class VkArchivePickerState {
    private var pending: CompletableDeferred<Uri?>? = null

    suspend fun awaitUri(launch: (onUnavailable: () -> Unit) -> Unit): Uri? =
        withContext(Dispatchers.Main.immediate) {
            pending?.complete(null)
            val request = CompletableDeferred<Uri?>()
            pending = request
            try {
                launch {
                    request.completeExceptionally(ImportException(ImportErrorKey.FileReadFailed))
                }
                request.await()
            } finally {
                if (pending === request) pending = null
            }
        }

    fun onResult(uri: Uri?) {
        val request = pending
        pending = null
        request?.complete(uri)
    }
}

private suspend fun readVkArchiveFromUri(
    context: Context,
    uri: Uri,
    libraryName: String,
): List<VkCollection> =
    withContext(Dispatchers.IO) {
        val displayName = runCatching { context.displayName(uri) }.getOrNull()
        val directory = File(context.cacheDir, "vk-import")
        if (!directory.isDirectory && !directory.mkdirs()) {
            throw ImportException(ImportErrorKey.FileReadFailed)
        }
        val temp =
            try {
                File.createTempFile("vk-archive-", archiveSuffix(context, uri, displayName), directory)
            } catch (_: Exception) {
                throw ImportException(ImportErrorKey.FileReadFailed)
            }
        try {
            copyArchiveToFile(context, uri, temp)
            VkArchive.read(temp, libraryName)
        } finally {
            temp.delete()
            directory.delete()
        }
    }

private suspend fun copyArchiveToFile(
    context: Context,
    uri: Uri,
    destination: File,
) {
    try {
        val input =
            context.contentResolver.openInputStream(uri)
                ?: throw ImportException(ImportErrorKey.FileReadFailed)
        input.use { source ->
            destination.outputStream().buffered(COPY_BUFFER_BYTES).use { target ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                var copied = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = source.read(buffer)
                    if (read < 0) break
                    copied += read
                    if (copied > MAX_VK_ARCHIVE_BYTES) {
                        throw ImportException(ImportErrorKey.FileReadFailed)
                    }
                    target.write(buffer, 0, read)
                }
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: ImportException) {
        throw error
    } catch (_: Exception) {
        throw ImportException(ImportErrorKey.FileReadFailed)
    }
}

private fun archiveSuffix(
    context: Context,
    uri: Uri,
    displayName: String?,
): String {
    val extension = displayName?.substringAfterLast('.', "")?.lowercase().orEmpty()
    if (extension in VK_ARCHIVE_EXTENSIONS) return ".$extension"
    val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull()?.lowercase()
    return when (mimeType) {
        "application/zip", "application/x-zip-compressed" -> ".zip"
        "text/html", "application/xhtml+xml" -> ".html"
        else -> ""
    }
}
