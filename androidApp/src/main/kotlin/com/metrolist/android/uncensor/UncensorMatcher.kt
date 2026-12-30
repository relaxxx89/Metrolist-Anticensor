/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * Artist, title and version matching adapted from Fluorouacil/spicetify-uncensor
 * (backend/src/matcher.rs and database.rs, b62023c). MIT license and attribution:
 * shared/src/commonMain/composeResources/files/licenses/spicetify-uncensor/LICENSE.txt
 */

package com.metrolist.android.uncensor

import android.net.Uri
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.uncensor.UncensorAudioTags
import com.metrolist.shared.uncensor.UncensorRecording
import com.metrolist.shared.uncensor.UncensorMatcher as SharedUncensorMatcher
import com.metrolist.shared.uncensor.UncensorMatcher.Identity as SharedIdentity

internal data class AndroidAudioTags(
    val artist: String?,
    val title: String?,
    val seconds: Long?,
    val perceptualLoudnessDb: Double? = null,
)

internal object UncensorMatcher {
    class Identity internal constructor(
        internal val shared: SharedIdentity,
        val title: String,
        val artists: Set<String>,
        val primaryArtist: String?,
    ) {
        constructor(
            title: String,
            artists: Set<String>,
            primaryArtist: String? = null,
        ) : this(SharedIdentity(title, artists, primaryArtist), title, artists, primaryArtist)

        val lookup: String get() = shared.lookup

        fun matches(other: Identity): Boolean = shared.matches(other.shared)

        fun exact(other: Identity): Boolean = shared.exact(other.shared)

        fun artistMatches(value: String): Boolean = shared.artistMatches(value)
    }

    private fun identity(shared: SharedIdentity): Identity = Identity(shared, shared.title, shared.artists, shared.primaryArtist)

    fun song(item: SongItem): Identity = identity(SharedUncensorMatcher.song(item))

    fun hasUncensoredTag(value: String): Boolean = SharedUncensorMatcher.hasUncensoredTag(value)

    fun soundCloudExact(
        item: SongItem,
        candidateTitle: String,
        hints: List<String>,
    ): Boolean = SharedUncensorMatcher.soundCloudExact(item, candidateTitle, hints)

    fun soundCloudReupload(
        item: SongItem,
        candidateTitle: String,
        hints: List<String>,
    ): Boolean = SharedUncensorMatcher.soundCloudReupload(item, candidateTitle, hints)

    fun catalog(text: String): Map<String, List<Identity>> =
        SharedUncensorMatcher.catalog(text).mapValues { (_, identities) -> identities.map(::identity) }

    data class Recording(
        val uri: Uri,
        val name: String,
        val identity: Identity,
        val explicit: Boolean,
        val seconds: Long?,
    )

    fun recording(
        uri: Uri,
        name: String,
        tags: AndroidAudioTags?,
    ): Recording? {
        val sharedTags = tags?.let { UncensorAudioTags(artist = it.artist, title = it.title, seconds = it.seconds) }
        val recording = SharedUncensorMatcher.recording(uri.toString(), name, sharedTags) ?: return null
        return Recording(
            uri = uri,
            name = recording.name,
            identity = identity(recording.identity),
            explicit = recording.explicit,
            seconds = recording.seconds,
        )
    }

    fun best(
        target: Identity,
        seconds: Long?,
        candidates: List<Recording>,
        isAudio: (Recording) -> Boolean = { true },
    ): Recording? {
        val sharedCandidates =
            candidates.mapIndexed { index, recording ->
                UncensorRecording(
                    key = index.toString(),
                    name = recording.name,
                    identity = recording.identity.shared,
                    explicit = recording.explicit,
                    seconds = recording.seconds,
                )
            }
        val best =
            SharedUncensorMatcher.best(target.shared, seconds, sharedCandidates) { recording ->
                isAudio(candidates[recording.key.toInt()])
            } ?: return null
        return candidates[best.key.toInt()]
    }
}
