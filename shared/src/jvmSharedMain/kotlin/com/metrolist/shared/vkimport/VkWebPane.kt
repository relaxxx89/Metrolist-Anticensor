@file:OptIn(
    ExperimentalLayoutApi::class,
    ExperimentalMaterial3Api::class,
    ExperimentalMaterial3ExpressiveApi::class,
)

package com.metrolist.shared.vkimport

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.back
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.import_provider_vk
import com.metrolist.shared.generated.resources.menu_reload
import com.metrolist.shared.generated.resources.n_track
import com.metrolist.shared.generated.resources.vk_library_name
import com.metrolist.shared.generated.resources.vk_web_check_hint
import com.metrolist.shared.generated.resources.vk_web_continue
import com.metrolist.shared.generated.resources.vk_web_discard
import com.metrolist.shared.generated.resources.vk_web_error
import com.metrolist.shared.generated.resources.vk_web_error_browser
import com.metrolist.shared.generated.resources.vk_web_error_invalid
import com.metrolist.shared.generated.resources.vk_web_error_list_changed
import com.metrolist.shared.generated.resources.vk_web_error_list_changed_count
import com.metrolist.shared.generated.resources.vk_web_error_no_rows
import com.metrolist.shared.generated.resources.vk_web_error_too_long
import com.metrolist.shared.generated.resources.vk_web_error_unsupported
import com.metrolist.shared.generated.resources.vk_web_error_viewer_mismatch
import com.metrolist.shared.generated.resources.vk_web_error_viewer_unverified
import com.metrolist.shared.generated.resources.vk_web_get_tracks
import com.metrolist.shared.generated.resources.vk_web_hint
import com.metrolist.shared.generated.resources.vk_web_library_error_empty
import com.metrolist.shared.generated.resources.vk_web_library_error_incomplete
import com.metrolist.shared.generated.resources.vk_web_library_error_limit
import com.metrolist.shared.generated.resources.vk_web_library_error_unavailable
import com.metrolist.shared.generated.resources.vk_web_my_music
import com.metrolist.shared.generated.resources.vk_web_read_list
import com.metrolist.shared.generated.resources.vk_web_reading
import com.metrolist.shared.generated.resources.vk_web_too_many
import com.metrolist.shared.playlistimport.PlaylistImportManager
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.navigation.NavigationBackHandler
import com.metrolist.shared.utils.isDesktop
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

private enum class VkReadAction { Library, OpenList }

private enum class VkViewerConflict { Different, Unverified }

private sealed interface VkWebError {
    data class Library(
        val failure: VkLibraryFailure,
    ) : VkWebError

    data class Read(
        val failure: VkWebReadFailure,
    ) : VkWebError

    data class Viewer(
        val conflict: VkViewerConflict,
    ) : VkWebError

    data object Limit : VkWebError

    data object Unknown : VkWebError
}

