@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.metrolist.shared.vkimport

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.back
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.clear_selection
import com.metrolist.shared.generated.resources.close
import com.metrolist.shared.generated.resources.import_error_no_library_matches
import com.metrolist.shared.generated.resources.import_provider_vk
import com.metrolist.shared.generated.resources.import_provider_vk_desc
import com.metrolist.shared.generated.resources.import_status_completed
import com.metrolist.shared.generated.resources.import_status_failed
import com.metrolist.shared.generated.resources.import_status_matching_tracks_short
import com.metrolist.shared.generated.resources.import_status_saving_tracks
import com.metrolist.shared.generated.resources.import_status_search_paused
import com.metrolist.shared.generated.resources.library
import com.metrolist.shared.generated.resources.n_selected
import com.metrolist.shared.generated.resources.n_track
import com.metrolist.shared.generated.resources.playlists
import com.metrolist.shared.generated.resources.retry
import com.metrolist.shared.generated.resources.select_all
import com.metrolist.shared.generated.resources.spotify_playlist_count
import com.metrolist.shared.generated.resources.tracks
import com.metrolist.shared.generated.resources.vk_analyze_cancelled
import com.metrolist.shared.generated.resources.vk_analyze_eta
import com.metrolist.shared.generated.resources.vk_analyze_failed
import com.metrolist.shared.generated.resources.vk_analyze_partial
import com.metrolist.shared.generated.resources.vk_analyze_paused_for
import com.metrolist.shared.generated.resources.vk_analyze_restored
import com.metrolist.shared.generated.resources.vk_analyze_waiting
import com.metrolist.shared.generated.resources.vk_analyzing
import com.metrolist.shared.generated.resources.vk_check_hint
import com.metrolist.shared.generated.resources.vk_check_tracks
import com.metrolist.shared.generated.resources.vk_choose_archive
import com.metrolist.shared.generated.resources.vk_choose_mode
import com.metrolist.shared.generated.resources.vk_combined_playlist_name
import com.metrolist.shared.generated.resources.vk_data_protection_url
import com.metrolist.shared.generated.resources.vk_error_archive
import com.metrolist.shared.generated.resources.vk_export_how
import com.metrolist.shared.generated.resources.vk_export_local_note
import com.metrolist.shared.generated.resources.vk_export_title
import com.metrolist.shared.generated.resources.vk_library_name
import com.metrolist.shared.generated.resources.vk_mode_all_desc
import com.metrolist.shared.generated.resources.vk_mode_all_title
import com.metrolist.shared.generated.resources.vk_mode_individual_desc
import com.metrolist.shared.generated.resources.vk_mode_individual_title
import com.metrolist.shared.generated.resources.vk_open_data_protection
import com.metrolist.shared.generated.resources.vk_reading_archive
import com.metrolist.shared.generated.resources.vk_review_ambiguous
import com.metrolist.shared.generated.resources.vk_review_ambiguous_hint
import com.metrolist.shared.generated.resources.vk_review_exact
import com.metrolist.shared.generated.resources.vk_review_failed
import com.metrolist.shared.generated.resources.vk_review_missing
import com.metrolist.shared.generated.resources.vk_review_title
import com.metrolist.shared.generated.resources.vk_save_failed
import com.metrolist.shared.generated.resources.vk_save_partial
import com.metrolist.shared.generated.resources.vk_save_tracks
import com.metrolist.shared.generated.resources.vk_saving
import com.metrolist.shared.generated.resources.vk_sign_in_required
import com.metrolist.shared.generated.resources.vk_skip_track
import com.metrolist.shared.generated.resources.vk_stopping
import com.metrolist.shared.generated.resources.vk_web_open_desc
import com.metrolist.shared.generated.resources.vk_web_open_title
import com.metrolist.shared.generated.resources.vk_web_sign_in
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playlistimport.PlaylistImportManager
import com.metrolist.shared.playlistimport.PlaylistImportManager.CsvTrack
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.navigation.NavigationBackHandler
import com.metrolist.shared.utils.formatDuration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private enum class VkStep { Start, Choose, Review, Result }

private enum class VkMode { Combined, Individual }

private enum class VkTask { Reading, Analyzing, Saving }

private data class VkProgress(
    val done: Int = 0,
    val total: Int = 0,
)

private const val VK_STALL_THRESHOLD_MS = 15_000L
private const val VK_ETA_MIN_FRESH_TRACKS = 5
private const val VK_ETA_MIN_ACTIVE_MS = 3_000L

private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

private data class VkAnalyzeSnapshot(
    val done: Int = 0,
    val total: Int = 0,
    val restored: Int = 0,
    val paused: Boolean = false,
    val pausedSinceMs: Long? = null,
    val lastClockMs: Long = 0L,
    val activeMs: Long = 0L,
    val lastFreshActiveMs: Long? = null,
    val windowStartActiveMs: Long? = null,
    val windowStartFresh: Int = 0,
    val freshDone: Int = 0,
) {
    val checked: Int
        get() {
            val value = maxOf(done, restored)
            return if (total > 0) value.coerceAtMost(total) else value
        }

    fun liveActiveMs(nowMs: Long): Long = activeMs + if (!paused) (nowMs - lastClockMs).coerceAtLeast(0L) else 0L

    fun liveWaitMs(nowMs: Long): Long = (liveActiveMs(nowMs) - (lastFreshActiveMs ?: 0L)).coerceAtLeast(0L)

    fun pausedElapsedMs(nowMs: Long): Long? = if (paused) pausedSinceMs?.let { (nowMs - it).coerceAtLeast(0L) } else null

    fun stalled(nowMs: Long): Boolean = !paused && checked < total && liveWaitMs(nowMs) >= VK_STALL_THRESHOLD_MS

    fun etaRemainingMs(nowMs: Long): Long? {
        if (paused || stalled(nowMs) || total <= 0 || checked >= total) return null
        val windowStart = windowStartActiveMs ?: return null
        val fresh = freshDone - windowStartFresh
        if (fresh < VK_ETA_MIN_FRESH_TRACKS) return null
        val active = liveActiveMs(nowMs) - windowStart
        if (active < VK_ETA_MIN_ACTIVE_MS) return null
        val remaining = total - checked
        val estimate = (remaining.toDouble() * active.toDouble() / fresh.toDouble()).toLong()
        return estimate.coerceAtLeast(1_000L)
    }
}

