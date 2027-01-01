package com.metrolist.shared.vkimport

import com.metrolist.shared.api.YouTubeRepository.PlaybackTrackingSession
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playlistimport.ImportErrorKey
import com.metrolist.shared.playlistimport.ImportException
import com.metrolist.shared.playlistimport.PlaylistImportManager
import com.metrolist.shared.playlistimport.PlaylistImportManager.CsvTrack
import com.metrolist.shared.playlistimport.PlaylistImportManager.Destination
import com.metrolist.shared.playlistimport.PlaylistImportManager.TrackResolution
import com.metrolist.shared.settings.BlockedContent
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.settings.SongBlockSnapshot
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.state.canonicalLanguageTag
import com.metrolist.shared.state.closestContentCountry
import com.metrolist.shared.utils.SystemLocale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

private const val MAX_ALTERNATIVES = 3
private const val TRANSFER_SOURCE_PREFIX = "vk-transfer-v1:"

class VkReview internal constructor(
    val exact: Int,
    val ambiguous: Map<CsvTrack, List<SongItem>>,
    val missing: List<CsvTrack>,
    val failed: List<CsvTrack>,
    internal val collections: List<VkCollection>,
    internal val combinedName: String?,
    internal val resolution: PlaylistImportManager.Resolution,
    internal val checkpointKey: String?,
    internal val checkpointMemoryKey: String?,
) {
    internal val accountScope: String = reviewAccountScope(resolution.session)
}

data class VkResult(
    val saved: Int,
    val playlists: Int,
)

