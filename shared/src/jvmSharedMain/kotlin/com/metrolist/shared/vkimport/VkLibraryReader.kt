package com.metrolist.shared.vkimport

import com.metrolist.shared.playlistimport.PlaylistImportManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.time.TimeSource

internal enum class VkLibraryFailure {
    Unavailable,
    Empty,
    Incomplete,
    Limit,
}

internal class VkLibraryException(
    val failure: VkLibraryFailure,
) : IllegalStateException(failure.name)

internal object VkLibraryReader {
    suspend fun read(
        libraryName: String,
        evaluate: suspend (String) -> String,
        openMusic: () -> Unit,
        onProgress: (Int) -> Unit,
    ): VkCollection = readWithViewer(libraryName, evaluate, openMusic, onProgress).second

    suspend fun readWithViewer(
        libraryName: String,
        evaluate: suspend (String) -> String,
        openMusic: () -> Unit,
        onProgress: (Int) -> Unit,
    ): Pair<String, VkCollection> {
        val title = sanitizeVkLibraryName(libraryName)
        val initial = probeMusicPage(evaluate)
        val account =
            if (initial?.music == true) {
                initial.account ?: waitForMusicPage(evaluate)
            } else {
                try {
                    openMusic()
                } catch (_: Exception) {
                    throw VkLibraryException(VkLibraryFailure.Unavailable)
                }
                delay(NAVIGATION_SETTLE_MS)
                waitForMusicPage(evaluate)
            }
        val started = TimeSource.Monotonic.markNow()
        val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()
        val seenStableIds = HashSet<String>()
        var expectedTotal: Int? = null
        var offset = 0
        var batches = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            if (started.elapsedNow().inWholeMilliseconds >= TOTAL_TIMEOUT_MS) {
                throw VkLibraryException(VkLibraryFailure.Incomplete)
            }
            if (batches >= MAX_BATCHES) {
                throw VkLibraryException(VkLibraryFailure.Limit)
            }
            val batch = requestBatch(evaluate, offset, account)
            batches++
            val total = expectedTotal ?: batch.count.also { expectedTotal = it }
            if (batch.count != total) throw VkLibraryException(VkLibraryFailure.Incomplete)
            if (total > MAX_TRACKS) throw VkLibraryException(VkLibraryFailure.Limit)
            if (total == 0) {
                if (batch.items.isNotEmpty()) throw VkLibraryException(VkLibraryFailure.Incomplete)
                throw VkLibraryException(VkLibraryFailure.Empty)
            }
            if (offset > total || batch.items.size > total - offset) {
                throw VkLibraryException(VkLibraryFailure.Incomplete)
            }
            if (batch.items.isEmpty()) {
                throw VkLibraryException(VkLibraryFailure.Incomplete)
            }
            for (item in batch.items) {
                if (!seenStableIds.add(item.stableId)) {
                    throw VkLibraryException(VkLibraryFailure.Incomplete)
                }
                tracks += item.toCsvTrack()
            }
            offset += batch.items.size
            if (offset > total) throw VkLibraryException(VkLibraryFailure.Incomplete)
            onProgress(tracks.size)
            if (offset == total) break
        }
        if (expectedTotal == null || tracks.size != expectedTotal) {
            throw VkLibraryException(VkLibraryFailure.Incomplete)
        }
        if (tracks.isEmpty()) throw VkLibraryException(VkLibraryFailure.Empty)
        return account to
            VkCollection(
                id = "main",
                title = title,
                tracks = tracks,
                isLibrary = true,
            )
    }

    private suspend fun probeMusicPage(evaluate: suspend (String) -> String): MusicPageProbe? {
        currentCoroutineContext().ensureActive()
        val raw = evaluateBounded(evaluate, vkLibraryProbeScript()) ?: return null
        return parseMusicPageProbe(raw)
    }

    private suspend fun waitForMusicPage(evaluate: suspend (String) -> String): String {
        val account =
            withTimeoutOrNull<String?>(READY_TIMEOUT_MS) {
                var found: String? = null
                while (found == null) {
                    currentCoroutineContext().ensureActive()
                    val probe = probeMusicPage(evaluate)
                    if (probe != null && probe.music && probe.account != null) {
                        found = probe.account
                        break
                    }
                    delay(READY_POLL_MS)
                }
                found
            }
        return account ?: throw VkLibraryException(VkLibraryFailure.Unavailable)
    }

    private suspend fun requestBatch(
        evaluate: suspend (String) -> String,
        offset: Int,
        expectedAccount: String,
    ): LibraryBatch {
        var nonce: String? = null
        try {
            nonce = startBatch(evaluate, offset, expectedAccount)
            return pollBatch(evaluate, nonce, offset, expectedAccount)
        } catch (error: Throwable) {
            val startedNonce = nonce
            if (startedNonce != null) cleanupBatch(evaluate, startedNonce)
            throw error
        }
    }

    private suspend fun startBatch(
        evaluate: suspend (String) -> String,
        offset: Int,
        expectedAccount: String,
    ): String {
        val raw =
            evaluateBounded(evaluate, vkLibraryStartScript(offset, expectedAccount))
                ?: throw VkLibraryException(VkLibraryFailure.Unavailable)
        val obj =
            decodeLibraryJson(raw) as? JsonObject
                ?: throw VkLibraryException(VkLibraryFailure.Unavailable)
        val ok =
            jsonBoolean(obj, "ok")
                ?: throw VkLibraryException(VkLibraryFailure.Unavailable)
        if (!ok) {
            throw VkLibraryException(failureForReason(jsonString(obj, "reason")))
        }
        val nonce =
            jsonString(obj, "nonce")
                ?.takeIf(noncePattern::matches)
                ?: throw VkLibraryException(VkLibraryFailure.Incomplete)
        val account = jsonString(obj, "account")
        val returnedOffset = jsonInt(obj, "offset")
        if (account != expectedAccount || returnedOffset != offset) {
            cleanupBatch(evaluate, nonce)
            throw VkLibraryException(VkLibraryFailure.Incomplete)
        }
        return nonce
    }

    private suspend fun pollBatch(
        evaluate: suspend (String) -> String,
        nonce: String,
        offset: Int,
        expectedAccount: String,
    ): LibraryBatch {
        val result =
            withTimeoutOrNull<LibraryBatch?>(BATCH_TIMEOUT_MS) {
                var batch: LibraryBatch? = null
                while (batch == null) {
                    currentCoroutineContext().ensureActive()
                    val raw =
                        evaluateBounded(evaluate, vkLibraryPollScript(nonce))
                            ?: throw VkLibraryException(VkLibraryFailure.Unavailable)
                    val obj =
                        decodeLibraryJson(raw) as? JsonObject
                            ?: throw VkLibraryException(VkLibraryFailure.Unavailable)
                    val ok =
                        jsonBoolean(obj, "ok")
                            ?: throw VkLibraryException(VkLibraryFailure.Unavailable)
                    if (!ok) {
                        throw VkLibraryException(failureForReason(jsonString(obj, "reason")))
                    }
                    when (jsonString(obj, "status")) {
                        "pending" -> delay(BATCH_POLL_MS)
                        "ready" -> batch = parseReadyBatch(obj, nonce, offset, expectedAccount)
                        else -> throw VkLibraryException(VkLibraryFailure.Unavailable)
                    }
                }
                batch
            }
        return result ?: throw VkLibraryException(VkLibraryFailure.Unavailable)
    }

    private suspend fun cleanupBatch(
        evaluate: suspend (String) -> String,
        nonce: String,
    ) {
        withContext(NonCancellable) {
            try {
                withTimeoutOrNull(CLEANUP_TIMEOUT_MS) {
                    evaluate(vkLibraryCancelScript(nonce))
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun parseMusicPageProbe(raw: String): MusicPageProbe? {
        val obj = decodeLibraryJson(raw) as? JsonObject ?: return null
        if (jsonBoolean(obj, "ok") != true) return MusicPageProbe(music = false, account = null)
        if (jsonBoolean(obj, "music") != true) return MusicPageProbe(music = false, account = null)
        val ready = jsonBoolean(obj, "ready") == true
        val account = if (ready) parseAccount(jsonString(obj, "account")) else null
        return MusicPageProbe(music = true, account = account)
    }

    private fun parseReadyBatch(
        obj: JsonObject,
        expectedNonce: String,
        expectedOffset: Int,
        expectedAccount: String,
    ): LibraryBatch {
        if (jsonString(obj, "nonce") != expectedNonce) {
            throw VkLibraryException(VkLibraryFailure.Incomplete)
        }
        if (jsonInt(obj, "offset") != expectedOffset) {
            throw VkLibraryException(VkLibraryFailure.Incomplete)
        }
        if (jsonString(obj, "account") != expectedAccount) {
            throw VkLibraryException(VkLibraryFailure.Incomplete)
        }
        val rawCount =
            jsonLong(obj, "count")
                ?: throw VkLibraryException(VkLibraryFailure.Incomplete)
        if (rawCount < 0) throw VkLibraryException(VkLibraryFailure.Incomplete)
        if (rawCount > MAX_TRACKS) throw VkLibraryException(VkLibraryFailure.Limit)
        val count = rawCount.toInt()
        if (expectedOffset > count) throw VkLibraryException(VkLibraryFailure.Incomplete)
        val elements =
            obj["items"] as? JsonArray
                ?: throw VkLibraryException(VkLibraryFailure.Incomplete)
        if (elements.size > BATCH_SIZE) throw VkLibraryException(VkLibraryFailure.Incomplete)
        val items = elements.map { parseLibraryItem(it) }
        return LibraryBatch(count = count, items = items)
    }

    private fun parseLibraryItem(element: JsonElement): LibraryItem {
        val obj =
            element as? JsonObject
                ?: throw VkLibraryException(VkLibraryFailure.Incomplete)
        val stableId =
            jsonString(obj, "id")?.takeIf {
                it.length <= MAX_STABLE_ID_CHARS && stableIdPattern.matches(it)
            } ?: throw VkLibraryException(VkLibraryFailure.Incomplete)
        val rawTitle =
            jsonString(obj, "title")
                ?: throw VkLibraryException(VkLibraryFailure.Incomplete)
        val rawArtist =
            jsonString(obj, "artist")
                ?: throw VkLibraryException(VkLibraryFailure.Incomplete)
        if (rawTitle.length > MAX_RAW_FIELD_CHARS || rawArtist.length > MAX_RAW_FIELD_CHARS) {
            throw VkLibraryException(VkLibraryFailure.Incomplete)
        }
        var title = sanitizeVkText(rawTitle)
        var artist = sanitizeVkText(rawArtist)
        if (title.length > MAX_TITLE_CHARS || artist.length > MAX_TITLE_CHARS) {
            throw VkLibraryException(VkLibraryFailure.Incomplete)
        }
        if (title.isEmpty()) throw VkLibraryException(VkLibraryFailure.Incomplete)
        if (artist.isEmpty()) {
            val split = splitVkArtistAndTitle(title)
            if (split.first.isNotEmpty()) {
                artist = split.first
                title = split.second
            }
        }
        val duration =
            when (val value = obj["duration"] ?: JsonNull) {
                JsonNull -> {
                    null
                }

                else -> {
                    val primitive =
                        value as? JsonPrimitive
                            ?: throw VkLibraryException(VkLibraryFailure.Incomplete)
                    if (primitive.isString) throw VkLibraryException(VkLibraryFailure.Incomplete)
                    val seconds =
                        primitive.longOrNull
                            ?: throw VkLibraryException(VkLibraryFailure.Incomplete)
                    if (seconds < 0 || seconds > MAX_DURATION_SECONDS) {
                        throw VkLibraryException(VkLibraryFailure.Incomplete)
                    }
                    seconds
                }
            }
        return LibraryItem(stableId, title, artist, duration)
    }
}

private data class LibraryItem(
    val stableId: String,
    val title: String,
    val artist: String,
    val durationSeconds: Long?,
) {
    fun toCsvTrack(): PlaylistImportManager.CsvTrack =
        PlaylistImportManager.CsvTrack(
            title = title,
            artist = artist,
            videoId = null,
            durationSeconds = durationSeconds,
        )
}

private data class LibraryBatch(
    val count: Int,
    val items: List<LibraryItem>,
)

private data class MusicPageProbe(
    val music: Boolean,
    val account: String?,
)

private fun decodeLibraryJson(raw: String): JsonElement? {
    if (raw.isEmpty() || raw.length > MAX_RAW_RESPONSE_CHARS) return null
    var text = raw.trim()
    if (text.isEmpty()) return null
    var element = parseLibraryJson(text) ?: return null
    var depth = 0
    while (element is JsonPrimitive && element.isString && depth < 2) {
        text = element.content.trim()
        if (text.isEmpty()) return null
        element = parseLibraryJson(text) ?: return null
        depth++
    }
    return element
}

private fun parseLibraryJson(text: String): JsonElement? {
    if (text.length > MAX_JSON_CHARS) return null
    return try {
        Json.parseToJsonElement(text)
    } catch (_: Exception) {
        null
    }
}

private fun jsonBoolean(
    obj: JsonObject,
    key: String,
): Boolean? {
    val primitive = obj[key] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    return primitive.booleanOrNull
}

private fun jsonString(
    obj: JsonObject,
    key: String,
): String? {
    val primitive = obj[key] as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return primitive.content
}

private fun jsonInt(
    obj: JsonObject,
    key: String,
): Int? {
    val primitive = obj[key] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    return primitive.intOrNull
}

private fun jsonLong(
    obj: JsonObject,
    key: String,
): Long? {
    val primitive = obj[key] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    return primitive.longOrNull
}

private fun parseAccount(value: String?): String? {
    if (value == null || !accountPattern.matches(value)) return null
    val number = value.toLongOrNull() ?: return null
    if (number <= 0 || number > MAX_SAFE_ACCOUNT_ID) return null
    return value
}

private fun failureForReason(reason: String?): VkLibraryFailure =
    when (reason) {
        "invalid", "changed" -> VkLibraryFailure.Incomplete
        "limit" -> VkLibraryFailure.Limit
        "empty" -> VkLibraryFailure.Empty
        else -> VkLibraryFailure.Unavailable
    }

private suspend fun evaluateBounded(
    evaluate: suspend (String) -> String,
    script: String,
): String? =
    try {
        withTimeout(REQUEST_TIMEOUT_MS) { evaluate(script) }
    } catch (_: TimeoutCancellationException) {
        null
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

private fun vkLibraryScript(argsJson: String): String = "($VK_LIBRARY_SCRIPT)($argsJson)"

private fun vkLibraryProbeScript(): String =
    vkLibraryScript(
        buildJsonObject {
            put("mode", "probe")
        }.toString(),
    )

private fun vkLibraryStartScript(
    offset: Int,
    expectedAccount: String,
): String =
    vkLibraryScript(
        buildJsonObject {
            put("mode", "start")
            put("offset", offset)
            put("count", BATCH_SIZE)
            put("expectedAccount", expectedAccount)
        }.toString(),
    )

private fun vkLibraryPollScript(nonce: String): String =
    vkLibraryScript(
        buildJsonObject {
            put("mode", "poll")
            put("nonce", nonce)
        }.toString(),
    )

private fun vkLibraryCancelScript(nonce: String): String =
    vkLibraryScript(
        buildJsonObject {
            put("mode", "cancel")
            put("nonce", nonce)
        }.toString(),
    )

private const val BATCH_SIZE = 200
private const val MAX_TRACKS = PlaylistImportManager.MAX_PLAYLIST_TRACKS
private const val MAX_BATCHES = 1000
private const val MAX_RAW_RESPONSE_CHARS = 8 * 1024 * 1024
private const val MAX_JSON_CHARS = 4 * 1024 * 1024
private const val MAX_RAW_FIELD_CHARS = 4000
private const val MAX_TITLE_CHARS = 1000
private const val MAX_STABLE_ID_CHARS = 80
private const val MAX_DURATION_SECONDS = 1_000_000L
private const val READY_TIMEOUT_MS = 30_000L
private const val READY_POLL_MS = 300L
private const val NAVIGATION_SETTLE_MS = 1_000L
private const val MAX_SAFE_ACCOUNT_ID = 9_007_199_254_740_991L
private const val REQUEST_TIMEOUT_MS = 10_000L
private const val BATCH_TIMEOUT_MS = 30_000L
private const val BATCH_POLL_MS = 100L
private const val CLEANUP_TIMEOUT_MS = 1_000L
private const val TOTAL_TIMEOUT_MS = 15 * 60 * 1000L
private val accountPattern = Regex("^[1-9][0-9]{0,15}$")
private val noncePattern = Regex("^op[1-9][0-9]{0,15}$")
private val stableIdPattern = Regex("^(?:-?\\d+_)?[1-9]\\d*$")

internal const val VK_LIBRARY_SCRIPT =
    """
function (args) {
  "use strict";
  var MUSIC_HOSTS = { "vk.com": 1, "www.vk.com": 1, "vk.ru": 1, "www.vk.ru": 1 };
  var MAX_BATCH = 200;
  var MAX_RAW_FIELD = 4000;
  var MAX_DURATION = 1000000;
  var MAX_ID = 80;
  var ID_PATTERN = /^(?:-?[0-9]+_)?[1-9][0-9]*${'$'}/;
  var ACCOUNT_PATTERN = /^[1-9][0-9]{0,15}${'$'}/;
  var NONCE_PATTERN = /^op[1-9][0-9]{0,15}${'$'}/;
  function fail(reason) {
    return JSON.stringify({ ok: false, reason: reason });
  }
  function hasOwn(obj, key) {
    return Object.prototype.hasOwnProperty.call(obj, key);
  }
  function isLibraryPath(path) {
    if (/^\/audio\/?${'$'}/.test(path)) return true;
    if (/^\/audios(?:-?\d+)?\/?${'$'}/.test(path)) return true;
    if (/^\/music\/?${'$'}/.test(path)) return true;
    return false;
  }
  function trustedLocation() {
    var loc = window && window.location;
    if (!loc || typeof loc.href !== "string") return false;
    var u = null;
    try {
      u = new URL(loc.href);
    } catch (e) {
      return false;
    }
    if (u.protocol !== "https:") return false;
    if (u.username !== "" || u.password !== "") return false;
    if (u.port !== "" && u.port !== "443") return false;
    var host = u.hostname.toLowerCase();
    if (!hasOwn(MUSIC_HOSTS, host)) return false;
    if (!isLibraryPath(u.pathname)) return false;
    try {
      if (u.searchParams.getAll("z").length > 0) return false;
    } catch (e) {
      return false;
    }
    return true;
  }
  function viewerId() {
    var vk = window && window.vk;
    if (!vk) return "";
    var id = vk.id;
    var number = null;
    if (typeof id === "number") {
      number = id;
    } else if (typeof id === "string" && ACCOUNT_PATTERN.test(id)) {
      number = Number(id);
    } else {
      return "";
    }
    if (!isFinite(number) || Math.floor(number) !== number || number <= 0 || number > 9007199254740991) return "";
    if (String(number) !== String(id)) return "";
    return String(number);
  }
  function ownerIdNumber(account) {
    var number = Number(account);
    if (!isFinite(number) || Math.floor(number) !== number || number <= 0 || number > 9007199254740991) return 0;
    if (String(number) !== account) return 0;
    return number;
  }
  function apiReady() {
    var api = window && window.vkApi;
    return !!(api && typeof api.api === "function");
  }
  function currentState() {
    var s = window.__metrolistVkLibraryState;
    return s && typeof s === "object" ? s : null;
  }
  function clearState(nonce) {
    var s = currentState();
    if (!s) return;
    if (nonce && s.nonce !== nonce) return;
    try {
      window.__metrolistVkLibraryState = null;
    } catch (e) {}
  }
  function nextNonce() {
    var seq = window.__metrolistVkLibrarySeq;
    if (typeof seq !== "number" || !isFinite(seq) || seq < 0 || Math.floor(seq) !== seq || seq > 1000000000) seq = 0;
    seq += 1;
    window.__metrolistVkLibrarySeq = seq;
    return "op" + seq;
  }
  function unwrapResponse(value) {
    var current = value;
    for (var depth = 0; depth < 2; depth++) {
      if (current && typeof current === "object" && !Array.isArray(current) && hasOwn(current, "response")) {
        current = current.response;
      } else {
        break;
      }
    }
    return current;
  }
  function safeId(item) {
    var id = "";
    if (typeof item.id === "number" && isFinite(item.id) && Math.floor(item.id) === item.id && item.id > 0) {
      id = String(item.id);
    } else if (typeof item.id === "string" && /^[1-9][0-9]{0,19}${'$'}/.test(item.id)) {
      id = item.id;
    }
    if (!id) return "";
    var owner = "";
    if (typeof item.owner_id === "number" && isFinite(item.owner_id) && Math.floor(item.owner_id) === item.owner_id && item.owner_id !== 0) {
      owner = String(item.owner_id);
    } else if (typeof item.owner_id === "string" && /^-?[0-9]{1,20}${'$'}/.test(item.owner_id)) {
      owner = item.owner_id;
    }
    var combined = owner ? owner + "_" + id : id;
    if (combined.length > MAX_ID || !ID_PATTERN.test(combined)) return "";
    return combined;
  }
  function normalizeItem(raw) {
    if (!raw || typeof raw !== "object" || Array.isArray(raw)) return null;
    if (typeof raw.title !== "string" || raw.title.length > MAX_RAW_FIELD) return null;
    var artist = "";
    if (raw.artist !== undefined && raw.artist !== null) {
      if (typeof raw.artist !== "string" || raw.artist.length > MAX_RAW_FIELD) return null;
      artist = raw.artist;
    }
    var duration = null;
    if (raw.duration !== undefined && raw.duration !== null) {
      if (typeof raw.duration === "number" && isFinite(raw.duration) && Math.floor(raw.duration) === raw.duration && raw.duration >= 0 && raw.duration <= MAX_DURATION) {
        duration = raw.duration;
      } else if (typeof raw.duration === "string" && /^[0-9]{1,7}${'$'}/.test(raw.duration)) {
        var parsed = parseInt(raw.duration, 10);
        if (!isFinite(parsed) || parsed > MAX_DURATION) return null;
        duration = parsed;
      } else {
        return null;
      }
    }
    var stableId = safeId(raw);
    if (!stableId) return null;
    return { id: stableId, title: raw.title, artist: artist, duration: duration };
  }
  function normalizeResponse(raw, offset, requestedCount) {
    var data = unwrapResponse(raw);
    var items = null;
    var count = null;
    if (Array.isArray(data)) {
      items = data;
      if (typeof data.count === "number") count = data.count;
    } else if (data && typeof data === "object" && Array.isArray(data.items)) {
      items = data.items;
      if (hasOwn(data, "count")) count = data.count;
    } else {
      return null;
    }
    if (count === null && raw && typeof raw === "object" && !Array.isArray(raw) && hasOwn(raw, "count")) {
      count = raw.count;
    }
    if (typeof count !== "number" || !isFinite(count) || Math.floor(count) !== count || count < 0 || count > 9007199254740991) {
      return null;
    }
    if (items.length > requestedCount || items.length > MAX_BATCH) return null;
    if (offset > count || items.length > count - offset) return null;
    var normalized = [];
    for (var i = 0; i < items.length; i++) {
      var item = normalizeItem(items[i]);
      if (!item) return null;
      normalized.push(item);
    }
    return { count: count, items: normalized };
  }
  function failOperation(nonce, reason) {
    var s = currentState();
    if (!s || s.nonce !== nonce || s.status !== "pending") return;
    s.status = "failed";
    s.reason = reason;
  }
  function completeOperation(nonce, account, ownerId, offset, requestedCount, raw) {
    var s = currentState();
    if (!s || s.nonce !== nonce || s.status !== "pending") return;
    if (!trustedLocation()) {
      s.status = "failed";
      s.reason = "context";
      return;
    }
    var current = viewerId();
    if (current !== account || ownerIdNumber(current) !== ownerId) {
      s.status = "failed";
      s.reason = "changed";
      return;
    }
    var normalized = normalizeResponse(raw, offset, requestedCount);
    if (!normalized) {
      s.status = "failed";
      s.reason = "invalid";
      return;
    }
    s.status = "ready";
    s.count = normalized.count;
    s.items = normalized.items;
  }
  function modeProbe() {
    if (!trustedLocation()) return fail("page");
    var account = viewerId();
    var ready = !!account && apiReady();
    return JSON.stringify({ ok: true, music: true, ready: ready, account: ready ? account : "" });
  }
  function modeStart() {
    if (!trustedLocation()) return fail("page");
    var account = viewerId();
    if (!account) return fail("account");
    var ownerId = ownerIdNumber(account);
    if (!ownerId) return fail("account");
    if (!apiReady()) return fail("api");
    var expected = typeof args.expectedAccount === "string" ? args.expectedAccount : "";
    if (expected && expected !== account) return fail("changed");
    var offset = args.offset;
    var count = args.count;
    if (typeof offset !== "number" || !isFinite(offset) || Math.floor(offset) !== offset || offset < 0 || offset > 1000000) return fail("invalid");
    if (typeof count !== "number" || !isFinite(count) || Math.floor(count) !== count || count < 1 || count > MAX_BATCH) return fail("invalid");
    var nonce = nextNonce();
    var pending = { nonce: nonce, status: "pending", account: account, ownerId: ownerId, offset: offset };
    try {
      window.__metrolistVkLibraryState = pending;
    } catch (e) {
      return fail("context");
    }
    var result;
    try {
      result = window.vkApi.api("audio.get", { count: count, offset: offset, owner_id: ownerId });
    } catch (e) {
      failOperation(nonce, "unavailable");
      return JSON.stringify({ ok: true, nonce: nonce, offset: offset, account: account });
    }
    if (result && typeof result.then === "function") {
      try {
        result.then(
          function (data) { completeOperation(nonce, account, ownerId, offset, count, data); },
          function () { failOperation(nonce, "unavailable"); }
        );
      } catch (e) {
        failOperation(nonce, "unavailable");
      }
    } else if (result === undefined) {
      failOperation(nonce, "unavailable");
    } else {
      completeOperation(nonce, account, ownerId, offset, count, result);
    }
    return JSON.stringify({ ok: true, nonce: nonce, offset: offset, account: account });
  }
  function modePoll() {
    var nonce = args.nonce;
    if (typeof nonce !== "string" || !NONCE_PATTERN.test(nonce)) return fail("invalid");
    var s = currentState();
    if (!s || s.nonce !== nonce) return fail("context");
    if (s.status !== "pending" && s.status !== "failed" && s.status !== "ready") {
      clearState(nonce);
      return fail("invalid");
    }
    if (s.status === "failed") {
      var reason = typeof s.reason === "string" ? s.reason : "unavailable";
      clearState(nonce);
      return fail(reason);
    }
    if (!trustedLocation()) {
      clearState(nonce);
      return fail("context");
    }
    var current = viewerId();
    if (current !== s.account || ownerIdNumber(current) !== s.ownerId) {
      clearState(nonce);
      return fail("changed");
    }
    if (s.status === "pending") {
      return JSON.stringify({ ok: true, status: "pending" });
    }
    var response = JSON.stringify({
      ok: true,
      status: "ready",
      nonce: nonce,
      offset: s.offset,
      account: s.account,
      count: s.count,
      items: s.items
    });
    clearState(nonce);
    return response;
  }
  function modeCancel() {
    var nonce = args.nonce;
    if (typeof nonce !== "string" || !NONCE_PATTERN.test(nonce)) return fail("invalid");
    clearState(nonce);
    return JSON.stringify({ ok: true });
  }
  try {
    var mode = args && typeof args.mode === "string" ? args.mode : "";
    if (mode === "probe") return modeProbe();
    if (mode === "start") return modeStart();
    if (mode === "poll") return modePoll();
    if (mode === "cancel") return modeCancel();
    return fail("invalid");
  } catch (e) {
    return fail("context");
  }
}
"""