private class VkAnalyzeTracker(
    initialTotal: Int = 0,
) {
    private val lock = Any()
    private val startedAtMs = monotonicNowMs()
    private val _state = MutableStateFlow(VkAnalyzeSnapshot(total = initialTotal.coerceAtLeast(0), lastClockMs = startedAtMs))
    val state: StateFlow<VkAnalyzeSnapshot> = _state

    private var done = 0
    private var total = initialTotal.coerceAtLeast(0)
    private var restored = 0
    private var freshDone = 0
    private var paused = false
    private var pausedSinceMs: Long? = null
    private var lastClockMs = startedAtMs
    private var activeMs = 0L
    private var lastFreshActiveMs: Long? = null
    private var windowStartActiveMs: Long? = null
    private var windowStartFresh = 0

    fun progress(): VkProgress {
        val snapshot = _state.value
        return VkProgress(done = snapshot.checked, total = snapshot.total)
    }

    fun onRestored(count: Int) {
        synchronized(lock) {
            advance(monotonicNowMs())
            val restoredCount = count.coerceAtLeast(0)
            if (restoredCount > restored) {
                restored = restoredCount
                val nextFresh = (maxOf(done, restored) - restored).coerceAtLeast(0)
                if (nextFresh != freshDone) {
                    freshDone = nextFresh
                    windowStartActiveMs = if (freshDone > 0) activeMs else null
                    windowStartFresh = freshDone
                    lastFreshActiveMs = if (freshDone > 0) activeMs else null
                }
            }
            publish()
        }
    }

    fun onSearchPaused(pausedValue: Boolean) {
        synchronized(lock) {
            if (paused == pausedValue) return
            val now = monotonicNowMs()
            advance(now)
            paused = pausedValue
            pausedSinceMs = if (pausedValue) now else null
            lastClockMs = now
            publish()
        }
    }

    fun onProgress(
        doneValue: Int,
        totalValue: Int,
    ) {
        synchronized(lock) {
            advance(monotonicNowMs())
            if (totalValue > 0) total = maxOf(total, totalValue)
            done =
                if (total > 0) {
                    doneValue.coerceIn(0, total)
                } else {
                    doneValue.coerceAtLeast(0)
                }
            val nextFresh = (maxOf(done, restored) - restored).coerceAtLeast(0)
            if (nextFresh > freshDone) {
                freshDone = nextFresh
                val previous = lastFreshActiveMs
                if (previous == null || activeMs - previous >= VK_STALL_THRESHOLD_MS) {
                    windowStartActiveMs = activeMs
                    windowStartFresh = freshDone
                }
                lastFreshActiveMs = activeMs
            } else if (nextFresh < freshDone) {
                freshDone = nextFresh
                windowStartActiveMs = null
                windowStartFresh = freshDone
                lastFreshActiveMs = null
            }
            publish()
        }
    }

    private fun advance(now: Long) {
        if (!paused) activeMs += (now - lastClockMs).coerceAtLeast(0L)
        lastClockMs = now
    }

    private fun publish() {
        _state.value =
            VkAnalyzeSnapshot(
                done = done,
                total = total,
                restored = restored,
                paused = paused,
                pausedSinceMs = pausedSinceMs,
                lastClockMs = lastClockMs,
                activeMs = activeMs,
                lastFreshActiveMs = lastFreshActiveMs,
                windowStartActiveMs = windowStartActiveMs,
                windowStartFresh = windowStartFresh,
                freshDone = freshDone,
            )
    }
}

private sealed interface VkFailure {
    data object Archive : VkFailure

    data class Analyze(
        val progress: VkProgress,
    ) : VkFailure

    data class Save(
        val progress: VkProgress,
    ) : VkFailure
}