@Composable
fun VkWebPane(
    onLoaded: (List<VkCollection>) -> Unit,
    onBack: () -> Unit,
    evaluate: suspend (String) -> String,
    openMusic: () -> Unit,
    onReloadSignIn: (() -> Unit)? = null,
    hideBottomControls: Boolean = false,
    browser: @Composable (Modifier) -> Unit,
) {
    val libraryName = stringResource(Res.string.vk_library_name)
    val scope = rememberCoroutineScope()
    var collections by remember { mutableStateOf<List<VkCollection>>(emptyList()) }
    var reading by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<VkWebError?>(null) }
    var lastAction by remember { mutableStateOf(VkReadAction.Library) }
    var boundViewer by remember { mutableStateOf<String?>(null) }
    var readJob by remember { mutableStateOf<Job?>(null) }

    fun leave() {
        readJob?.cancel()
        onBack()
    }

    fun checkViewer(viewer: String?): VkViewerConflict? {
        if (collections.isEmpty()) return null
        val existing = boundViewer ?: return VkViewerConflict.Unverified
        if (viewer == null) return VkViewerConflict.Unverified
        if (viewer != existing) return VkViewerConflict.Different
        return null
    }

    fun applyCollection(
        collection: VkCollection,
        viewer: String?,
    ) {
        val conflict = checkViewer(viewer)
        if (conflict != null) {
            error = VkWebError.Viewer(conflict)
            return
        }
        val updated =
            if (collection.isLibrary) {
                collections.filterNot { it.isLibrary } + collection
            } else if (collections.any { it.id == collection.id }) {
                collections.map { if (it.id == collection.id) collection else it }
            } else {
                collections + collection
            }
        if (updated.sumOf { it.tracks.size.toLong() } > PlaylistImportManager.MAX_PLAYLIST_TRACKS) {
            error = VkWebError.Limit
            return
        }
        if (collections.isEmpty()) boundViewer = viewer
        collections = updated
        progress = collection.tracks.size
    }

    fun readCollection(action: VkReadAction) {
        if (reading) return
        error = null
        progress = 0
        reading = true
        lastAction = action
        val job =
            scope.launch(Dispatchers.Main.immediate) {
                try {
                    when (action) {
                        VkReadAction.Library -> {
                            val (rawViewer, collection) =
                                VkLibraryReader.readWithViewer(libraryName, evaluate, openMusic) { count ->
                                    progress = count
                                }
                            applyCollection(collection, normalizeVkViewerId(rawViewer))
                        }

                        VkReadAction.OpenList -> {
                            val viewerBefore = readVkViewer(evaluate)
                            val beforeConflict = checkViewer(viewerBefore)
                            if (beforeConflict != null) {
                                error = VkWebError.Viewer(beforeConflict)
                                return@launch
                            }
                            val collection = VkWebReader.read(libraryName, evaluate) { count -> progress = count }
                            val viewerAfter = readVkViewer(evaluate)
                            val viewer =
                                when {
                                    viewerBefore == null || viewerAfter == null -> {
                                        null
                                    }

                                    viewerBefore != viewerAfter -> {
                                        error =
                                            VkWebError.Viewer(
                                                if (collections.isNotEmpty()) {
                                                    VkViewerConflict.Different
                                                } else {
                                                    VkViewerConflict.Unverified
                                                },
                                            )
                                        return@launch
                                    }

                                    else -> {
                                        viewerAfter
                                    }
                                }
                            applyCollection(collection, viewer)
                        }
                    }
                } catch (failure: VkLibraryException) {
                    error = VkWebError.Library(failure.failure)
                } catch (failure: VkWebReadException) {
                    error =
                        if (failure.failure == VkWebReadFailure.TooManyTracks) {
                            VkWebError.Limit
                        } else {
                            VkWebError.Read(failure.failure)
                        }
                } catch (cancellation: CancellationException) {
                    if (currentCoroutineContext().isActive) error = VkWebError.Unknown
                    throw cancellation
                } catch (_: Exception) {
                    error =
                        if (action == VkReadAction.Library) {
                            VkWebError.Library(VkLibraryFailure.Unavailable)
                        } else {
                            VkWebError.Unknown
                        }
                } finally {
                    reading = false
                }
            }
        readJob = job
    }

    NavigationBackHandler(enabled = true) { leave() }

    val compact = !isDesktop
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconButton(onClick = { leave() }, shapes = IconButtonDefaults.shapes()) {
                    Icon(
                        MetrolistIcons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(Res.string.back),
                    )
                }
                Text(
                    stringResource(Res.string.import_provider_vk),
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(
                    onClick = {
                        error = null
                        openMusic()
                    },
                    enabled = !reading,
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(Res.string.vk_web_my_music))
                }
                if (onReloadSignIn != null) {
                    IconButton(
                        onClick = {
                            error = null
                            onReloadSignIn()
                        },
                        enabled = !reading,
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(
                            MetrolistIcons.Outlined.Refresh,
                            contentDescription = stringResource(Res.string.menu_reload),
                        )
                    }
                }
            }
            HorizontalDivider()
            browser(Modifier.fillMaxWidth().weight(1f))
            if (hideBottomControls) return@Column
            HorizontalDivider()
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (compact) 12.dp else 16.dp,
                            vertical = if (compact) 8.dp else 10.dp,
                        ),
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
            ) {
                if (collections.isNotEmpty()) {
                    VkLoadedList(
                        collections = collections,
                        enabled = !reading,
                        onDiscard = { collection ->
                            val remaining = collections.filterNot { it.id == collection.id }
                            collections = remaining
                            if (remaining.isEmpty()) {
                                boundViewer = null
                                if (error is VkWebError.Viewer) error = null
                            }
                        },
                    )
                }
                if (reading) {
                    LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }
                val libraryFailure = (error as? VkWebError.Library)?.failure
                val errorFailure = (error as? VkWebError.Read)?.failure
                val viewerConflict = (error as? VkWebError.Viewer)?.conflict
                val statusText =
                    when {
                        reading -> {
                            pluralStringResource(Res.plurals.vk_web_reading, progress, progress)
                        }

                        libraryFailure != null -> {
                            when (libraryFailure) {
                                VkLibraryFailure.Unavailable -> {
                                    stringResource(Res.string.vk_web_library_error_unavailable)
                                }

                                VkLibraryFailure.Empty -> {
                                    stringResource(Res.string.vk_web_library_error_empty)
                                }

                                VkLibraryFailure.Incomplete -> {
                                    stringResource(Res.string.vk_web_library_error_incomplete)
                                }

                                VkLibraryFailure.Limit -> {
                                    stringResource(Res.string.vk_web_library_error_limit)
                                }
                            }
                        }

                        viewerConflict == VkViewerConflict.Different -> {
                            stringResource(Res.string.vk_web_error_viewer_mismatch)
                        }

                        viewerConflict == VkViewerConflict.Unverified -> {
                            stringResource(Res.string.vk_web_error_viewer_unverified)
                        }

                        error == VkWebError.Limit -> {
                            stringResource(Res.string.vk_web_too_many, PlaylistImportManager.MAX_PLAYLIST_TRACKS)
                        }

                        errorFailure == VkWebReadFailure.NoRows -> {
                            stringResource(Res.string.vk_web_error_no_rows)
                        }

                        errorFailure == VkWebReadFailure.UnsupportedRoute -> {
                            stringResource(Res.string.vk_web_error_unsupported)
                        }

                        errorFailure == VkWebReadFailure.BrowserUnavailable -> {
                            stringResource(Res.string.vk_web_error_browser)
                        }

                        errorFailure == VkWebReadFailure.InvalidResponse -> {
                            stringResource(Res.string.vk_web_error_invalid)
                        }

                        errorFailure == VkWebReadFailure.ListChanged || errorFailure == VkWebReadFailure.ListScrolled -> {
                            if (progress > 0) {
                                pluralStringResource(Res.plurals.vk_web_error_list_changed_count, progress, progress)
                            } else {
                                stringResource(Res.string.vk_web_error_list_changed)
                            }
                        }

                        errorFailure == VkWebReadFailure.TooLong -> {
                            stringResource(Res.string.vk_web_error_too_long)
                        }

                        error == VkWebError.Unknown -> {
                            stringResource(Res.string.vk_web_error)
                        }

                        collections.isNotEmpty() -> {
                            stringResource(Res.string.vk_web_check_hint)
                        }

                        else -> {
                            stringResource(Res.string.vk_web_hint)
                        }
                    }
                val statusIsError = error != null && !reading
                Text(
                    statusText,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
                ) {
                    when {
                        reading -> {
                            OutlinedButton(onClick = { readJob?.cancel() }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(Res.string.cancel))
                            }
                        }

                        error != null -> {
                            if (collections.isNotEmpty()) {
                                OutlinedButton(onClick = { onLoaded(collections) }, shapes = ButtonDefaults.shapes()) {
                                    Text(stringResource(Res.string.vk_web_continue))
                                }
                            }
                            if (lastAction == VkReadAction.Library) {
                                OutlinedButton(
                                    onClick = { readCollection(VkReadAction.OpenList) },
                                    shapes = ButtonDefaults.shapes(),
                                ) {
                                    Text(stringResource(Res.string.vk_web_read_list))
                                }
                                Button(onClick = { readCollection(VkReadAction.Library) }, shapes = ButtonDefaults.shapes()) {
                                    Text(stringResource(Res.string.vk_web_get_tracks))
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { readCollection(VkReadAction.Library) },
                                    shapes = ButtonDefaults.shapes(),
                                ) {
                                    Text(stringResource(Res.string.vk_web_get_tracks))
                                }
                                Button(onClick = { readCollection(VkReadAction.OpenList) }, shapes = ButtonDefaults.shapes()) {
                                    Text(stringResource(Res.string.vk_web_read_list))
                                }
                            }
                        }

                        collections.isEmpty() -> {
                            OutlinedButton(
                                onClick = { readCollection(VkReadAction.OpenList) },
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(stringResource(Res.string.vk_web_read_list))
                            }
                            Button(onClick = { readCollection(VkReadAction.Library) }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(Res.string.vk_web_get_tracks))
                            }
                        }

                        else -> {
                            if (collections.none { it.isLibrary }) {
                                OutlinedButton(
                                    onClick = { readCollection(VkReadAction.Library) },
                                    shapes = ButtonDefaults.shapes(),
                                ) {
                                    Text(stringResource(Res.string.vk_web_get_tracks))
                                }
                            }
                            OutlinedButton(
                                onClick = { readCollection(VkReadAction.OpenList) },
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(stringResource(Res.string.vk_web_read_list))
                            }
                            Button(onClick = { onLoaded(collections) }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(Res.string.vk_web_continue))
                            }
                        }
                    }
                }
            }
        }
    }
}

