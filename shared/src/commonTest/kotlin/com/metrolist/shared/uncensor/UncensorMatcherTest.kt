package com.metrolist.shared.uncensor

import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.SongItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UncensorMatcherTest {
    private fun song(
        title: String,
        artist: String,
        duration: Long? = null,
    ) = SongItem(
        id = "song",
        title = title,
        thumbnail = null,
        artists = listOf(ArtistTiny(id = null, name = artist)),
        album = null,
        duration = duration,
    )

    private fun recording(
        name: String,
        artist: String,
        title: String,
        seconds: Long? = null,
        key: String = name,
    ) = assertNotNull(
        UncensorMatcher.recording(
            key = key,
            name = name,
            tags = UncensorAudioTags(artist = artist, title = title, seconds = seconds),
        ),
    )

    @Test
    fun yoFoldsToYeAndMatchesCatalog() {
        val target = UncensorMatcher.song(song("Ёжик в тумане", "Исполнитель"))
        val catalog = UncensorMatcher.catalog("Исполнитель\tЕжик в тумане")
        val matches = catalog[target.lookup].orEmpty()
        assertEquals(1, matches.size)
        assertTrue(target.matches(matches.single()))
    }

    @Test
    fun transliteratedAliasMatchesCatalogLookup() {
        val target = UncensorMatcher.song(song("Привет", "Исполнитель"))
        val catalog = UncensorMatcher.catalog("Ispolnitel\tPrivet")
        val matches = catalog[target.lookup].orEmpty()
        assertEquals(1, matches.size)
        assertTrue(target.matches(matches.single()))
    }

    @Test
    fun featuredSuffixIsStrippedFromSongTitle() {
        val target = UncensorMatcher.song(song("Song feat. Guest", "Artist"))
        val catalog = UncensorMatcher.catalog("Artist\tSong")
        val matches = catalog[target.lookup].orEmpty()
        assertEquals(1, matches.size)
        assertTrue(target.matches(matches.single()))
    }

    @Test
    fun featuredVersionSuffixesAndClausesArePreserved() {
        val target = UncensorMatcher.song(song("Ночь", "Artist"))
        assertNull(
            UncensorMatcher.recording(
                key = "clean",
                name = "track.mp3",
                tags = UncensorAudioTags("Artist", "Ночь feat. Guest (Clean)", 200),
            ),
        )
        val remix = recording("track.mp3", "Artist", "Ночь feat. Guest (Remix)", seconds = 200)
        val live = recording("track.mp3", "Artist", "Ночь feat. Guest (Live)", seconds = 200)
        val featured = recording("track.mp3", "Artist", "Ночь (feat. Guest)", seconds = 200)
        assertNull(UncensorMatcher.best(target, 200, listOf(remix)))
        assertNull(UncensorMatcher.best(target, 200, listOf(live)))
        assertEquals(featured, UncensorMatcher.best(target, 200, listOf(featured)))

        val item = song("Ночь", "Artist", duration = 200)
        assertTrue(UncensorMatcher.soundCloudExact(item, "Artist - Ночь (feat. Guest)", listOf("Artist")))
        assertFalse(UncensorMatcher.soundCloudExact(item, "Artist - Ночь feat. Guest (Clean)", listOf("Artist")))
        assertFalse(UncensorMatcher.soundCloudExact(item, "Artist - Ночь feat. Guest (Remix)", listOf("Artist")))
        assertFalse(UncensorMatcher.soundCloudExact(item, "Artist - Ночь feat. Guest (Live)", listOf("Artist")))
    }

    @Test
    fun sharedGuestDoesNotOverrideDifferentPrimaryArtist() {
        val target = UncensorMatcher.song(song("Ночь", "Alpha;Guest"))
        val other = recording("other.mp3", "Beta feat. Guest", "Ночь", seconds = 200)
        assertNull(UncensorMatcher.best(target, 200, listOf(other)))
        val catalog = UncensorMatcher.catalog("Beta feat. Guest\tНочь")
        assertTrue(catalog[target.lookup].orEmpty().none(target::matches))

        val featured = recording("featured.mp3", "Alpha feat. Guest", "Ночь", seconds = 200)
        assertEquals(featured, UncensorMatcher.best(target, 200, listOf(featured)))
        val primary = recording("primary.mp3", "Alpha", "Ночь", seconds = 200)
        assertEquals(primary, UncensorMatcher.best(target, 200, listOf(primary)))

        val aliased = UncensorMatcher.song(song("Ночь", "Альфа;Гость"))
        val aliasedCatalog = UncensorMatcher.catalog("Alfa feat. Gost\tНочь")
        assertTrue(aliasedCatalog[aliased.lookup].orEmpty().single().let(aliased::matches))
    }

    @Test
    fun ogInArtistNameIsPreservedAndNotAnUncensoredTag() {
        val item = song("Ночь", "OG Example", duration = 200)
        assertTrue(UncensorMatcher.soundCloudReupload(item, "OG Example - Ночь (без цензуры)", listOf("OG Example")))
        assertFalse(UncensorMatcher.hasUncensoredTag("OG Example - Ночь"))
        assertTrue(UncensorMatcher.hasUncensoredTag("Ночь (OG)"))
    }

    @Test
    fun bestAllowsFiveSecondToleranceAndRejectsBeyond() {
        val target = UncensorMatcher.song(song("Song", "Artist"))
        val near = recording("near.mp3", "Artist", "Song", seconds = 205)
        val far = recording("far.mp3", "Artist", "Song", seconds = 206)
        assertEquals(near, UncensorMatcher.best(target, 200, listOf(far, near)))
        assertNull(UncensorMatcher.best(target, 200, listOf(far)))
    }

    @Test
    fun bestPrefersExplicitAndReturnsNullOnAmbiguity() {
        val target = UncensorMatcher.song(song("Song", "Artist"))
        val clean1 = recording("clean1.mp3", "Artist", "Song", seconds = 200, key = "1")
        val clean2 = recording("clean2.mp3", "Artist", "Song", seconds = 201, key = "2")
        val reupload = recording("Song (без цензуры).mp3", "Artist", "Song (без цензуры)", seconds = 200, key = "3")
        assertEquals(reupload, UncensorMatcher.best(target, 200, listOf(clean1, clean2, reupload)))
        assertNull(UncensorMatcher.best(target, 200, listOf(clean1, clean2)))
    }
}
