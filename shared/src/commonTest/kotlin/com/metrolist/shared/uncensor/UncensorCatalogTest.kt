/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.uncensor

import com.metrolist.shared.constants.LocalUncensorCatalogKey
import com.metrolist.shared.settings.Settings
import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UncensorCatalogTest {
    @Test
    fun spotifyKeepsDistinctVersionsAndIgnoresLinks() {
        val data = """{"tracks":{
            "1":{"title":"Track","artists":["One","Two"],"version":"Оригинал","audioUrl":"unused"},
            "2":{"title":"Track","artists":["One","Two"],"version":"Remix"},
            "3":{"title":"Track (Remix)","artists":["One","Two"],"version":"Remix"},
            "4":{"title":"Track","artists":[]}
        }}"""
        assertEquals(setOf("One;Two\tTrack", "One;Two\tTrack (Remix)"), UncensorCatalog.parseSpotify(data))
    }

    @Test
    fun legacyCacheAndSwitchWorkOfflineAfterRestart() {
        val store = MapSettings()
        store.putString(LocalUncensorCatalogKey, "One\tSong")
        val initial = Settings(store)
        assertFalse(initial.localUncensorExtended)
        initial.localUncensorExtraCatalog = "One\tSong\nTwo\tOther"
        assertEquals("One\tSong", initial.localUncensorCatalog)
        initial.localUncensorExtended = true
        val restored = Settings(store)
        assertTrue(restored.localUncensorExtended)
        assertEquals("One\tSong\nTwo\tOther", restored.localUncensorCatalog)
        restored.localUncensorExtended = false
        assertEquals("One\tSong", restored.localUncensorCatalog)
    }

    @Test
    fun optionalRequestsAreOptInAndPartialFailureRetainsCachedRows() =
        runTest {
            val settings = Settings(MapSettings()).apply { localUncensorEnabled = true }
            val urls = mutableListOf<String>()
            var failSpotify = false
            val fetch: suspend (String) -> String? = { url ->
                urls += url
                when {
                    url.contains("Hazzz895") -> {
                        "## Tracks\n<table><tr>" +
                            "<a href=\"https://music.yandex.ru/track/1\">Song</a>" +
                            "<a href=\"https://music.yandex.ru/artist/2\">One</a></tr></table>"
                    }

                    url.endsWith("README.md") -> {
                        "| 1 | [Song](https://music.yandex.ru/track/1) | One |"
                    }

                    url.contains("SpotifyLibertyDB") -> {
                        if (failSpotify) "{}" else """{"tracks":{"1":{"title":"Other","artists":["Two"]}}}"""
                    }

                    url.endsWith("catalog.json") -> {
                        """{"tracks":[{"title":"Song","artists":"One"}]}"""
                    }

                    else -> {
                        """{"sources":[{"tracks":{"1":{"title":"Song","artists":[{"name":"One"}]}}}]}"""
                    }
                }
            }
            UncensorCatalog.refresh(settings, fetch)
            assertEquals(5, urls.size)
            assertEquals("One\tSong", settings.localUncensorCatalog)
            urls.clear()
            settings.localUncensorExtended = true
            UncensorCatalog.refresh(settings, fetch)
            assertEquals(10, urls.toSet().size)
            assertEquals("One\tSong\nTwo\tOther", settings.localUncensorCatalog)
            failSpotify = true
            assertFailsWith<Exception> { UncensorCatalog.refresh(settings, fetch) }
            assertEquals("One\tSong\nTwo\tOther", settings.localUncensorCatalog)
            settings.localUncensorExtended = false
            assertEquals("One\tSong", settings.localUncensorCatalog)
        }

    @Test
    fun failedFetchRetainsCachedRows() =
        runTest {
            val settings = Settings(MapSettings()).apply { localUncensorEnabled = true }
            val body =
                mapOf(
                    "Hazzz895" to
                        "## Tracks\n<table><tr>" +
                        "<a href=\"https://music.yandex.ru/track/1\">Song</a>" +
                        "<a href=\"https://music.yandex.ru/artist/2\">One</a></tr></table>",
                    "README.md" to "| 1 | [Song](https://music.yandex.ru/track/1) | One |",
                    "catalog.json" to """{"tracks":[{"title":"Song","artists":"One"}]}""",
                    "else" to """{"sources":[{"tracks":{"1":{"title":"Song","artists":[{"name":"One"}]}}}]}""",
                )
            UncensorCatalog.refresh(settings) { url ->
                body.entries.firstOrNull { url.contains(it.key) }?.value ?: body.getValue("else")
            }
            assertEquals("One\tSong", settings.localUncensorCatalog)
            assertFailsWith<Exception> {
                UncensorCatalog.refresh(settings) { url ->
                    if (url.endsWith("catalog.json")) null else "{}"
                }
            }
            assertEquals("One\tSong", settings.localUncensorCatalog)
        }
}
