package com.metrolist.shared.ui.settings

import androidx.compose.runtime.Composable
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.uncensor_ab_badge_original
import com.metrolist.shared.generated.resources.uncensor_manager_now_playing_local
import com.metrolist.shared.generated.resources.uncensor_manager_now_playing_stream
import com.metrolist.shared.uncensor.SoundCloudStreamResolver
import com.metrolist.shared.youtube.playback.PlaybackResource
import org.jetbrains.compose.resources.stringResource

/** Report the source actually playing, not the rule or file selected for the next play. */
@Composable
fun uncensorPlaybackLabel(
    resource: PlaybackResource?,
    songId: String?,
    localProfileId: String,
): String? {
    if (resource == null || resource.videoId != songId) return null
    return stringResource(
        when (resource.profileId) {
            localProfileId -> Res.string.uncensor_manager_now_playing_local
            SoundCloudStreamResolver.PROFILE_ID -> Res.string.uncensor_manager_now_playing_stream
            else -> Res.string.uncensor_ab_badge_original
        },
    )
}
