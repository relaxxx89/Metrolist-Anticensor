package com.metrolist.shared.uncensor

import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.SongItem
import kotlin.test.Test
import kotlin.test.assertEquals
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
