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

    private fun catalogBody(url: String): String =
        when {
            url.contains("Hazzz895") -> {
                "## Tracks\n<table><tr>" +
                    "<a href=\"https://music.yandex.ru/track/1\">Song</a>" +
                    "<a href=\"https://music.yandex.ru/artist/2\">One</a></tr></table>"
            }

            url.contains("SpotifyLibertyDB") -> {
                """{"tracks":{"1":{"title":"Other","artists":["Two"]}}}"""
            }

            url.endsWith("README.md") -> {
                "| 1 | [Song](https://music.yandex.ru/track/1) | One |"
            }

            url.endsWith("catalog.json") -> {
                """{"tracks":[{"title":"Song","artists":"One"}]}"""
            }

            else -> {
                """{"sources":[{"tracks":{"1":{"title":"Song","artists":[{"name":"One"}]}}}]}"""
            }
        }

    @Test
    fun conditionalGetSendsEtagAndKeepsRowsOnNotModified() =
        runTest {
            val settings = Settings(MapSettings()).apply { localUncensorEnabled = true }
            val callsByUrl = mutableMapOf<String, Int>()
            val fetched = mutableListOf<String>()
            val fetch: suspend (String, String?) -> UncensorCatalog.CatalogFetchResult = { url, etag ->
                fetched += url
                val call = (callsByUrl[url] ?: 0) + 1
                callsByUrl[url] = call
                if (call == 1) {
                    UncensorCatalog.CatalogFetchResult(body = catalogBody(url), etag = "\"v1-${url.hashCode()}\"")
                } else {
                    assertEquals("\"v1-${url.hashCode()}\"", etag)
                    UncensorCatalog.CatalogFetchResult(etag = etag, notModified = true)
                }
            }
            UncensorCatalog.refreshConditional(settings, fetch = fetch)
            val firstRoundUrls = fetched.toList()
            assertEquals(5, firstRoundUrls.toSet().size)
            assertEquals("One\tSong", settings.localUncensorCatalog)
            val firstStatus = UncensorCatalog.status.value
            assertTrue(firstStatus.lastRefreshMs > 0L)
            assertEquals(1, firstStatus.totalEntries)
            for (url in firstRoundUrls) {
                val source = firstStatus.sources.getValue(url)
                assertTrue(source.lastSuccessMs > 0L)
                assertEquals(null, source.lastError)
                assertEquals(1, source.entryCount)
                assertEquals("\"v1-${url.hashCode()}\"", source.etag)
            }

            fetched.clear()
            UncensorCatalog.refreshConditional(settings, fetch = fetch)
            assertEquals(firstRoundUrls.toSet(), fetched.toSet())
            assertEquals("One\tSong", settings.localUncensorCatalog)
            val secondStatus = UncensorCatalog.status.value
            assertEquals(1, secondStatus.totalEntries)
            for (url in firstRoundUrls) {
                val source = secondStatus.sources.getValue(url)
                assertTrue(source.lastSuccessMs >= firstStatus.sources.getValue(url).lastSuccessMs)
                assertEquals(null, source.lastError)
                assertEquals(1, source.entryCount)
                assertEquals("\"v1-${url.hashCode()}\"", source.etag)
            }
        }

    @Test
    fun persistedEtagIsSentAfterRestart() =
        runTest {
            val store = MapSettings()
            val targetUrl = "https://raw.githubusercontent.com/Hazzz895/FckCensorData/main/README.md"
            val first = Settings(store).apply { localUncensorEnabled = true }
            UncensorCatalog.refreshConditional(first) { url, _ ->
                UncensorCatalog.CatalogFetchResult(
                    body = catalogBody(url),
                    etag = if (url == targetUrl) "\"v1\"" else null,
                )
            }
            assertTrue(first.localUncensorETag.contains(targetUrl))
            val second = Settings(store).apply { localUncensorEnabled = true }
            assertEquals(first.localUncensorETag, second.localUncensorETag)
            var targetEtag: String? = null
            UncensorCatalog.refreshConditional(second) { url, etag ->
                if (url == targetUrl) targetEtag = etag
                UncensorCatalog.CatalogFetchResult(body = catalogBody(url), etag = etag)
            }
            assertEquals("\"v1\"", targetEtag)
            assertEquals("One\tSong", second.localUncensorCatalog)
        }

    @Test
    fun statusRecordsSourceFailureAndPreservesLastSuccess() =
        runTest {
            val settings = Settings(MapSettings()).apply { localUncensorEnabled = true }
            val targetUrl = "https://raw.githubusercontent.com/Hazzz895/FckCensorData/main/README.md"
            var failTarget = false
            val fetch: suspend (String, String?) -> UncensorCatalog.CatalogFetchResult = { url, _ ->
                if (url == targetUrl && failTarget) error("mirror down")
                UncensorCatalog.CatalogFetchResult(
                    body = catalogBody(url),
                    etag = if (url == targetUrl) "\"haz\"" else null,
                )
            }
            UncensorCatalog.refreshConditional(settings, fetch = fetch)
            val before =
                UncensorCatalog.status.value.sources
                    .getValue(targetUrl)
            assertTrue(before.lastSuccessMs > 0L)
            assertEquals("\"haz\"", before.etag)

            failTarget = true
            assertFailsWith<Exception> { UncensorCatalog.refreshConditional(settings, fetch = fetch) }
            val after =
                UncensorCatalog.status.value.sources
                    .getValue(targetUrl)
            assertEquals("mirror down", after.lastError)
            assertEquals(before.lastSuccessMs, after.lastSuccessMs)
            assertEquals(before.etag, after.etag)
            assertEquals(before.entryCount, after.entryCount)
            assertEquals("One\tSong", settings.localUncensorCatalog)
        }

    @Test
    fun refreshStopsWhenTotalBytesCapIsExceeded() =
        runTest {
            val settings =
                Settings(MapSettings()).apply {
                    localUncensorEnabled = true
                    localUncensorExtended = true
                }
            val firstUrl = "https://raw.githubusercontent.com/Hazzz895/FckCensorData/main/README.md"
            val secondUrl = "https://raw.githubusercontent.com/fcensor-data/FkCensorData/main/README.md"
            val firstBody = catalogBody(firstUrl)
            val maxTotalBytes = firstBody.encodeToByteArray().size.toLong() + 4L
            val fetched = mutableListOf<String>()
            val fetch: suspend (String, String?) -> UncensorCatalog.CatalogFetchResult = { url, _ ->
                fetched += url
                UncensorCatalog.CatalogFetchResult(body = if (url == firstUrl) firstBody else catalogBody(url))
            }
            assertFailsWith<Exception> {
                UncensorCatalog.refreshConditional(settings, maxTotalBytes = maxTotalBytes, fetch = fetch)
            }
            assertEquals(2, fetched.size)
            assertEquals(firstUrl, fetched.first())
            assertTrue(fetched.none { it.contains("SpotifyLibertyDB") })
            assertEquals("One\tSong", settings.localUncensorCatalog)
            assertEquals(
                null,
                UncensorCatalog.status.value.sources
                    .getValue(firstUrl)
                    .lastError,
            )
            assertTrue(
                UncensorCatalog.status.value.sources
                    .getValue(secondUrl)
                    .lastError
                    ?.contains("byte cap") == true,
            )
        }

    @Test
    fun aggregateBudgetBoundsEachFetchAndStopsBeforeExtendedGroup() =
        runTest {
            val settings =
                Settings(MapSettings()).apply {
                    localUncensorEnabled = true
                    localUncensorExtended = true
                }
            val baseFirst = "https://raw.githubusercontent.com/Hazzz895/FckCensorData/main/README.md"
            val baseSecond = "https://raw.githubusercontent.com/fcensor-data/FkCensorData/main/README.md"
            val firstBody = catalogBody(baseFirst)
            val firstBytes = firstBody.encodeToByteArray().size.toLong()
            val maxTotalBytes = firstBytes + 12L
            val fetched = mutableListOf<String>()
            val limits = mutableListOf<Long>()
            val fetch: suspend (String, String?, Long) -> UncensorCatalog.CatalogFetchResult = { url, _, maxBytes ->
                fetched += url
                limits += maxBytes
                if (url == baseFirst) {
                    UncensorCatalog.CatalogFetchResult(body = firstBody)
                } else {
                    UncensorCatalog.CatalogFetchResult(body = "x".repeat(maxBytes.toInt() + 1))
                }
            }
            assertFailsWith<Exception> {
                UncensorCatalog.refreshWithBudget(settings, maxTotalBytes, fetch)
            }
            assertEquals(listOf(baseFirst, baseSecond), fetched)
            assertEquals(listOf(maxTotalBytes, 12L), limits)
            assertTrue(fetched.none { it.contains("SpotifyLibertyDB") })
            assertTrue(
                UncensorCatalog.status.value.sources
                    .getValue(baseSecond)
                    .lastError
                    ?.contains("byte cap") == true,
            )
            assertEquals("One\tSong", settings.localUncensorCatalog)
        }
}
