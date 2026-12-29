/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.uncensor

import com.metrolist.shared.constants.LocalUncensorCatalogKey
import com.metrolist.shared.settings.Settings
import com.russhwolf.settings.MapSettings
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
            val paths = mutableListOf<String>()
            var failSpotify = false
            val client =
                OkHttpClient
                    .Builder()
                    .addInterceptor { chain ->
                        val request = chain.request()
                        val path = request.url.encodedPath
                        paths += path
                        val body =
                            when {
                                path.contains("Hazzz895") -> {
                                    "## Tracks\n<table><tr>" +
                                        "<a href=\"https://music.yandex.ru/track/1\">Song</a>" +
                                        "<a href=\"https://music.yandex.ru/artist/2\">One</a></tr></table>"
                                }

                                path.endsWith("README.md") -> {
                                    "| 1 | [Song](https://music.yandex.ru/track/1) | One |"
                                }

                                path.contains("SpotifyLibertyDB") -> {
                                    if (failSpotify) "{}" else """{"tracks":{"1":{"title":"Other","artists":["Two"]}}}"""
                                }

                                path.endsWith("catalog.json") -> {
                                    """{"tracks":[{"title":"Song","artists":"One"}]}"""
                                }

                                else -> {
                                    """{"sources":[{"tracks":{"1":{"title":"Song","artists":[{"name":"One"}]}}}]}"""
                                }
                            }
                        Response
                            .Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(body.toResponseBody())
                            .build()
                    }.build()
            UncensorCatalog.refresh(settings, client)
            assertEquals(5, paths.size)
            assertEquals("One\tSong", settings.localUncensorCatalog)
            paths.clear()
            settings.localUncensorExtended = true
            UncensorCatalog.refresh(settings, client)
            assertEquals(10, paths.toSet().size)
            assertEquals("One\tSong\nTwo\tOther", settings.localUncensorCatalog)
            failSpotify = true
            assertFailsWith<Exception> { UncensorCatalog.refresh(settings, client) }
            assertEquals("One\tSong\nTwo\tOther", settings.localUncensorCatalog)
            settings.localUncensorExtended = false
            assertEquals("One\tSong", settings.localUncensorCatalog)
        }
}
