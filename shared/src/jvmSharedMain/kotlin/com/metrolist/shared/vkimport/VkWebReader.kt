package com.metrolist.shared.vkimport

import com.metrolist.shared.playlistimport.PlaylistDurationFormat
import com.metrolist.shared.playlistimport.PlaylistImportManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URI
import kotlin.math.abs
import kotlin.time.TimeSource

internal data class VkWebRow(
    val stableId: String?,
    val title: String,
    val artist: String,
    val durationSeconds: Long?,
)

internal data class VkWebSample(
    val collectionId: String,
    val title: String,
    val rootKey: String,
    val rows: List<VkWebRow>,
    val scrollTop: Int,
    val clientHeight: Int,
    val scrollHeight: Int,
    val atEnd: Boolean,
)

internal enum class VkWebReadFailure {
    UnsupportedRoute,
    BrowserUnavailable,
    InvalidResponse,
    NoRows,
    ListChanged,
    ListScrolled,
    TooLong,
    TooManyTracks,
}

internal class VkWebReadException(
    val failure: VkWebReadFailure,
    message: String,
) : IllegalStateException(message)

object VkWebReader {
    const val SIGN_IN_URL = "https://m.vk.com/"
    const val MUSIC_URL = "https://vk.com/audio"

    fun allowNavigation(url: String): Boolean {
        val uri = parseHttpsUri(url) ?: return false
        return uri.host.lowercase() in NAVIGATION_HOSTS
    }

    fun isMusicPage(url: String): Boolean {
        val uri = parseHttpsUri(url) ?: return false
        if (uri.host.lowercase() !in MUSIC_HOSTS) return false
        if (!isMusicPath(uri.path ?: return false)) return false
        return isMusicQuery(uri)
    }

    suspend fun read(
        libraryName: String,
        evaluate: suspend (String) -> String,
        onProgress: (Int) -> Unit,
    ): VkCollection {
        val fallbackTitle = sanitizeLibraryName(libraryName)
        val started = TimeSource.Monotonic.markNow()
        var requestCount = 0

        suspend fun request(mode: String): VkWebSample {
            currentCoroutineContext().ensureActive()
            val elapsedMs = started.elapsedNow().inWholeMilliseconds
            if (elapsedMs >= TOTAL_TIMEOUT_MS) {
                throw VkWebReadException(VkWebReadFailure.BrowserUnavailable, "VK music page timed out")
            }
            if (++requestCount > MAX_REQUESTS) {
                throw VkWebReadException(VkWebReadFailure.TooLong, "VK music list is too long to read")
            }
            val timeoutMs = minOf(REQUEST_TIMEOUT_MS, TOTAL_TIMEOUT_MS - elapsedMs).coerceAtLeast(1L)
            val raw =
                try {
                    withTimeout(timeoutMs) { evaluate(vkWebScriptFor(mode)) }
                } catch (_: TimeoutCancellationException) {
                    throw VkWebReadException(VkWebReadFailure.BrowserUnavailable, "VK music page timed out")
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    throw VkWebReadException(VkWebReadFailure.BrowserUnavailable, "VK page could not be read")
                }
            return parseVkWebSample(raw)
        }

        val reset = request("reset")
        val collectionId = reset.collectionId
        val isLibrary = collectionId == "main" || collectionId.startsWith("audios:")
        delay(RESET_SETTLE_MS)

        val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()
        val keys = HashMap<String, Int>()
        var playlistTitle: String? = null
        var expectedRootKey: String? = null

        fun verifyIdentity(sample: VkWebSample) {
            if (sample.collectionId != collectionId) {
                throw VkWebReadException(VkWebReadFailure.ListChanged, "VK music page changed")
            }
            val knownRoot = expectedRootKey
            if (knownRoot != null && sample.rootKey != knownRoot) {
                throw VkWebReadException(VkWebReadFailure.ListChanged, "VK music page changed")
            }
        }

        fun verifyScroll(
            previous: VkWebSample,
            next: VkWebSample,
        ) {
            val delta = next.scrollTop.toLong() - previous.scrollTop.toLong()
            val maxForward = previous.clientHeight.coerceAtLeast(1).toLong() + 2L
            val maxBackward = minOf(MAX_SCROLL_BACKWARD_DRIFT, previous.clientHeight.coerceAtLeast(1) / 10L).coerceAtLeast(8L)
            if (delta < -maxBackward || delta > maxForward) {
                throw VkWebReadException(VkWebReadFailure.ListScrolled, "VK music list was scrolled unexpectedly")
            }
        }

        fun consume(sample: VkWebSample): Int {
            verifyIdentity(sample)
            if (sample.rows.isNotEmpty() && expectedRootKey == null) {
                expectedRootKey = sample.rootKey
            }
            if (!isLibrary && sample.title.isNotEmpty()) {
                val known = playlistTitle
                if (known == null) {
                    playlistTitle = sample.title
                } else if (known != sample.title) {
                    throw VkWebReadException(VkWebReadFailure.ListChanged, "VK music page changed")
                }
            }
            var changed = 0
            for (row in sample.rows) {
                val stableId = row.stableId
                if (stableId != null) {
                    val existingIndex = keys[stableId]
                    if (existingIndex == null) {
                        if (tracks.size >= MAX_TRACKS) {
                            throw VkWebReadException(VkWebReadFailure.TooManyTracks, "VK music library has too many tracks")
                        }
                        keys[stableId] = tracks.size
                        tracks += row.toCsvTrack()
                        changed++
                    } else if (row.isMoreCompleteThan(tracks[existingIndex])) {
                        tracks[existingIndex] = row.toCsvTrack()
                        changed++
                    }
                    continue
                }
                val rowKey = "meta:${row.title}\u0000${row.artist}\u0000${row.durationSeconds ?: ""}"
                if (keys.containsKey(rowKey)) continue
                if (tracks.size >= MAX_TRACKS) {
                    throw VkWebReadException(VkWebReadFailure.TooManyTracks, "VK music library has too many tracks")
                }
                keys[rowKey] = tracks.size
                tracks += row.toCsvTrack()
                changed++
            }
            return changed
        }

        var sample = request("sample")
        if (sample.scrollTop > MAX_INITIAL_SCROLL_DRIFT) {
            throw VkWebReadException(VkWebReadFailure.ListScrolled, "VK music list was scrolled unexpectedly")
        }
        var endStable = 0
        var emptyPolls = 0
        var steps = 0
        var lastScrollHeight = -1
        var lastScrollTop = -1
        var lastAtEnd = false
        while (true) {
            val sizeBefore = tracks.size
            val added = consume(sample)
            if (tracks.size > sizeBefore) onProgress(tracks.size)
            if (tracks.isEmpty()) {
                emptyPolls++
                if (sample.atEnd && emptyPolls >= MAX_EMPTY_POLLS) {
                    throw VkWebReadException(VkWebReadFailure.NoRows, "VK music page has no tracks")
                }
            } else {
                emptyPolls = 0
            }
            if (sample.atEnd) {
                val unchanged =
                    lastAtEnd &&
                        abs(lastScrollHeight - sample.scrollHeight) <= END_DRIFT_PX &&
                        abs(lastScrollTop - sample.scrollTop) <= END_DRIFT_PX &&
                        added == 0
                endStable = if (unchanged) endStable + 1 else 0
                if (tracks.isNotEmpty() && endStable >= REQUIRED_END_POLLS) break
                lastAtEnd = true
                lastScrollHeight = sample.scrollHeight
                lastScrollTop = sample.scrollTop
                delay(END_POLL_MS)
                val next = request("sample")
                verifyIdentity(next)
                verifyScroll(sample, next)
                sample = next
                continue
            }
            endStable = 0
            lastAtEnd = false
            lastScrollHeight = -1
            lastScrollTop = -1
            steps++
            if (steps > MAX_SCROLL_STEPS) {
                throw VkWebReadException(VkWebReadFailure.TooLong, "VK music list is too long to read")
            }
            val moved = request("step")
            verifyIdentity(moved)
            verifyScroll(sample, moved)
            if (moved.scrollTop <= sample.scrollTop && !moved.atEnd) {
                throw VkWebReadException(VkWebReadFailure.ListScrolled, "VK music list could not be scrolled")
            }
            delay(SCROLL_SETTLE_MS)
            val next = request("sample")
            verifyIdentity(next)
            verifyScroll(sample, next)
            sample = next
        }
        if (tracks.isEmpty()) {
            throw VkWebReadException(VkWebReadFailure.NoRows, "VK music page has no tracks")
        }
        val title = if (isLibrary) fallbackTitle else playlistTitle?.takeIf { it.isNotEmpty() } ?: fallbackTitle
        return VkCollection(
            id = collectionId,
            title = title,
            tracks = tracks,
            isLibrary = isLibrary,
        )
    }
}

