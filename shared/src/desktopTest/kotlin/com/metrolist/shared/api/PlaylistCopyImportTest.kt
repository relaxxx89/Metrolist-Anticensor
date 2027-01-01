package com.metrolist.shared.api

import com.metrolist.innertubex.InnerTube
import com.metrolist.shared.db.OfflineSongAvailability
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.db.getDatabaseBuilder
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playlistimport.ImportErrorKey
import com.metrolist.shared.playlistimport.ImportException
import com.metrolist.shared.playlistimport.PlaylistImportFallbackTitles
import com.metrolist.shared.playlistimport.PlaylistImportManager
import com.metrolist.shared.playlistimport.PlaylistImportManager.CsvTrack
import com.metrolist.shared.playlistimport.PlaylistImportManager.TrackResolution
import com.metrolist.shared.playlistimport.UnifiedPlaylistImporter
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.vkimport.VkCollection
import com.metrolist.shared.vkimport.VkReview
import com.metrolist.shared.vkimport.VkTransfer
import com.russhwolf.settings.MapSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaylistCopyImportTest {
    @Test
    fun importKeepsExplicitRecordingsAndLocalFilesWithoutSubstitutingLookalikes() =
        runTest {
            val path = Files.createTempFile("playlist-ids", ".db")
            Files.deleteIfExists(path)
            val database = getDatabaseBuilder(path.toFile()).build()
            val queue =
                """{"queueDatas":[{"content":{"playlistPanelVideoRenderer":{
                    "videoId":"abcdefghijk","title":{"runs":[{"text":"Recording"}]}
                }}}]}"""
            val truncated = AtomicBoolean(true)
            val outage = AtomicBoolean(true)
            val refusals = AtomicInteger(2)
            val client =
                HttpClient(
                    MockEngine { request ->
                        val body = (request.body as TextContent).text
                        val payload =
                            when {
                                "defghijklmn" in body && refusals.getAndDecrement() > 0 -> {
                                    val page = "<html>Sorry...</html>"
                                    val length = headersOf(HttpHeaders.ContentLength, page.length.toString())
                                    return@MockEngine respond(page, HttpStatusCode.Forbidden, length)
                                }

                                "defghijklmn" in body -> {
                                    queue.replace("abcdefghijk", "defghijklmn")
                                }

                                "cdefghijklm" in body && outage.get() -> {
                                    return@MockEngine respond("", HttpStatusCode.BadGateway)
                                }

                                "cdefghijklm" in body -> {
                                    queue.replace("abcdefghijk", "cdefghijklm")
                                }

                                "abcdefghijk" in body && truncated.getAndSet(false) -> {
                                    "{"
                                }

                                else -> {
                                    queue
                                }
                            }
                        respond(payload, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    },
                ) { install(ContentNegotiation) { json() } }
            val tube = InnerTube(client, retryDelay = {})
            Settings.replaceSharedForTest(Settings(MapSettings()))
            try {
                val manager = PlaylistImportManager(database, YouTubeRepository(tube))
                val direct = CsvTrack("Recording", "Artist", "abcdefghijk", customTitle = "Local name")
                val missing = direct.copy(videoId = "bcdefghijkl")
                val file = CsvTrack("Recording", "Artist", null, directReference = "file:///song.flac")
                val local = file.copy(isResolvedLocalReference = true)
                val resolution =
                    manager.resolveImportTracks(
                        listOf(direct, missing, local, file, direct),
                        PlaylistImportManager.Destination.NewLocal,
                        provider = null,
                    )
                assertEquals(listOf(missing, file), resolution.unmatched)
                val matches = resolution.matches
                assertEquals(listOf(direct, local, direct), matches.map { it.first })
                assertEquals(listOf("abcdefghijk", "file:///song.flac", "abcdefghijk"), matches.map { it.second.id })
                assertEquals("Local name", matches.first().second.title)
                assertEquals("Recording", matches.first().second.canonicalTitle)
                assertTrue(matches[1].second.isLocal)

                val unreachable = direct.copy(videoId = "cdefghijklm")
                val destination = PlaylistImportManager.Destination.NewLocal
                val tracks = listOf(direct, unreachable, missing, direct)
                val partial = manager.resolveImportTracks(tracks, destination, provider = null)
                assertEquals(tracks, partial.outcomes.map { it.track })
                assertEquals(listOf(direct, direct), partial.matches.map { it.first })
                assertEquals(listOf(unreachable, missing), partial.unresolved)
                assertEquals(listOf(unreachable), partial.failed)
                assertEquals(listOf(missing), partial.unmatched)
                val saved = manager.importResolvedTracks("Partial", partial, destination, null).getOrThrow()
                assertEquals(2, saved.importedSongCount)

                val failed = UnifiedPlaylistImporter.executeImport(manager, "Outage", partial.failed, destination) {}
                assertEquals(ImportErrorKey.ResolutionFailed, assertIs<ImportException>(failed.exceptionOrNull()).errorKey)
                assertNull(database.dao().findPlaylistByName("Outage"))
                val unmatched = UnifiedPlaylistImporter.executeImport(manager, "Missing", partial.unmatched, destination) {}
                assertEquals(ImportErrorKey.NoLibraryMatches, assertIs<ImportException>(unmatched.exceptionOrNull()).errorKey)
                assertNull(database.dao().findPlaylistByName("Missing"))

                val refused = direct.copy(videoId = "defghijklmn")
                val resumed = manager.resolveImportTracks(listOf(refused, direct), destination, provider = null)
                assertEquals(listOf("defghijklmn", "abcdefghijk"), resumed.matches.map { it.second.id })
                refusals.set(Int.MAX_VALUE)
                val blocked = UnifiedPlaylistImporter.executeImport(manager, "Refused", listOf(refused), destination) {}
                assertEquals(ImportErrorKey.SearchLimited, assertIs<ImportException>(blocked.exceptionOrNull()).errorKey)

                outage.set(false)
                val existing = PlaylistImportManager.Destination.EXISTING(saved.playlist)
                val retry = UnifiedPlaylistImporter.executeImport(manager, "Partial", partial.failed, existing) {}.getOrThrow()
                assertEquals(1, retry.importedTracks)
                assertEquals(
                    listOf(direct.videoId, direct.videoId, unreachable.videoId),
                    database.dao().playlistSongMaps(saved.playlist.id, 0).map { it.songId },
                )
                val repeated = UnifiedPlaylistImporter.executeImport(manager, "Partial", tracks + unreachable, existing) {}.getOrThrow()
                assertEquals(1, repeated.importedTracks)
                assertEquals(2, database.dao().checkInPlaylist(saved.playlist.id, "cdefghijklm"))
                outage.set(true)
                val unavailableCache =
                    YouTubeRepository(
                        tube,
                        databaseProvider = { database },
                        offlineSongAvailabilityProvider = { OfflineSongAvailability { error("Offline index unavailable") } },
                    )
                val isolated = PlaylistImportManager(database, unavailableCache).resolveImportTracks(tracks, destination, null)
                assertEquals(listOf(unreachable), isolated.failed)
                assertEquals(listOf(direct, direct), isolated.matches.map { it.first })
                val offline =
                    YouTubeRepository(
                        tube,
                        databaseProvider = { database },
                        offlineSongAvailabilityProvider = { OfflineSongAvailability { setOf("cdefghijklm") } },
                    )
                val recovered = PlaylistImportManager(database, offline).resolveImportTracks(partial.failed, destination, null)
                assertEquals(
                    unreachable.videoId,
                    recovered.matches
                        .single()
                        .second.id,
                )

                assertFailsWith<CancellationException> {
                    manager.resolveImportTracks(listOf(direct), destination, null) { _, _, _ -> throw CancellationException() }
                }
                tube.cookie = "SAPISID=other-account"
                assertFailsWith<CancellationException> { manager.importResolvedTracks("Stale", partial, destination, null) }
                assertFailsWith<CancellationException> {
                    manager
                        .importVerbose(
                            "Stale",
                            partial.matches.map { it.second },
                            PlaylistImportManager.Destination.NewSynced,
                            session = partial.session,
                        ).getOrThrow()
                }
                assertNull(database.dao().findPlaylistByName("Stale"))
            } finally {
                Settings.replaceSharedForTest(null)
                tube.close()
                client.close()
                database.close()
                Files.deleteIfExists(path)
            }
        }

    @Test
    fun pastedYouTubePlaylistsPreserveOccurrencesAndRejectInvalidOrEmptySources() =
        runBlocking {
            val path = Files.createTempFile("playlist-input", ".db")
            Files.deleteIfExists(path)
            val database = getDatabaseBuilder(path.toFile()).build()
            val sourceSongs = listOf("abcdefghijk", "bcdefghijkl", "abcdefghijk")
            val sourceTitle = "Source playlist"
            val client =
                HttpClient(
                    MockEngine { request ->
                        val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                        val ids = if (body["browseId"]?.jsonPrimitive?.content == "VLPLempty12345") emptyList() else sourceSongs
                        respond(playlist(ids, sourceTitle), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    },
                ) { install(ContentNegotiation) { json() } }
            val tube = InnerTube(client, retryDelay = {})
            val titles = PlaylistImportFallbackTitles("Playlist", "Imported playlist", "Album", "Track")
            Settings.replaceSharedForTest(Settings(MapSettings()))
            try {
                val manager = PlaylistImportManager(database, YouTubeRepository(tube))
                for (input in listOf(
                    "https://MUSIC.YOUTUBE.COM/playlist?list=PLsource12345",
                    "https://YOUTU.BE/example?list=PLsource12345",
                    "PLsource12345",
                )) {
                    val loaded = manager.prepareFromInput(input, titles).getOrThrow()
                    assertEquals("PLsource12345", loaded.sourceYouTubePlaylistId)
                    assertEquals(sourceSongs, loaded.tracks.map { it.videoId })
                    assertEquals(sourceTitle, loaded.title)
                }
                val invalid = manager.prepareFromInput("https://MUSIC.YOUTUBE.COM/playlist", titles).exceptionOrNull()
                assertEquals(ImportErrorKey.InvalidYouTubeUrl, assertIs<ImportException>(invalid).errorKey)
                val empty = manager.prepareFromInput("https://music.youtube.com/playlist?list=PLempty12345", titles).exceptionOrNull()
                assertEquals(ImportErrorKey.NoTracksToImport, assertIs<ImportException>(empty).errorKey)
                val text = manager.prepareFromInput("Artist - Song", titles).getOrThrow()
                assertEquals("Song", text.tracks.single().title)
                assertEquals("Artist", text.tracks.single().artist)
            } finally {
                Settings.replaceSharedForTest(null)
                tube.close()
                client.close()
                database.close()
                Files.deleteIfExists(path)
            }
        }

    @Test
    fun matchingDoesNotUndoLocalPlaylistEdits() =
        runBlocking {
            val path = Files.createTempFile("playlist-edits", ".db")
            Files.deleteIfExists(path)
            val database = getDatabaseBuilder(path.toFile()).build()
            val client = HttpClient(MockEngine { error("Local imports need no network") })
            val tube = InnerTube(client, retryDelay = {})
            Settings.replaceSharedForTest(Settings(MapSettings()))
            try {
                val manager = PlaylistImportManager(database, YouTubeRepository(tube))
                val original = PlaylistEntity(name = "Original", isLocal = true)
                val destination = PlaylistImportManager.Destination.EXISTING(original)
                val songs = listOf(SongItem("song-1", "Song", null, emptyList(), null))
                database.dao().insert(original.copy(name = "Renamed"))
                manager.importVerbose(original.name, songs, destination).getOrThrow()
                assertEquals("Renamed", database.dao().findPlaylistEntity(original.id)?.name)

                database.dao().deletePlaylistById(original.id)
                assertTrue(manager.importVerbose(original.name, songs, destination).isFailure)
                assertNull(database.dao().findPlaylistEntity(original.id))
            } finally {
                Settings.replaceSharedForTest(null)
                tube.close()
                client.close()
                database.close()
                Files.deleteIfExists(path)
            }
        }

    @Test
    fun vkTransferCoalescesMatchingSearchesAndIsolatesSessions() =
        runBlocking {
            val path = Files.createTempFile("vk-search-cache", ".db")
            Files.deleteIfExists(path)
            val database = getDatabaseBuilder(path.toFile()).build()
            val requests = AtomicInteger()
            val client =
                HttpClient(
                    MockEngine {
                        requests.incrementAndGet()
                        respond(
                            """{"contents":{"sectionListRenderer":{"contents":[
                                {"musicShelfRenderer":{"title":{"runs":[{"text":"Songs"}]},"contents":[
                                  {"musicResponsiveListItemRenderer":{
                                    "playlistItemData":{"videoId":"shared-song"},
                                    "flexColumns":[
                                      {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Shared Song"}]}}},
                                      {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[
                                        {"text":"Artist"},{"text":" • "},{"text":"Album"},{"text":" • "},{"text":"3:20"}
                                      ]}}}
                                    ]
                                  }}
                                ]}}
                            ]}}}""",
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    },
                ) { install(ContentNegotiation) { json() } }
            val tube = InnerTube(client, retryDelay = {}).apply { cookie = "SAPISID=test" }
            Settings.replaceSharedForTest(Settings(MapSettings()))
            try {
                val manager = PlaylistImportManager(database, YouTubeRepository(tube))
                val session = manager.currentTransferSession()
                val first = CsvTrack("Shared Song", "Artist", null)
                val restoredTrack = CsvTrack("Restored Song", "Artist", null)
                val restoredSong = SongItem("restored-song", "Restored Song", null, emptyList(), null)
                val second = CsvTrack("Shared Song", "Artist", null, durationSeconds = 200)
                val resolved = mutableListOf<Int>()
                val progress = mutableListOf<Pair<Int, Int>>()
                val resolution =
                    manager.resolveImportTracksForTransfer(
                        tracks = listOf(first, restoredTrack, second),
                        expectedSession = session,
                        restored = mapOf(1 to (TrackResolution.Matched(restoredTrack, restoredSong) to emptyList())),
                        onResolved = { index, _, _ -> resolved += index },
                        onProgress = { done, total, _ -> progress += done to total },
                    )
                assertEquals(listOf("shared-song", "restored-song", "shared-song"), resolution.matches.map { it.second.id })
                assertEquals(1, requests.get())
                assertEquals(setOf(0, 2), resolved.toSet())
                assertEquals(3 to 3, progress.last())
                assertTrue(progress.all { it.second == 3 })

                tube.cookie = "SAPISID=other"
                assertFailsWith<CancellationException> {
                    manager.resolveImportTracksForTransfer(
                        tracks = listOf(first),
                        expectedSession = session,
                    )
                }
                assertEquals(1, requests.get())

                val otherResolution =
                    manager.resolveImportTracksForTransfer(
                        tracks = listOf(first),
                        expectedSession = manager.currentTransferSession(),
                    )
                assertEquals(listOf("shared-song"), otherResolution.matches.map { it.second.id })
                assertEquals(2, requests.get())
            } finally {
                Settings.replaceSharedForTest(null)
                tube.close()
                client.close()
                database.close()
                Files.deleteIfExists(path)
            }
        }

    @Test
    fun vkAnalyzeResolvesUniqueTracksWithoutWritingPlaylists() =
        runBlocking {
            val path = Files.createTempFile("vk-transfer", ".db")
            Files.deleteIfExists(path)
            val database = getDatabaseBuilder(path.toFile()).build()
            val ids = listOf("vid-one", "vid-two", "vid-three")
            val client =
                HttpClient(
                    MockEngine { request ->
                        val body = (request.body as TextContent).text
                        val id = ids.firstOrNull { it in body } ?: error("Unexpected request: $body")
                        val response =
                            if (id == "vid-three") {
                                "{}"
                            } else {
                                """{"queueDatas":[{"content":{"playlistPanelVideoRenderer":{
                                    "videoId":"$id","title":{"runs":[{"text":"Title $id"}]}
                                }}}]}"""
                            }
                        respond(response, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    },
                ) { install(ContentNegotiation) { json() } }
            val tube = InnerTube(client, retryDelay = {}).apply { cookie = "SAPISID=test" }
            Settings.replaceSharedForTest(Settings(MapSettings()))
            try {
                val manager = PlaylistImportManager(database, YouTubeRepository(tube))
                val transfer = VkTransfer(manager)
                val first = CsvTrack("Title one", "Artist", "vid-one")
                val second = CsvTrack("Title two", "Artist", "vid-two")
                val missing = CsvTrack("Title three", "Artist", "vid-three")
                val collections =
                    listOf(
                        VkCollection("a", "A", listOf(first, second)),
                        VkCollection("b", "B", listOf(first, missing)),
                    )
                val progress = mutableListOf<Pair<Int, Int>>()
                val review = transfer.analyze(collections, "Combined") { done, total -> progress += done to total }
                assertEquals(2, review.exact)
                assertEquals(listOf(missing), review.missing)
                assertTrue(review.ambiguous.isEmpty())
                assertTrue(review.failed.isEmpty())
                assertEquals(3 to 3, progress.last())
                assertNull(database.dao().findPlaylistByName("Combined"))
                assertNull(database.dao().findPlaylistByName("A"))
                assertNull(database.dao().findPlaylistByName("B"))
            } finally {
                Settings.replaceSharedForTest(null)
                tube.close()
                client.close()
                database.close()
                Files.deleteIfExists(path)
            }
        }

    @Test
    fun vkSaveRetriesSamePlaylistWithoutDuplicateCreationOrSongs() =
        runBlocking {
            val path = Files.createTempFile("vk-save", ".db")
            Files.deleteIfExists(path)
            val database = getDatabaseBuilder(path.toFile()).build()
            val ids = listOf("vid-one", "vid-two")
            val destinationSongs = mutableMapOf<String, MutableList<String>>()
            val failBrowse = AtomicBoolean(true)
            val failFirstAdd = AtomicBoolean(false)
            var creates = 0
            val client =
                HttpClient(
                    MockEngine { request ->
                        val bodyText = (request.body as? TextContent)?.text.orEmpty()
                        val bodyJson = runCatching { Json.parseToJsonElement(bodyText).jsonObject }.getOrNull()
                        val actions = bodyJson?.get("actions")?.jsonArray
                        val browseId = bodyJson?.get("browseId")?.jsonPrimitive?.content
                        val title = bodyJson?.get("title")?.jsonPrimitive?.content
                        val (content, status) =
                            when {
                                request.url.toString().contains("playlist/create") || title != null -> {
                                    creates++
                                    val id = "PL$creates"
                                    destinationSongs[id] = mutableListOf()
                                    """{"playlistId":"VL$id"}""" to HttpStatusCode.OK
                                }

                                actions == null && ids.any { it in bodyText } -> {
                                    val id = ids.first { it in bodyText }
                                    """{"queueDatas":[{"content":{"playlistPanelVideoRenderer":{
                                        "videoId":"$id","title":{"runs":[{"text":"Title $id"}]}
                                    }}}]}""" to HttpStatusCode.OK
                                }

                                browseId?.removePrefix("VL") in destinationSongs -> {
                                    if (failBrowse.get()) {
                                        "{}" to HttpStatusCode.ServiceUnavailable
                                    } else {
                                        playlist(destinationSongs.getValue(browseId!!.removePrefix("VL"))) to HttpStatusCode.OK
                                    }
                                }

                                actions != null -> {
                                    val playlistId =
                                        bodyJson
                                            ?.get("playlistId")
                                            ?.jsonPrimitive
                                            ?.content
                                            ?.removePrefix("VL")
                                    val songs = destinationSongs.getValue(requireNotNull(playlistId))
                                    var failed = false
                                    for (element in actions) {
                                        val action = element.jsonObject
                                        if (action["action"]?.jsonPrimitive?.content == "ACTION_ADD_VIDEO") {
                                            val addedId = requireNotNull(action["addedVideoId"]).jsonPrimitive.content
                                            if (addedId == ids.first() && failFirstAdd.get()) {
                                                failed = true
                                                break
                                            }
                                            songs += addedId
                                        }
                                    }
                                    if (failed) {
                                        "{}" to HttpStatusCode.ServiceUnavailable
                                    } else {
                                        """{"status":"STATUS_SUCCEEDED"}""" to HttpStatusCode.OK
                                    }
                                }

                                else -> {
                                    error("Unexpected request ${request.url}: $bodyText")
                                }
                            }
                        respond(content, status, headersOf(HttpHeaders.ContentType, "application/json"))
                    },
                ) { install(ContentNegotiation) { json() } }
            val tube = InnerTube(client, retryDelay = {}).apply { cookie = "SAPISID=test" }
            Settings.replaceSharedForTest(Settings(MapSettings()))
            try {
                val manager = PlaylistImportManager(database, YouTubeRepository(tube))
                val transfer = VkTransfer(manager)
                val collections =
                    listOf(
                        VkCollection(
                            "a",
                            "A",
                            listOf(
                                CsvTrack("Title one", "Artist", "vid-one"),
                                CsvTrack("Title two", "Artist", "vid-two"),
                            ),
                        ),
                    )
                val review = transfer.analyze(collections, "Combined") { _, _ -> }
                assertEquals(2, review.exact)
                assertTrue(runCatching { transfer.save(review, emptyMap()) { _, _ -> } }.isFailure)
                assertEquals(1, creates)
                assertTrue(destinationSongs.getValue("PL1").isEmpty())
                val created = requireNotNull(database.dao().findPlaylistByName("Combined"))
                assertTrue(database.dao().playlistSongMaps(created.id, 0).isEmpty())

                failBrowse.set(false)
                val firstRetry = transfer.save(review, emptyMap()) { _, _ -> }
                assertEquals(2, firstRetry.saved)
                assertEquals(1, firstRetry.playlists)
                assertEquals(1, creates)
                assertEquals(ids, destinationSongs.getValue("PL1"))
                assertEquals(ids, database.dao().playlistSongMaps(created.id, 0).map { it.songId })
                val firstRepeated = transfer.save(review, emptyMap()) { _, _ -> }
                assertEquals(2, firstRepeated.saved)
                assertEquals(1, firstRepeated.playlists)
                assertEquals(1, creates)
                assertEquals(ids, destinationSongs.getValue("PL1"))
                assertEquals(ids, database.dao().playlistSongMaps(created.id, 0).map { it.songId })

                val orderedName = "Ordered"
                val orderedReview = transfer.analyze(collections, orderedName) { _, _ -> }
                assertEquals(2, orderedReview.exact)
                failFirstAdd.set(true)
                val failedProgress = mutableListOf<Pair<Int, Int>>()
                val failure =
                    assertFailsWith<PlaylistImportManager.IncompleteImportException> {
                        transfer.save(orderedReview, emptyMap()) { done, total -> failedProgress += done to total }
                    }
                assertEquals(0, failure.importedSongCount)
                assertEquals(2, failure.failedSongCount)
                assertEquals(listOf(1 to 2), failedProgress)
                assertEquals(2, creates)
                assertTrue(destinationSongs.getValue("PL2").isEmpty())
                val ordered = requireNotNull(database.dao().findPlaylistByName(orderedName))
                assertTrue(database.dao().playlistSongMaps(ordered.id, 0).isEmpty())
                assertEquals(ids, database.dao().playlistSongMaps(created.id, 0).map { it.songId })

                failFirstAdd.set(false)
                val retryProgress = mutableListOf<Pair<Int, Int>>()
                val orderedRetry = transfer.save(orderedReview, emptyMap()) { done, total -> retryProgress += done to total }
                assertEquals(2, orderedRetry.saved)
                assertEquals(1, orderedRetry.playlists)
                assertEquals(listOf(1 to 2, 2 to 2), retryProgress)
                assertEquals(2, creates)
                assertEquals(ids, destinationSongs.getValue("PL2"))
                assertEquals(ordered.id, requireNotNull(database.dao().findPlaylistByName(orderedName)).id)
                assertEquals(ids, database.dao().playlistSongMaps(ordered.id, 0).map { it.songId })
                val orderedRepeated = transfer.save(orderedReview, emptyMap()) { _, _ -> }
                assertEquals(2, orderedRepeated.saved)
                assertEquals(1, orderedRepeated.playlists)
                assertEquals(2, creates)
                assertEquals(ids, destinationSongs.getValue("PL2"))
                assertEquals(ids, database.dao().playlistSongMaps(ordered.id, 0).map { it.songId })

                val cancelledName = "Cancelled"
                val cancelledReview = transfer.analyze(collections, cancelledName) { _, _ -> }
                val createsBeforeCancel = creates
                assertFailsWith<CancellationException> {
                    transfer.save(cancelledReview, emptyMap()) { done, _ ->
                        if (done == 1) throw CancellationException("Planned interruption")
                    }
                }
                assertEquals(createsBeforeCancel + 1, creates)
                val cancelledRemoteId = "PL${createsBeforeCancel + 1}"
                assertEquals(listOf("vid-one"), destinationSongs.getValue(cancelledRemoteId))
                val cancelled = requireNotNull(database.dao().findPlaylistByName(cancelledName))
                assertEquals(listOf("vid-one"), database.dao().playlistSongMaps(cancelled.id, 0).map { it.songId })

                val cancelledRetry = transfer.save(cancelledReview, emptyMap()) { _, _ -> }
                assertEquals(2, cancelledRetry.saved)
                assertEquals(1, cancelledRetry.playlists)
                assertEquals(createsBeforeCancel + 1, creates)
                assertEquals(ids, destinationSongs.getValue(cancelledRemoteId))
                assertEquals(cancelled.id, requireNotNull(database.dao().findPlaylistByName(cancelledName)).id)
                assertEquals(ids, database.dao().playlistSongMaps(cancelled.id, 0).map { it.songId })

                // A review stays bound to its session: after an account change a retry writes nothing.
                tube.cookie = "SAPISID=other-account"
                assertFailsWith<CancellationException> { transfer.save(cancelledReview, emptyMap()) { _, _ -> } }
                assertEquals(createsBeforeCancel + 1, creates)
                assertEquals(ids, destinationSongs.getValue(cancelledRemoteId))
                assertEquals(ids, database.dao().playlistSongMaps(cancelled.id, 0).map { it.songId })
            } finally {
                Settings.replaceSharedForTest(null)
                tube.close()
                client.close()
                database.close()
                Files.deleteIfExists(path)
            }
        }

    @Test
    fun vkSaveIsolatesDivergentPlansAndServerEditsAndReconcilesDelayedAdds() =
        runBlocking {
            val path = Files.createTempFile("vk-divergence", ".db")
            Files.deleteIfExists(path)
            val database = getDatabaseBuilder(path.toFile()).build()
            val rows =
                listOf(
                    CsvTrack("Title one", "Example", "vid-one"),
                    CsvTrack("Title two", "Example", "vid-two"),
                    CsvTrack("Title last", "Example", "vid-last"),
                )
            val collections = listOf(VkCollection("a", "A", rows))
            val destinationSongs = linkedMapOf<String, MutableList<String>>()
            val destinationNames = mutableMapOf<String, String>()
            val ambiguousTwo = AtomicBoolean(true)
            val failLast = AtomicBoolean(false)
            val pendingMisses = AtomicInteger()
            val vidTwoAdds = AtomicInteger()
            var creates = 0
            val client =
                HttpClient(
                    MockEngine { request ->
                        val bodyText = (request.body as? TextContent)?.text.orEmpty()
                        val bodyJson = runCatching { Json.parseToJsonElement(bodyText).jsonObject }.getOrNull()
                        val actions = bodyJson?.get("actions")?.jsonArray
                        val browseId = bodyJson?.get("browseId")?.jsonPrimitive?.content
                        val title = bodyJson?.get("title")?.jsonPrimitive?.content
                        val response =
                            when {
                                request.url.toString().contains("playlist/create") || title != null -> {
                                    val id = "PL${++creates}"
                                    destinationSongs[id] = mutableListOf()
                                    destinationNames[id] = title.orEmpty()
                                    """{"playlistId":"VL$id"}"""
                                }

                                actions == null && rows.any { row -> row.videoId?.let { it in bodyText } == true } -> {
                                    val id = rows.first { row -> row.videoId?.let { it in bodyText } == true }.videoId
                                    """{"queueDatas":[{"content":{"playlistPanelVideoRenderer":{
                                        "videoId":"$id","title":{"runs":[{"text":"Title $id"}]}
                                    }}}]}"""
                                }

                                browseId?.removePrefix("VL") in destinationSongs -> {
                                    val id = browseId!!.removePrefix("VL")
                                    val songs = destinationSongs.getValue(id)
                                    val stale = pendingMisses.getAndUpdate { if (it > 0) it - 1 else 0 } > 0
                                    playlist(if (stale) songs.filterNot { it == "vid-two" } else songs)
                                }

                                actions != null -> {
                                    val id =
                                        bodyJson
                                            .getValue("playlistId")
                                            .jsonPrimitive.content
                                            .removePrefix("VL")
                                    val songs = destinationSongs.getValue(id)
                                    var failed = false
                                    for (element in actions) {
                                        val action = element.jsonObject
                                        if (action["action"]?.jsonPrimitive?.content == "ACTION_ADD_VIDEO") {
                                            val added = requireNotNull(action["addedVideoId"]).jsonPrimitive.content
                                            if (added == "vid-two") vidTwoAdds.incrementAndGet()
                                            when {
                                                added == "vid-two" && ambiguousTwo.getAndSet(false) -> {
                                                    songs += added
                                                    pendingMisses.set(1)
                                                    failed = true
                                                }

                                                added == "vid-last" && failLast.getAndSet(false) -> {
                                                    failed = true
                                                }

                                                else -> {
                                                    songs += added
                                                }
                                            }
                                        }
                                    }
                                    if (failed) """{"status":"STATUS_FAILED"}""" else """{"status":"STATUS_SUCCEEDED"}"""
                                }

                                else -> {
                                    error("Unexpected request ${request.url}: $bodyText")
                                }
                            }
                        respond(response, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                    },
                ) { install(ContentNegotiation) { json() } }
            val tube = InnerTube(client, retryDelay = {}).apply { cookie = "SAPISID=test" }
            Settings.replaceSharedForTest(Settings(MapSettings()))
            try {
                val manager = PlaylistImportManager(database, YouTubeRepository(tube))
                val transfer = VkTransfer(manager)
                val analyzed = transfer.analyze(collections, "Combined") { _, _ -> }
                val middle = rows[1]
                val pick1 = analyzed.resolution.matches[1].second
                val pick2 = pick1.copy(id = "other-two")
                val pick3 = pick1.copy(id = "third-two")
                val options = mapOf(middle to listOf(pick1, pick2, pick3))

                fun review(name: String) =
                    VkReview(2, options, emptyList(), emptyList(), collections, name, analyzed.resolution, null, null)

                fun remoteFor(name: String): List<List<String>> =
                    destinationSongs.filterKeys { destinationNames[it] == name }.values.map { it.toList() }

                suspend fun localFor(name: String): List<List<String>> =
                    database.dao().allPlaylists().first().filter { it.name == name }.map { playlist ->
                        database.dao().playlistSongMaps(playlist.id, 0).map { it.songId }
                    }

                val combinedReview = review("Combined")
                val delayed = transfer.save(combinedReview, mapOf(middle to pick1)) { _, _ -> }
                assertEquals(3, delayed.saved)
                assertEquals(1, delayed.playlists)
                assertEquals(1, vidTwoAdds.get())
                assertEquals(listOf("vid-one", "vid-two", "vid-last"), remoteFor("Combined").single())
                assertEquals(listOf("vid-one", "vid-two", "vid-last"), localFor("Combined").single())

                // Unchanged retry of the same review, with the first read lagging behind:
                // neither the destination check nor the write snapshot may re-add vid-two.
                pendingMisses.set(1)
                val unchangedRetry = transfer.save(combinedReview, mapOf(middle to pick1)) { _, _ -> }
                assertEquals(3, unchangedRetry.saved)
                assertEquals(1, vidTwoAdds.get())
                assertEquals(listOf("vid-one", "vid-two", "vid-last"), remoteFor("Combined").single())
                assertEquals(listOf("vid-one", "vid-two", "vid-last"), localFor("Combined").single())

                val remoteCombinedId = destinationNames.entries.single { it.value == "Combined" }.key
                destinationSongs.getValue(remoteCombinedId).removeAt(0)
                val diverged = transfer.save(combinedReview, mapOf(middle to pick1)) { _, _ -> }
                assertEquals(3, diverged.saved)
                val combinedRemote = remoteFor("Combined")
                assertEquals(2, combinedRemote.size)
                assertTrue(listOf("vid-two", "vid-last") in combinedRemote)
                assertTrue(listOf("vid-one", "vid-two", "vid-last") in combinedRemote)
                val combinedLocal = localFor("Combined")
                assertEquals(2, combinedLocal.size)
                assertTrue(combinedLocal.all { it == listOf("vid-one", "vid-two", "vid-last") })

                // Editing the isolated replacement remotely must isolate again, never overwrite it.
                val isolatedId =
                    destinationNames.entries
                        .single { it.value == "Combined" && destinationSongs.getValue(it.key) == listOf("vid-one", "vid-two", "vid-last") }
                        .key
                destinationSongs.getValue(isolatedId).removeAt(0)
                val divergedAgain = transfer.save(combinedReview, mapOf(middle to pick1)) { _, _ -> }
                assertEquals(3, divergedAgain.saved)
                val combinedRemoteAgain = remoteFor("Combined")
                assertEquals(3, combinedRemoteAgain.size)
                assertEquals(2, combinedRemoteAgain.count { it == listOf("vid-two", "vid-last") })
                assertEquals(1, combinedRemoteAgain.count { it == listOf("vid-one", "vid-two", "vid-last") })
                val combinedLocalAgain = localFor("Combined")
                assertEquals(3, combinedLocalAgain.size)
                assertTrue(combinedLocalAgain.all { it == listOf("vid-one", "vid-two", "vid-last") })

                for (
                (name, retryChoices, expected) in
                listOf(
                    Triple("Repick", mapOf(middle to pick2), listOf("vid-one", "other-two", "vid-last")),
                    Triple("Third", mapOf(middle to pick3), listOf("vid-one", "third-two", "vid-last")),
                    Triple("Skip", emptyMap<CsvTrack, SongItem>(), listOf("vid-one", "vid-last")),
                )
                ) {
                    val namedReview = review(name)
                    failLast.set(true)
                    assertFailsWith<PlaylistImportManager.IncompleteImportException> {
                        transfer.save(namedReview, mapOf(middle to pick1)) { _, _ -> }
                    }
                    assertEquals(listOf(listOf("vid-one", "vid-two")), remoteFor(name))
                    assertEquals(listOf(listOf("vid-one", "vid-two")), localFor(name))
                    failLast.set(false)
                    val retried = transfer.save(namedReview, retryChoices) { _, _ -> }
                    assertEquals(expected.size, retried.saved)
                    assertEquals(1, retried.playlists)
                    val remote = remoteFor(name)
                    assertEquals(2, remote.size)
                    assertTrue(listOf("vid-one", "vid-two") in remote)
                    assertTrue(expected in remote)
                    val local = localFor(name)
                    assertEquals(2, local.size)
                    assertTrue(listOf("vid-one", "vid-two") in local)
                    assertTrue(expected in local)
                }
            } finally {
                Settings.replaceSharedForTest(null)
                tube.close()
                client.close()
                database.close()
                Files.deleteIfExists(path)
            }
        }

    @Test
    fun completeSourceUsesOneServerCopy() = verifyCopy("STATUS_SUCCEEDED", copyApplied = true, expectedCopies = 1, expectedAdds = 0)

    @Test
    fun rejectedCopyFallsBackToSongs() = verifyCopy("STATUS_FAILED", copyApplied = false, expectedCopies = 1, expectedAdds = 2)

    @Test
    fun uncertainCopyReconcilesBeforeFallback() = verifyCopy("STATUS_FAILED", copyApplied = true, expectedCopies = 1, expectedAdds = 0)

    @Test
    fun partialSourceSelectionUsesSongs() =
        verifyCopy("STATUS_SUCCEEDED", copyApplied = false, selectedCount = 1, expectedCopies = 0, expectedAdds = 1)

    @Test
    fun collectionsWithoutRemoteSourceUseSongs() =
        verifyCopy("STATUS_SUCCEEDED", copyApplied = false, sourceId = null, expectedCopies = 0, expectedAdds = 2)

    @Test
    fun duplicateSourceOccurrencesUseSongs() =
        verifyCopy(
            "STATUS_SUCCEEDED",
            copyApplied = false,
            sourceSongs = listOf("song-1", "song-2", "song-1"),
            expectedCopies = 0,
            expectedAdds = 2,
        )

    @Test
    fun existingDestinationOverlapUsesSongs() =
        verifyCopy(
            "STATUS_SUCCEEDED",
            copyApplied = false,
            existingSongs = listOf("song-1"),
            expectedCopies = 0,
            expectedAdds = 1,
        )

    private fun verifyCopy(
        copyStatus: String,
        copyApplied: Boolean,
        selectedCount: Int = 2,
        sourceId: String? = "PLsource",
        sourceSongs: List<String> = listOf("song-1", "song-2"),
        existingSongs: List<String> = emptyList(),
        expectedCopies: Int,
        expectedAdds: Int,
    ) = runBlocking {
        val path = Files.createTempFile("playlist-copy", ".db")
        Files.deleteIfExists(path)
        val database = getDatabaseBuilder(path.toFile()).build()
        val destinationSongs = existingSongs.toMutableList()
        var copies = 0
        var adds = 0
        var destinationReads = 0
        val client =
            HttpClient(
                MockEngine { request ->
                    val body = Json.parseToJsonElement((request.body as TextContent).text).jsonObject
                    val actions = body["actions"]?.jsonArray
                    val response =
                        if (actions != null) {
                            val action = actions.single().jsonObject
                            when (action["action"]?.jsonPrimitive?.content) {
                                "ACTION_ADD_PLAYLIST" -> {
                                    copies++
                                    if (copyApplied) destinationSongs.addAll(listOf("song-1", "song-2"))
                                    """{"status":"$copyStatus"}"""
                                }

                                "ACTION_ADD_VIDEO" -> {
                                    adds++
                                    destinationSongs.add(requireNotNull(action["addedVideoId"]).jsonPrimitive.content)
                                    """{"status":"STATUS_SUCCEEDED"}"""
                                }

                                else -> {
                                    error("Unexpected action: $action")
                                }
                            }
                        } else if (body["browseId"]?.jsonPrimitive?.content == "VLPLsource") {
                            playlist(sourceSongs)
                        } else {
                            destinationReads++
                            playlist(destinationSongs)
                        }
                    respond(response, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                },
            ) { install(ContentNegotiation) { json() } }
        val tube = InnerTube(client, retryDelay = {}).apply { cookie = "SAPISID=test" }
        Settings.replaceSharedForTest(Settings(MapSettings()))
        try {
            val manager = PlaylistImportManager(database, YouTubeRepository(tube))
            val destination = PlaylistEntity(id = "local-cache", name = "Destination", browseId = "PLdestination", isEditable = true)
            database.dao().insert(destination.copy(name = "Renamed during matching"))
            val songs = (1..selectedCount).map { SongItem("song-$it", "Song $it", null, emptyList(), null) }
            val result =
                manager
                    .importVerbose(
                        "Copy",
                        songs,
                        PlaylistImportManager.Destination.EXISTING(destination),
                        sourceYouTubePlaylistId = sourceId,
                    ).getOrThrow()
            assertEquals("Renamed during matching", database.dao().findPlaylistEntity(destination.id)?.name)
            assertEquals(selectedCount, result.importedSongCount)
            assertEquals(expectedCopies, copies)
            assertEquals(expectedAdds, adds)
            assertEquals(songs.map { it.id }, destinationSongs)
            assertEquals(if (copyStatus == "STATUS_FAILED" && copies > 0) 2 else 1, destinationReads)
            assertEquals(selectedCount, database.dao().playlistSongMaps(destination.id, 0).size)
        } finally {
            Settings.replaceSharedForTest(null)
            tube.close()
            client.close()
            database.close()
            Files.deleteIfExists(path)
        }
    }

    private fun playlist(
        ids: List<String>,
        title: String? = null,
    ): String {
        val rows =
            ids.joinToString(",") { id ->
                """{"musicResponsiveListItemRenderer":{
              "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$id"}]}}}],
              "playlistItemData":{"videoId":"$id"}
            }}"""
            }
        val header = title?.let { """"header":{"musicDetailHeaderRenderer":{"title":{"runs":[{"text":"$it"}]}}},""" }.orEmpty()
        return """{$header"contents":{"sectionListRenderer":{"contents":[{"musicPlaylistShelfRenderer":{"contents":[$rows]}}]}}}"""
    }
}