@Composable
fun VkImportContent(
    manager: PlaylistImportManager,
    desktop: Boolean,
    signedIn: Boolean,
    readArchive: suspend (libraryName: String) -> List<VkCollection>?,
    onDismiss: () -> Unit,
    onImported: () -> Unit,
    signIn: @Composable (onLoaded: (List<VkCollection>) -> Unit, onBack: () -> Unit) -> Unit,
    runTask: suspend (
        saving: Boolean,
        operation: suspend (progress: (Int, Int) -> Unit) -> Unit,
    ) -> Unit = { _, operation -> operation { _, _ -> } },
) {
    val transfer = remember(manager) { VkTransfer(manager) }
    val scope = rememberCoroutineScope()
    val libraryName = stringResource(Res.string.vk_library_name)
    val combinedName = stringResource(Res.string.vk_combined_playlist_name)

    var step by remember { mutableStateOf(VkStep.Start) }
    var signingIn by remember { mutableStateOf(false) }
    var collections by remember { mutableStateOf<List<VkCollection>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var mode by remember { mutableStateOf(VkMode.Combined) }
    var review by remember { mutableStateOf<VkReview?>(null) }
    var choices by remember { mutableStateOf<Map<CsvTrack, SongItem>>(emptyMap()) }
    var result by remember { mutableStateOf<VkResult?>(null) }
    var busy by remember { mutableStateOf<VkTask?>(null) }
    var failure by remember { mutableStateOf<VkFailure?>(null) }
    var cancelling by remember { mutableStateOf(false) }
    var analyzeStopped by remember { mutableStateOf(false) }
    var analyzeTracker by remember { mutableStateOf(VkAnalyzeTracker()) }
    val analyzeState by analyzeTracker.state.collectAsState()
    val progressState = remember { MutableStateFlow(VkProgress()) }
    val progress by progressState.collectAsState()
    val activeJob = remember { AtomicReference<Job?>(null) }
    val cancelRequested = remember { AtomicBoolean(false) }

    val uniqueTrackCount = remember(collections) { collections.flatMapTo(hashSetOf()) { it.tracks }.size }
    val selectedUniqueTrackCount =
        remember(collections, selectedIds) {
            collections.filter { it.id in selectedIds }.flatMapTo(hashSetOf()) { it.tracks }.size
        }
    val selectedCollections =
        if (mode == VkMode.Combined) collections else collections.filter { it.id in selectedIds }
    val selectedTrackCount = if (mode == VkMode.Combined) uniqueTrackCount else selectedUniqueTrackCount
    val saveCount = (review?.exact ?: 0) + choices.size

    fun cancelTask() {
        if (busy == null) return
        cancelling = true
        cancelRequested.set(true)
        activeJob.get()?.cancel()
    }

    fun resetToStart() {
        step = VkStep.Start
        collections = emptyList()
        selectedIds = emptySet()
        mode = VkMode.Combined
        review = null
        choices = emptyMap()
        result = null
        failure = null
        cancelling = false
        analyzeStopped = false
        analyzeTracker = VkAnalyzeTracker()
        progressState.value = VkProgress()
    }

    fun applyCollections(loaded: List<VkCollection>): Boolean {
        val usable = loaded.filter { it.tracks.isNotEmpty() }
        if (usable.isEmpty()) return false
        collections = usable
        selectedIds = usable.mapTo(linkedSetOf()) { it.id }
        mode = VkMode.Combined
        review = null
        choices = emptyMap()
        failure = null
        cancelling = false
        analyzeStopped = false
        step = VkStep.Choose
        return true
    }

    fun chooseArchive() {
        if (busy != null || !signedIn) return
        failure = null
        cancelling = false
        analyzeStopped = false
        busy = VkTask.Reading
        progressState.value = VkProgress()
        scope.launch {
            try {
                val loaded = readArchive(libraryName)
                if (loaded == null) {
                    busy = null
                    return@launch
                }
                currentCoroutineContext().ensureActive()
                if (!applyCollections(loaded)) {
                    busy = null
                    failure = VkFailure.Archive
                    return@launch
                }
                busy = null
            } catch (error: CancellationException) {
                busy = null
                cancelling = false
                if (!currentCoroutineContext().isActive) throw error
            } catch (_: Exception) {
                busy = null
                cancelling = false
                failure = VkFailure.Archive
            }
        }
    }

    fun analyzeSelected() {
        if (busy != null || !signedIn) return
        val targets = selectedCollections
        if (targets.isEmpty() || targets.sumOf { it.tracks.size } == 0) return
        val targetName = if (mode == VkMode.Combined) combinedName else null
        val tracker = VkAnalyzeTracker(initialTotal = targets.flatMapTo(hashSetOf()) { it.tracks }.size)
        analyzeTracker = tracker
        failure = null
        analyzeStopped = false
        cancelling = false
        cancelRequested.set(false)
        busy = VkTask.Analyzing
        progressState.value = VkProgress()
        scope.launch {
            val holder = AtomicReference<VkReview?>()
            try {
                runTask(false) { notify ->
                    coroutineScope {
                        if (cancelRequested.get()) return@coroutineScope
                        val job =
                            launch {
                                val analyzed =
                                    transfer.analyze(
                                        collections = targets,
                                        combinedName = targetName,
                                        onSearchPaused = { paused -> tracker.onSearchPaused(paused) },
                                        onRestored = { count -> tracker.onRestored(count) },
                                    ) { done, total ->
                                        tracker.onProgress(done, total)
                                        notify(done, total)
                                    }
                                holder.set(analyzed)
                            }
                        activeJob.set(job)
                        if (cancelRequested.get()) job.cancel()
                        try {
                            job.join()
                        } finally {
                            activeJob.compareAndSet(job, null)
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                activeJob.set(null)
                val analyzed = holder.get()
                busy = null
                cancelling = false
                if (cancelRequested.get()) {
                    failure = null
                    analyzeStopped = true
                    step = VkStep.Choose
                } else if (analyzed == null) {
                    failure = VkFailure.Analyze(tracker.progress())
                } else {
                    review = analyzed
                    choices = emptyMap()
                    failure = null
                    analyzeStopped = false
                    step = VkStep.Review
                }
            } catch (error: CancellationException) {
                activeJob.set(null)
                busy = null
                cancelling = false
                if (!currentCoroutineContext().isActive) throw error
                failure = VkFailure.Analyze(tracker.progress())
            } catch (_: Exception) {
                activeJob.set(null)
                busy = null
                cancelling = false
                failure = VkFailure.Analyze(tracker.progress())
            }
        }
    }

    fun saveReviewed() {
        val currentReview = review ?: return
        if (busy != null || !signedIn) return
        failure = null
        cancelling = false
        cancelRequested.set(false)
        busy = VkTask.Saving
        progressState.value = VkProgress()
        val selectedChoices = choices
        scope.launch {
            val holder = AtomicReference<VkResult?>()
            try {
                runTask(true) { notify ->
                    coroutineScope {
                        if (cancelRequested.get()) return@coroutineScope
                        val job =
                            launch {
                                val saved =
                                    transfer.save(currentReview, selectedChoices) { done, total ->
                                        progressState.value = VkProgress(done, total)
                                        notify(done, total)
                                    }
                                holder.set(saved)
                            }
                        activeJob.set(job)
                        if (cancelRequested.get()) job.cancel()
                        try {
                            job.join()
                        } finally {
                            activeJob.compareAndSet(job, null)
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                activeJob.set(null)
                val saved = holder.get()
                busy = null
                cancelling = false
                if (cancelRequested.get() || saved == null) {
                    failure = VkFailure.Save(progressState.value)
                } else {
                    result = saved
                    failure = null
                    step = VkStep.Result
                    onImported()
                }
            } catch (error: CancellationException) {
                activeJob.set(null)
                busy = null
                cancelling = false
                if (!currentCoroutineContext().isActive) throw error
                failure = VkFailure.Save(progressState.value)
            } catch (_: Exception) {
                activeJob.set(null)
                busy = null
                cancelling = false
                failure = VkFailure.Save(progressState.value)
            }
        }
    }

    fun handleBack() {
        if (busy != null) return
        when (val activeFailure = failure) {
            VkFailure.Archive -> {
                onDismiss()
            }

            is VkFailure.Save -> {
                onDismiss()
            }

            is VkFailure.Analyze -> {
                failure = null
                analyzeStopped = false
                step = VkStep.Choose
            }

            null -> {
                when (step) {
                    VkStep.Start, VkStep.Result -> {
                        onDismiss()
                    }

                    VkStep.Choose -> {
                        resetToStart()
                    }

                    VkStep.Review -> {
                        failure = null
                        analyzeStopped = false
                        step = VkStep.Choose
                        review = null
                        choices = emptyMap()
                    }
                }
            }
        }
    }

    if (signingIn) {
        signIn(
            { loaded ->
                signingIn = false
                applyCollections(loaded)
            },
            { signingIn = false },
        )
        return
    }

    NavigationBackHandler(enabled = true) { handleBack() }

    val activeTask = busy
    val activeFailure = failure
    val activeReview = review
    val activeResult = result
    val footerHint =
        when {
            activeTask != null || activeFailure != null || step == VkStep.Start || step == VkStep.Result -> null
            !signedIn -> stringResource(Res.string.vk_sign_in_required)
            step == VkStep.Choose && analyzeStopped -> stringResource(Res.string.vk_analyze_cancelled)
            step == VkStep.Choose -> stringResource(Res.string.vk_check_hint)
            saveCount == 0 && activeReview?.ambiguous?.isNotEmpty() == true -> stringResource(Res.string.vk_review_ambiguous_hint)
            saveCount == 0 -> stringResource(Res.string.import_error_no_library_matches)
            else -> pluralStringResource(Res.plurals.n_selected, saveCount, saveCount)
        }
    val footerHintIsError = activeTask == null && activeFailure == null && (!signedIn || (step == VkStep.Review && saveCount == 0))

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize()) {
            VkHeader(
                desktop = desktop,
                showBack = activeFailure == null && (step == VkStep.Choose || step == VkStep.Review),
                enabled = activeTask == null,
                onBack = { handleBack() },
                onClose = { if (activeTask == null) onDismiss() },
            )
            HorizontalDivider()
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when {
                    activeTask != null -> {
                        VkBusyContent(
                            task = activeTask,
                            progress = progress,
                            analyze = analyzeState,
                            cancelling = cancelling,
                            desktop = desktop,
                            onCancel =
                                if (activeTask == VkTask.Reading) {
                                    null
                                } else {
                                    { cancelTask() }
                                },
                        )
                    }

                    activeFailure != null -> {
                        VkFailureContent(activeFailure, desktop)
                    }

                    step == VkStep.Start -> {
                        VkStartContent(
                            desktop = desktop,
                            signedIn = signedIn,
                            onChooseArchive = { chooseArchive() },
                        )
                    }

                    step == VkStep.Choose -> {
                        VkChooseContent(
                            desktop = desktop,
                            signedIn = signedIn,
                            collections = collections,
                            selectedIds = selectedIds,
                            onSelectedIdsChange = { selectedIds = it },
                            mode = mode,
                            onModeChange = { mode = it },
                            combinedName = combinedName,
                            uniqueTrackCount = uniqueTrackCount,
                        )
                    }

                    step == VkStep.Review && activeReview != null -> {
                        VkReviewContent(
                            desktop = desktop,
                            signedIn = signedIn,
                            review = activeReview,
                            choices = choices,
                            onChoice = { track, song ->
                                choices = if (song == null) choices - track else choices + (track to song)
                            },
                        )
                    }

                    else -> {
                        activeResult?.let { VkResultContent(it, desktop) }
                    }
                }
            }
            if (activeTask == null) {
                HorizontalDivider()
                VkFooter(desktop, hint = footerHint, hintError = footerHintIsError) {
                    when {
                        activeFailure != null -> {
                            when (activeFailure) {
                                VkFailure.Archive -> {
                                    TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                                        Text(stringResource(Res.string.close))
                                    }
                                    Button(
                                        onClick = { chooseArchive() },
                                        enabled = signedIn,
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text(stringResource(Res.string.vk_choose_archive))
                                    }
                                }

                                is VkFailure.Analyze -> {
                                    TextButton(
                                        onClick = {
                                            failure = null
                                            step = VkStep.Choose
                                        },
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text(stringResource(Res.string.back))
                                    }
                                    Button(
                                        onClick = { analyzeSelected() },
                                        enabled = signedIn,
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text(stringResource(Res.string.retry))
                                    }
                                }

                                is VkFailure.Save -> {
                                    TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                                        Text(stringResource(Res.string.close))
                                    }
                                    Button(
                                        onClick = { saveReviewed() },
                                        enabled = signedIn,
                                        shapes = ButtonDefaults.shapes(),
                                    ) {
                                        Text(stringResource(Res.string.retry))
                                    }
                                }
                            }
                        }

                        step == VkStep.Start -> {
                            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(Res.string.close))
                            }
                            Button(
                                onClick = { signingIn = true },
                                enabled = signedIn,
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(stringResource(Res.string.vk_web_sign_in))
                            }
                        }

                        step == VkStep.Choose -> {
                            TextButton(onClick = { resetToStart() }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(Res.string.back))
                            }
                            Button(
                                onClick = { analyzeSelected() },
                                enabled = signedIn && selectedTrackCount > 0,
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(pluralStringResource(Res.plurals.vk_check_tracks, selectedTrackCount, selectedTrackCount))
                            }
                        }

                        step == VkStep.Review -> {
                            TextButton(
                                onClick = {
                                    failure = null
                                    step = VkStep.Choose
                                    review = null
                                    choices = emptyMap()
                                },
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(stringResource(Res.string.back))
                            }
                            Button(
                                onClick = { saveReviewed() },
                                enabled = signedIn && saveCount > 0,
                                shapes = ButtonDefaults.shapes(),
                            ) {
                                Text(stringResource(Res.string.vk_save_tracks))
                            }
                        }

                        else -> {
                            Button(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(Res.string.close))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VkHeader(
    desktop: Boolean,
    showBack: Boolean,
    enabled: Boolean,
    onBack: () -> Unit,
    onClose: () -> Unit,
) {
    val horizontalPadding = if (desktop) 32.dp else 16.dp
    val verticalPadding = if (desktop) 18.dp else 12.dp
    val iconSize = if (desktop) 44.dp else 38.dp
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showBack) {
            IconButton(onClick = onBack, enabled = enabled, shapes = IconButtonDefaults.shapes()) {
                Icon(
                    MetrolistIcons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(Res.string.back),
                )
            }
        }
        Surface(
            modifier = Modifier.size(iconSize),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    MetrolistIcons.Filled.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(if (desktop) 24.dp else 20.dp),
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(Res.string.import_provider_vk),
                style = if (desktop) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                stringResource(Res.string.import_provider_vk_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onClose, enabled = enabled, shapes = IconButtonDefaults.shapes()) {
            Icon(
                MetrolistIcons.Outlined.Close,
                contentDescription = stringResource(Res.string.close),
            )
        }
    }
}

@Composable
private fun VkFooter(
    desktop: Boolean,
    hint: String?,
    hintError: Boolean,
    actions: @Composable RowScope.() -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        if (desktop) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (hint != null) {
                    Text(
                        hint,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hintError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = actions,
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (hint != null) {
                    Text(
                        hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hintError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    content = actions,
                )
            }
        }
    }
}

@Composable
private fun VkStartContent(
    desktop: Boolean,
    signedIn: Boolean,
    onChooseArchive: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val url = stringResource(Res.string.vk_data_protection_url)
    val horizontalPadding = if (desktop) 32.dp else 20.dp
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier =
                Modifier
                    .widthIn(max = 760.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = horizontalPadding, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!signedIn) VkSignInCard()
            VkInfoCard(
                icon = MetrolistIcons.AutoMirrored.Filled.Login,
                title = stringResource(Res.string.vk_web_open_title),
                body = stringResource(Res.string.vk_web_open_desc),
            )
            VkInfoCard(
                icon = MetrolistIcons.Outlined.Description,
                title = stringResource(Res.string.vk_export_title),
                body = stringResource(Res.string.vk_export_how, url),
                action = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(
                            onClick = onChooseArchive,
                            enabled = signedIn,
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text(stringResource(Res.string.vk_choose_archive))
                        }
                        TextButton(
                            onClick = { val _ = runCatching { uriHandler.openUri(url) } },
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Icon(
                                MetrolistIcons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(Res.string.vk_open_data_protection))
                        }
                    }
                },
            )
            VkInfoCard(
                icon = MetrolistIcons.Outlined.Security,
                body = stringResource(Res.string.vk_export_local_note),
            )
        }
    }
}

@Composable
private fun VkInfoCard(
    icon: ImageVector,
    body: String,
    modifier: Modifier = Modifier,
    title: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (title != null) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Text(
                    body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                action?.invoke()
            }
        }
    }
}

