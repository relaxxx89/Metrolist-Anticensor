package com.metrolist.shared.playlistimport

import com.metrolist.shared.model.AlbumTiny
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.MUSIC_VIDEO_TYPE_LIVE
import com.metrolist.shared.model.MUSIC_VIDEO_TYPE_OMV
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playlistimport.PlaylistImportManager.CsvTrack
import com.metrolist.shared.playlistimport.PlaylistImportManager.TrackResolution
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.vkimport.VK_MATCH_CHECKPOINT_TTL_MS
import com.metrolist.shared.vkimport.VkArchive
import com.metrolist.shared.vkimport.VkCheckpointOutcome
import com.metrolist.shared.vkimport.VkCheckpointRecord
import com.metrolist.shared.vkimport.VkLibraryException
import com.metrolist.shared.vkimport.VkLibraryFailure
import com.metrolist.shared.vkimport.VkLibraryReader
import com.metrolist.shared.vkimport.VkMatchCheckpointJournal
import com.metrolist.shared.vkimport.VkMatchCheckpointMemory
import com.metrolist.shared.vkimport.VkMatchCheckpointStore
import com.metrolist.shared.vkimport.VkWebReadException
import com.metrolist.shared.vkimport.VkWebReadFailure
import com.metrolist.shared.vkimport.VkWebReader
import com.metrolist.shared.vkimport.parseVkWebSample
import com.metrolist.shared.vkimport.restoreCheckpointOutcomes
import com.metrolist.shared.vkimport.vkMatchCheckpointKey
import com.russhwolf.settings.MapSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UniversalPlaylistParserTest {
    private suspend fun match(
        source: CsvTrack,
        results: List<SongItem>,
        cached: SongItem? = null,
    ) = matchPlaylistTrack(source, cached, { null }) { results }

    @Test
    fun importsOnlyTheRequestedRecordingAndCredits() =
        runTest {
            val source = CsvTrack("Signal", "Mira", null)
            val studio = song("studio")
            val guest = song("guest", "Signal (feat. Rio)")
            val duet = source.copy(artist = "Mira, Rio")
            val other = song("other", artist = "Other").copy(artists = listOf(ArtistTiny(null, "Other"), ArtistTiny(null, "Rio")))
            assertEquals(guest, match(duet, listOf(other, studio, guest)))
            assertNull(match(duet, listOf(other, studio, song("wrong", "Signal (feat. Tom)"))))
            val collaboration = studio.copy(artists = listOf(ArtistTiny(null, "Mira"), ArtistTiny(null, "Rio")))
            val reversed = collaboration.copy(artists = collaboration.artists.reversed())
            assertEquals(reversed, match(duet, listOf(reversed)))
            assertNull(match(source.copy(artist = "Mira feat. Rio"), listOf(reversed)))
            assertNull(match(source.copy(title = "Signal (feat. Rio)"), listOf(reversed)))
            for (title in listOf("Don't Stop", "Don’t Stop")) {
                val track = studio.copy(title = title)
                assertEquals(track, match(source.copy(title = "Dont Stop"), listOf(track)))
                assertNull(match(source.copy(title = "Don T Stop"), listOf(track)))
            }
            for (artists in listOf("Mira / Rio", "Mira+Rio", "Mira and Rio", "Mira&Rio", "Mira & Rio")) {
                assertEquals(collaboration, match(source.copy(artist = artists), listOf(studio, other, collaboration)))
            }
            assertNull(match(source, listOf(studio.copy(isUnavailable = true))))
            assertNull(match(source, listOf(studio.copy(album = AlbumTiny(null, "Live at the Garden")))))
            val live = song("live", "Signal (Live)")
            assertEquals(live, match(source.copy(title = "Signal - Live"), listOf(studio, live)))
            assertEquals(studio, match(source.copy(title = "Signal!"), listOf(studio, studio)))
            assertNull(match(source.copy(title = "Café"), listOf(song("other", "Cafe"))))
            val cafe = song("cafe", "Cafe\u0301")
            assertEquals(cafe, match(source.copy(title = "Café"), listOf(cafe)))
            val day = song("day", "दिन")
            assertEquals(day, match(source.copy(title = "दिन"), listOf(song("night", "दीन"), day)))
        }

    @Test
    fun guestCreditCanMoveBetweenTitleAndArtistListOnDuplicateReleases() =
        runTest {
            val source = CsvTrack("Signal", "Mira, Rio", null)
            val titleOnly = song("a", "Signal (feat. Rio)").copy(album = AlbumTiny(null, "Collection"), duration = 180)
            val both = titleOnly.copy(id = "b", artists = titleOnly.artists + ArtistTiny("rio", "Rio"))
            val artistsOnly = both.copy(id = "c", title = source.title)
            val releases = listOf(titleOnly, both, artistsOnly)
            for (results in listOf(releases, releases.reversed())) {
                assertEquals(titleOnly, match(source, results))
            }
            val edit = artistsOnly.copy(title = "Signal (Radio Edit)")
            val withSuffix = source.copy(title = "Signal feat. Rio - Radio Edit", artist = "Mira")
            assertEquals(edit, match(withSuffix, listOf(artistsOnly, edit)))
            val differentGuest = artistsOnly.copy(artists = titleOnly.artists + ArtistTiny("other", "Rio"))
            assertNull(match(source, listOf(titleOnly, both, differentGuest)))
        }

    @Test
    fun tiedBandAndDuetCreditsAreDifferentRecordings() =
        runTest {
            val source = CsvTrack("Signal", "Mira&Rio", null, album = "Signal", durationSeconds = 180)
            val band =
                song("band").copy(
                    artists = listOf(ArtistTiny("band-id", "Mira&Rio")),
                    album = AlbumTiny(null, source.album),
                    duration = 180,
                )
            val duet = band.copy(id = "duet", artists = listOf(ArtistTiny("mira", "Mira"), ArtistTiny("rio", "Rio")))
            assertEquals(duet, match(source, listOf(duet)))
            assertEquals(band, match(source, listOf(band, band.copy(id = "reissue"))))
            assertNull(match(source, listOf(band, duet)))
            assertNull(match(source, listOf(duet, band)))
            val unlinked = duet.copy(artists = listOf(ArtistTiny(null, "Mira"), ArtistTiny(null, "Rio")))
            assertNull(match(source, listOf(unlinked, band)))
        }

    @Test
    fun titleOnlyFilesRequireOneDistinctExactRecording() =
        runTest {
            val inputs =
                listOf(
                    PlaylistImportManager.parseCsv("Title\nSignal").single(),
                    UniversalPlaylistParser.parse("""[{"title":"Signal"}]""").single(),
                    UniversalPlaylistParser.parse("Signal").single(),
                )
            val exact = song("studio").copy(album = AlbumTiny(null, "Collection"), duration = 180)
            val otherArtist = exact.copy(id = "other", artists = listOf(ArtistTiny(null, "Other")))
            val duet = exact.copy(id = "duet", artists = listOf(ArtistTiny(null, "Other"), ArtistTiny(null, "Rio")))
            val remix = song("remix", "Signal (Remix)")
            for (track in inputs) {
                assertEquals(exact, match(track, listOf(remix, exact, exact)))
                assertEquals(duet, match(track, listOf(duet)))
                assertNull(match(track, listOf(duet, exact)))
                assertNull(match(track, listOf(remix)))
                assertNull(match(track, listOf(exact, otherArtist)))
                assertNull(match(track, emptyList(), cached = exact))
            }
            val withGuest = inputs.first().copy(title = "Signal (feat. Rio)")
            assertEquals(duet, match(withGuest, listOf(exact, duet)))
            assertNull(match(withGuest, listOf(exact)))
            assertNull(match(withGuest.copy(title = "Signal (feat. Tom)"), listOf(duet)))
            val withAlbum = inputs.first().copy(album = "Collection")
            val ambiguous =
                matchPlaylistTrack(withAlbum, null, { null }) { query ->
                    if ("Collection" in query) listOf(exact) else listOf(otherArtist)
                }
            assertNull(ambiguous)
            val inferred = UniversalPlaylistParser.parse("https://example.invalid/Signal.mp3").single()
            assertNull(match(inferred, listOf(exact)))

            val supplied = UniversalPlaylistParser.parse("#EXTM3U\n#EXTINF:180,Mira - Signal\nhttps://example.invalid/file").single()
            assertEquals(exact, match(supplied, listOf(exact)))
            assertNull(match(supplied, listOf(exact.copy(duration = 200))))
            val blocked = UniversalPlaylistParser.parse("""[{"title":"Signal","artist":"Mira","search_allowed":false}]""").single()
            val invalid = UniversalPlaylistParser.parse("""[{"title":"Signal","artist":"Mira","video_id":"invalid"}]""").single()
            val filename = UniversalPlaylistParser.parse("Signal.mp3").single()
            for (track in listOf(blocked, invalid, inferred, filename, supplied.copy(title = "https://example.invalid/file"))) {
                assertNull(matchPlaylistTrack(track, null, { error("No ID") }) { error("No search metadata") })
            }
        }

    @Test
    fun albumOnlyEditsAndMixesCannotReplaceTheOriginal() =
        runTest {
            val source = CsvTrack("Signal", "Mira", null)
            val original = song("original").copy(album = AlbumTiny(null, "Collection"))
            for (version in listOf("Radio Edit", "Extended Version", "Mono Mix")) {
                val album = "Signal ($version)"
                val edited = song("edit").copy(album = AlbumTiny(null, album))
                val request = source.copy(album = album)
                assertNull(match(request, listOf(original)))
                assertNull(match(source, listOf(edited)))
                assertEquals(edited, match(request, listOf(original, edited)))
            }
            val stereo = original.copy(album = AlbumTiny(null, "Signal (Stereo Mix)"), duration = 181)
            assertNull(match(source.copy(album = "Signal (Mono Mix)", durationSeconds = 180), listOf(stereo)))
            val concert = source.copy(album = "Signal (Live)", durationSeconds = 180)
            val studio = original.copy(duration = 180)
            val live = song("live").copy(album = AlbumTiny(null, concert.album), duration = 181)
            assertNull(match(concert, listOf(studio)))
            assertNull(match(source, listOf(live)))
            assertEquals(live, match(concert, listOf(studio, live)))
            val longLive = studio.copy(album = AlbumTiny(null, "Long Live"))
            assertEquals(longLive, match(source, listOf(longLive)))
            assertEquals(studio, match(source.copy(album = "Long Live"), listOf(studio)))
            val compilation = studio.copy(id = "reissue", album = AlbumTiny(null, "Anthology"))
            assertNotNull(match(source.copy(durationSeconds = 180), listOf(compilation, longLive)))
            for (album in listOf("Live", "Live!", "Signal (Live!)", "Signal [Live]", "Signal - LIVE", "Live at the Garden")) {
                val recording = studio.copy(album = AlbumTiny(null, album))
                assertNull(match(source, listOf(recording)))
                assertNull(match(source.copy(album = album), listOf(studio)))
            }
            val video = CsvTrack("Video", "India.Arie", null)
            val acousticSoul = song("video", video.title, video.artist).copy(album = AlbumTiny(null, "Acoustic Soul"))
            assertEquals(acousticSoul, match(video, listOf(acousticSoul)))
            for (album in listOf("MTV Unplugged", "Acoustic Sessions, Vol. 1", "Unplugged (Deluxe Edition)")) {
                val alternate = studio.copy(album = AlbumTiny(null, album))
                assertNull(match(source, listOf(alternate)))
                assertNull(match(source.copy(album = album), listOf(studio)))
                assertEquals(alternate, match(source.copy(album = album), listOf(alternate)))
            }
        }

    @Test
    fun versionsCanMoveBetweenTitleAndAlbumWithoutLosingRecordingDetails() =
        runTest {
            val source = CsvTrack("Signal", "Mira", null, album = "Collection (2011 Remastered)", durationSeconds = 180)
            val remaster = song("a").copy(album = AlbumTiny(null, "Collection (2011 Remaster)"), duration = 181)
            val onTitle = song("b", "Signal - Remastered 2011").copy(album = AlbumTiny(null, "Collection"), duration = 181)
            val wrongYear = song("c").copy(album = AlbumTiny(null, "Collection (2015 Remaster)"), duration = 180)
            val missingYear = song("d").copy(album = AlbumTiny(null, "Collection (Remaster)"), duration = 180)
            val results = listOf(remaster, onTitle, wrongYear, missingYear)
            val sameYear = onTitle.copy(title = "Signal - Remastered in 2011")
            assertEquals(sameYear, match(source, listOf(sameYear, wrongYear, missingYear)))
            assertNull(match(source, listOf(wrongYear, missingYear)))
            assertEquals(remaster, match(source, results))
            assertEquals(remaster, match(source, results.reversed()))
            for (edition in listOf("Digital Remaster", "Digitally Remastered", "Remastered Edition")) {
                val request = source.copy(album = "Collection 2011 $edition")
                assertEquals(remaster, match(request, listOf(remaster)))
                assertEquals(remaster, match(source.copy(album = "Collection (2011 $edition)"), listOf(remaster)))
                assertNull(match(request, listOf(missingYear, wrongYear)))
                val wrong = remaster.copy(album = AlbumTiny(null, "Collection 2015 $edition"))
                assertNull(match(request, listOf(wrong)))
            }

            val remix = source.copy(title = "Signal (Rio Remix)", album = "Signal (Remixes)")
            val named = song("named", remix.title).copy(duration = 180)
            assertEquals(named, match(remix, listOf(named)))
            assertNull(match(remix, listOf(song("anonymous", "Signal (Remix)"), song("other", "Signal (Tom Remix)"))))
            val live = source.copy(title = "Signal (Live)", album = "Live at the Garden")
            val concert = song("live", "Signal - Live at the Garden").copy(duration = 180)
            assertEquals(concert, match(live, listOf(concert)))
            assertNull(match(live, listOf(song("live", "Signal (Live)"), song("other", "Signal (Live at Wembley)"))))
        }

    @Test
    fun combinedLabelsPreserveYearsVenuesAndFeaturedArtists() =
        runTest {
            val source = CsvTrack("Signal (Live) (2011 Remaster)", "Mira", null)
            val combined = song("live", "Signal (Live, 2011 Remaster)")
            assertEquals(combined, match(source, listOf(combined)))
            assertNull(match(source, listOf(song("wrong", "Signal (Live, 2015 Remaster)"), song("missing", "Signal (Live)"))))
            val concert = source.copy(title = "Signal (Live in Austin, TX) (2011 Remaster)")
            val venue = song("concert", "Signal (Live in Austin, TX, 2011 Remaster)")
            assertEquals(venue, match(concert, listOf(venue)))
            assertNull(match(concert, listOf(combined, song("other", "Signal (Live in Austin, MN, 2011 Remaster)"))))

            val duet = source.copy(title = "Signal (Live) (feat. Rio)")
            val guest = song("duet", "Signal (Live, feat. Rio)")
            assertEquals(guest, match(duet, listOf(guest)))
            val creditFirst = song("first", "Signal (feat. Rio, Live)")
            assertEquals(creditFirst, match(duet, listOf(creditFirst)))
            for (delimiter in listOf(" - ", " – ", " — ", " / ")) {
                val remaster = source.copy(title = "Signal (feat. Rio${delimiter}2011 Remaster)")
                val exact = song("exact", "Signal (feat. Rio) (2011 Remaster)")
                assertEquals(exact, match(remaster, listOf(exact)))
                assertNull(
                    match(remaster, listOf(song("wrong", "Signal (feat. Rio) (2015 Remaster)"), song("plain", "Signal (feat. Rio)"))),
                )
            }
            val creditBetween = song("between", "Signal (Live, feat. Rio, 2011 Remaster)")
            assertEquals(creditBetween, match(source.copy(artist = "Mira, Rio"), listOf(creditBetween)))
            assertNull(match(duet, listOf(song("solo", "Signal (Live)"), song("other", "Signal (Live, feat. Tom)"))))
        }

    @Test
    fun bareLabelsNeedExplicitEvidenceAndLiveVideosNeedMatchingVersions() =
        runTest {
            val source = CsvTrack("Signal", "Mira", null)
            for (label in listOf("Remix", "Live", "Acoustic")) {
                val marked = song("a", "Signal ($label)").copy(album = AlbumTiny(null, "Collection"), duration = 180)
                val bare = marked.copy(id = "b", title = "Signal $label")
                assertEquals(bare, match(source.copy(title = marked.title), listOf(bare)))
                assertEquals(marked, match(source.copy(title = bare.title), listOf(marked)))
                assertEquals(marked, match(source.copy(title = marked.title), listOf(bare, marked)))
                assertNull(match(source, listOf(bare)))
            }
            assertNull(match(source.copy(title = "Signal (Rio Remix)"), listOf(song("generic", "Signal Remix"))))
            val ordinary = song("studio", "Long Live")
            val liveVideo = song("live", "Signal Live").copy(musicVideoType = MUSIC_VIDEO_TYPE_LIVE)
            assertEquals(liveVideo, match(source.copy(title = "Signal (Live)"), listOf(liveVideo)))
            assertEquals(ordinary, match(source.copy(title = ordinary.title), listOf(ordinary)))
            assertNull(match(source.copy(title = ordinary.title), listOf(ordinary.copy(musicVideoType = MUSIC_VIDEO_TYPE_LIVE))))
            val performance = ordinary.copy(title = "Long (Live)", musicVideoType = MUSIC_VIDEO_TYPE_LIVE)
            assertNull(match(source.copy(title = ordinary.title), listOf(performance)))

            val live = source.copy(title = "Signal (Live at Wembley)")
            val concert = song("concert", live.title).copy(musicVideoType = MUSIC_VIDEO_TYPE_LIVE)
            assertEquals(concert, match(live, listOf(concert)))
            assertNull(match(source, listOf(concert)))
            assertNull(match(live, listOf(concert.copy(title = "Signal (Live)"))))
            assertNull(match(live, listOf(concert.copy(musicVideoType = MUSIC_VIDEO_TYPE_OMV))))
        }

    @Test
    fun broaderSearchPreservesCreditsAndEarlierAmbiguities() =
        runTest {
            val track = CsvTrack("Signal (feat. Rio)", "Mira, Rio", null, album = "Collection")
            val exact = song("track", "Signal (feat. Rio)")
            val remix = song("remix", "Signal (Remix)")
            val live = song("live", "Signal (Live)")
            val results =
                mapOf(
                    "Signal (feat. Rio) Mira, Rio Collection" to listOf(remix),
                    "Signal (feat. Rio) Mira, Rio" to listOf(live),
                    "Signal Mira" to listOf(exact),
                )
            assertEquals(exact, matchPlaylistTrack(track, null, { null }) { results[it].orEmpty() })
            val ambiguous =
                matchPlaylistTrack(track, null, { null }) { query ->
                    if (query.endsWith("Collection")) listOf(exact, exact.copy(id = "other")) else listOf(exact)
                }
            assertNull(ambiguous)
            val cancelled = runCatching { matchPlaylistTrack(track, null, { null }) { throw CancellationException() } }
            assertTrue(cancelled.exceptionOrNull() is CancellationException)
        }

    @Test
    fun failedMatchesOfferAtMostThreeRelatedSearchAlternatives() =
        runTest {
            val source = CsvTrack("Signal", "Mira", null, durationSeconds = 180)
            val live = song("live", "Signal (Live)")
            val remix = song("remix", "Signal (Remix)")
            val long = song("long", "Signal").copy(duration = 240)
            val acoustic = song("acoustic", "Signal (Acoustic)")
            val unrelatedTitle = song("other-title", "Other")
            val unrelatedArtist = song("other-artist", "Signal", "Other")
            val local = song("local", "Signal").copy(isLocal = true)
            val unavailable = song("unavailable", "Signal").copy(isUnavailable = true)
            val podcast = song("podcast", "Signal").copy(podcastId = "p")
            var captured: List<SongItem>? = null
            val result =
                matchPlaylistTrack(
                    source = source,
                    cached = null,
                    lookup = { null },
                    search = { listOf(local, unavailable, unrelatedTitle, unrelatedArtist, live, remix, long, acoustic, podcast) },
                    onCandidates = { captured = it },
                )
            assertNull(result)
            assertEquals(listOf("long", "live", "remix"), captured?.map(SongItem::id))

            var callbackInvoked = false
            val matched =
                matchPlaylistTrack(
                    source = source,
                    cached = null,
                    lookup = { null },
                    search = { listOf(live, song("studio", "Signal").copy(duration = 180)) },
                    onCandidates = { callbackInvoked = true },
                )
            assertNotNull(matched)
            assertTrue(!callbackInvoked)
        }

    @Test
    fun equivalentAlbumReleasesAgreeButCompetingVersionsStayUnmatched() =
        runTest {
            val source = CsvTrack("Blackest Eyes", "Porcupine Tree", null)
            val original =
                song("album-a", source.title, source.artist).copy(
                    artists = listOf(ArtistTiny("porcupine-tree", source.artist)),
                    album = AlbumTiny("release-a", "In Absentia"),
                    duration = 265,
                )
            val reissue = original.copy(id = "album-b", album = AlbumTiny("release-b", "In Absentia"), duration = 264)
            val otherArtist = song("other", source.title, "Apache").copy(duration = 263)
            val acoustic = song("acoustic", "Blackest Eyes (acoustic fragmented version)", "Laura Rue")
            val results = listOf(original, reissue, otherArtist, acoustic)

            val selected = match(source, results)
            assertEquals(original, selected)
            assertEquals(selected, match(source, results.reversed()))
            assertEquals(reissue, match(source.copy(durationSeconds = 264), results))
            assertEquals(reissue, match(source, listOf(reissue), cached = original))
            assertEquals(reissue, match(source, results, cached = reissue))
            assertEquals(original, match(source.copy(durationSeconds = 265), results, cached = reissue))
            assertNull(match(source, listOf(original, reissue.copy(duration = 280)), cached = reissue))
            assertNull(match(source, emptyList(), cached = original))

            val copies = List(5) { original.copy(id = "copy-$it") }
            val conflicts =
                listOf(
                    reissue.copy(album = AlbumTiny(null, "In Absentia (Remastered)")),
                    reissue.copy(album = null),
                    reissue.copy(duration = null),
                    reissue.copy(duration = 270),
                    reissue.copy(isExplicit = true),
                    reissue.copy(artists = listOf(ArtistTiny("different-artist", source.artist))),
                    reissue.copy(isUploaded = true),
                )
            for (conflict in conflicts) {
                assertNull(match(source, copies + conflict.copy(id = "last")))
            }
            val differentTracks = listOf(original.copy(trackNumber = 1), reissue.copy(trackNumber = 2))
            assertNull(match(source, differentTracks))
            val spread = listOf(original, reissue.copy(duration = 263), reissue.copy(id = "album-c", duration = 266))
            assertNull(match(source, spread))
        }

    @Test
    fun distinguishesRecordingsBySourceLengthAndRecognizesCopiesAcrossAlbums() =
        runTest {
            val friday = CsvTrack("Friday", "Goldspot", null)
            val original =
                song("original", friday.title, friday.artist).copy(
                    album = AlbumTiny(null, "Tally Of The Yes Men"),
                    duration = 288,
                    trackNumber = 3,
                )
            val duplicate = original.copy(id = "reissue", album = AlbumTiny(null, "Tally of the Yes Men"))
            val collection = original.copy(id = "compilation", album = AlbumTiny(null, "Act to Change"), duration = 289, trackNumber = 7)
            val releases = listOf(collection, original, duplicate, song("unrelated", "Friday", "Outtake of Evil"))
            for (results in listOf(releases, releases.reversed())) {
                val selected = match(friday, results)
                assertEquals(original.id, selected?.id)
                assertEquals(collection.id, match(friday.copy(album = "Act to Change"), results)?.id)
            }
            assertNull(match(friday, listOf(collection, original), cached = duplicate))
            assertNull(match(friday, releases + collection.copy(id = "longer", duration = 320)))

            val juliet = CsvTrack("Check Yes Juliet", "We The Kings", null)
            val full = song("full", "Check Yes, Juliet", juliet.artist).copy(album = AlbumTiny(null, "We The Kings"), duration = 221)
            val short = song("short", juliet.title, juliet.artist).copy(album = AlbumTiny(null, "Check Yes Juliet"), duration = 193)
            val versions = listOf(short, full)
            assertEquals(full, match(juliet.copy(durationSeconds = 220), versions))
            assertEquals(short, match(juliet.copy(durationSeconds = 193), versions.reversed()))
            assertEquals(full, match(juliet.copy(album = "We The Kings"), versions))
            assertNull(match(juliet, versions))

            val land = CsvTrack("This Land Is Your Land", "Woody Guthrie", null, durationSeconds = 139)
            val first = song("first", land.title, land.artist).copy(album = AlbumTiny(null, "American Country Celebration"), duration = 139)
            val second = first.copy(id = "second", album = AlbumTiny(null, "Hard Travelin'"))
            val longer = first.copy(id = "long", album = AlbumTiny(null, "The Asch Recordings"), duration = 166)
            val other = first.copy(id = "other", album = AlbumTiny(null, "Anthology"), duration = 168)
            val songs = listOf(other, second, longer, first)
            assertEquals(first, match(land, songs))
            assertEquals(first, match(land, songs.reversed()))
            val differentAlbum = land.copy(album = "Missing collection")
            val tied = listOf(first.copy(duration = 138), second.copy(duration = 140))
            assertNull(match(differentAlbum, tied))
            assertNull(match(differentAlbum, tied.reversed()))
            assertEquals(second, match(land.copy(album = "Hard Travelin'"), songs))
            assertEquals(longer, match(land.copy(durationSeconds = 166), songs))
            assertNull(match(land.copy(durationSeconds = null), songs))
            val acoustic = second.copy(album = AlbumTiny(null, "Acoustic Sessions"))
            assertNull(match(land, listOf(first, acoustic)))
            val closeVersions = listOf(first.copy(duration = 140), acoustic)
            assertNull(match(land, closeVersions))
            assertEquals(acoustic, match(land.copy(album = "Acoustic Sessions"), closeVersions))
            assertNull(match(land.copy(album = "Acoustic Sessions"), listOf(first)))
            val remaster = land.copy(title = "This Land Is Your Land - Remastered 2011", artist = "The Woody Guthrie")
            assertEquals(first, match(remaster, listOf(longer, first)))
            assertNull(match(remaster, listOf(first.copy(duration = 143))))
            assertNull(match(remaster, listOf(first.copy(title = "This Land Is Your Land (Remastered 1999)"))))
            val explicit = second.copy(isExplicit = true)
            assertNull(match(land, listOf(first, explicit)))
            assertEquals(explicit, match(land.copy(isExplicit = true), listOf(first, explicit)))
            assertEquals(first, match(land.copy(isExplicit = false), listOf(explicit, first)))
        }

    private fun song(
        id: String,
        title: String = "Signal",
        artist: String = "Mira",
    ) = SongItem(id, title, null, listOf(ArtistTiny(null, artist)), null)

    @Test
    fun fileImportsKeepDurationUnitsForMatching() {
        val csv =
            PlaylistImportManager.parseCsv(
                "Track Name,Artist,Duration (ms)\nCheck Yes Juliet,We The Kings,221700\nFriday,Goldspot,-1",
            )
        assertEquals(listOf(221L, null), csv.map { it.durationSeconds })
        val clocks =
            PlaylistImportManager.parseCsv(
                "Title,Artist,Duration\nFriday,Goldspot,4:48\nOther,Goldspot,3:67\nMore,Goldspot,288000",
            )
        assertEquals(listOf(288L, null, null), clocks.map { it.durationSeconds })
        val uneven =
            PlaylistImportManager.parseCsv(
                "Title,Artist,Duration,Duration (ms)\nShort,Mira\nTwo,Mira,2:30,165000\nFallback,Mira,,91000",
            )
        assertEquals(listOf(null, 150L, 91L), uneven.map { it.durationSeconds })
        val tracks =
            UniversalPlaylistParser.parse(
                """[{"title":"Friday","album":{"name":"Tally Of The Yes Men"},"duration_ms":288500},
                   {"title":"This Land Is Your Land","album":"Hard Travelin'","durationSeconds":139},
                   {"title":"Other","album":null,"durationMs":{}}]""",
            )
        assertEquals(listOf("Tally Of The Yes Men", "Hard Travelin'", ""), tracks.map { it.album })
        assertEquals(listOf(288L, 139L, null), tracks.map { it.durationSeconds })
    }

    @Test
    fun onlyExplicitFileTitlesBecomeCustomMetadata() {
        val inputs =
            listOf(
                """[{"title":"Renamed song","videoId":"abcdefghijk"},{"videoId":"bcdefghijkl"}]""",
                "title,url\nRenamed song,abcdefghijk\n,bcdefghijkl",
                "#EXTM3U\n#EXTINF:-1,Artist - Renamed song\nhttps://youtu.be/abcdefghijk\nhttps://youtu.be/bcdefghijkl",
            )
        for (input in inputs) {
            val tracks = UniversalPlaylistParser.parse(input)
            assertEquals(listOf("Renamed song", null), tracks.map { it.customTitle })
        }
        val text = UniversalPlaylistParser.parse("Artist - Renamed song\nhttps://youtu.be/abcdefghijk\nbcdefghijkl")
        assertEquals(listOf("Renamed song", null, null), text.map { it.customTitle })
        val local = UniversalPlaylistParser.parse("#EXTM3U\nfile:///music/filename.mp3")
        assertNull(local.single().customTitle)
    }

    @Test
    fun parsesJsonTrackList() {
        val jsonInput =
            """
            [
                {"title": "Bohemian Rhapsody", "artist": "Queen"},
                {"name": "Hotel California", "artist": "Eagles", "videoId": "abcdefghijk"},
                {"trackName": "Stairway to Heaven", "artists": [{"name": "Led Zeppelin"}]}
            ]
            """.trimIndent()

        val tracks = UniversalPlaylistParser.parse(jsonInput)
        assertEquals(3, tracks.size)
        assertEquals("Bohemian Rhapsody", tracks[0].title)
        assertEquals("Queen", tracks[0].artist)
        assertEquals("Hotel California", tracks[1].title)
        assertEquals("abcdefghijk", tracks[1].videoId)
        assertEquals("Stairway to Heaven", tracks[2].title)
        assertEquals("Led Zeppelin", tracks[2].artist)
    }

    @Test
    fun parsesM3uFileWithExtInf() {
        val m3uInput =
            """
            #EXTM3U
            #EXTINF:354,Queen - Bohemian Rhapsody
            https://music.youtube.com/watch?v=fJ9rUzIMcZQ
            #EXTINF:390,Eagles - Hotel California
            /storage/emulated/0/Music/hotel_california.mp3
            """.trimIndent()

        val tracks = UniversalPlaylistParser.parse(m3uInput)
        assertEquals(2, tracks.size)
        assertEquals(listOf(354L, 390L), tracks.map { it.durationSeconds })
        assertEquals("Bohemian Rhapsody", tracks[0].title)
        assertEquals("Queen", tracks[0].artist)
        assertEquals("fJ9rUzIMcZQ", tracks[0].videoId)
        assertEquals("Hotel California", tracks[1].title)
        assertEquals("Eagles", tracks[1].artist)
    }

    @Test
    fun parsesM3uBomUtf16AndDoesNotTreatLocalNamesAsVideoIds() {
        val input =
            "#EXTM3U\r\n#EXT-X-VERSION:3\r\n#EXTINF:-1,Custom title\r\n" +
                "../Music/abcdefghijk.mp3\r\n#EXTINF:-1,Artist - YouTube song\r\n" +
                "https://www.youtube.com/watch?list=PL1234567890&v=dQw4w9WgXcQ\r\n"
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + input.toByteArray(Charsets.UTF_16LE)

        val tracks = UniversalPlaylistParser.parse(readPlaylistText(ByteArrayInputStream(utf16)))

        assertEquals(2, tracks.size)
        assertEquals("Custom title", tracks[0].title)
        assertNull(tracks[0].videoId)
        assertEquals("YouTube song", tracks[1].title)
        assertEquals("Artist", tracks[1].artist)
        assertEquals("dQw4w9WgXcQ", tracks[1].videoId)
        assertNull(UniversalPlaylistParser.extractVideoId("https://example.invalid/watch?v=dQw4w9WgXcQ"))
        assertNull(UniversalPlaylistParser.extractVideoId("file://youtube.com/watch?v=dQw4w9WgXcQ"))
        assertNull(UniversalPlaylistParser.extractVideoId("http:/watch?v=dQw4w9WgXcQ"))

        val csv = UniversalPlaylistParser.parse("title,artist,url\nLocal song,Local artist,file:///music/song.mp3?v=dQw4w9WgXcQ")
        assertEquals(1, csv.size)
        assertNull(csv.single().videoId)

        val relative = UniversalPlaylistParser.parse("#EXTM3U\nrelative/my+song.mp3")
        assertEquals("my+song", relative.single().title)
    }

    @Test
    fun resolvesM3uFilesWithoutSearchingForLookalikeYouTubeIds() {
        val tracks =
            UniversalPlaylistParser.parse(
                "#EXTM3U\n#EXTINF:-1,Local song\n../music/abcdefghijk.mp3\nfile:///music/dQw4w9WgXcQ.flac",
            ) { reference ->
                "file:///resolved/${reference.substringAfterLast('/')}"
            }

        assertEquals(2, tracks.size)
        assertNull(tracks[0].videoId)
        assertEquals("file:///resolved/abcdefghijk.mp3", tracks[0].directReference)
        assertTrue(tracks[0].isResolvedLocalReference)
        assertNull(tracks[1].videoId)
        assertTrue(tracks[1].isResolvedLocalReference)
    }

    @Test
    fun boundedReaderHandlesUtf16WithoutBomAndRejectsMalformedOrOversizedInput() {
        val utf16 = "#EXTM3U\nArtist - Song".toByteArray(Charsets.UTF_16LE)
        assertEquals("#EXTM3U\nArtist - Song", readPlaylistText(ByteArrayInputStream(utf16)))

        org.junit.Assert.assertThrows(Exception::class.java) {
            readPlaylistText(ByteArrayInputStream(byteArrayOf(0xC3.toByte(), 0x28)))
        }
        org.junit.Assert.assertThrows(Exception::class.java) {
            readPlaylistText(ByteArrayInputStream("too long".toByteArray()), maxCharacters = 3)
        }
    }

    @Test
    fun parsesPlainTextTracklist() {
        val textInput =
            """
            1. Queen - Bohemian Rhapsody
            2. "Hotel California" by Eagles
            3. Pink Floyd - Comfortably Numb
            4. https://music.youtube.com/watch?v=dQw4w9WgXcQ
            5. AC/DC - Thunderstruck
            6. Performer - Love/Hate
            """.trimIndent()

        val tracks = UniversalPlaylistParser.parseImportable(textInput)
        assertEquals(6, tracks.size)
        assertEquals("Bohemian Rhapsody", tracks[0].title)
        assertEquals("Queen", tracks[0].artist)
        assertEquals("Hotel California", tracks[1].title)
        assertEquals("Eagles", tracks[1].artist)
        assertEquals("Comfortably Numb", tracks[2].title)
        assertEquals("Pink Floyd", tracks[2].artist)
        assertEquals("dQw4w9WgXcQ", tracks[3].videoId)
        assertEquals("AC/DC", tracks[4].artist)
        assertEquals("Thunderstruck", tracks[4].title)
        assertEquals("Performer", tracks[5].artist)
        assertEquals("Love/Hate", tracks[5].title)
    }

    @Test
    fun retainsProviderReferencesAndTheirSearchMetadata() {
        val tracks =
            UniversalPlaylistParser.parse(
                "title,artist,uri\n" +
                    "Spotify song,Spotify artist,spotify:track:abc123\n" +
                    "Apple song,Apple artist,https://music.apple.com/us/song/example/123\n" +
                    "Deezer song,Deezer artist,https://www.deezer.com/track/456",
            )

        assertEquals(listOf("Spotify song", "Apple song", "Deezer song"), tracks.map { it.title })
        assertEquals(listOf("Spotify artist", "Apple artist", "Deezer artist"), tracks.map { it.artist })
        assertEquals(
            listOf(
                "spotify:track:abc123",
                "https://music.apple.com/us/song/example/123",
                "https://www.deezer.com/track/456",
            ),
            tracks.map { it.directReference },
        )
        assertTrue(tracks.none { it.isResolvedLocalReference })
    }

    @Test
    fun parsesTabAndSemicolonDelimitedLists() {
        val tsvInput =
            """
            Track	Artist
            Song A	Artist A
            Song B	Artist B
            """.trimIndent()

        val tsvTracks = UniversalPlaylistParser.parse(tsvInput)
        assertEquals(2, tsvTracks.size)
        assertEquals("Song A", tsvTracks[0].title)
        assertEquals("Artist A", tsvTracks[0].artist)

        val csvSemicolon =
            """
            Song X;Artist X
            Song Y;Artist Y
            """.trimIndent()

        val semiTracks = UniversalPlaylistParser.parse(csvSemicolon)
        assertEquals(2, semiTracks.size)
        assertEquals("Song X", semiTracks[0].title)
        assertEquals("Artist X", semiTracks[0].artist)
    }

    @Test
    fun detectsProviderUrlsCorrectly() {
        assertEquals(
            ImportSourceType.SPOTIFY,
            UnifiedPlaylistImporter.detectSource("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M"),
        )
        assertEquals(
            ImportSourceType.APPLE_MUSIC,
            UnifiedPlaylistImporter.detectSource("https://music.apple.com/us/playlist/todays-hits/pl.f4d106fed2bd41149aaacabb233eb5eb"),
        )
        assertEquals(
            ImportSourceType.DEEZER,
            UnifiedPlaylistImporter.detectSource("https://www.deezer.com/playlist/3155776842"),
        )
        assertEquals(
            ImportSourceType.YOUTUBE,
            UnifiedPlaylistImporter.detectSource("https://music.youtube.com/playlist?list=RDCLAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY"),
        )
        assertEquals(
            ImportSourceType.TIDAL,
            UnifiedPlaylistImporter.detectSource("https://tidal.com/browse/playlist/12345"),
        )
        assertEquals(
            ImportSourceType.AMAZON,
            UnifiedPlaylistImporter.detectSource("https://music.amazon.com/playlists/B012345"),
        )
    }

    @Test
    fun extractsAppleMusicUserTokenFromCookieHeader() {
        val cookie1 = "media-user-token=AgAAAA...xyz; other-cookie=123"
        assertEquals("AgAAAA...xyz", AppleMusicPlaylistImporter.extractAppleMusicUserToken(cookie1))

        val cookie2 = "itunes=test; media-user-token=token_abc_123"
        assertEquals("token_abc_123", AppleMusicPlaylistImporter.extractAppleMusicUserToken(cookie2))

        val cookieNone = "session=xyz; token=abc"
        assertEquals(null, AppleMusicPlaylistImporter.extractAppleMusicUserToken(cookieNone))

        assertEquals(null, AppleMusicPlaylistImporter.extractAppleMusicUserToken(null))
        assertEquals(null, AppleMusicPlaylistImporter.extractAppleMusicUserToken(""))
    }

    @Test
    fun handlesLargeTracklistSafely() {
        val largeBuilder = StringBuilder()
        for (i in 1..15_000) {
            largeBuilder.append("Artist $i - Song $i\n")
        }
        val tracks = UniversalPlaylistParser.parse(largeBuilder.toString())
        assertEquals(15_000, tracks.size)
        assertEquals("Song 10000", tracks[9999].title)
        assertEquals("Artist 10000", tracks[9999].artist)
    }

    @Test
    fun amazonEmbedListsEveryTrackOrFails() =
        runTest {
            val requests = mutableListOf<String>()
            var html = AMAZON_EMBED
            val client =
                HttpClient(
                    MockEngine(
                        MockEngineConfig().apply {
                            dispatcher = StandardTestDispatcher(testScheduler)
                            addHandler { request ->
                                requests += request.url.toString()
                                val curated = "B0DH4YKZRJ" in request.url.toString()
                                if (curated && request.url.parameters["musicTerritory"] != "DE") {
                                    respond("", HttpStatusCode.NotFound)
                                } else {
                                    respond(html)
                                }
                            }
                        },
                    ),
                )
            Settings.replaceSharedForTest(Settings(MapSettings()))
            AmazonMusicPlaylistImporter.resetClientForTests(client)
            try {
                val user = "https://music.amazon.com/user-playlists/c7620e5f5d2a45b69af35dff06e3ef4dc2a0"
                val playlist = AmazonMusicPlaylistImporter.loadPlaylist(user).getOrThrow()
                assertEquals("90s HITS | R&B", playlist.title)
                assertEquals("https://m.media-amazon.com/images/I/cover._SY176_.jpg", playlist.coverUrl)
                assertEquals(
                    listOf("No Scrubs" to "TLC", "Don't Let Go (Love)" to "En Vogue & Friends"),
                    playlist.tracks.map { it.title to it.artist },
                )
                assertEquals(listOf(true, null), playlist.tracks.map { it.isExplicit })
                assertEquals("https://music.amazon.com/embed/c7620e5f5d2a45b69af35dff06e3ef4dc2a0", requests.single())

                val curated = "https://music.amazon.de/playlists/B0DH4YKZRJ?musicTerritory=US"
                assertEquals(playlist.tracks, AmazonMusicPlaylistImporter.loadPlaylist(curated).getOrThrow().tracks)

                val album = AmazonMusicPlaylistImporter.loadPlaylist("https://music.amazon.com/albums/B0025ZS3YS").getOrThrow()
                assertEquals(setOf("90s HITS | R&B"), album.tracks.map { it.album }.toSet())

                html = AMAZON_EMBED.replace("aria-setsize=\"2\"", "aria-setsize=\"3\"")
                val incomplete = AmazonMusicPlaylistImporter.loadPlaylist(user).exceptionOrNull()
                assertEquals(ImportErrorKey.IncompleteSource, (incomplete as ImportException).errorKey)
            } finally {
                AmazonMusicPlaylistImporter.resetClientForTests()
                Settings.replaceSharedForTest(null)
                client.close()
            }
        }

    @Test
    fun vkArchiveReadsOfficialZipWithPrefixPagesEntitiesAndPrivateContentIgnored() {
        val page0 =
            vkHtml(
                crumbs = listOf("Профиль", "Музыка", "Моя музыка"),
                tracks =
                    listOf(
                        "Artist &mdash; Song &amp; More" to "4:45",
                        "Второй &nbsp;&mdash;&nbsp;Трек" to "3:07",
                    ),
            ).toByteArray(Charsets.UTF_8)
        val page50 =
            vkHtml(
                charset = "windows-1251",
                crumbs = listOf("Профиль", "Музыка", "Моя музыка"),
                tracks =
                    listOf(
                        "Кино &mdash; Группа крови" to "2:30",
                        "Ария — Улица роз" to "4:00",
                    ),
            ).toByteArray(vkCp1251)
        val page100 =
            vkHtml(
                crumbs = listOf("Профиль", "Музыка", "Моя музыка"),
                tracks = listOf("Кино — Звезда по имени Солнце" to "5:02"),
            ).toByteArray(vkCp1251)
        val albumPage0 =
            vkHtml(
                charset = "windows-1251",
                crumbs = listOf("Профиль", "Музыка", "Дорожная"),
                tracks = listOf("Кино &mdash; Восьмиклассница" to "3:40"),
            ).toByteArray(vkCp1251)
        val albumPage50 =
            vkHtml(
                charset = "windows-1251",
                crumbs = listOf("Профиль", "Музыка", "Дорожная"),
                tracks = listOf("Кино &mdash; Мама, анархия" to "4:12"),
            ).toByteArray(vkCp1251)
        val privatePage =
            vkHtml(
                crumbs = listOf("Private"),
                tracks = listOf("Private &mdash; Ignore" to "1:00"),
            ).toByteArray(Charsets.UTF_8)

        withVkZip(
            mapOf(
                "vk_export/audio/audios0.html" to page0,
                "vk_export/audio/audios50.html" to page50,
                "vk_export/audio/audios100.html" to page100,
                "vk_export/audio/audio-albums/7/audios0.html" to albumPage0,
                "vk_export/audio/audio-albums/7/audios50.html" to albumPage50,
                "vk_export/friends/private.html" to privatePage,
                "vk_export/audio/notes.txt" to "<div class=\"audio__title\">Not &mdash; Html</div>".toByteArray(),
                "vk_export/audio/audios.html.bak" to page0,
            ),
        ) { file ->
            val collections = VkArchive.read(file, "Local library")
            assertEquals(listOf("main", "album:7"), collections.map { it.id })
            assertEquals(listOf("Local library", "Дорожная"), collections.map { it.title })
            assertEquals(listOf(true, false), collections.map { it.isLibrary })

            val library = collections[0]
            assertEquals(
                listOf("Song & More", "Трек", "Группа крови", "Улица роз", "Звезда по имени Солнце"),
                library.tracks.map { it.title },
            )
            assertEquals(listOf("Artist", "Второй", "Кино", "Ария", "Кино"), library.tracks.map { it.artist })
            assertEquals(listOf(285L, 187L, 150L, 240L, 302L), library.tracks.map { it.durationSeconds })
            assertTrue(library.tracks.all { it.videoId == null && it.customTitle == null })

            val album = collections[1]
            assertEquals(listOf("Восьмиклассница", "Мама, анархия"), album.tracks.map { it.title })
            assertEquals(listOf("Кино", "Кино"), album.tracks.map { it.artist })
            assertEquals(listOf(220L, 252L), album.tracks.map { it.durationSeconds })

            assertEquals(collections.map { it.id }, VkArchive.read(file, "Local library").map { it.id })
        }
    }

    @Test
    fun vkArchiveReadsStandaloneHtmlAndFallbackLibraryName() {
        val html =
            """
            <!DOCTYPE html>
            <html><head>
            <!-- <div class="audio__title">Comment &mdash; Decoy</div> -->
            <script>var x = '<div class="ui_crumb">Fake crumb</div><div class="audio__title">Script &mdash; Decoy</div>';</script>
            </head><body>
            <div class="audio_row">
              <div class="fl_l audio__title">Mira &ndash; Signal <span>(Live)</span></div>
              <span class="fl_r audio__duration">1:02:03</span>
            </div>
            <div class="audio_row">
              <div class="fl_l audio__title">Hyphen - Track</div>
              <span class="fl_r audio__duration">0:07</span>
            </div>
            <div class="audio_row">
              <div class="fl_l audio__title">Numeric &#8212; Entity</div>
              <span class="fl_r audio__duration">2:05</span>
            </div>
            <div class="audio_row">
              <div class="fl_l audio__title">Em—Dash</div>
            </div>
            <div class="audio_row">
              <div class="fl_l audio__title">Solo Title</div>
            </div>
            <div class="audio_row">
              <div class="fl_l audio__title">Bad - Duration</div>
              <span class="fl_r audio__duration">3:67</span>
            </div>
            </body></html>
            """.trimIndent()
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + html.toByteArray(Charsets.UTF_8)
        withVkHtml(bytes) { file ->
            val collection = VkArchive.read(file, "Fallback Library").single()
            assertEquals("main", collection.id)
            assertEquals("Fallback Library", collection.title)
            assertTrue(collection.isLibrary)
            assertEquals(
                listOf("Signal (Live)", "Track", "Entity", "Dash", "Solo Title", "Duration"),
                collection.tracks.map { it.title },
            )
            assertEquals(listOf("Mira", "Hyphen", "Numeric", "Em", "", "Bad"), collection.tracks.map { it.artist })
            assertEquals(listOf(3723L, 7L, 125L, null, null, null), collection.tracks.map { it.durationSeconds })
        }
    }

    @Test
    fun vkArchiveRejectsConflictingPrefixesAndSupportsSelectiveExtraction() {
        val page = vkHtml(tracks = listOf("Artist &mdash; One" to "1:00")).toByteArray()
        val albumPage =
            vkHtml(
                crumbs = listOf("Профиль", "Музыка", "Road Trip"),
                tracks = listOf("Artist &mdash; Two" to "2:00"),
            ).toByteArray()
        withVkZip(
            mapOf(
                "one/audio/audios0.html" to page,
                "two/audio/audio-albums/3/audios0.html" to albumPage,
            ),
        ) { file ->
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(file, "Local library") }
        }

        withVkZip(
            mapOf(
                "audio/audio-albums/5/audios0.html" to albumPage,
                "messages/private.html" to vkHtml(tracks = listOf("Private &mdash; Ignore" to "1:00")).toByteArray(),
            ),
        ) { file ->
            val album = VkArchive.read(file, "Local library").single()
            assertEquals("album:5", album.id)
            assertEquals("Road Trip", album.title)
            assertEquals(false, album.isLibrary)
            assertEquals(listOf("Two"), album.tracks.map { it.title })
        }

        val rootPage =
            vkHtml(
                crumbs = listOf("Профиль", "Музыка", "Saved"),
                tracks = listOf("Artist &mdash; Root" to "3:00"),
            ).toByteArray()
        withVkZip(mapOf("audios.html" to rootPage)) { file ->
            val collection = VkArchive.read(file, "Local library").single()
            assertEquals("main", collection.id)
            assertEquals("Local library", collection.title)
            assertTrue(collection.isLibrary)
            assertEquals(listOf("Root"), collection.tracks.map { it.title })
        }
    }

    @Test
    fun vkArchiveRejectsEmptyUnsupportedAndMalformedInput() {
        val empty = Files.createTempFile("vk-empty-", ".zip").toFile()
        try {
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(empty, "Library") }
        } finally {
            empty.delete()
        }
        withVkZip(emptyMap()) { file ->
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(file, "Library") }
        }
        withVkZip(
            mapOf(
                "friends/private.html" to
                    vkHtml(tracks = listOf("Private &mdash; Ignore" to "1:00")).toByteArray(),
            ),
        ) { file ->
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(file, "Library") }
        }
        withVkZip(
            mapOf(
                "audio/audios0.html" to
                    "<!DOCTYPE html><html><body><div class=\"audio__title\">Artist &mdash; Title</body></html>"
                        .toByteArray(),
            ),
        ) { file ->
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(file, "Library") }
        }
        withVkZip(
            mapOf(
                "messages/private/audios.html" to
                    vkHtml(tracks = listOf("Private &mdash; Ignore" to "1:00")).toByteArray(),
            ),
        ) { file ->
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(file, "Library") }
        }
        val invalidUtf8 =
            "<!DOCTYPE html><html><head><meta charset=\"utf-8\"></head><body><div class=\"audio__title\">Artist &mdash; "
                .toByteArray(Charsets.UTF_8) +
                byteArrayOf(0xC3.toByte(), 0x28.toByte()) +
                "</div><span class=\"audio__duration\">1:00</span></body></html>".toByteArray(Charsets.UTF_8)
        withVkZip(mapOf("audio/audios0.html" to invalidUtf8)) { file ->
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(file, "Library") }
        }
        withVkZip(
            mapOf(
                "audio/audios0.html" to
                    vkHtml(
                        charset = "iso-8859-1",
                        tracks = listOf("Artist &mdash; Title" to "1:00"),
                    ).toByteArray(),
            ),
        ) { file ->
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(file, "Library") }
        }
        withVkZip(
            mapOf(
                "../audio/audios0.html" to
                    vkHtml(tracks = listOf("Artist &mdash; Title" to "1:00")).toByteArray(),
            ),
        ) { file ->
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(file, "Library") }
        }
        val nested =
            "<!DOCTYPE html><html><body>" +
                "<div>".repeat(129) +
                "<div class=\"audio__title\">Artist &mdash; Title</div>" +
                "</div>".repeat(129) +
                "</body></html>"
        withVkZip(mapOf("audio/audios0.html" to nested.toByteArray())) { file ->
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(file, "Library") }
        }
        val corrupt = Files.createTempFile("vk-corrupt-", ".zip").toFile()
        try {
            corrupt.writeBytes(byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 3, 4, 0, 0))
            assertThrows(IOException::class.java) { VkArchive.read(corrupt, "Library") }
        } finally {
            corrupt.delete()
        }
    }

    @Test
    fun vkArchiveKeepsDurationsWithinTheirAudioRows() {
        val html =
            """
            <!DOCTYPE html><html><body><div class="audio_list">
            <div class="audio_row">
              <div class="fl_l audio__title">First &mdash; Missing Duration</div>
            </div>
            <div class="item">
              <div class="item__main">
                <span class="fl_r audio__duration">4:21</span>
                <div class="fl_l audio__title">Second &mdash; Leading Duration</div>
              </div>
            </div>
            <div class="audio_row">
              <div class="fl_l audio__title">Third &mdash; Ambiguous</div>
              <span class="fl_r audio__duration">1:00</span>
              <span class="fl_r audio__duration">2:00</span>
            </div>
            <div class="fl_l audio__title">Flat &mdash; One</div>
            <span class="fl_r audio__duration">1:00</span>
            <div class="fl_l audio__title">Flat &mdash; Two</div>
            <span class="fl_r audio__duration">2:00</span>
            </div></body></html>
            """.trimIndent()
        withVkHtml(html.toByteArray()) { file ->
            val tracks = VkArchive.read(file, "Library").single().tracks
            assertEquals(
                listOf("Missing Duration", "Leading Duration", "Ambiguous", "One", "Two"),
                tracks.map { it.title },
            )
            assertEquals(listOf(null, 261L, null, null, null), tracks.map { it.durationSeconds })
        }
    }

    @Test
    fun vkArchiveRejectsOversizedInputAndTooManyEntries() {
        val entries =
            linkedMapOf(
                "audio/audios0.html" to
                    vkHtml(tracks = listOf("Artist &mdash; One" to "1:00")).toByteArray(),
            )
        repeat(4096) { entries["friends/page$it.html"] = ByteArray(0) }
        withVkZip(entries) { file ->
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(file, "Library") }
        }

        val oversized = Files.createTempFile("vk-oversized-", ".zip").toFile()
        try {
            RandomAccessFile(oversized, "rw").use { file ->
                file.write("PK".toByteArray())
                file.setLength(512L * 1024 * 1024 + 1)
            }
            assertThrows(IllegalArgumentException::class.java) { VkArchive.read(oversized, "Library") }
        } finally {
            oversized.delete()
        }
    }

    @Test
    fun vkWebReaderAllowsOnlyRecognizedNavigationAndMusicPages() {
        val navigation =
            listOf(
                "https://vk.com/",
                "https://vk.com/audio",
                "https://www.vk.com/audios-71897180",
                "https://m.vk.ru/music/playlist/-173441691_44_30eb8045",
                "https://vk.com/audio?z=audio_playlist-173441691_44_secret",
                "https://id.vk.com/auth?app=1",
                "https://id.vk.ru/",
                "https://login.vk.com/?act=login",
                "https://oauth.vk.com/authorize",
                "https://vk.com:443/audio",
            )
        for (url in navigation) assertTrue(url, VkWebReader.allowNavigation(url))
        val blockedNavigation =
            listOf(
                "http://vk.com/audio",
                "https://vk.com@evil.com/audio",
                "https://vk.com:8443/audio",
                "https://evilvk.com/audio",
                "https://vk.com.evil.com/audio",
                "https://sub.vk.com/audio",
                "https://evil.com/",
                "https://vkid.ru/",
                "https://vkid.com/",
                "javascript:alert(1)",
                "https://vk.com:443\\@evil.com/",
                "https://vk.com/audio\n",
                "file:///etc/passwd",
                "",
            )
        for (url in blockedNavigation) assertFalse(url, VkWebReader.allowNavigation(url))

        val musicPages =
            listOf(
                "https://vk.com/audio",
                "https://vk.com/audio/",
                "https://vk.ru/audios",
                "https://www.vk.com/audios",
                "https://m.vk.com/audios-71897180",
                "https://vk.com/audios123",
                "https://vk.com/music",
                "https://vk.com/music/",
                "https://vk.com/music/playlist/-173441691_44",
                "https://vk.com/music/playlist/-173441691_44_30eb80456156deeffc",
                "https://vk.com/audios-71897180?z=audio_playlist-71897180_42_abc",
                "https://vk.ru/audio?z=audio_playlist123_456",
                "https://vk.com/audio?section=my",
                "https://vk.com/audio?z=audio_playlist1_2&foo=1",
                "https://vk.com/music/playlist/-1_2?section=my",
                "https://vk.com/music/album/-1_2",
            )
        for (url in musicPages) assertTrue(url, VkWebReader.isMusicPage(url))
        val notMusicPages =
            listOf(
                "https://vk.com/login",
                "https://id.vk.com/audio",
                "https://vk.com/audio/extra",
                "https://vk.com/audios-",
                "https://vk.com/music/playlist",
                "https://vk.com/music/playlist/",
                "https://vk.com/music/playlist/abc",
                "https://vk.com/audio?z=audio_playlist",
                "https://vk.com/audio?z=audio_playlist1_2&z=audio_playlist3_4",
                "https://vk.com/audio?z=bogus",
                "https://vk.com/feed?z=audio_playlist1_2",
                "https://vk.com/musical",
                "http://vk.com/audio",
                "https://evil.com/audio",
            )
        for (url in notMusicPages) assertFalse(url, VkWebReader.isMusicPage(url))
    }

    @Test
    fun vkWebSampleParsesRenderedMetadataDedupesAndDropsUnknownFields() {
        val sampleJson =
            """
            {
              "ok": true,
              "collectionId": "playlist:-173441691_44",
              "title": "  Road   Trip  ",
              "rootKey": "dialog:div:MusicPlaylistPage:testid",
              "rows": [
                {"id":"full:-173441691_44","title":"  Signal & Noise  ","artist":"Mira","duration":"3:07","subtitle":"Live","token":"secret","cookie":"x"},
                {"id":"bogus-secret","title":"Second - Track","artist":"","duration":"1:02:03","subtitle":""},
                {"id":"audio:9001","title":"Third","artist":"A, B","duration":"bad","subtitle":"Third"},
                {"id":"","title":"   ","artist":"Skipped","duration":"1:00","subtitle":""},
                {"id":"id:12","title":"Fourth","artist":"C","duration":"","subtitle":"Version"}
              ],
              "scrollTop": 120,
              "clientHeight": 800,
              "scrollHeight": 2400,
              "atEnd": false,
              "href": "https://vk.com/audio"
            }
            """.trimIndent()
        val sample = parseVkWebSample(sampleJson)
        assertEquals("playlist:-173441691_44", sample.collectionId)
        assertEquals("Road Trip", sample.title)
        assertEquals("dialog:div:MusicPlaylistPage:testid", sample.rootKey)
        assertEquals(120, sample.scrollTop)
        assertEquals(800, sample.clientHeight)
        assertEquals(2400, sample.scrollHeight)
        assertFalse(sample.atEnd)
        assertEquals(4, sample.rows.size)
        assertEquals("full:-173441691_44", sample.rows[0].stableId)
        assertEquals("Signal & Noise (Live)", sample.rows[0].title)
        assertEquals("Mira", sample.rows[0].artist)
        assertEquals(187L, sample.rows[0].durationSeconds)
        assertNull(sample.rows[1].stableId)
        assertEquals("Track", sample.rows[1].title)
        assertEquals("Second", sample.rows[1].artist)
        assertEquals(3723L, sample.rows[1].durationSeconds)
        assertEquals("audio:9001", sample.rows[2].stableId)
        assertEquals("Third", sample.rows[2].title)
        assertEquals("A, B", sample.rows[2].artist)
        assertNull(sample.rows[2].durationSeconds)
        assertEquals("id:12", sample.rows[3].stableId)
        assertEquals("Fourth (Version)", sample.rows[3].title)
        assertNull(sample.rows[3].durationSeconds)
        assertEquals(sample, parseVkWebSample(JsonPrimitive(sampleJson).toString()))
    }

    @Test
    fun vkWebSampleRejectsUnsupportedInvalidAndOversizedInput() {
        val unsupported = parseFailure("""{"ok":false,"reason":"unsupported","href":"https://vk.com/login"}""")
        assertTrue(unsupported is IllegalStateException)
        assertTrue(parseFailure("") is IllegalStateException)
        assertTrue(parseFailure("null") is IllegalStateException)
        assertTrue(parseFailure("not json") is IllegalStateException)
        assertTrue(
            parseFailure(
                """{"ok":"true","collectionId":"main","rootKey":"page:testid","rows":[],"scrollTop":0,"clientHeight":1,"scrollHeight":1,"atEnd":true}""",
            ) is IllegalStateException,
        )
        assertTrue(
            parseFailure(
                """{"ok":true,"collectionId":"playlist:-1_2_leaked","rootKey":"page:none","rows":[],"scrollTop":0,"clientHeight":1,"scrollHeight":1,"atEnd":true}""",
            ) is IllegalStateException,
        )
        assertTrue(
            parseFailure(
                """{"ok":true,"collectionId":"main","rootKey":"page:none","rows":[],"scrollTop":-1,"clientHeight":1,"scrollHeight":1,"atEnd":true}""",
            ) is IllegalStateException,
        )
        assertTrue(
            parseFailure(
                """{"ok":true,"collectionId":"main","rootKey":"page:none","rows":{},"scrollTop":0,"clientHeight":1,"scrollHeight":1,"atEnd":true}""",
            ) is IllegalStateException,
        )
        val longTitle = "a".repeat(1001)
        assertTrue(
            parseFailure(
                """{"ok":true,"collectionId":"main","rootKey":"page:none","rows":[{"title":"$longTitle","artist":"A"}],"scrollTop":0,"clientHeight":1,"scrollHeight":1,"atEnd":true}""",
            ) is IllegalStateException,
        )
    }

    @Test
    fun vkWebReaderReadsVirtualizedOverlappingSamplesAndStabilizesEnd() =
        runTest {
            val reset =
                """{"ok":true,"collectionId":"playlist:-1_42","title":"","rootKey":"page:none","rows":[],"scrollTop":0,"clientHeight":600,"scrollHeight":1800,"atEnd":false}"""
            val first =
                """{"ok":true,"collectionId":"playlist:-1_42","title":"Road Trip","rootKey":"dialog:div:testid","rows":[{"id":"full:-1_42","title":"First — One","artist":"","duration":"3:07","subtitle":""},{"id":"audio:2","title":"Second","artist":"Mira","duration":"","subtitle":""}],"scrollTop":0,"clientHeight":600,"scrollHeight":1800,"atEnd":false}"""
            val second =
                """{"ok":true,"collectionId":"playlist:-1_42","title":"Road Trip","rootKey":"dialog:div:testid","rows":[{"id":"audio:2","title":"Second","artist":"Mira","duration":"1:02:03","subtitle":"Live"},{"id":"","title":"Third","artist":"A, B","duration":"","subtitle":"Remix"}],"scrollTop":510,"clientHeight":600,"scrollHeight":1800,"atEnd":false}"""
            val third =
                """{"ok":true,"collectionId":"playlist:-1_42","title":"Road Trip","rootKey":"dialog:div:testid","rows":[{"id":"","title":"Third","artist":"A, B","duration":"","subtitle":"Remix"},{"id":"full:-1_43","title":"Fourth","artist":"C","duration":"0:07","subtitle":"Fourth"}],"scrollTop":1020,"clientHeight":600,"scrollHeight":1800,"atEnd":false}"""
            val last =
                """{"ok":true,"collectionId":"playlist:-1_42","title":"Road Trip","rootKey":"dialog:div:testid","rows":[{"id":"full:-1_43","title":"Fourth","artist":"C","duration":"0:07","subtitle":"Fourth"}],"scrollTop":1200,"clientHeight":600,"scrollHeight":1800,"atEnd":true}"""
            val samples = listOf(first, second, third, last)
            val steps =
                listOf(
                    """{"ok":true,"collectionId":"playlist:-1_42","title":"","rootKey":"dialog:div:testid","rows":[],"scrollTop":510,"clientHeight":600,"scrollHeight":1800,"atEnd":false}""",
                    """{"ok":true,"collectionId":"playlist:-1_42","title":"","rootKey":"dialog:div:testid","rows":[],"scrollTop":1020,"clientHeight":600,"scrollHeight":1800,"atEnd":false}""",
                    """{"ok":true,"collectionId":"playlist:-1_42","title":"","rootKey":"dialog:div:testid","rows":[],"scrollTop":1200,"clientHeight":600,"scrollHeight":1800,"atEnd":true}""",
                )
            var sampleIndex = 0
            var stepIndex = 0
            var progress = 0
            val collection =
                VkWebReader.read(
                    libraryName = "Local library",
                    evaluate = { script ->
                        when (readMode(script)) {
                            "reset" -> reset
                            "step" -> steps[stepIndex++]
                            else -> samples[minOf(sampleIndex++, samples.lastIndex)]
                        }
                    },
                    onProgress = { progress = it },
                )
            assertEquals("playlist:-1_42", collection.id)
            assertEquals("Road Trip", collection.title)
            assertFalse(collection.isLibrary)
            assertEquals(listOf("One", "Second (Live)", "Third (Remix)", "Fourth"), collection.tracks.map { it.title })
            assertEquals(listOf("First", "Mira", "A, B", "C"), collection.tracks.map { it.artist })
            assertEquals(listOf(187L, 3723L, null, 7L), collection.tracks.map { it.durationSeconds })
            assertEquals(4, progress)
        }

    @Test
    fun vkWebReaderRejectsUnsupportedEmptyChangedAndTimedOutPages() =
        runTest {
            val resetMain =
                """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[],"scrollTop":0,"clientHeight":600,"scrollHeight":1200,"atEnd":false}"""
            val emptyEnd =
                """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[],"scrollTop":0,"clientHeight":600,"scrollHeight":600,"atEnd":true}"""
            assertTrue(
                runCatching {
                    VkWebReader.read("Library", { """{"ok":false,"reason":"unsupported"}""" }) {}
                }.exceptionOrNull() is IllegalStateException,
            )
            assertTrue(
                runCatching {
                    VkWebReader.read("   ", { error("must not evaluate") }) {}
                }.exceptionOrNull() is IllegalArgumentException,
            )
            assertTrue(
                runCatching {
                    VkWebReader.read(
                        "Library",
                        { script ->
                            when (readMode(script)) {
                                "reset" -> {
                                    resetMain
                                }

                                else -> {
                                    """{"ok":true,"collectionId":"playlist:1_2","title":"","rootKey":"page:testid","rows":[],"scrollTop":0,"clientHeight":600,"scrollHeight":1200,"atEnd":false}"""
                                }
                            }
                        },
                    ) {}
                }.exceptionOrNull() is IllegalStateException,
            )
            var rootCall = 0
            assertTrue(
                runCatching {
                    VkWebReader.read(
                        "Library",
                        { script ->
                            when (readMode(script)) {
                                "reset" -> {
                                    resetMain
                                }

                                else -> {
                                    if (rootCall++ == 0) {
                                        """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[{"id":"audio:1","title":"One","artist":"A","duration":"1:00","subtitle":""}],"scrollTop":0,"clientHeight":600,"scrollHeight":1200,"atEnd":false}"""
                                    } else {
                                        """{"ok":true,"collectionId":"main","title":"","rootKey":"dialog:div","rows":[],"scrollTop":510,"clientHeight":600,"scrollHeight":1200,"atEnd":false}"""
                                    }
                                }
                            }
                        },
                    ) {}
                }.exceptionOrNull() is IllegalStateException,
            )
            var jumpCalls = 0
            assertTrue(
                runCatching {
                    VkWebReader.read(
                        "Library",
                        { script ->
                            when (readMode(script)) {
                                "reset" -> {
                                    resetMain
                                }

                                "step" -> {
                                    """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[],"scrollTop":900,"clientHeight":600,"scrollHeight":3000,"atEnd":false}"""
                                }

                                else -> {
                                    if (jumpCalls++ == 0) {
                                        """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[{"id":"audio:1","title":"One","artist":"A","duration":"1:00","subtitle":""}],"scrollTop":0,"clientHeight":600,"scrollHeight":3000,"atEnd":false}"""
                                    } else {
                                        error("must not sample after skipped scroll")
                                    }
                                }
                            }
                        },
                    ) {}
                }.exceptionOrNull() is IllegalStateException,
            )
            assertTrue(
                runCatching {
                    VkWebReader.read("Library", { emptyEnd }) {}
                }.exceptionOrNull() is IllegalStateException,
            )
            assertTrue(
                runCatching {
                    VkWebReader.read("Library", { awaitCancellation() }) {}
                }.exceptionOrNull() is IllegalStateException,
            )
        }

    @Test
    fun vkWebReaderReportsTypedFailureReasons() =
        runTest {
            suspend fun failure(block: suspend () -> Unit): VkWebReadFailure {
                val error =
                    try {
                        block()
                        null
                    } catch (error: Throwable) {
                        error
                    }
                assertTrue(error is VkWebReadException)
                return (error as VkWebReadException).failure
            }
            assertEquals(
                VkWebReadFailure.UnsupportedRoute,
                failure { VkWebReader.read("Library", { """{"ok":false,"reason":"unsupported"}""" }) {} },
            )
            assertEquals(
                VkWebReadFailure.BrowserUnavailable,
                failure { VkWebReader.read("Library", { "" }) {} },
            )
            val emptyEnd =
                """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[],"scrollTop":0,"clientHeight":600,"scrollHeight":600,"atEnd":true}"""
            assertEquals(
                VkWebReadFailure.NoRows,
                failure { VkWebReader.read("Library", { emptyEnd }) {} },
            )
            val resetMain =
                """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[],"scrollTop":0,"clientHeight":600,"scrollHeight":1800,"atEnd":false}"""
            var samples = 0
            assertEquals(
                VkWebReadFailure.ListChanged,
                failure {
                    VkWebReader.read(
                        "Library",
                        { script ->
                            when (readMode(script)) {
                                "reset" -> {
                                    resetMain
                                }

                                "step" -> {
                                    """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[],"scrollTop":510,"clientHeight":600,"scrollHeight":1800,"atEnd":false}"""
                                }

                                else -> {
                                    if (samples++ == 0) {
                                        """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[{"id":"audio:1","title":"One","artist":"A","duration":"1:00","subtitle":""}],"scrollTop":0,"clientHeight":600,"scrollHeight":1800,"atEnd":false}"""
                                    } else {
                                        """{"ok":true,"collectionId":"playlist:1_2","title":"","rootKey":"page:testid","rows":[],"scrollTop":510,"clientHeight":600,"scrollHeight":1800,"atEnd":true}"""
                                    }
                                }
                            }
                        },
                    ) {}
                },
            )
            var jumpCalls = 0
            assertEquals(
                VkWebReadFailure.ListScrolled,
                failure {
                    VkWebReader.read(
                        "Library",
                        { script ->
                            when (readMode(script)) {
                                "reset" -> {
                                    resetMain
                                }

                                "step" -> {
                                    """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[],"scrollTop":900,"clientHeight":600,"scrollHeight":3000,"atEnd":false}"""
                                }

                                else -> {
                                    if (jumpCalls++ == 0) {
                                        """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[{"id":"audio:1","title":"One","artist":"A","duration":"1:00","subtitle":""}],"scrollTop":0,"clientHeight":600,"scrollHeight":3000,"atEnd":false}"""
                                    } else {
                                        error("must not sample after skipped scroll")
                                    }
                                }
                            }
                        },
                    ) {}
                },
            )
        }

    @Test
    fun vkWebReaderAllowsSmallSettledEndDrift() =
        runTest {
            val reset =
                """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[],"scrollTop":0,"clientHeight":600,"scrollHeight":1200,"atEnd":false}"""
            val samples =
                listOf(
                    """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[{"id":"audio:1","title":"One","artist":"A","duration":"1:00","subtitle":""}],"scrollTop":0,"clientHeight":600,"scrollHeight":1200,"atEnd":false}""",
                    """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[{"id":"audio:1","title":"One","artist":"A","duration":"1:00","subtitle":""},{"id":"audio:2","title":"Two","artist":"B","duration":"2:00","subtitle":""}],"scrollTop":510,"clientHeight":600,"scrollHeight":1200,"atEnd":true}""",
                    """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[{"id":"audio:1","title":"One","artist":"A","duration":"1:00","subtitle":""},{"id":"audio:2","title":"Two","artist":"B","duration":"2:00","subtitle":""}],"scrollTop":480,"clientHeight":600,"scrollHeight":1200,"atEnd":true}""",
                    """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[{"id":"audio:1","title":"One","artist":"A","duration":"1:00","subtitle":""},{"id":"audio:2","title":"Two","artist":"B","duration":"2:00","subtitle":""}],"scrollTop":480,"clientHeight":600,"scrollHeight":1200,"atEnd":true}""",
                )
            var sampleIndex = 0
            val collection =
                VkWebReader.read(
                    "Library",
                    { script ->
                        when (readMode(script)) {
                            "reset" -> {
                                reset
                            }

                            "step" -> {
                                """{"ok":true,"collectionId":"main","title":"","rootKey":"page:testid","rows":[],""" +
                                    """"scrollTop":510,"clientHeight":600,"scrollHeight":1200,"atEnd":true}"""
                            }

                            else -> {
                                samples[minOf(sampleIndex++, samples.lastIndex)]
                            }
                        }
                    },
                ) {}
            assertEquals("main", collection.id)
            assertEquals(listOf("One", "Two"), collection.tracks.map { it.title })
        }

    @Test
    fun vkLibraryReaderReadsPaginatedSavedTracksThroughBridge() =
        runTest {
            var nonce = ""
            var pendingReturned = false
            val progress = mutableListOf<Int>()
            val collection =
                VkLibraryReader.read(
                    " Saved ",
                    { script ->
                        when (libraryMode(script)) {
                            "probe" -> {
                                libraryProbe()
                            }

                            "start" -> {
                                val offset = libraryOffset(script)
                                nonce = if (offset == 0) "op1" else "op2"
                                libraryStart(nonce, offset)
                            }

                            "poll" -> {
                                if (nonce == "op1") {
                                    if (!pendingReturned) {
                                        pendingReturned = true
                                        """{"ok":true,"status":"pending"}"""
                                    } else {
                                        libraryReady(
                                            nonce,
                                            0,
                                            count = 3,
                                            items =
                                                listOf(
                                                    """{"id":"-71897180_101","title":"First — One","artist":"","duration":187,"url":"https://secret","access_token":"secret"}""",
                                                    """{"id":"-71897180_102","title":"Second","artist":"Mira","duration":3723}""",
                                                ),
                                        )
                                    }
                                } else {
                                    libraryReady(
                                        nonce,
                                        2,
                                        count = 3,
                                        items = listOf(libraryItem("71897180_103", "Third", "A, B", null)),
                                    )
                                }
                            }

                            else -> {
                                error("unexpected mode")
                            }
                        }
                    },
                    {},
                ) { progress += it }
            assertEquals("main", collection.id)
            assertEquals("Saved", collection.title)
            assertTrue(collection.isLibrary)
            assertEquals(
                listOf(
                    CsvTrack("One", "First", null, durationSeconds = 187L),
                    CsvTrack("Second", "Mira", null, durationSeconds = 3723L),
                    CsvTrack("Third", "A, B", null, durationSeconds = null),
                ),
                collection.tracks,
            )
            assertEquals(3, progress.last())
        }

    @Test
    fun vkLibraryReaderRejectsMismatchedIdsTotalsAndDeniedAccess() =
        runTest {
            suspend fun failure(evaluate: suspend (String) -> String): VkLibraryFailure {
                val error = runCatching { VkLibraryReader.read("Library", evaluate, {}) {} }.exceptionOrNull()
                assertTrue("expected VkLibraryException but found $error", error is VkLibraryException)
                return (error as VkLibraryException).failure
            }

            fun bridge(
                pageOne: String,
                pageTwo: String? = null,
                errorReason: String? = null,
            ): suspend (String) -> String =
                { script ->
                    when (libraryMode(script)) {
                        "probe" -> {
                            libraryProbe()
                        }

                        "start" -> {
                            val offset = libraryOffset(script)
                            libraryStart(if (offset == 0) "op1" else "op2", offset)
                        }

                        "poll" -> {
                            if (errorReason != null) {
                                """{"ok":false,"reason":"$errorReason"}"""
                            } else if (libraryNonce(script) == "op1" || pageTwo == null) {
                                pageOne
                            } else {
                                pageTwo
                            }
                        }

                        "cancel" -> {
                            """{"ok":true}"""
                        }

                        else -> {
                            error("unexpected mode")
                        }
                    }
                }

            val firstPageItems =
                listOf(libraryItem("71897180_1", "One", "A", 1), libraryItem("71897180_2", "Two", "B", 2))
            assertEquals(
                VkLibraryFailure.Empty,
                failure(bridge(libraryReady("op1", 0, count = 0, items = emptyList()))),
            )
            assertEquals(
                VkLibraryFailure.Limit,
                failure(bridge(libraryReady("op1", 0, count = 100001, items = emptyList()))),
            )
            assertEquals(
                VkLibraryFailure.Incomplete,
                failure(
                    bridge(
                        libraryReady(
                            "op1",
                            0,
                            count = 1,
                            items = listOf("""{"title":"No id","artist":"A","duration":1}"""),
                        ),
                    ),
                ),
            )
            assertEquals(
                VkLibraryFailure.Incomplete,
                failure(bridge(libraryReady("op1", 0, count = 1, items = listOf(libraryItem("0", "Zero", "A", 1))))),
            )
            assertEquals(
                VkLibraryFailure.Incomplete,
                failure(
                    bridge(
                        libraryReady("op1", 0, count = 3, items = firstPageItems),
                        libraryReady(
                            "op2",
                            2,
                            count = 3,
                            items = listOf(libraryItem("71897180_2", "Two", "B", 2), libraryItem("71897180_3", "Three", "C", 3)),
                        ),
                    ),
                ),
            )
            assertEquals(
                VkLibraryFailure.Incomplete,
                failure(
                    bridge(
                        libraryReady("op1", 0, count = 3, items = firstPageItems),
                        libraryReady("op2", 2, count = 3, items = emptyList()),
                    ),
                ),
            )
            assertEquals(
                VkLibraryFailure.Incomplete,
                failure(
                    bridge(
                        libraryReady("op1", 0, count = 3, items = firstPageItems),
                        libraryReady("op2", 2, count = 4, items = listOf(libraryItem("71897180_3", "Three", "C", 3))),
                    ),
                ),
            )
            assertEquals(
                VkLibraryFailure.Unavailable,
                failure(bridge(libraryReady("op1", 0, count = 0, items = emptyList()), errorReason = "denied")),
            )
            assertEquals(
                VkLibraryFailure.Unavailable,
                failure(bridge(libraryReady("op1", 0, count = 0, items = emptyList()), errorReason = "context")),
            )

            var cleanupNonce: String? = null
            val cancelled =
                runCatching {
                    VkLibraryReader.read(
                        "Library",
                        { script ->
                            when (libraryMode(script)) {
                                "probe" -> {
                                    libraryProbe()
                                }

                                "start" -> {
                                    libraryStart("op1", 0)
                                }

                                "poll" -> {
                                    throw CancellationException("stop")
                                }

                                "cancel" -> {
                                    cleanupNonce = libraryNonce(script)
                                    """{"ok":true}"""
                                }

                                else -> {
                                    error("unexpected mode")
                                }
                            }
                        },
                        {},
                    ) {}
                }.exceptionOrNull()
            assertTrue(cancelled is CancellationException)
            assertEquals("op1", cleanupNonce)
        }

    @Test
    fun vkMatchCheckpointPersistsSanitizedIncrementalRowsAndRecoversLog() {
        val directory = Files.createTempDirectory("vk-checkpoint-").toFile()
        val now = 1_700_000_000_000L
        val diskKey = "a".repeat(64)
        val memoryKey = "vk-memory-${System.nanoTime()}"
        val tracks =
            listOf(
                CsvTrack("raw-title-zero", "raw-artist-zero", "vid-zero"),
                CsvTrack("raw-title-one", "raw-artist-one", "vid-one"),
                CsvTrack("raw-title-two", "raw-artist-two", "vid-two"),
                CsvTrack("raw-title-three", "raw-artist-three", "vid-three"),
            )
        val dirty =
            song("vid-two", "Matched").copy(
                thumbnail = "https://i.ytimg.com/vi/vid-two/hqdefault.jpg",
                artists = listOf(ArtistTiny("artist-one", "Mira", "https://yt3.ggpht.com/photo?token=secret")),
                endpointParams = "endpoint-secret",
                libraryAddToken = "add-secret",
                libraryRemoveToken = "remove-secret",
                playlistSetVideoId = "playlist-secret",
                originalQueueItemId = "queue-secret",
                playbackPositionMs = 1234,
                playbackProgressPercent = 50,
                queueSourceTitle = "queue-title",
            )
        val unavailable = song("vid-unavailable").copy(isUnavailable = true)
        val local = song("vid-local").copy(isLocal = true)
        val candidateA = song("vid-candidate-a", "Candidate A")
        val candidateB = song("vid-candidate-b", "Candidate B")
        try {
            val store = VkMatchCheckpointStore(directory)
            val journal = VkMatchCheckpointJournal(memoryKey, diskKey, tracks.size, store, { now })
            journal.record(2, TrackResolution.Matched(tracks[2], dirty), emptyList())
            journal.record(
                0,
                TrackResolution.Unmatched(tracks[0]),
                listOf(unavailable, local, candidateA, candidateA, candidateB),
            )
            journal.record(1, TrackResolution.Failed(tracks[1], ImportErrorKey.ResolutionFailed), emptyList())
            journal.close()

            val file = File(directory, "vk-match-v1-$diskKey.log")
            assertTrue(file.isFile)
            val text = file.readText()
            assertFalse(text.contains("raw-title"))
            assertFalse(text.contains("raw-artist"))
            assertFalse(text.contains("endpoint-secret"))
            assertFalse(text.contains("add-secret"))
            assertFalse(text.contains("remove-secret"))
            assertFalse(text.contains("playlist-secret"))
            assertFalse(text.contains("queue-secret"))
            assertFalse(text.contains("queue-title"))
            assertFalse(text.contains("token=secret"))
            assertFalse(text.contains("vid-unavailable"))
            assertFalse(text.contains("vid-local"))
            assertTrue(text.contains("https://i.ytimg.com/vi/vid-two/hqdefault.jpg"))

            VkMatchCheckpointMemory.clear(memoryKey)
            val reopened = VkMatchCheckpointJournal(memoryKey, diskKey, tracks.size, store, { now + 10L })
            val restoredRecords = reopened.restore()
            assertEquals(setOf(0, 2), restoredRecords.keys)
            val restored = restoreCheckpointOutcomes(tracks, restoredRecords)
            assertEquals(setOf(0, 2), restored.keys)
            val matched = restored.getValue(2).first as TrackResolution.Matched
            assertEquals("vid-two", matched.song.id)
            assertEquals("https://i.ytimg.com/vi/vid-two/hqdefault.jpg", matched.song.thumbnail)
            assertNull(
                matched.song.artists
                    .single()
                    .thumbnail,
            )
            assertNull(matched.song.endpointParams)
            assertNull(matched.song.libraryAddToken)
            assertNull(matched.song.libraryRemoveToken)
            assertNull(matched.song.playlistSetVideoId)
            assertNull(matched.song.originalQueueItemId)
            assertNull(matched.song.playbackPositionMs)
            assertNull(matched.song.playbackProgressPercent)
            assertNull(matched.song.queueSourceTitle)
            val unmatched = restored.getValue(0)
            assertTrue(unmatched.first is TrackResolution.Unmatched)
            assertEquals(listOf("vid-candidate-a", "vid-candidate-b"), unmatched.second.map(SongItem::id))

            file.appendText("""{"index":3,"outcome":"Matched","song":{"id":"vid-partial""")
            val appended = VkMatchCheckpointJournal(memoryKey, diskKey, tracks.size, store, { now + 20L })
            appended.record(3, TrackResolution.Matched(tracks[3], song("vid-three", "Third")), emptyList())
            appended.close()
            VkMatchCheckpointMemory.clear(memoryKey)
            val afterTruncated = VkMatchCheckpointJournal(memoryKey, diskKey, tracks.size, store, { now + 30L })
            val reloaded = afterTruncated.restore()
            assertEquals(setOf(0, 2, 3), reloaded.keys)
            assertEquals("vid-three", (restoreCheckpointOutcomes(tracks, reloaded).getValue(3).first as TrackResolution.Matched).song.id)
            assertEquals(1, file.readLines().count { it.contains("\"version\":") })
        } finally {
            VkMatchCheckpointMemory.clear(memoryKey)
            directory.deleteRecursively()
        }
    }

    @Test
    fun vkMatchCheckpointRestoreReappliesBlockedUnavailableAndCustomTitle() {
        Settings.replaceSharedForTest(Settings(MapSettings()))
        try {
            Settings.shared.blockedSongIds = "vid-blocked"
            val tracks =
                listOf(
                    CsvTrack("Raw zero", "Artist", null),
                    CsvTrack("Raw one", "Artist", null, customTitle = "Override"),
                    CsvTrack("Raw two", "Artist", null),
                    CsvTrack("Raw three", "Artist", null),
                )
            val records =
                mapOf(
                    0 to VkCheckpointRecord(0, VkCheckpointOutcome.Matched, song = song("vid-blocked")),
                    1 to VkCheckpointRecord(1, VkCheckpointOutcome.Matched, song = song("vid-ok")),
                    2 to VkCheckpointRecord(2, VkCheckpointOutcome.Matched, song = song("vid-unavailable").copy(isUnavailable = true)),
                    3 to
                        VkCheckpointRecord(
                            3,
                            VkCheckpointOutcome.Unmatched,
                            candidates = listOf(song("vid-blocked"), song("vid-ok")),
                        ),
                )
            val restored = restoreCheckpointOutcomes(tracks, records)
            assertEquals(setOf(1, 3), restored.keys)
            val matched = restored.getValue(1).first as TrackResolution.Matched
            assertEquals("Override", matched.song.title)
            assertEquals("Override", matched.song.customTitle)
            assertTrue(restored.getValue(3).first is TrackResolution.Unmatched)
            assertEquals(listOf("vid-ok"), restored.getValue(3).second.map(SongItem::id))
        } finally {
            Settings.replaceSharedForTest(null)
        }
    }

    @Test
    fun vkMatchCheckpointKeySeparatesScopeAndRejectsExpiredAndCorruptLogs() {
        val tracks = listOf(CsvTrack("Alpha", "Artist", "vid-a"), CsvTrack("Beta", "Artist", "vid-b"))
        val key = vkMatchCheckpointKey("account-a", "en-US", "US", tracks, 0)
        assertEquals(64, key.length)
        assertFalse(key.contains("account-a"))
        assertEquals(key, vkMatchCheckpointKey("account-a", "en-US", "US", tracks, 0))
        assertFalse(key == vkMatchCheckpointKey("account-b", "en-US", "US", tracks, 0))
        assertFalse(key == vkMatchCheckpointKey("account-a", "ru-RU", "US", tracks, 0))
        assertFalse(key == vkMatchCheckpointKey("account-a", "en-US", "DE", tracks, 0))
        assertFalse(key == vkMatchCheckpointKey("account-a", "en-US", "US", tracks, 1))
        assertFalse(key == vkMatchCheckpointKey("account-a", "en-US", "US", tracks.reversed(), 0))
        val directory = Files.createTempDirectory("vk-checkpoint-expiry-").toFile()
        val now = 1_700_000_000_000L
        val memoryKey = "vk-memory-${System.nanoTime()}"
        try {
            val store = VkMatchCheckpointStore(directory)
            val journal = VkMatchCheckpointJournal(memoryKey, key, tracks.size, store, { now })
            journal.record(0, TrackResolution.Matched(tracks[0], song("vid-a", "Alpha")), emptyList())
            journal.close()
            VkMatchCheckpointMemory.clear(memoryKey)
            val file = File(directory, "vk-match-v1-$key.log")
            assertTrue(file.isFile)
            assertTrue(store.load(key, tracks.size, now + VK_MATCH_CHECKPOINT_TTL_MS + 1L).isEmpty())
            assertFalse(file.exists())

            val renewed = VkMatchCheckpointJournal(memoryKey, key, tracks.size, store, { now + 10L })
            renewed.record(0, TrackResolution.Matched(tracks[0], song("vid-a", "Alpha")), emptyList())
            renewed.close()
            VkMatchCheckpointMemory.clear(memoryKey)
            assertTrue(file.isFile)
            assertTrue(store.load(key, tracks.size + 1, now + 20L).isEmpty())
            assertFalse(file.exists())

            file.writeText("not-a-checkpoint\n")
            assertTrue(store.load(key, tracks.size, now + 30L).isEmpty())
            assertFalse(file.exists())

            val recovering = VkMatchCheckpointJournal(memoryKey, key, tracks.size, store, { now + 40L })
            recovering.record(1, TrackResolution.Matched(tracks[1], song("vid-b", "Beta")), emptyList())
            recovering.close()
            VkMatchCheckpointMemory.clear(memoryKey)
            file.appendText("not json\n{\"index\":0,\"outcome\":\"Matched\"}\n")
            assertEquals(setOf(1), store.load(key, tracks.size, now + 50L).keys)
        } finally {
            VkMatchCheckpointMemory.clear(memoryKey)
            directory.deleteRecursively()
        }
    }

    private fun libraryProbe(): String = """{"ok":true,"music":true,"ready":true,"account":"71897180"}"""

    private fun libraryStart(
        nonce: String,
        offset: Int,
        account: String = "71897180",
    ): String = """{"ok":true,"nonce":"$nonce","offset":$offset,"account":"$account"}"""

    private fun libraryReady(
        nonce: String,
        offset: Int,
        count: Int,
        items: List<String>,
        account: String = "71897180",
    ): String =
        """{"ok":true,"status":"ready","nonce":"$nonce","offset":$offset,"account":"$account","count":$count,"items":[${items.joinToString(
            ",",
        )}]}"""

    private fun libraryItem(
        id: String,
        title: String,
        artist: String,
        duration: Int?,
    ): String = """{"id":"$id","title":"$title","artist":"$artist","duration":${duration ?: "null"}}"""

    private fun libraryMode(script: String): String =
        Regex("\\{\"mode\":\"([a-z]+)\"").find(script)?.groupValues?.get(1) ?: error("Missing library mode")

    private fun libraryNonce(script: String): String =
        Regex("\"nonce\":\"(op[0-9]+)\"").find(script)?.groupValues?.get(1) ?: error("Missing library nonce")

    private fun libraryOffset(script: String): Int =
        Regex("\"offset\":([0-9]+)")
            .find(script)
            ?.groupValues
            ?.get(1)
            ?.toInt() ?: error("Missing library offset")

    private fun parseFailure(raw: String): Throwable? = runCatching { parseVkWebSample(raw) }.exceptionOrNull()

    private fun readMode(script: String): String =
        Regex("""\{"mode":"(reset|step|sample)"\}""").find(script)?.groupValues?.get(1) ?: error("Missing mode")

    private fun withVkZip(
        entries: Map<String, ByteArray>,
        block: (File) -> Unit,
    ) {
        val file = Files.createTempFile("vk-archive-", ".zip").toFile()
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((path, bytes) in entries) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            block(file)
        } finally {
            file.delete()
        }
    }

    private fun withVkHtml(
        bytes: ByteArray,
        block: (File) -> Unit,
    ) {
        val file = Files.createTempFile("vk-page-", ".html").toFile()
        try {
            file.writeBytes(bytes)
            block(file)
        } finally {
            file.delete()
        }
    }

    private fun vkHtml(
        charset: String? = null,
        crumbs: List<String> = emptyList(),
        tracks: List<Pair<String, String?>> = emptyList(),
    ): String =
        buildString {
            append("<!DOCTYPE html><html><head>")
            if (charset != null) append("<meta charset=\"$charset\">")
            append("<title>VK music</title>")
            append("<script>var decoy = '<div class=\"audio__title\">Script &mdash; Decoy</div>';</script>")
            append("</head><body>")
            append("<!-- <div class=\"audio__duration\">9:59</div> -->")
            if (crumbs.isNotEmpty()) {
                append("<div id=\"breadcrumbs\">")
                crumbs.forEachIndexed { index, crumb ->
                    if (index > 0) append("<span class=\"ui_crumb__sep\">/</span>")
                    append("<a class=\"ui_crumb\" href=\"#\">$crumb</a>")
                }
                append("</div>")
            }
            append("<div class=\"audio_list\">")
            for ((title, duration) in tracks) {
                append("<div class=\"item\"><div class=\"item__main\"><div class=\"clear_fix audio\">")
                append("<div class=\"fl_l audio__title\">$title</div>")
                if (duration != null) append("<span class=\"fl_r audio__duration\">$duration</span>")
                append("</div></div></div>")
            }
            append("</div></body></html>")
        }

    private companion object {
        val vkCp1251: Charset = Charset.forName("windows-1251")

        // Reduced from music.amazon.com/embed, December 2026.
        val AMAZON_EMBED =
            """
            <img id="_tracking_pix" src="https://example.invalid/noImg.png">
            <img src="https://m.media-amazon.com/images/I/cover._SY176_.jpg" class="" alt="Cover Art">
            <a id="contentTitle" href="https://music.amazon.com/x" class="refLink white">90s HITS | R&amp;B</a>
            <ul id="tracksContainer" role="list" aria-label="Songs">
            <li class="trackItem albumTrackItem trackList" data-asin="B0" id="trackId_0" aria-setsize="2">
              <div class="trackContent container truncate">
                <div class="trackListTitle truncate">
                  <a href="https://music.amazon.com/albums/B0?trackAsin&#x3D;B0&amp;ref&#x3D;x" target="_blank" class="refLink white" aria-label="song">
                    No Scrubs [Explicit]
                  </a>
                </div>
                <div class="trackListArtist truncate">
                  <a href="https://music.amazon.com/artists/B1" target="_blank" class="refLink grey" aria-label="artist">
                    TLC
                  </a>
                </div>
              </div>
            </li>
            <li class="trackItem albumTrackItem trackList" data-asin="B1" id="trackId_1" aria-setsize="2">
              <div class="trackContent container truncate">
                <div class="trackListTitle truncate">
                  <a href="https://music.amazon.com/albums/B0?trackAsin&#x3D;B1&amp;ref&#x3D;x" target="_blank" class="refLink white" aria-label="song">
                    Don&#x27;t Let Go (Love)
                  </a>
                </div>
                <div class="trackListArtist truncate">
                  <a href="https://music.amazon.com/artists/B1" target="_blank" class="refLink grey" aria-label="artist">
                    En Vogue &amp; Friends
                  </a>
                </div>
              </div>
            </li>
            </ul>
            """.trimIndent()
    }
}
