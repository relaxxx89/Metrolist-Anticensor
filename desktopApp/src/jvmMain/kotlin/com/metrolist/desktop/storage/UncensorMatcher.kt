/*
 * Artist, title and version matching adapted from Fluorouacil/spicetify-uncensor
 * (backend/src/matcher.rs and database.rs, b62023c). MIT license and attribution:
 * shared/src/commonMain/composeResources/files/licenses/spicetify-uncensor/LICENSE.txt
 */

package com.metrolist.desktop.storage

import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.ffmpeg.LocalAudioTags
import com.metrolist.shared.uncensor.UncensorAudioTags
import com.metrolist.shared.uncensor.UncensorRecording
import java.io.File
import com.metrolist.shared.uncensor.UncensorMatcher as SharedUncensorMatcher
import com.metrolist.shared.uncensor.UncensorMatcher.Identity as SharedIdentity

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
        val file: File,
        val identity: Identity,
        val explicit: Boolean,
        val seconds: Long?,
    )

    fun recording(
        file: File,
        tags: LocalAudioTags,
    ): Recording? {
        val sharedTags = UncensorAudioTags(artist = tags.artist, title = tags.title, seconds = tags.seconds)
        val recording = SharedUncensorMatcher.recording(file.absolutePath, file.name, sharedTags) ?: return null
        return Recording(
            file = file,
            identity = identity(recording.identity),
            explicit = recording.explicit,
            seconds = recording.seconds,
        )
    }

    fun best(
        target: Identity,
        seconds: Long?,
        candidates: List<Recording>,
    ): File? {
        val sharedCandidates =
            candidates.mapIndexed { index, recording ->
                UncensorRecording(
                    key = index.toString(),
                    name = recording.file.name,
                    identity = recording.identity.shared,
                    explicit = recording.explicit,
                    seconds = recording.seconds,
                )
            }
        val best =
            SharedUncensorMatcher.best(target.shared, seconds, sharedCandidates) { recording ->
                LocalUncensor.isAudio(candidates[recording.key.toInt()].file)
            } ?: return null
        return candidates[best.key.toInt()].file
    }
}