@Composable
private fun VkSignInCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                MetrolistIcons.Filled.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(20.dp),
            )
            Text(
                stringResource(Res.string.vk_sign_in_required),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Composable
private fun VkChooseContent(
    desktop: Boolean,
    signedIn: Boolean,
    collections: List<VkCollection>,
    selectedIds: Set<String>,
    onSelectedIdsChange: (Set<String>) -> Unit,
    mode: VkMode,
    onModeChange: (VkMode) -> Unit,
    combinedName: String,
    uniqueTrackCount: Int,
) {
    val allSelected = collections.isNotEmpty() && collections.all { it.id in selectedIds }
    val selectedCount = collections.count { it.id in selectedIds }
    val allTitle = stringResource(Res.string.vk_mode_all_title)
    val allDescription = pluralStringResource(Res.plurals.vk_mode_all_desc, uniqueTrackCount, uniqueTrackCount, combinedName)
    val individualTitle = stringResource(Res.string.vk_mode_individual_title)
    val individualDescription = stringResource(Res.string.vk_mode_individual_desc)
    val horizontalPadding = if (desktop) 32.dp else 20.dp
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!signedIn) item { VkSignInCard() }
        item { VkArchiveSummary(uniqueTrackCount, collections.size) }
        item {
            Text(
                stringResource(Res.string.vk_choose_mode),
                modifier = Modifier.padding(top = 4.dp).semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        item {
            if (desktop) {
                Row(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    VkModeCard(
                        selected = mode == VkMode.Combined,
                        title = allTitle,
                        description = allDescription,
                        icon = MetrolistIcons.Filled.MusicNote,
                        onClick = { onModeChange(VkMode.Combined) },
                        modifier = Modifier.weight(1f),
                    )
                    VkModeCard(
                        selected = mode == VkMode.Individual,
                        title = individualTitle,
                        description = individualDescription,
                        icon = MetrolistIcons.AutoMirrored.Filled.QueueMusic,
                        onClick = { onModeChange(VkMode.Individual) },
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    VkModeCard(
                        selected = mode == VkMode.Combined,
                        title = allTitle,
                        description = allDescription,
                        icon = MetrolistIcons.Filled.MusicNote,
                        onClick = { onModeChange(VkMode.Combined) },
                    )
                    VkModeCard(
                        selected = mode == VkMode.Individual,
                        title = individualTitle,
                        description = individualDescription,
                        icon = MetrolistIcons.AutoMirrored.Filled.QueueMusic,
                        onClick = { onModeChange(VkMode.Individual) },
                    )
                }
            }
        }
        if (mode == VkMode.Combined) {
            item { VkCombinedTarget(combinedName, uniqueTrackCount) }
        } else {
            item {
                VkPlaylistSelectionHeader(
                    selectedCount = selectedCount,
                    allSelected = allSelected,
                    onSelectAll = { onSelectedIdsChange(collections.mapTo(linkedSetOf()) { it.id }) },
                    onClear = { onSelectedIdsChange(emptySet()) },
                )
            }
            items(collections) { collection ->
                VkPlaylistRow(
                    collection = collection,
                    selected = collection.id in selectedIds,
                    onToggle = {
                        onSelectedIdsChange(
                            if (collection.id in selectedIds) {
                                selectedIds - collection.id
                            } else {
                                selectedIds + collection.id
                            },
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun VkArchiveSummary(
    trackCount: Int,
    playlistCount: Int,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        MetrolistIcons.Filled.LibraryMusic,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    pluralStringResource(Res.plurals.n_track, trackCount, trackCount),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    pluralStringResource(Res.plurals.spotify_playlist_count, playlistCount, playlistCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun VkModeCard(
    selected: Boolean,
    title: String,
    description: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(20.dp)
    Surface(
        modifier = modifier.fillMaxWidth().clip(shape).selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            icon,
                            contentDescription = null,
                            tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Text(
                    title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (selected) {
                    Icon(
                        MetrolistIcons.Filled.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color =
                    if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
        }
    }
}

@Composable
private fun VkCombinedTarget(
    name: String,
    trackCount: Int,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        MetrolistIcons.AutoMirrored.Filled.PlaylistAdd,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    pluralStringResource(Res.plurals.n_track, trackCount, trackCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun VkPlaylistSelectionHeader(
    selectedCount: Int,
    allSelected: Boolean,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(Res.string.playlists),
                modifier = Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                pluralStringResource(Res.plurals.n_selected, selectedCount, selectedCount),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = onSelectAll, enabled = !allSelected, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(Res.string.select_all))
            }
            TextButton(onClick = onClear, enabled = selectedCount > 0, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(Res.string.clear_selection))
            }
        }
    }
}

@Composable
private fun VkPlaylistRow(
    collection: VkCollection,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        modifier = Modifier.fillMaxWidth().clip(shape).toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() }),
        shape = shape,
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(12.dp),
                color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        if (collection.isLibrary) MetrolistIcons.Filled.LibraryMusic else MetrolistIcons.AutoMirrored.Filled.QueueMusic,
                        contentDescription = null,
                        tint =
                            if (selected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    collection.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        pluralStringResource(Res.plurals.n_track, collection.tracks.size, collection.tracks.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (collection.isLibrary) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Text(
                                stringResource(Res.string.library),
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
            }
            Checkbox(checked = selected, onCheckedChange = null)
        }
    }
}

@Composable
private fun VkReviewContent(
    desktop: Boolean,
    signedIn: Boolean,
    review: VkReview,
    choices: Map<CsvTrack, SongItem>,
    onChoice: (CsvTrack, SongItem?) -> Unit,
) {
    val ambiguousTitle = stringResource(Res.string.vk_review_ambiguous)
    val ambiguousHint = stringResource(Res.string.vk_review_ambiguous_hint)
    val missingTitle = stringResource(Res.string.vk_review_missing)
    val failedTitle = stringResource(Res.string.vk_review_failed)
    val ambiguousEntries = remember(review) { review.ambiguous.entries.toList() }
    val neutralTint = MaterialTheme.colorScheme.onSurfaceVariant
    val errorTint = MaterialTheme.colorScheme.error
    val horizontalPadding = if (desktop) 32.dp else 20.dp
    if (desktop && review.ambiguous.isNotEmpty()) {
        Row(Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.weight(0.4f).fillMaxHeight(),
                contentPadding = PaddingValues(start = horizontalPadding, end = 20.dp, top = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                vkReviewHeaderItems(desktop, signedIn, review)
                vkTrackSection(missingTitle, review.missing, MetrolistIcons.Filled.SearchOff, neutralTint)
                vkTrackSection(failedTitle, review.failed, MetrolistIcons.Filled.Warning, errorTint)
            }
            Box(
                Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )
            LazyColumn(
                modifier = Modifier.weight(0.6f).fillMaxHeight(),
                contentPadding = PaddingValues(start = 20.dp, end = horizontalPadding, top = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                vkAmbiguousItems(ambiguousEntries, choices, onChoice, ambiguousTitle, ambiguousHint)
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            vkReviewHeaderItems(desktop, signedIn, review)
            vkAmbiguousItems(ambiguousEntries, choices, onChoice, ambiguousTitle, ambiguousHint)
            vkTrackSection(missingTitle, review.missing, MetrolistIcons.Filled.SearchOff, neutralTint)
            vkTrackSection(failedTitle, review.failed, MetrolistIcons.Filled.Warning, errorTint)
        }
    }
}

private fun LazyListScope.vkReviewHeaderItems(
    desktop: Boolean,
    signedIn: Boolean,
    review: VkReview,
) {
    item {
        Text(
            stringResource(Res.string.vk_review_title),
            style = if (desktop) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
    }
    if (!signedIn) item { VkSignInCard() }
    item { VkStatsGrid(review) }
}

private fun LazyListScope.vkAmbiguousItems(
    entries: List<Map.Entry<CsvTrack, List<SongItem>>>,
    choices: Map<CsvTrack, SongItem>,
    onChoice: (CsvTrack, SongItem?) -> Unit,
    title: String,
    hint: String,
) {
    if (entries.isEmpty()) return
    item { VkSectionTitle(title, hint) }
    itemsIndexed(entries) { _, entry ->
        val track = entry.key
        val candidates = entry.value
        VkAmbiguousCard(
            track = track,
            candidates = candidates,
            chosen = choices[track],
            onChoose = { onChoice(track, it) },
        )
    }
}

private fun LazyListScope.vkTrackSection(
    title: String,
    tracks: List<CsvTrack>,
    icon: ImageVector,
    tint: Color,
) {
    if (tracks.isEmpty()) return
    item { VkSectionTitle(title) }
    itemsIndexed(tracks) { _, track -> VkTrackRow(track, icon, tint) }
}

@Composable
private fun VkStatsGrid(review: VkReview) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VkStatCard(
                value = review.exact,
                label = stringResource(Res.string.vk_review_exact),
                valueColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            VkStatCard(
                value = review.ambiguous.size,
                label = stringResource(Res.string.vk_review_ambiguous),
                valueColor = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.weight(1f),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val neutral = MaterialTheme.colorScheme.onSurfaceVariant
            VkStatCard(
                value = review.missing.size,
                label = stringResource(Res.string.vk_review_missing),
                valueColor = neutral,
                modifier = Modifier.weight(1f),
            )
            VkStatCard(
                value = review.failed.size,
                label = stringResource(Res.string.vk_review_failed),
                valueColor = if (review.failed.isEmpty()) neutral else MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun VkStatCard(
    value: Int,
    label: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                value.toString(),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = valueColor,
                maxLines = 1,
            )
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun VkSectionTitle(
    title: String,
    hint: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.semantics { heading() },
        )
        if (hint != null) {
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun VkAmbiguousCard(
    track: CsvTrack,
    candidates: List<SongItem>,
    chosen: SongItem?,
    onChoose: (SongItem?) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VkTrackText(track)
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                candidates.forEach { candidate ->
                    VkCandidateRow(
                        candidate = candidate,
                        selected = chosen == candidate,
                        onClick = { onChoose(candidate) },
                    )
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = chosen == null, role = Role.RadioButton, onClick = { onChoose(null) })
                            .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RadioButton(selected = chosen == null, onClick = null)
                    Text(
                        stringResource(Res.string.vk_skip_track),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun VkCandidateRow(
    candidate: SongItem,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val artist = candidate.artists.joinToString { it.name }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                candidate.title,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (artist.isNotBlank()) {
                Text(
                    artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        candidate.duration?.takeIf { it > 0 }?.let { seconds ->
            Text(
                formatDuration(seconds * 1000L),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun VkTrackText(
    track: CsvTrack,
    modifier: Modifier = Modifier,
) {
    val details =
        listOfNotNull(
            track.artist.takeIf { it.isNotBlank() },
            track.durationSeconds?.takeIf { it > 0 }?.let { formatDuration(it * 1000L) },
        ).joinToString(" • ")
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            track.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (details.isNotEmpty()) {
            Text(
                details,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun VkTrackRow(
    track: CsvTrack,
    icon: ImageVector,
    tint: Color,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
            VkTrackText(track, Modifier.weight(1f))
        }
    }
}

@Composable
private fun VkFailureContent(
    failure: VkFailure,
    desktop: Boolean,
) {
    val message =
        when (failure) {
            VkFailure.Archive -> {
                stringResource(Res.string.vk_error_archive)
            }

            is VkFailure.Analyze -> {
                if (failure.progress.total > 0 && failure.progress.done > 0) {
                    stringResource(Res.string.vk_analyze_partial, failure.progress.done, failure.progress.total)
                } else {
                    stringResource(Res.string.vk_analyze_failed)
                }
            }

            is VkFailure.Save -> {
                if (failure.progress.total > 0 && failure.progress.done > 0) {
                    stringResource(Res.string.vk_save_partial, failure.progress.done, failure.progress.total)
                } else {
                    stringResource(Res.string.vk_save_failed)
                }
            }
        }
    val icon =
        when (failure) {
            VkFailure.Archive -> MetrolistIcons.Filled.Warning
            is VkFailure.Analyze, is VkFailure.Save -> MetrolistIcons.Filled.Error
        }
    Box(
        modifier = Modifier.fillMaxSize().padding(horizontal = if (desktop) 32.dp else 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(64.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.errorContainer,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
            Text(
                stringResource(Res.string.import_status_failed),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun VkBusyContent(
    task: VkTask,
    progress: VkProgress,
    analyze: VkAnalyzeSnapshot,
    cancelling: Boolean,
    desktop: Boolean,
    onCancel: (() -> Unit)?,
) {
    val icon =
        when (task) {
            VkTask.Reading -> MetrolistIcons.Outlined.Description
            VkTask.Analyzing -> MetrolistIcons.Filled.Search
            VkTask.Saving -> MetrolistIcons.Filled.Sync
        }
    val title =
        when (task) {
            VkTask.Reading -> stringResource(Res.string.vk_reading_archive)
            VkTask.Analyzing -> stringResource(Res.string.vk_analyzing)
            VkTask.Saving -> stringResource(Res.string.vk_saving)
        }
    val analyzing = task == VkTask.Analyzing
    var nowMs by remember(task) { mutableLongStateOf(monotonicNowMs()) }
    LaunchedEffect(task) {
        if (task == VkTask.Analyzing) {
            while (true) {
                nowMs = monotonicNowMs()
                delay(1_000L)
            }
        }
    }
    val frameMs = maxOf(nowMs, analyze.lastClockMs)
    val done = if (analyzing) analyze.checked else progress.done
    val total = if (analyzing) analyze.total else progress.total
    val countText =
        when {
            analyzing && analyze.paused && analyze.total > 0 -> {
                stringResource(Res.string.import_status_search_paused, analyze.checked, analyze.total)
            }

            analyzing && analyze.total > 0 -> {
                stringResource(Res.string.import_status_matching_tracks_short, analyze.checked, analyze.total)
            }

            task == VkTask.Saving && progress.total > 0 -> {
                stringResource(Res.string.import_status_saving_tracks, progress.done, progress.total)
            }

            else -> {
                null
            }
        }
    val restoredText =
        if (analyzing && analyze.restored > 0) {
            pluralStringResource(Res.plurals.vk_analyze_restored, analyze.restored, analyze.restored)
        } else {
            null
        }
    val detailText =
        when {
            !analyzing -> {
                null
            }

            analyze.paused -> {
                analyze.pausedElapsedMs(frameMs)?.let { elapsed ->
                    stringResource(Res.string.vk_analyze_paused_for, formatDuration(elapsed))
                }
            }

            analyze.stalled(frameMs) -> {
                stringResource(Res.string.vk_analyze_waiting, formatDuration(analyze.liveWaitMs(frameMs)))
            }

            else -> {
                analyze.etaRemainingMs(frameMs)?.let { remaining ->
                    stringResource(Res.string.vk_analyze_eta, formatDuration(remaining))
                }
            }
        }
    val fraction = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null
    Box(
        modifier = Modifier.fillMaxSize().padding(horizontal = if (desktop) 32.dp else 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                modifier = Modifier.size(68.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(32.dp),
                    )
                }
            }
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            if (countText != null || restoredText != null || detailText != null) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (countText != null) {
                        Text(
                            countText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    if (restoredText != null) {
                        Text(
                            restoredText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                    if (detailText != null) {
                        Text(
                            detailText,
                            style = MaterialTheme.typography.bodySmall,
                            color =
                                if (analyzing && analyze.paused) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            if (fraction != null) {
                LinearWavyProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
            if (onCancel != null) {
                OutlinedButton(
                    onClick = onCancel,
                    enabled = !cancelling,
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(if (cancelling) Res.string.vk_stopping else Res.string.cancel))
                }
            }
        }
    }
}

@Composable
private fun VkResultContent(
    result: VkResult,
    desktop: Boolean,
) {
    Box(
        modifier = Modifier.fillMaxSize().padding(horizontal = if (desktop) 32.dp else 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().widthIn(max = 440.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                modifier = Modifier.size(68.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        MetrolistIcons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(34.dp),
                    )
                }
            }
            Text(
                stringResource(Res.string.import_status_completed),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                VkStatCard(
                    value = result.saved,
                    label = stringResource(Res.string.tracks),
                    valueColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                VkStatCard(
                    value = result.playlists,
                    label = stringResource(Res.string.playlists),
                    valueColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
