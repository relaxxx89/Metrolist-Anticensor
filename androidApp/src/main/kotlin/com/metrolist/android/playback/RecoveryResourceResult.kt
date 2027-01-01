package com.metrolist.android.playback

import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlaybackException
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.PlaybackFailureCategory
import com.metrolist.shared.playback.PlaybackFailureClassifier
import com.metrolist.shared.playback.PlaybackRecoveryAction
import com.metrolist.shared.playback.PlaybackRecoveryBudget
import com.metrolist.shared.playback.PlaybackRecoveryPolicy
import com.metrolist.shared.playback.ffmpeg.isUncensorReplacement
import com.metrolist.shared.playback.playbackAudioQuality
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import com.metrolist.shared.youtube.playback.PlaybackResource
import com.metrolist.shared.youtube.playback.StreamResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Instant

internal data class RecoveryResourceResult(
    val resource: PlaybackResource?,
    val budget: PlaybackRecoveryBudget,
    val failure: Throwable? = null,
    val replacementRefreshAttempted: Boolean = false,
    val replacementFallback: Boolean = false,
)

internal fun shouldNotifyUncensorOriginalFallback(
    replacementEnabled: Boolean,
    excludedForSession: Boolean,
    explicitlyExcludedByRule: Boolean,
): Boolean = replacementEnabled && !excludedForSession && !explicitlyExcludedByRule

internal fun usableRefreshedReplacement(
    failed: PlaybackResource?,
    candidate: PlaybackResource?,
    sourceSong: SongItem,
    allowSameUrl: Boolean = false,
): PlaybackResource? {
    if (failed == null || candidate == null) return null
    if (!failed.isUncensorReplacement() || !candidate.isUncensorReplacement()) return null
    if (failed.videoId != sourceSong.id || candidate.videoId != sourceSong.id) return null
    val sameUrl = candidate.url == failed.url && candidate.profileId == failed.profileId
    val localUrl =
        failed.url.startsWith("content://") || failed.url.startsWith("file:") || failed.url.startsWith("${LegacyAudioFile.SCHEME}:")
    if (sameUrl && (!allowSameUrl || localUrl)) return null
    return candidate
}