internal fun vkWebScriptFor(mode: String): String {
    require(mode == "reset" || mode == "step" || mode == "sample") { "Unknown VK read mode" }
    return "($WEB_SCRIPT)({\"mode\":${JsonPrimitive(mode)}})"
}

internal fun parseVkWebSample(raw: String): VkWebSample {
    val element = decodeEvaluationResult(raw)
    val obj = element as? JsonObject ?: throw invalidVkResponse()
    val ok = requireJsonBoolean(obj, "ok")
    if (!ok) {
        val reason = (obj["reason"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (reason == "unsupported") {
            throw VkWebReadException(VkWebReadFailure.UnsupportedRoute, "VK music page is not open")
        }
        if (reason == "changed") {
            throw VkWebReadException(VkWebReadFailure.ListChanged, "VK music page changed")
        }
        throw VkWebReadException(VkWebReadFailure.InvalidResponse, "VK music page is not ready")
    }
    val collectionId = requireJsonString(obj, "collectionId")
    if (collectionId.length > MAX_COLLECTION_ID_CHARS || !collectionIdPattern.matches(collectionId)) {
        throw VkWebReadException(VkWebReadFailure.UnsupportedRoute, "VK music page is not supported")
    }
    val rootKey = requireJsonString(obj, "rootKey")
    if (rootKey.isEmpty() || rootKey.length > MAX_ROOT_KEY_CHARS || rootKey.any { it.isISOControl() }) {
        throw invalidVkResponse()
    }
    val title = sanitizeText(optionalJsonString(obj, "title") ?: "")
    if (title.length > MAX_TITLE_CHARS) {
        throw VkWebReadException(VkWebReadFailure.InvalidResponse, "VK music metadata is too long")
    }
    val rows = parseRows(obj["rows"])
    val scrollTop = requireJsonInt(obj, "scrollTop")
    val clientHeight = requireJsonInt(obj, "clientHeight")
    val scrollHeight = requireJsonInt(obj, "scrollHeight")
    val atEnd = requireJsonBoolean(obj, "atEnd")
    return VkWebSample(
        collectionId = collectionId,
        title = title,
        rootKey = rootKey,
        rows = rows,
        scrollTop = scrollTop,
        clientHeight = clientHeight,
        scrollHeight = scrollHeight,
        atEnd = atEnd,
    )
}

private fun parseRows(element: JsonElement?): List<VkWebRow> {
    val array = element as? JsonArray ?: throw invalidVkResponse()
    val rows = mutableListOf<VkWebRow>()
    for (item in array) {
        val obj = item as? JsonObject ?: throw invalidVkResponse()
        val stableId =
            optionalJsonString(obj, "id")
                ?.takeIf { it.isNotEmpty() && it.length <= MAX_STABLE_ID_CHARS && stableRowIdPattern.matches(it) }
        val rawTitle = optionalJsonString(obj, "title") ?: ""
        val rawArtist = optionalJsonString(obj, "artist") ?: ""
        val rawSubtitle = optionalJsonString(obj, "subtitle") ?: ""
        val rawDuration = optionalJsonString(obj, "duration") ?: ""
        if (rawTitle.length > MAX_RAW_FIELD_CHARS ||
            rawArtist.length > MAX_RAW_FIELD_CHARS ||
            rawSubtitle.length > MAX_RAW_FIELD_CHARS ||
            rawDuration.length > MAX_RAW_FIELD_CHARS
        ) {
            throw VkWebReadException(VkWebReadFailure.InvalidResponse, "VK track metadata is too long")
        }
        var title = sanitizeText(rawTitle)
        val rawArtistClean = sanitizeText(rawArtist)
        val subtitle = sanitizeText(rawSubtitle)
        val durationText = sanitizeText(rawDuration)
        if (title.isEmpty()) continue
        if (title.length > MAX_TITLE_CHARS ||
            rawArtistClean.length > MAX_TITLE_CHARS ||
            subtitle.length > MAX_SUBTITLE_CHARS ||
            durationText.length > MAX_DURATION_CHARS
        ) {
            throw VkWebReadException(VkWebReadFailure.InvalidResponse, "VK track metadata is too long")
        }
        if (subtitle.isNotEmpty() &&
            !title.lowercase().contains(subtitle.lowercase()) &&
            !rawArtistClean.lowercase().contains(subtitle.lowercase())
        ) {
            title = "$title ($subtitle)"
            if (title.length > MAX_TITLE_CHARS) {
                throw VkWebReadException(VkWebReadFailure.InvalidResponse, "VK track metadata is too long")
            }
        }
        var artist = rawArtistClean
        if (artist.isEmpty()) {
            val split = splitArtistAndTitle(title)
            artist = split.first
            title = split.second
        }
        val durationSeconds =
            durationText.takeIf { it.isNotEmpty() }?.let { PlaylistDurationFormat.CLOCK.parse(it) }
        rows += VkWebRow(stableId, title, artist, durationSeconds)
    }
    return rows
}

private fun VkWebRow.toCsvTrack(): PlaylistImportManager.CsvTrack =
    PlaylistImportManager.CsvTrack(
        title = title,
        artist = artist,
        videoId = null,
        durationSeconds = durationSeconds,
    )

private fun decodeEvaluationResult(raw: String): JsonElement {
    if (raw.length > MAX_RAW_RESPONSE_CHARS) {
        throw VkWebReadException(VkWebReadFailure.InvalidResponse, "VK page response is too large")
    }
    var text = raw.trim()
    if (text.isEmpty()) {
        throw VkWebReadException(VkWebReadFailure.BrowserUnavailable, "VK page did not respond")
    }
    var element = parseJson(text)
    var depth = 0
    while (element is JsonPrimitive && element.isString && depth < 2) {
        text = element.content.trim()
        if (text.isEmpty()) {
            throw VkWebReadException(VkWebReadFailure.BrowserUnavailable, "VK page did not respond")
        }
        element = parseJson(text)
        depth++
    }
    return element
}

private fun parseJson(text: String): JsonElement {
    if (text.length > MAX_SAMPLE_CHARS) {
        throw VkWebReadException(VkWebReadFailure.InvalidResponse, "VK page response is too large")
    }
    return try {
        Json.parseToJsonElement(text)
    } catch (_: Exception) {
        throw VkWebReadException(VkWebReadFailure.InvalidResponse, "VK page returned invalid data")
    }
}

private fun requireJsonString(
    obj: JsonObject,
    key: String,
): String {
    val primitive = obj[key] as? JsonPrimitive ?: throw invalidVkResponse()
    if (!primitive.isString) throw invalidVkResponse()
    return primitive.content
}

private fun optionalJsonString(
    obj: JsonObject,
    key: String,
): String? {
    val element = obj[key] ?: return null
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: throw invalidVkResponse()
    if (!primitive.isString) throw invalidVkResponse()
    return primitive.content
}

private fun requireJsonBoolean(
    obj: JsonObject,
    key: String,
): Boolean {
    val primitive = obj[key] as? JsonPrimitive ?: throw invalidVkResponse()
    if (primitive.isString) throw invalidVkResponse()
    return primitive.booleanOrNull ?: throw invalidVkResponse()
}

private fun requireJsonInt(
    obj: JsonObject,
    key: String,
): Int {
    val primitive = obj[key] as? JsonPrimitive ?: throw invalidVkResponse()
    if (primitive.isString) throw invalidVkResponse()
    val value = primitive.intOrNull ?: throw invalidVkResponse()
    if (value < 0) throw invalidVkResponse()
    return value
}

private fun invalidVkResponse(): VkWebReadException = VkWebReadException(VkWebReadFailure.InvalidResponse, "VK page returned invalid data")

private fun sanitizeLibraryName(name: String): String {
    if (name.length > MAX_RAW_FIELD_CHARS) throw IllegalArgumentException("Library name is too long")
    val sanitized = sanitizeText(name)
    require(sanitized.isNotEmpty()) { "Library name is required" }
    if (sanitized.length > MAX_TITLE_CHARS) throw IllegalArgumentException("Library name is too long")
    return sanitized
}

private fun sanitizeText(value: String): String {
    val output = StringBuilder(value.length)
    var pendingSpace = false
    for (char in value) {
        if (char.isWhitespace() ||
            char.isISOControl() ||
            char == '\u00A0' ||
            char == '\u202F' ||
            char == '\u2009' ||
            char == '\u200B' ||
            char == '\uFEFF'
        ) {
            if (output.isNotEmpty()) pendingSpace = true
        } else {
            if (pendingSpace) {
                output.append(' ')
                pendingSpace = false
            }
            output.append(char)
        }
    }
    return output.toString()
}

private fun VkWebRow.isMoreCompleteThan(existing: PlaylistImportManager.CsvTrack): Boolean {
    val score =
        (if (artist.isNotEmpty()) 1 else 0) +
            (if (durationSeconds != null) 1 else 0) +
            (if (title.length > existing.title.length) 1 else 0)
    val existingScore =
        (if (existing.artist.isNotEmpty()) 1 else 0) +
            (if (existing.durationSeconds != null) 1 else 0) +
            (if (existing.title.length > title.length) 1 else 0)
    return score > existingScore
}

private fun splitArtistAndTitle(displayTitle: String): Pair<String, String> {
    val match = titleSeparator.find(displayTitle) ?: return "" to displayTitle
    val artist = displayTitle.substring(0, match.range.first).trim()
    val title = displayTitle.substring(match.range.last + 1).trim()
    if (artist.isEmpty() || title.isEmpty()) return "" to displayTitle
    return artist to title
}

private fun parseHttpsUri(url: String): URI? {
    if (url.isEmpty() || url.length > MAX_URL_CHARS) return null
    if (url.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
    val uri =
        try {
            URI(url)
        } catch (_: Exception) {
            return null
        }
    if (!uri.isAbsolute || uri.isOpaque) return null
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    if (uri.rawUserInfo != null) return null
    if (uri.port != -1 && uri.port != 443) return null
    if (uri.host.isNullOrEmpty()) return null
    return uri
}

private fun isMusicPath(path: String): Boolean {
    if (audioPath.matches(path)) return true
    if (audiosPath.matches(path)) return true
    if (musicRootPath.matches(path)) return true
    val playlist = playlistPath.matchEntire(path)
    if (playlist != null) return isPlaylistId(playlist.groupValues[1])
    if (path == "/music/playlist" || path == "/music/playlist/") return false
    return musicSubpath.matches(path)
}

private fun isMusicQuery(uri: URI): Boolean {
    val rawQuery = uri.rawQuery
    if (rawQuery.isNullOrEmpty()) return true
    val query = uri.query ?: return false
    var zValue: String? = null
    for (part in query.split('&')) {
        if (part.isEmpty()) continue
        if (part.substringBefore('=') != "z") continue
        if ('=' !in part) return false
        if (zValue != null) return false
        zValue = part.substringAfter('=')
    }
    return zValue == null || playlistQueryValue.matches(zValue)
}

private fun isPlaylistId(value: String): Boolean = playlistIdPattern.matches(value)

internal fun sanitizeVkLibraryName(name: String): String = sanitizeLibraryName(name)

internal fun sanitizeVkText(value: String): String = sanitizeText(value)

internal fun splitVkArtistAndTitle(displayTitle: String): Pair<String, String> = splitArtistAndTitle(displayTitle)

private const val MAX_TRACKS = PlaylistImportManager.MAX_PLAYLIST_TRACKS
private const val MAX_URL_CHARS = 4096
private const val MAX_SAMPLE_CHARS = 4 * 1024 * 1024
private const val MAX_RAW_RESPONSE_CHARS = 8 * 1024 * 1024
private const val MAX_RAW_FIELD_CHARS = 4000
private const val MAX_TITLE_CHARS = 1000
private const val MAX_SUBTITLE_CHARS = 500
private const val MAX_DURATION_CHARS = 32
private const val MAX_COLLECTION_ID_CHARS = 200
private const val MAX_ROOT_KEY_CHARS = 200
private const val MAX_STABLE_ID_CHARS = 80
private const val REQUEST_TIMEOUT_MS = 5_000L
private const val TOTAL_TIMEOUT_MS = 15 * 60 * 1000L
private const val RESET_SETTLE_MS = 250L
private const val SCROLL_SETTLE_MS = 120L
private const val END_POLL_MS = 700L
private const val REQUIRED_END_POLLS = 4
private const val MAX_EMPTY_POLLS = 6
private const val MAX_SCROLL_STEPS = 20_000
private const val MAX_REQUESTS = 60_000
private const val MAX_SCROLL_BACKWARD_DRIFT = 96L
private const val MAX_INITIAL_SCROLL_DRIFT = 8
private const val END_DRIFT_PX = 2

private val NAVIGATION_HOSTS =
    setOf(
        "vk.com",
        "www.vk.com",
        "m.vk.com",
        "vk.ru",
        "www.vk.ru",
        "m.vk.ru",
        "id.vk.com",
        "id.vk.ru",
        "login.vk.com",
        "login.vk.ru",
        "oauth.vk.com",
        "oauth.vk.ru",
    )
private val MUSIC_HOSTS =
    setOf(
        "vk.com",
        "www.vk.com",
        "m.vk.com",
        "vk.ru",
        "www.vk.ru",
        "m.vk.ru",
    )
private val audioPath = Regex("^/audio/?$")
private val audiosPath = Regex("^/audios(?:-?\\d+)?/?$")
private val musicRootPath = Regex("^/music/?$")
private val playlistPath = Regex("^/music/playlist/([^/]+)/?$")
private val playlistIdPattern = Regex("^-?\\d+_\\d+(?:_[A-Za-z0-9_-]+)?$")
private val musicSubpath = Regex("^/music/[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*/?$")
private val playlistQueryValue = Regex("^audio_playlist-?\\d+_\\d+(?:_[A-Za-z0-9_-]+)?$")
private val collectionIdPattern = Regex("^(?:main|audios:-?\\d+|playlist:-?\\d+_\\d+|music:[A-Za-z0-9_/-]{1,200})$")
private val stableRowIdPattern = Regex("^(?:audio|full|id):-?\\d+(?:_\\d+)?$")
private val titleSeparator = Regex("""\s*(?:—|–)\s*|\s+-\s+""")

private const val WEB_SCRIPT =
    """
function (args) {
  "use strict";
  var MUSIC_HOSTS = { "vk.com": 1, "www.vk.com": 1, "m.vk.com": 1, "vk.ru": 1, "www.vk.ru": 1, "m.vk.ru": 1 };
  var PLAYLIST_Z = /^audio_playlist(-?\d+_\d+)(?:_[A-Za-z0-9_-]+)?${'$'}/;
  var PLAYLIST_ID = /^(-?\d+_\d+)(?:_[A-Za-z0-9_-]+)?${'$'}/;
  var ACCESS_KEY_SEGMENT = /^(-?\d+_\d+)_[A-Za-z0-9_-]+${'$'}/;
  var CLOCK_PATTERN = /^[0-9]{1,10}:[0-9]{2}(?::[0-9]{2})?${'$'}/;
  var CLOCK_SEARCH = /[0-9]{1,2}:[0-9]{2}/;
  var TRACK_TITLE_SELECTOR = '[data-testid="MusicTrackRow_Title"], .audio_row__title_inner, .audio_row__title, .audio__title';
  var MARKER_SELECTOR = TRACK_TITLE_SELECTOR + ', a[href^="/audio"]';
  var MODAL_DIALOG_SELECTOR = '[role="dialog"], [aria-modal="true"], [data-testid*="Modal"]';
  var POPOVER_SELECTOR = '[data-testid*="Popover"]';
  var PLAYLIST_SPECIFIC_SELECTORS = [
    '[data-testid="MusicPlaylistTracks"]',
    '[data-testid="MusicPlaylistPage"]'
  ];
  var PLAYLIST_SELECTORS = PLAYLIST_SPECIFIC_SELECTORS.concat([
    '[data-testid="MusicTrackList"]',
    '[data-testid="MusicPage"]'
  ]);
  var LEGACY_SELECTORS = [".audio_page__rows_wrap", ".audio_list"];
  var LIBRARY_SELECTORS = [
    '[data-testid="MusicLibrary"]',
    '[data-testid="MusicTrackList"]',
    '[data-testid="MusicPage"]'
  ].concat(LEGACY_SELECTORS);
  var ROW_SELECTORS = ['[data-testid="MusicTrackRow"]', ".audio_row", "[data-audio-id]"];
  var EXCLUDED_TAGS = { ASIDE: 1, NAV: 1, HEADER: 1, FOOTER: 1 };
  var EXCLUDED_ROLES = { navigation: 1, complementary: 1, banner: 1, contentinfo: 1 };
  var EXCLUDED_WORDS = /chat|message|conversation|messenger|comment|sidebar|editorial|recommendation|reklama|promo|banner|advert|advertisement/;
  function fail(reason) {
    return { ok: false, reason: reason };
  }
  function parseUrl(href) {
    var u;
    try {
      u = new URL(href);
    } catch (e) {
      return null;
    }
    if (u.protocol !== "https:") return null;
    if (u.username !== "" || u.password !== "") return null;
    if (u.port !== "" && u.port !== "443") return null;
    var host = u.hostname.toLowerCase();
    if (!Object.prototype.hasOwnProperty.call(MUSIC_HOSTS, host)) return null;
    return u;
  }
  function queryZ(u) {
    var values = u.searchParams.getAll("z");
    if (values.length === 0) return { valid: true, playlist: null };
    if (values.length > 1) return { valid: false, playlist: null };
    var m = PLAYLIST_Z.exec(values[0]);
    if (!m) return { valid: false, playlist: null };
    return { valid: true, playlist: m[1] };
  }
  function collectionInfo(u) {
    var path = u.pathname;
    var pathInfo = null;
    var playlistMatch = /^\/music\/playlist\/([^/]+)\/?${'$'}/.exec(path);
    if (playlistMatch) {
      var idMatch = PLAYLIST_ID.exec(playlistMatch[1]);
      if (!idMatch) return null;
      pathInfo = { id: "playlist:" + idMatch[1], isLibrary: false, overlay: false };
    } else if (/^\/audio\/?${'$'}/.test(path)) {
      pathInfo = { id: "main", isLibrary: true, overlay: false };
    } else {
      var audios = /^\/audios(-?\d+)?\/?${'$'}/.exec(path);
      if (audios) {
        pathInfo = audios[1]
          ? { id: "audios:" + audios[1], isLibrary: true, overlay: false }
          : { id: "main", isLibrary: true, overlay: false };
      } else if (/^\/music\/?${'$'}/.test(path)) {
        pathInfo = { id: "main", isLibrary: true, overlay: false };
      } else if (/^\/music\/[A-Za-z0-9_-]+(?:\/[A-Za-z0-9_-]+)*\/?${'$'}/.test(path)) {
        var rel = path.replace(/^\/music\//, "").replace(/\/${'$'}/, "");
        if (rel === "playlist" || rel.indexOf("playlist/") === 0) return null;
        var segments = rel.split("/");
        var normalized = [];
        for (var i = 0; i < segments.length; i++) {
          var seg = segments[i];
          var keyMatch = ACCESS_KEY_SEGMENT.exec(seg);
          if (keyMatch) seg = keyMatch[1];
          normalized.push(seg);
        }
        pathInfo = { id: "music:" + normalized.join("/"), isLibrary: false, overlay: false };
      } else {
        return null;
      }
    }
    var query = queryZ(u);
    if (!query.valid) return null;
    if (query.playlist !== null) {
      var playlistId = "playlist:" + query.playlist;
      if (pathInfo.id.indexOf("playlist:") === 0 && pathInfo.id !== playlistId) return null;
      if (pathInfo.id.indexOf("playlist:") !== 0) return { id: playlistId, isLibrary: false, overlay: true };
    }
    return pathInfo;
  }
  function isVisible(el) {
    if (!el || !el.getClientRects) return false;
    if (el.getClientRects().length === 0) return false;
    var style = window.getComputedStyle(el);
    return style.visibility !== "hidden" && style.display !== "none";
  }
  function cleanText(value) {
    if (typeof value !== "string") return "";
    return value.replace(/[\u0000-\u001f\u007f]+/g, " ").replace(/[\s\u00a0\u202f\u2009\u200b\ufeff]+/g, " ").trim();
  }
  function elementText(el) {
    if (!el) return "";
    var value = (typeof el.innerText === "string") ? el.innerText : el.textContent;
    return cleanText(value || "");
  }
  function scopeKey(el, kind) {
    var label = el.getAttribute && (el.getAttribute("data-testid") || el.getAttribute("id"));
    if (!label) label = el.tagName ? el.tagName.toLowerCase() : "node";
    label = String(label).replace(/[^A-Za-z0-9_-]/g, "");
    if (label.length > 60) label = label.slice(0, 60);
    return kind + ":" + label;
  }
  function hasExcludedToken(value) {
    if (!value) return false;
    var text = String(value);
    if (EXCLUDED_WORDS.test(text.toLowerCase())) return true;
    var tokens = text.replace(/([a-z0-9])([A-Z])/g, "${'$'}1 ${'$'}2").toLowerCase().split(/[^a-z0-9]+/);
    for (var i = 0; i < tokens.length; i++) {
      if (tokens[i] === "ad" || tokens[i] === "ads") return true;
    }
    return false;
  }
  function isExcludedRegion(el) {
    var node = el;
    while (node && node.nodeType === 1) {
      if (EXCLUDED_TAGS[node.tagName]) return true;
      var role = node.getAttribute && node.getAttribute("role");
      if (role && EXCLUDED_ROLES[role.toLowerCase()]) return true;
      if (hasExcludedToken(node.getAttribute && node.getAttribute("id"))) return true;
      if (hasExcludedToken(node.getAttribute && node.getAttribute("class"))) return true;
      if (hasExcludedToken(node.getAttribute && node.getAttribute("data-testid"))) return true;
      if (hasExcludedToken(node.getAttribute && node.getAttribute("aria-label"))) return true;
      if (node === document.body || node === document.documentElement) break;
      node = node.parentElement;
    }
    return false;
  }
  function insideControl(el, root) {
    var node = el;
    while (node && node !== root) {
      var tag = node.tagName;
      if (tag === "BUTTON" || tag === "INPUT" || tag === "SELECT" || tag === "TEXTAREA" || tag === "OPTION") return true;
      var role = node.getAttribute && node.getAttribute("role");
      if (role === "button" || role === "menuitem" || role === "menu" || role === "tooltip") return true;
      if (node.getAttribute && node.getAttribute("aria-hidden") === "true") return true;
      node = node.parentElement;
    }
    return false;
  }
  function visibleTextLines(root) {
    var fragments = [];
    if (!document.createTreeWalker || !document.createRange) return [];
    var walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null, false);
    var node;
    while ((node = walker.nextNode())) {
      var text = cleanText(node.nodeValue || "");
      if (!text) continue;
      var el = node.parentElement;
      if (!el) continue;
      var tag = el.tagName;
      if (tag === "SCRIPT" || tag === "STYLE" || tag === "NOSCRIPT" || tag === "TEMPLATE" || tag === "SVG") continue;
      if (insideControl(el, root)) continue;
      if (!isVisible(el)) continue;
      var rect;
      try {
        var range = document.createRange();
        range.selectNodeContents(node);
        var rects = range.getClientRects();
        rect = rects.length > 0 ? rects[0] : range.getBoundingClientRect();
      } catch (e) {
        rect = el.getBoundingClientRect();
      }
      if (!rect || (rect.width <= 0 && rect.height <= 0)) continue;
      fragments.push({ text: text, top: rect.top, bottom: rect.bottom, left: rect.left, right: rect.right });
    }
    fragments.sort(function (a, b) { return a.top - b.top || a.left - b.left; });
    var groups = [];
    for (var i = 0; i < fragments.length; i++) {
      var f = fragments[i];
      var placed = false;
      for (var g = 0; g < groups.length; g++) {
        var grp = groups[g];
        var vertOverlap = f.top < grp.bottom - 2 && grp.top < f.bottom - 2;
        if (!vertOverlap) continue;
        var gap = Math.max(f.left - grp.right, grp.left - f.right);
        if (gap > 32) continue;
        grp.fragments.push(f);
        grp.left = Math.min(grp.left, f.left);
        grp.right = Math.max(grp.right, f.right);
        grp.top = Math.min(grp.top, f.top);
        grp.bottom = Math.max(grp.bottom, f.bottom);
        placed = true;
        break;
      }
      if (!placed) {
        groups.push({ top: f.top, bottom: f.bottom, left: f.left, right: f.right, fragments: [f] });
      }
    }
    var lines = [];
    for (var j = 0; j < groups.length; j++) {
      var group = groups[j];
      group.fragments.sort(function (a, b) { return a.left - b.left; });
      var texts = [];
      for (var k = 0; k < group.fragments.length; k++) texts.push(group.fragments[k].text);
      var lineText = cleanText(texts.join(" "));
      if (!lineText) continue;
      lines.push({ text: lineText, top: group.top, bottom: group.bottom, left: group.left, right: group.right });
    }
    lines.sort(function (a, b) { return a.top - b.top || a.left - b.left; });
    return lines;
  }
  function rowLayout(row) {
    var rect = row.getBoundingClientRect();
    var lines = visibleTextLines(row);
    var duration = "";
    var durationRight = -1;
    var leftLines = [];
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i];
      if (CLOCK_PATTERN.test(line.text) && line.left >= rect.left + rect.width * 0.55 && line.right <= rect.right + 8) {
        if (line.right > durationRight) {
          durationRight = line.right;
          duration = line.text;
        }
        continue;
      }
      if (line.left < rect.left + rect.width * 0.6) leftLines.push(line);
    }
    leftLines.sort(function (a, b) { return a.top - b.top || a.left - b.left; });
    var title = "";
    var artist = "";
    var titleLine = null;
    for (var j = 0; j < leftLines.length; j++) {
      var current = leftLines[j];
      if (!title) {
        title = current.text;
        titleLine = current;
        continue;
      }
      if (titleLine && current.top >= titleLine.top + 4 && current.top >= titleLine.bottom - 3) {
        artist = current.text;
        break;
      }
    }
    return { title: cleanText(title), artist: cleanText(artist), duration: cleanText(duration) };
  }
  function firstVisibleText(root, selectors) {
    for (var s = 0; s < selectors.length; s++) {
      var nodes = root.querySelectorAll(selectors[s]);
      for (var i = 0; i < nodes.length; i++) {
        var el = nodes[i];
        if (!isVisible(el)) continue;
        if (elementText(el)) return el;
      }
    }
    return null;
  }
  function isStrictTrackHref(href) {
    if (typeof href !== "string" || !href) return false;
    if (/^\/audio(?:-|\/)?-?\d+_\d+(?:[?#].*)?${'$'}/.test(href)) return true;
    return /^\/audio\?[^#]*\bz=audio_-?\d+_\d+(?:&[^#]*)?${'$'}/.test(href);
  }
  function trackLink(row) {
    var links = row.querySelectorAll("a[href]");
    for (var i = 0; i < links.length; i++) {
      var link = links[i];
      if (!isVisible(link)) continue;
      if (!isStrictTrackHref(link.getAttribute("href") || "")) continue;
      if (elementText(link)) return link;
    }
    return null;
  }
  function titleElement(row) {
    var el = firstVisibleText(row, [
      '[data-testid="MusicTrackRow_Title"]',
      ".audio_row__title_inner",
      ".audio_row__title",
      ".audio__title"
    ]);
    if (el) return el;
    return trackLink(row);
  }
  function artistElement(row) {
    return firstVisibleText(row, [
      '[data-testid="MusicTrackRow_Authors"]',
      ".audio_row__performers",
      ".audio_row__performer_title",
      ".audio_row__performer"
    ]);
  }
  function artistLinksText(row) {
    var anchors = row.querySelectorAll('a[href^="/artist/"], a[href*="performer=1"]');
    var parts = [];
    for (var i = 0; i < anchors.length; i++) {
      if (!isVisible(anchors[i])) continue;
      var text = elementText(anchors[i]);
      if (text && parts.indexOf(text) === -1) parts.push(text);
    }
    return parts.join(", ");
  }
  function readArtist(row) {
    var el = artistElement(row);
    if (el) {
      var links = el.querySelectorAll("a");
      if (links.length > 0) {
        var parts = [];
        for (var i = 0; i < links.length; i++) {
          var text = elementText(links[i]);
          if (text && parts.indexOf(text) === -1) parts.push(text);
        }
        if (parts.length > 0) return parts.join(", ");
      }
      var value = elementText(el);
      if (value) return value;
    }
    return artistLinksText(row);
  }
  function durationElement(row) {
    var nodes = row.querySelectorAll('[data-testid="MusicTrackRow_Duration"], .audio_row__duration, .audio__duration');
    for (var i = 0; i < nodes.length; i++) {
      if (!isVisible(nodes[i])) continue;
      if (elementText(nodes[i])) return nodes[i];
    }
    return null;
  }
  function leafClock(row, rowRect) {
    var nodes = row.querySelectorAll("*");
    var best = "";
    var bestRight = -1;
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (insideControl(el, row)) continue;
      var rect = el.getBoundingClientRect();
      if (rect.width <= 0 || rect.height <= 0) continue;
      if (!isVisible(el)) continue;
      if (rect.left < rowRect.left + rowRect.width * 0.55) continue;
      var childText = false;
      for (var c = 0; c < el.children.length; c++) {
        if (cleanText(el.children[c].textContent || "")) {
          childText = true;
          break;
        }
      }
      if (childText) continue;
      var text = cleanText(el.textContent || "");
      if (!CLOCK_PATTERN.test(text)) continue;
      if (rect.right > bestRight) {
        bestRight = rect.right;
        best = text;
      }
    }
    return best;
  }
  function subtitleElement(row) {
    return row.querySelector('[data-testid="MusicTrackRow_Subtitle"]') ||
      row.querySelector(".audio_row__subtitle") ||
      row.querySelector(".audio_row__title_extra");
  }
  function extractRow(row) {
    var rect = row.getBoundingClientRect();
    var title = elementText(titleElement(row));
    var artist = readArtist(row);
    var duration = elementText(durationElement(row));
    if (!CLOCK_PATTERN.test(duration)) {
      var clock = leafClock(row, rect);
      if (clock) duration = clock;
    }
    if (!title || !artist) {
      var layout = rowLayout(row);
      if (!title) title = layout.title;
      if (!artist) artist = layout.artist;
      if (!duration) duration = layout.duration;
    }
    if (!title) return null;
    return { title: title, artist: artist, duration: duration };
  }
  function hasRowMusicMarker(row) {
    if (row.matches && row.matches('[data-audio-id], [data-testid="MusicTrackRow"], .audio_row')) return true;
    if (row.querySelector(TRACK_TITLE_SELECTOR)) return true;
    var links = row.querySelectorAll('a[href^="/audio"]');
    for (var i = 0; i < links.length; i++) {
      if (isVisible(links[i]) && isStrictTrackHref(links[i].getAttribute("href") || "")) return true;
    }
    return false;
  }
  function analyzeFallbackRow(row) {
    var rect = row.getBoundingClientRect();
    var layout = rowLayout(row);
    if (!layout.title || !layout.artist) return null;
    return { row: row, title: layout.title, artist: layout.artist, duration: layout.duration || "", rect: rect };
  }
  function fallbackRowsFromParent(parent, requireMarker) {
    var kids = parent.children;
    if (!kids || kids.length < 2) return null;
    if (isExcludedRegion(parent)) return null;
    var parentRect = parent.getBoundingClientRect();
    if (parentRect.width <= 0 || parentRect.height <= 0) return null;
    var rowLike = [];
    var quickClock = 0;
    var visibleKids = 0;
    for (var k = 0; k < kids.length; k++) {
      var kid = kids[k];
      if (!isVisible(kid) || isExcludedRegion(kid)) continue;
      visibleKids++;
      var rect = kid.getBoundingClientRect();
      if (rect.width < 180 || rect.height < 24 || rect.height > 180) continue;
      if (rect.width < parentRect.width * 0.45) continue;
      if (requireMarker && !hasRowMusicMarker(kid)) continue;
      rowLike.push(kid);
      if (CLOCK_SEARCH.test(kid.textContent || "")) quickClock++;
    }
    if (rowLike.length < 2 || quickClock < 2) return null;
    var infos = [];
    var withDuration = 0;
    for (var r = 0; r < rowLike.length; r++) {
      var info = analyzeFallbackRow(rowLike[r]);
      if (!info) continue;
      infos.push(info);
      if (info.duration && CLOCK_PATTERN.test(info.duration)) withDuration++;
    }
    if (infos.length < 2 || withDuration < 2) return null;
    var heights = [];
    var widths = [];
    for (var h = 0; h < infos.length; h++) {
      heights.push(infos[h].rect.height);
      widths.push(infos[h].rect.width);
    }
    heights.sort(function (a, b) { return a - b; });
    widths.sort(function (a, b) { return a - b; });
    var medianHeight = heights[Math.floor(heights.length / 2)];
    var medianWidth = widths[Math.floor(widths.length / 2)];
    var filtered = [];
    var filteredDuration = 0;
    for (var f = 0; f < infos.length; f++) {
      var candidate = infos[f];
      if (Math.abs(candidate.rect.height - medianHeight) > Math.max(16, medianHeight * 0.4)) continue;
      if (Math.abs(candidate.rect.width - medianWidth) > Math.max(80, medianWidth * 0.25)) continue;
      filtered.push(candidate);
      if (candidate.duration && CLOCK_PATTERN.test(candidate.duration)) filteredDuration++;
    }
    if (filtered.length < 2 || filteredDuration < 2) return null;
    if (filtered.length * 2 < rowLike.length || filtered.length * 2 < visibleKids) return null;
    var rows = [];
    for (var q = 0; q < filtered.length; q++) rows.push(filtered[q].row);
    return { parent: parent, rows: rows };
  }
  function findContainerFallbackGroup(container) {
    var groups = [];
    var nodes = [container];
    var descendants = container.querySelectorAll("*");
    for (var i = 0; i < descendants.length; i++) nodes.push(descendants[i]);
    for (var n = 0; n < nodes.length; n++) {
      var group = fallbackRowsFromParent(nodes[n], false);
      if (group) groups.push(group);
    }
    return groups.length === 1 ? groups[0] : null;
  }
  function findMarkedFallbackGroup(scope) {
    var markers = scope.querySelectorAll(MARKER_SELECTOR);
    var parents = [];
    var seen = typeof Set === "function" ? new Set() : null;
    function addParent(parent) {
      if (!parent || parent === document.documentElement || isExcludedRegion(parent)) return;
      if (scope && scope.contains && !scope.contains(parent)) return;
      if (seen) {
        if (seen.has(parent)) return;
        seen.add(parent);
      } else if (parents.indexOf(parent) !== -1) {
        return;
      }
      parents.push(parent);
    }
    for (var i = 0; i < markers.length; i++) {
      var marker = markers[i];
      if (!isVisible(marker)) continue;
      if (marker.tagName === "A" && !isStrictTrackHref(marker.getAttribute("href") || "")) continue;
      var node = marker;
      for (var depth = 0; depth < 5; depth++) {
        var parent = node.parentElement;
        if (!parent || parent === document.documentElement) break;
        addParent(parent);
        if (parent === scope || parent === document.body) break;
        node = parent;
      }
    }
    var groups = [];
    for (var p = 0; p < parents.length; p++) {
      var group = fallbackRowsFromParent(parents[p], true);
      if (group) groups.push(group);
    }
    return groups.length === 1 ? groups[0] : null;
  }
  function bindingState() {
    var state = window.__metrolistVkState;
    return state && state.kind === "fallback" ? state : null;
  }
  function clearBinding() {
    try {
      window.__metrolistVkState = null;
    } catch (e) {}
  }
  function nextBindingToken() {
    var seq = (window.__metrolistVkSeq || 0) + 1;
    window.__metrolistVkSeq = seq;
    return "g" + seq;
  }
  function fallbackGroupKey(parent) {
    return scopeKey(parent, "group");
  }
  function bindFallback(info, rootScope, group, modal, requireMarker, keyPrefix) {
    if (!rootScope || !rootScope.contains || !rootScope.contains(group.parent)) return null;
    var token = nextBindingToken();
    var key = "fallback:" + token + ":" + keyPrefix + fallbackGroupKey(group.parent);
    try {
      window.__metrolistVkState = {
        kind: "fallback",
        collectionId: info.id,
        root: rootScope,
        parent: group.parent,
        key: key,
        modal: modal,
        requireMarker: requireMarker
      };
    } catch (e) {}
    return { root: rootScope, rows: group.rows, key: key, modal: modal, pending: false };
  }
  function boundFallbackPage(state) {
    var parent = state.parent;
    if (!parent || !document.documentElement.contains(parent)) return null;
    if (!state.root || !document.documentElement.contains(state.root) || !state.root.contains(parent)) return null;
    var group = fallbackRowsFromParent(parent, state.requireMarker);
    if (!group || group.parent !== parent) return null;
    return { root: state.root, rows: group.rows, key: state.key, modal: state.modal, pending: false };
  }
  function selectRows(scope) {
    var bestRows = [];
    var bestMode = "none";
    for (var i = 0; i < ROW_SELECTORS.length; i++) {
      var sel = ROW_SELECTORS[i];
      var found = scope.querySelectorAll(sel);
      if (found.length === 0) continue;
      var rows = [];
      for (var j = 0; j < found.length; j++) {
        var row = found[j];
        if (!isVisible(row) || isExcludedRegion(row)) continue;
        var p = row.parentElement;
        var nested = false;
        while (p && p !== scope && p !== document.body) {
          if (p.matches && p.matches(sel)) {
            nested = true;
            break;
          }
          p = p.parentElement;
        }
        if (!nested) rows.push(row);
      }
      if (rows.length > bestRows.length) {
        bestRows = rows;
        bestMode = i === 0 ? "testid" : (i === 1 ? "audio-row" : "audio-id");
      }
    }
    return { rows: bestRows, mode: bestMode };
  }
  function musicContainerSelectors(info) {
    if (info.overlay) return PLAYLIST_SPECIFIC_SELECTORS;
    var selectors = info.isLibrary ? LIBRARY_SELECTORS : PLAYLIST_SELECTORS;
    if (!info.isLibrary) selectors = selectors.concat(LEGACY_SELECTORS);
    return selectors;
  }
  function findContainer(selectors, root) {
    var scope = root || document;
    var fallback = null;
    var best = null;
    var bestCount = 0;
    for (var s = 0; s < selectors.length; s++) {
      var candidates = scope.querySelectorAll(selectors[s]);
      for (var c = 0; c < candidates.length; c++) {
        var el = candidates[c];
        if (!isVisible(el) || isExcludedRegion(el)) continue;
        if (!fallback) fallback = el;
        var selected = selectRows(el);
        if (selected.rows.length > bestCount) {
          bestCount = selected.rows.length;
          best = el;
        }
      }
    }
    return best || fallback;
  }
  function hasRowsIn(selectors) {
    for (var s = 0; s < selectors.length; s++) {
      var candidates = document.querySelectorAll(selectors[s]);
      for (var c = 0; c < candidates.length; c++) {
        var el = candidates[c];
        if (!isVisible(el) || isExcludedRegion(el)) continue;
        if (selectRows(el).rows.length > 0) return true;
      }
    }
    return false;
  }
  function pendingPage(key) {
    return { root: document.body || document.documentElement, rows: [], key: key, modal: false, pending: true };
  }
  function expandSingleContainerRow(container, selectedRows) {
    if (!selectedRows || selectedRows.length !== 1) return null;
    var group = findContainerFallbackGroup(container);
    if (!group || group.rows.length <= selectedRows.length) return null;
    var found = false;
    for (var i = 0; i < group.rows.length; i++) {
      if (group.rows[i] === selectedRows[0]) {
        found = true;
        break;
      }
    }
    return found ? group : null;
  }
  function modalMusicPage(rootScope, info) {
    var container = findContainer(musicContainerSelectors(info), rootScope);
    if (container) {
      var rows = selectRows(container);
      if (rows.rows.length > 0) {
        if (rows.rows.length === 1) {
          var expanded = expandSingleContainerRow(container, rows.rows);
          var boundExpanded = expanded ? bindFallback(info, rootScope, expanded, true, false, "dialog:" + scopeKey(rootScope, "dialog") + ":") : null;
          if (boundExpanded) return boundExpanded;
        }
        return { root: rootScope, rows: rows.rows, key: scopeKey(rootScope, "dialog"), modal: true, pending: false };
      }
      var containerFallback = findContainerFallbackGroup(container);
      var boundContainer = containerFallback ? bindFallback(info, rootScope, containerFallback, true, false, "dialog:" + scopeKey(rootScope, "dialog") + ":") : null;
      if (boundContainer) return boundContainer;
    }
    if (info.overlay) return null;
    var selected = selectRows(rootScope);
    if (selected.rows.length > 0) {
      return { root: rootScope, rows: selected.rows, key: scopeKey(rootScope, "dialog"), modal: true, pending: false };
    }
    var marked = findMarkedFallbackGroup(rootScope);
    var boundMarked = marked ? bindFallback(info, rootScope, marked, true, true, "dialog:" + scopeKey(rootScope, "dialog") + ":") : null;
    if (boundMarked) return boundMarked;
    return null;
  }
  function resolvePage(info, mode) {
    if (mode === "reset") clearBinding();
    var bound = bindingState();
    if (bound) {
      if (bound.collectionId !== info.id) {
        clearBinding();
      } else {
        var boundPage = boundFallbackPage(bound);
        if (!boundPage) return { invalid: true, reason: "changed" };
        return boundPage;
      }
    }
    var dialogs = document.querySelectorAll(MODAL_DIALOG_SELECTOR);
    var dialog = null;
    for (var i = 0; i < dialogs.length; i++) {
      var candidateDialog = dialogs[i];
      if (!isVisible(candidateDialog) || isExcludedRegion(candidateDialog)) continue;
      dialog = candidateDialog;
    }
    if (dialog) {
      var dialogPage = modalMusicPage(dialog, info);
      if (dialogPage) return dialogPage;
      return pendingPage(scopeKey(dialog, "dialog") + ":pending");
    }
    var popovers = document.querySelectorAll(POPOVER_SELECTOR);
    var overlayPopover = null;
    for (var p = 0; p < popovers.length; p++) {
      var popover = popovers[p];
      if (!isVisible(popover) || isExcludedRegion(popover)) continue;
      var popPage = modalMusicPage(popover, info);
      if (popPage) return popPage;
      if (!info.isLibrary) {
        var popRect = popover.getBoundingClientRect();
        if (popRect.width >= 240 && popRect.height >= 120) overlayPopover = popover;
      }
    }
    if (overlayPopover) return pendingPage(scopeKey(overlayPopover, "dialog") + ":pending");
    var container = findContainer(musicContainerSelectors(info));
    if (container) {
      var chosen = selectRows(container);
      if (chosen.rows.length > 0) {
        if (chosen.rows.length === 1) {
          var expanded = expandSingleContainerRow(container, chosen.rows);
          var boundExpanded = expanded ? bindFallback(info, container, expanded, false, false, "container:" + scopeKey(container, "container") + ":") : null;
          if (boundExpanded) return boundExpanded;
        }
        return { root: container, rows: chosen.rows, key: scopeKey(container, "container"), modal: false, pending: false };
      }
      var containerFallback = findContainerFallbackGroup(container);
      var boundContainer = containerFallback ? bindFallback(info, container, containerFallback, false, false, "container:" + scopeKey(container, "container") + ":") : null;
      if (boundContainer) return boundContainer;
      return pendingPage(scopeKey(container, "container") + ":pending");
    }
    if (!info.isLibrary) {
      if (info.overlay || hasRowsIn(LIBRARY_SELECTORS)) return pendingPage("pending:playlist");
    } else if (hasRowsIn(['[data-testid="MusicPlaylistTracks"]', '[data-testid="MusicPlaylistPage"]'])) {
      return pendingPage("pending:library");
    }
    var body = document.body || document.documentElement;
    var bodyRows = selectRows(body);
    if (bodyRows.rows.length < 2) {
      var marked = findMarkedFallbackGroup(body);
      if (marked && marked.rows.length > bodyRows.rows.length) {
        var boundMarked = bindFallback(info, body, marked, false, true, "page:");
        if (boundMarked) return boundMarked;
      }
    }
    if (bodyRows.rows.length > 0) {
      return { root: body, rows: bodyRows.rows, key: "page", modal: false, pending: false };
    }
    var markedOnly = findMarkedFallbackGroup(body);
    var boundOnly = markedOnly ? bindFallback(info, body, markedOnly, false, true, "page:") : null;
    if (boundOnly) return boundOnly;
    return pendingPage("page");
  }
  function isScrollableY(el) {
    if (!el) return false;
    var style = window.getComputedStyle(el);
    var overflowY = style.overflowY;
    return overflowY === "auto" || overflowY === "scroll" || overflowY === "overlay";
  }
  function findScroller(page) {
    var el = page.rows.length > 0 ? page.rows[0] : page.root;
    while (el && el !== document.documentElement && el !== document.body) {
      if (el.nodeType === 1 && el.scrollHeight > el.clientHeight + 4 && isScrollableY(el)) {
        return { el: el, key: scopeKey(el, "scroll"), window: false };
      }
      if (page.modal && el === page.root) break;
      el = el.parentElement;
    }
    var body = document.body;
    if (body && body.scrollHeight > body.clientHeight + 4 && isScrollableY(body)) {
      var scrollEl = document.scrollingElement || document.documentElement;
      if (!scrollEl || scrollEl === body || scrollEl.scrollHeight <= window.innerHeight + 4) {
        return { el: body, key: "scroll:body", window: false };
      }
    }
    if (page.modal) {
      return { el: page.root, key: scopeKey(page.root, "modalroot"), window: false };
    }
    var doc = document.scrollingElement || document.documentElement;
    return { el: doc, key: "window", window: true };
  }
  function readScroll(scroller) {
    var el = scroller.el;
    var scrollTop = 0;
    var clientHeight = 0;
    var scrollHeight = 0;
    if (scroller.window) {
      var docEl = document.scrollingElement || document.documentElement;
      var body = document.body;
      scrollTop = Math.max(0, Math.round(Math.max(
        window.pageYOffset || 0,
        docEl ? docEl.scrollTop || 0 : 0,
        body && body !== docEl ? body.scrollTop || 0 : 0
      )));
      clientHeight = Math.max(0, Math.round(window.innerHeight || (docEl ? docEl.clientHeight : 0) || 0));
      scrollHeight = Math.max(0, Math.round(Math.max(
        docEl ? docEl.scrollHeight : 0,
        clientHeight
      )));
      if (body && body !== docEl && body.scrollTop > 0) {
        scrollHeight = Math.max(scrollHeight, Math.round(body.scrollHeight || 0));
      }
      if (docEl === body && body) {
        scrollHeight = Math.max(scrollHeight, Math.round(body.scrollHeight || 0));
      }
    } else {
      scrollTop = Math.max(0, Math.round(el.scrollTop || 0));
      clientHeight = Math.max(0, Math.round(el.clientHeight || 0));
      scrollHeight = Math.max(0, Math.round(el.scrollHeight || 0));
    }
    var maxTop = Math.max(0, scrollHeight - clientHeight);
    return {
      scrollTop: scrollTop,
      clientHeight: clientHeight,
      scrollHeight: scrollHeight,
      atEnd: scrollTop >= maxTop - 2
    };
  }
  function withInstantScroll(scroller, action) {
    var targets = scroller.window ? [document.documentElement, document.body] : [scroller.el];
    var saved = [];
    for (var i = 0; i < targets.length; i++) {
      var el = targets[i];
      if (!el || !el.style || !el.style.setProperty) continue;
      saved.push({
        el: el,
        value: el.style.getPropertyValue("scroll-behavior"),
        priority: el.style.getPropertyPriority("scroll-behavior")
      });
      el.style.setProperty("scroll-behavior", "auto", "important");
    }
    try {
      action();
    } finally {
      for (var j = saved.length - 1; j >= 0; j--) {
        var item = saved[j];
        if (item.value) {
          item.el.style.setProperty("scroll-behavior", item.value, item.priority);
        } else {
          item.el.style.removeProperty("scroll-behavior");
        }
      }
    }
  }
  function setScrollPosition(scroller, target) {
    withInstantScroll(scroller, function () {
      if (scroller.window) {
        var scrollEl = document.scrollingElement || document.documentElement;
        if (window.scrollTo) {
          try {
            window.scrollTo({ top: target, left: 0, behavior: "instant" });
          } catch (e) {
            window.scrollTo(0, target);
          }
        }
        if (scrollEl) scrollEl.scrollTop = target;
        if (document.body && document.body !== scrollEl && document.body.scrollTop > 0) {
          document.body.scrollTop = target;
        }
      } else {
        var el = scroller.el;
        el.scrollTop = target;
        if (el.scrollTo) {
          try {
            el.scrollTo({ top: target, left: 0, behavior: "instant" });
          } catch (e) {
            el.scrollTop = target;
          }
        }
      }
    });
  }
  function scrollToTop(scroller) {
    setScrollPosition(scroller, 0);
  }
  function scrollStep(scroller, stats) {
    var step = Math.max(1, Math.floor((stats.clientHeight || 1) * 0.85));
    var maxTop = Math.max(0, stats.scrollHeight - stats.clientHeight);
    var target = Math.min(maxTop, stats.scrollTop + step);
    if (target <= stats.scrollTop) target = Math.min(maxTop, stats.scrollTop + 1);
    setScrollPosition(scroller, target);
  }
  function stableRowId(row) {
    var nodes = [row];
    var parent = row.parentElement;
    for (var depth = 0; parent && depth < 2; depth++, parent = parent.parentElement) nodes.push(parent);
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      var full = el.getAttribute && el.getAttribute("data-full-id");
      if (full && /^-?\d+_\d+${'$'}/.test(full)) return "full:" + full;
      var audio = el.getAttribute && el.getAttribute("data-audio-id");
      if (audio && /^\d+${'$'}/.test(audio)) return "audio:" + audio;
      if (audio && /^-?\d+_\d+${'$'}/.test(audio)) return "full:" + audio;
      if (i === 0) {
        var dataId = el.getAttribute && el.getAttribute("data-id");
        if (dataId && /^\d+${'$'}/.test(dataId)) return "id:" + dataId;
      }
      var id = el.getAttribute && el.getAttribute("id");
      if (id) {
        var m = /^(?:audio|audio_row)_(-?\d+_\d+|\d+)${'$'}/.exec(id);
        if (m) return "id:" + m[1];
      }
    }
    return "";
  }
  function collectRows(page, scroller) {
    var bounds;
    if (scroller.window || scroller.el === document.body || scroller.el === document.documentElement) {
      bounds = { top: 0, bottom: window.innerHeight || scroller.el.clientHeight || 0 };
    } else {
      var rect = scroller.el.getBoundingClientRect();
      var height = scroller.el.clientHeight || rect.height;
      bounds = { top: rect.top, bottom: rect.top + height };
    }
    var result = [];
    for (var i = 0; i < page.rows.length; i++) {
      var row = page.rows[i];
      if (!isVisible(row)) continue;
      var r = row.getBoundingClientRect();
      if (r.width <= 0 && r.height <= 0) continue;
      if (r.bottom < bounds.top - 8 || r.top > bounds.bottom + 8) continue;
      var extracted = extractRow(row);
      if (!extracted) continue;
      result.push({
        id: stableRowId(row),
        title: extracted.title,
        artist: extracted.artist,
        duration: extracted.duration,
        subtitle: elementText(subtitleElement(row))
      });
    }
    return result;
  }
  function pageTitle(page, info) {
    if (info.isLibrary) return "";
    var selectors = [
      '[data-testid="playlist-title"]',
      ".audio_pl_snippet_info_maintitle",
      ".AudioPlaylistSnippet__title",
      "h1.AudioPlaylistSnippet__title--main",
      ".page_name",
      "h1"
    ];
    for (var i = 0; i < selectors.length; i++) {
      var nodes = page.root.querySelectorAll(selectors[i]);
      for (var j = 0; j < nodes.length; j++) {
        if (!isVisible(nodes[j])) continue;
        var value = elementText(nodes[j]);
        if (value) return value;
      }
    }
    return "";
  }
  var u = parseUrl(window.location.href);
  if (!u) return JSON.stringify(fail("unsupported"));
  var info = collectionInfo(u);
  if (!info) return JSON.stringify(fail("unsupported"));
  var mode = args && args.mode ? args.mode : "sample";
  var page = resolvePage(info, mode);
  if (page.invalid) return JSON.stringify(fail(page.reason || "changed"));
  if (page.pending) {
    return JSON.stringify({
      ok: true,
      collectionId: info.id,
      title: "",
      rootKey: page.key,
      rows: [],
      scrollTop: 0,
      clientHeight: 0,
      scrollHeight: 0,
      atEnd: true
    });
  }
  var scroller = findScroller(page);
  if (mode === "reset") scrollToTop(scroller);
  var stats = readScroll(scroller);
  if (mode === "step") {
    scrollStep(scroller, stats);
    stats = readScroll(scroller);
  }
  var rows = [];
  var title = "";
  if (mode === "sample") {
    rows = collectRows(page, scroller);
    title = pageTitle(page, info);
  }
  return JSON.stringify({
    ok: true,
    collectionId: info.id,
    title: title,
    rootKey: page.key,
    rows: rows,
    scrollTop: stats.scrollTop,
    clientHeight: stats.clientHeight,
    scrollHeight: stats.scrollHeight,
    atEnd: stats.atEnd
  });
}
"""