class VkTransfer(
    private val manager: PlaylistImportManager,
) {
    private companion object {
        val saveMutex = Mutex()
    }

    suspend fun analyze(
        collections: List<VkCollection>,
        combinedName: String?,
        onSearchPaused: (Boolean) -> Unit = {},
        onRestored: (Int) -> Unit = {},
        onProgress: (Int, Int) -> Unit,
    ): VkReview =
        withContext(Dispatchers.IO) {
            manager.requireSignedIn()
            val snapshot = collections.snapshot()
            val uniqueTracks = orderedUniqueTracks(snapshot)
            val session = manager.currentTransferSession()
            val (locale, region) = checkpointLocaleRegion()
            val blockedSnapshot = BlockedContent.snapshot()
            val filterSalt = blockedSnapshot.hashCode()
            val accountScope = stableAccountScope(session)
            val checkpointKey =
                accountScope?.let { scope ->
                    vkMatchCheckpointKey(scope, locale, region, uniqueTracks, filterSalt)
                }
            val memoryKey = vkMatchMemoryCheckpointKey(session, accountScope, locale, region, uniqueTracks, filterSalt)
            val store = if (checkpointKey != null) runCatching { VkMatchCheckpointStore() }.getOrNull() else null
            val journal =
                VkMatchCheckpointJournal(
                    memoryKey = memoryKey,
                    diskKey = checkpointKey,
                    trackCount = uniqueTracks.size,
                    store = store,
                )
            try {
                val restored = restoreCheckpointOutcomes(uniqueTracks, journal.restore(), blockedSnapshot)
                if (restored.isNotEmpty()) onRestored(restored.size)
                val resolution =
                    manager.resolveImportTracksForTransfer(
                        tracks = uniqueTracks,
                        expectedSession = session,
                        restored = restored,
                        onSearchPaused = onSearchPaused,
                        onResolved = { index, outcome, candidates ->
                            journal.record(index, outcome, candidates)
                        },
                        onProgress = { resolved, total, _ ->
                            onProgress(resolved, total)
                        },
                    )
                var exact = 0
                val ambiguous = linkedMapOf<CsvTrack, List<SongItem>>()
                val missing = mutableListOf<CsvTrack>()
                val failed = mutableListOf<CsvTrack>()
                resolution.outcomes.forEachIndexed { index, outcome ->
                    when (outcome) {
                        is TrackResolution.Matched -> {
                            val song = outcome.song
                            if (!isSaveableSong(song)) {
                                missing += outcome.track
                            } else if (isWeakTitleOnlyMatch(outcome.track)) {
                                ambiguous[outcome.track] = listOf(song)
                            } else {
                                exact++
                            }
                        }

                        is TrackResolution.Failed -> {
                            failed += outcome.track
                        }

                        is TrackResolution.Unmatched -> {
                            val candidates =
                                resolution.candidates
                                    .getOrNull(index)
                                    .orEmpty()
                                    .filter(::isSaveableSong)
                                    .distinctBy(SongItem::id)
                                    .take(MAX_ALTERNATIVES)
                            if (candidates.isEmpty()) {
                                missing += outcome.track
                            } else {
                                ambiguous[outcome.track] = candidates
                            }
                        }
                    }
                }
                VkReview(
                    exact = exact,
                    ambiguous = ambiguous,
                    missing = missing,
                    failed = failed,
                    collections = snapshot,
                    combinedName = combinedName,
                    resolution = resolution,
                    checkpointKey = checkpointKey,
                    checkpointMemoryKey = memoryKey,
                )
            } finally {
                withContext(NonCancellable) { journal.close() }
            }
        }

    suspend fun save(
        review: VkReview,
        choices: Map<CsvTrack, SongItem>,
        onProgress: (Int, Int) -> Unit,
    ): VkResult =
        withContext(Dispatchers.IO) {
            saveMutex.withLock {
                val session = review.resolution.session
                manager.requireSignedIn()
                manager.checkImportSession(session)
                val targets = buildTargets(review, choices)
                val totalProgress = targets.sumOf { it.matches.size }
                var completedProgress = 0
                val confirmedSongIds = linkedSetOf<String>()
                for (target in targets) {
                    manager.checkImportSession(session)
                    // Revalidate on every save, including a retry of this same review: the remote may
                    // have been edited between attempts, and a different choice may now be selected.
                    val destination =
                        manager.prepareRemotePlaylistDestination(
                            name = target.name,
                            songs = target.matches.map { it.second },
                            session = session,
                            importSourceId = target.sourceKey,
                            isolatedSourceId = target.isolatedSourceKey,
                        )
                    manager.checkImportSession(session)
                    val base = completedProgress
                    var processed = 0
                    val result =
                        manager.importResolvedTracks(
                            name = target.name,
                            resolution = review.resolution.forMatches(target.matches),
                            destination = Destination.EXISTING(destination),
                            provider = null,
                            stopOnFirstRemoteAddFailure = true,
                            onProgress = { _, _, _ ->
                                processed++
                                onProgress((base + processed).coerceAtMost(totalProgress), totalProgress)
                            },
                        )
                    val _ = result.getOrThrow()
                    completedProgress += target.matches.size
                    if (processed < target.matches.size) onProgress(completedProgress.coerceAtMost(totalProgress), totalProgress)
                    confirmedSongIds += target.matches.map { it.second.id }
                }
                manager.checkImportSession(session)
                review.checkpointMemoryKey?.let(VkMatchCheckpointMemory::clear)
                review.checkpointKey?.let { key ->
                    runCatching { VkMatchCheckpointStore().delete(key) }
                }
                VkResult(saved = confirmedSongIds.size, playlists = targets.size)
            }
        }

    private fun buildTargets(
        review: VkReview,
        choices: Map<CsvTrack, SongItem>,
    ): List<TransferTarget> {
        val outcomes = review.resolution.outcomes.associateBy { it.track }

        fun select(tracks: List<CsvTrack>): List<Pair<CsvTrack, SongItem>> =
            tracks.mapNotNull { track ->
                val candidates = review.ambiguous[track]
                val song =
                    if (candidates != null) {
                        choices[track]?.let { chosen -> candidates.firstOrNull { it.id == chosen.id } }
                    } else {
                        (outcomes[track] as? TrackResolution.Matched)?.song
                    }
                song?.takeIf(::isSaveableSong)?.let { selected -> track to selected }
            }

        val combinedName = review.combinedName
        if (combinedName != null) {
            val name = combinedName.trim()
            if (name.isEmpty()) throw ImportException(ImportErrorKey.EmptyInput)
            val matches = select(orderedUniqueTracks(review.collections)).distinctBy { it.second.id }
            if (matches.isEmpty()) throw ImportException(ImportErrorKey.NoTracksToImport)
            val sourceKey =
                transferSourceKey(
                    accountScope = review.accountScope,
                    mode = "combined",
                    name = name,
                    collections = review.collections,
                )
            return listOf(
                TransferTarget(
                    sourceKey = sourceKey,
                    isolatedSourceKey = isolatedTransferSourceKey(sourceKey, matches.map { it.second.id }),
                    name = name,
                    matches = matches,
                ),
            )
        }

        val targets =
            buildList {
                review.collections.forEach { collection ->
                    val matches = select(collection.tracks)
                    if (matches.isEmpty()) return@forEach
                    val name = collection.title.trim().ifEmpty { collection.id.trim() }
                    if (name.isEmpty()) throw ImportException(ImportErrorKey.EmptyInput)
                    val sourceKey =
                        transferSourceKey(
                            accountScope = review.accountScope,
                            mode = "collection",
                            name = name,
                            collections = listOf(collection),
                        )
                    add(
                        TransferTarget(
                            sourceKey = sourceKey,
                            isolatedSourceKey = isolatedTransferSourceKey(sourceKey, matches.map { it.second.id }),
                            name = name,
                            matches = matches,
                        ),
                    )
                }
            }.distinctBy { it.sourceKey }
        if (targets.isEmpty()) throw ImportException(ImportErrorKey.NoTracksToImport)
        return targets
    }
}

private data class TransferTarget(
    val sourceKey: String,
    val isolatedSourceKey: String,
    val name: String,
    val matches: List<Pair<CsvTrack, SongItem>>,
)

private fun List<VkCollection>.snapshot(): List<VkCollection> =
    map { collection ->
        VkCollection(
            id = collection.id,
            title = collection.title,
            tracks = collection.tracks.toList(),
            isLibrary = collection.isLibrary,
        )
    }