private suspend fun readVkViewer(evaluate: suspend (String) -> String): String? =
    try {
        parseVkViewerId(evaluate(VK_VIEWER_SCRIPT))
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }

private fun normalizeVkViewerId(raw: String): String? {
    val value = raw.trim()
    if (!vkViewerPattern.matches(value)) return null
    val number = value.toLongOrNull() ?: return null
    if (number > MAX_VK_VIEWER_ID) return null
    return number.toString()
}

private fun parseVkViewerId(raw: String): String? {
    val text = raw.trim()
    if (text.isEmpty() || text.length > MAX_VK_VIEWER_RESULT_CHARS) return null
    val element =
        try {
            Json.parseToJsonElement(text)
        } catch (_: Exception) {
            return null
        }
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val id = primitive.longOrNull ?: return null
    if (id <= 0L || id > MAX_VK_VIEWER_ID) return null
    return id.toString()
}

private const val MAX_VK_VIEWER_ID = 9_007_199_254_740_991L
private const val MAX_VK_VIEWER_RESULT_CHARS = 32
private val vkViewerPattern = Regex("^[1-9][0-9]{0,15}$")

private const val VK_VIEWER_SCRIPT =
    """
(function () {
  try {
    var l = window && window.location;
    if (!l || l.protocol !== "https:" || l.username !== "" || l.password !== "") return null;
    if (l.port !== "" && l.port !== "443") return null;
    var h = String(l.hostname || "").toLowerCase();
    if (h !== "vk.com" && h !== "www.vk.com" && h !== "m.vk.com" &&
        h !== "vk.ru" && h !== "www.vk.ru" && h !== "m.vk.ru") return null;
    var p = String(l.pathname || "");
    var playlist = /^\/music\/playlist\/([^/]+)\/?${'$'}/.exec(p);
    if (playlist) {
      if (!/^-?\d+_\d+(?:_[A-Za-z0-9_-]+)?${'$'}/.test(playlist[1])) return null;
    } else if (p === "/music/playlist" || p === "/music/playlist/") {
      return null;
    } else if (!/^\/audio\/?${'$'}/.test(p) &&
               !/^\/audios(?:-?\d+)?\/?${'$'}/.test(p) &&
               !/^\/music\/?${'$'}/.test(p) &&
               !/^\/music\/[A-Za-z0-9_-]+(?:\/[A-Za-z0-9_-]+)*\/?${'$'}/.test(p)) {
      return null;
    }
    var raw = window.vk && window.vk.id;
    var id = null;
    if (typeof raw === "number") {
      id = raw;
    } else if (typeof raw === "string" && /^[1-9][0-9]{0,15}${'$'}/.test(raw)) {
      id = Number(raw);
    }
    if (id === null || !isFinite(id) || Math.floor(id) !== id || id <= 0 || id > 9007199254740991) return null;
    if (typeof raw === "string" && String(id) !== raw) return null;
    return id;
  } catch (e) {
    return null;
  }
})()
"""

@Composable
private fun VkLoadedList(
    collections: List<VkCollection>,
    enabled: Boolean,
    onDiscard: (VkCollection) -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(max = 120.dp)
                .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        collections.forEach { collection ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        collection.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        pluralStringResource(Res.plurals.n_track, collection.tracks.size, collection.tracks.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = { onDiscard(collection) },
                    enabled = enabled,
                    shapes = IconButtonDefaults.shapes(),
                ) {
                    Icon(
                        MetrolistIcons.Outlined.Close,
                        contentDescription = stringResource(Res.string.vk_web_discard),
                    )
                }
            }
        }
    }
}