internal suspend fun recoverPlaybackResource(
    streamResolver: StreamResolver,
    retryNetworkResource: Boolean,
    now: Instant,
    action: PlaybackRecoveryAction,
    currentResource: PlaybackResource?,
    videoId: String,
    hints: ContentHints,
    sourceSong: SongItem,
    budget: PlaybackRecoveryBudget,
    failure: Throwable? = null,
    positionMs: Long = 0L,
    excludedProfiles: Set<String> = emptySet(),
    category: PlaybackFailureCategory = PlaybackFailureClassifier.fromThrowable(failure),
    replacementRefresh: (suspend () -> PlaybackResource?)? = null,
    replacementRefreshAllowed: Boolean = true,
): RecoveryResourceResult {
    val localSong = sourceSong.isLocal || videoId.startsWith("local_")
    val failedLocalResource =
        !localSong && currentResource?.url?.let {
            it.startsWith("content://") || it.startsWith("file:") || it.startsWith("${LegacyAudioFile.SCHEME}:")
        } == true
    if (action == PlaybackRecoveryAction.REBUILD_RENDERER || (!failedLocalResource && action == PlaybackRecoveryAction.RETRY_SAME_URL)) {
        val resource =
            if (action == PlaybackRecoveryAction.REBUILD_RENDERER && currentResource?.hasVideo == true &&
                failure?.isVideoRendererFailure() == true
            ) {
                currentResource.copy(
                    videoUrl = null,
                    videoWidth = null,
                    videoHeight = null,
                    videoMimeType = null,
                    videoCodecs = null,
                    videoBitrate = null,
                    videoItag = null,
                    videoContentLengthBytes = null,
                    sabrVideoBootstrap = null,
                )
            } else {
                currentResource
            }
        return RecoveryResourceResult(resource, budget)
    }
    if (budget.requestsRemaining <= 0) return RecoveryResourceResult(null, budget)

    if (action == PlaybackRecoveryAction.INVALIDATE_NETWORK) {
        streamResolver.invalidateNetworkScope(PlaybackNetworkStateStore.current)
    }
    if (
        !failedLocalResource && action == PlaybackRecoveryAction.INVALIDATE_NETWORK && retryNetworkResource &&
        currentResource?.expiresAt?.let { it > now } == true
    ) {
        return RecoveryResourceResult(currentResource, budget)
    }

    var workingBudget = budget
    var replacementRefreshAttempted = false
    val failedReplacement = currentResource?.takeIf { it.isUncensorReplacement() }
    if (
        failedReplacement != null && replacementRefresh != null && replacementRefreshAllowed &&
        workingBudget.requestsRemaining > 1
    ) {
        workingBudget = workingBudget.consumeRequest()
        replacementRefreshAttempted = true
        val refreshed =
            try {
                withContext(Dispatchers.IO) { replacementRefresh() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        val usable =
            usableRefreshedReplacement(
                failed = failedReplacement,
                candidate = refreshed,
                sourceSong = sourceSong,
                allowSameUrl =
                    category == PlaybackFailureCategory.NETWORK ||
                        action == PlaybackRecoveryAction.INVALIDATE_NETWORK,
            )
        if (usable != null) {
            return RecoveryResourceResult(
                resource = usable,
                budget = workingBudget,
                replacementRefreshAttempted = true,
            )
        }
    }
    val replacementFallback = failedReplacement != null
    when (action) {
        PlaybackRecoveryAction.REFRESH_TOKEN -> streamResolver.invalidateAttestation()
        PlaybackRecoveryAction.RELOAD_PLAYER_CONFIG -> streamResolver.refreshPlayerConfigAfterStreamRejection()
        else -> Unit
    }
    if (workingBudget.requestsRemaining <= 0) {
        return RecoveryResourceResult(
            resource = null,
            budget = workingBudget,
            replacementRefreshAttempted = replacementRefreshAttempted,
            replacementFallback = replacementFallback,
        )
    }
    val nextBudget = workingBudget.consumeRequest()
    val excluded =
        excludedProfiles + PlaybackRecoveryPolicy.recoveryExclusions(category, currentResource, positionMs, action)
    val retryHints =
        if (action == PlaybackRecoveryAction.RETRY_CLIENT ||
            excluded.isNotEmpty()
        ) {
            hints.copy(playbackClientOverrideId = null)
        } else {
            hints
        }
    return try {
        val resource =
            withContext(Dispatchers.IO) {
                if (localSong) {
                    streamResolver.refresh(videoId, retryHints, playbackAudioQuality(), sourceSong = sourceSong)
                } else {
                    streamResolver.resolveRemote(
                        videoId,
                        retryHints,
                        playbackAudioQuality(),
                        sourceSong = sourceSong,
                        refresh = true,
                        excludedProfiles = excluded,
                    )
                }
            }
        RecoveryResourceResult(
            resource = resource,
            budget = nextBudget,
            replacementRefreshAttempted = replacementRefreshAttempted,
            replacementFallback = replacementFallback,
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        RecoveryResourceResult(
            resource =
                PlaybackRecoveryPolicy.retainCurrentResourceAfterFailedRefresh(
                    action,
                    currentResource.takeUnless { failedLocalResource },
                ),
            budget = nextBudget,
            failure = e,
            replacementRefreshAttempted = replacementRefreshAttempted,
            replacementFallback = replacementFallback,
        )
    }
}

private fun Throwable.isVideoRendererFailure(): Boolean =
    generateSequence(this) { it.cause }
        .filterIsInstance<ExoPlaybackException>()
        .any { it.type == ExoPlaybackException.TYPE_RENDERER && MimeTypes.isVideo(it.rendererFormat?.sampleMimeType) }