private fun orderedUniqueTracks(collections: List<VkCollection>): List<CsvTrack> {
    val seen = hashSetOf<CsvTrack>()
    val tracks = mutableListOf<CsvTrack>()
    for (collection in collections) {
        for (track in collection.tracks) {
            if (seen.add(track)) tracks += track
        }
    }
    return tracks
}

internal fun isSaveableSong(song: SongItem): Boolean = song.id.isNotBlank() && !song.isLocal && !song.isUnavailable

private fun isWeakTitleOnlyMatch(track: CsvTrack): Boolean =
    track.videoId == null && track.artist.isBlank() && track.durationSeconds == null

private fun checkpointLocaleRegion(): Pair<String, String> {
    val locale = SystemLocale.current
    val settings = Settings.shared
    val configuredLanguage = settings.contentLanguage.takeUnless { it.isBlank() || it == GlobalYouTube.SYSTEM }
    val language =
        configuredLanguage
            ?.replace('_', '-')
            ?.let(::canonicalLanguageTag)
            ?.takeIf { it.isNotBlank() }
            ?: locale.toLanguageTag()
    val region = settings.contentCountry.takeUnless { it.isBlank() || it == GlobalYouTube.SYSTEM } ?: closestContentCountry(locale)
    return language to region
}

internal fun restoreCheckpointOutcomes(
    tracks: List<CsvTrack>,
    records: Map<Int, VkCheckpointRecord>,
    blocked: SongBlockSnapshot = BlockedContent.snapshot(),
): Map<Int, Pair<TrackResolution, List<SongItem>>> {
    if (records.isEmpty()) return emptyMap()
    val restored = linkedMapOf<Int, Pair<TrackResolution, List<SongItem>>>()
    for (index in records.keys.sorted()) {
        val track = tracks.getOrNull(index) ?: continue
        val record = records.getValue(index)
        when (record.outcome) {
            VkCheckpointOutcome.Matched -> {
                val song = record.song ?: continue
                if (!isSaveableSong(song) || blocked.isBlocked(song)) continue
                restored[index] = TrackResolution.Matched(track, track.withCustomTitle(song)) to emptyList()
            }

            VkCheckpointOutcome.Unmatched -> {
                val candidates =
                    record.candidates
                        .filter { isSaveableSong(it) && !blocked.isBlocked(it) }
                        .distinctBy(SongItem::id)
                        .take(MAX_ALTERNATIVES)
                if (record.candidates.isNotEmpty() && candidates.isEmpty()) continue
                restored[index] = TrackResolution.Unmatched(track) to candidates
            }
        }
    }
    return restored
}

private fun transferSourceKey(
    accountScope: String,
    mode: String,
    name: String,
    collections: List<VkCollection>,
): String {
    val builder = StringBuilder()
    builder.appendField(mode)
    builder.appendField(accountScope)
    builder.appendField(name)
    builder.append(collections.size).append(':')
    collections.forEach { collection ->
        builder.appendField(collection.id)
        builder.appendField(collection.title)
        builder.appendField(collection.isLibrary.toString())
        builder.append(collection.tracks.size).append(':')
        collection.tracks.forEach { track ->
            builder.appendCsvTrackFingerprint(track)
        }
    }
    return TRANSFER_SOURCE_PREFIX + builder.toString().sha256Hex()
}

private fun isolatedTransferSourceKey(
    sourceKey: String,
    selectedSongIds: List<String>,
): String {
    val builder = StringBuilder()
    builder.appendField("isolated")
    builder.appendField(sourceKey)
    builder.append(selectedSongIds.size).append(':')
    selectedSongIds.forEach { songId -> builder.appendField(songId) }
    return TRANSFER_SOURCE_PREFIX + builder.toString().sha256Hex()
}

private fun stableAccountScope(session: PlaybackTrackingSession): String? {
    val snapshot = session.snapshot
    val dataSyncId = snapshot.dataSyncId.orEmpty()
    val delegatedSessionId = snapshot.delegatedSessionId.orEmpty()
    if (dataSyncId.isBlank() && delegatedSessionId.isBlank()) return null
    return StringBuilder()
        .appendField(dataSyncId)
        .appendField(delegatedSessionId)
        .appendField(snapshot.authUser)
        .toString()
}

private fun reviewAccountScope(session: PlaybackTrackingSession): String =
    stableAccountScope(session) ?: StringBuilder()
        .appendField("")
        .appendField("")
        .appendField(session.snapshot.authUser)
        // Without either stable account identifier, scope the key to this review so another account cannot collide.
        .appendField("review:${UUID.randomUUID()}")
        .toString()

private fun CsvTrack.withCustomTitle(song: SongItem): SongItem {
    val titleOverride = customTitle?.takeIf(String::isNotBlank) ?: return song
    return song.copy(
        title = titleOverride,
        customTitle = titleOverride,
        canonicalTitle = song.canonicalTitle ?: song.title,
    )
}
