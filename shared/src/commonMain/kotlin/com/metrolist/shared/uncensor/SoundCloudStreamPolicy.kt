/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.uncensor

import kotlin.math.abs

object SoundCloudStreamPolicy {
    const val HLS_MIME = "application/vnd.apple.mpegurl"
    const val MAX_CACHE_ENTRIES = 256
    const val MAX_HLS_SEGMENTS = 2_000
    const val RESOLVE_TTL_MS = 4L * 60L * 1_000L
    const val SESSION_TTL_MS = 6L * 60L * 60L * 1_000L
    const val DOWNLOAD_FAILURE_COOLDOWN_MS = 15L * 60L * 1_000L
    const val STREAM_FAILURE_COOLDOWN_MS = 30L * 1_000L

    fun isRejectedTrackPolicy(policy: String?): Boolean {
        val normalized = policy?.trim()?.lowercase() ?: return false
        return normalized == "snip" || normalized == "block"
    }

    fun isPlayableTranscoding(
        url: String?,
        protocol: String?,
        snipped: Boolean,
    ): Boolean {
        if (snipped || url.isNullOrBlank()) return false
        val normalized = protocol?.trim()?.lowercase().orEmpty()
        if (normalized.contains("encrypted")) return false
        return normalized == "progressive" || normalized == "hls"
    }

    fun isHlsStream(
        protocol: String?,
        mimeType: String?,
        streamUrl: String,
    ): Boolean {
        if (protocol?.trim().equals("hls", ignoreCase = true)) return true
        if (mimeType.orEmpty().contains("mpegurl", ignoreCase = true)) return true
        val path = streamUrl.substringBefore('#').substringBefore('?')
        return path.endsWith(".m3u8", ignoreCase = true)
    }

    fun transcodingPriority(
        protocol: String?,
        mimeType: String?,
        preset: String?,
        snipped: Boolean,
    ): Pair<Boolean, Int> {
        val normalizedProtocol = protocol?.trim()?.lowercase().orEmpty()
        val mime = mimeType?.trim()?.lowercase().orEmpty()
        val normalizedPreset = preset?.trim()?.lowercase().orEmpty()
        val isHlsMaster = mime == "audio/mpegurl"
        val isMp3 = !isHlsMaster && (normalizedPreset.contains("mp3") || mime.contains("audio/mpeg"))
        val tier =
            when {
                normalizedProtocol == "progressive" -> 5
                normalizedProtocol == "hls" && isMp3 -> 4
                normalizedProtocol == "hls" && !isHlsMaster && normalizedPreset.contains("160") -> 3
                normalizedProtocol == "hls" && !isHlsMaster -> 2
                normalizedProtocol == "hls" -> 1
                else -> 0
            }
        return !snipped to tier
    }

    fun durationAcceptable(
        expectedMs: Long?,
        candidateMs: Long?,
    ): Boolean {
        val expected = expectedMs?.takeIf { it >= 15_000L } ?: return true
        val candidate = candidateMs ?: return true
        val maxDiff = maxOf(expected / 4L, 20_000L)
        return abs(candidate - expected) <= maxDiff
    }

    fun durationTier(
        expectedMs: Long?,
        candidateMs: Long?,
    ): Int {
        val expected = expectedMs?.takeIf { it >= 15_000L } ?: return 0
        val candidate = candidateMs ?: return 0
        val diff = abs(candidate - expected)
        return when {
            diff <= 6_000L -> 2
            diff <= 15_000L -> 1
            else -> 0
        }
    }

    fun isResolveCacheFresh(
        fetchedAtMs: Long,
        nowMs: Long,
        ttlMs: Long = RESOLVE_TTL_MS,
    ): Boolean = fetchedAtMs > 0L && nowMs >= fetchedAtMs && nowMs - fetchedAtMs < ttlMs

    fun resolveExpiryEpochMs(
        fetchedAtMs: Long,
        ttlMs: Long = RESOLVE_TTL_MS,
    ): Long = fetchedAtMs + ttlMs

    fun isFailureCooldownActive(
        failedAtMs: Long?,
        nowMs: Long,
        cooldownMs: Long,
    ): Boolean = failedAtMs != null && failedAtMs > 0L && nowMs >= failedAtMs && nowMs - failedAtMs < cooldownMs

    fun recordFailure(
        failures: MutableMap<String, Long>,
        key: String,
        nowMs: Long,
        cooldownMs: Long,
        maxEntries: Int = MAX_CACHE_ENTRIES,
    ) {
        val existing = failures[key]
        if (existing == null || !isFailureCooldownActive(existing, nowMs, cooldownMs)) {
            failures[key] = nowMs
        }
        failures.entries.removeAll { (_, failedAt) -> !isFailureCooldownActive(failedAt, nowMs, cooldownMs) }
        while (failures.size > maxEntries) {
            val oldest = failures.minByOrNull { it.value }?.key ?: break
            failures.remove(oldest)
        }
    }

    fun <T> trimResolveCache(
        cache: MutableMap<String, T>,
        nowMs: Long,
        fetchedAtMs: (T) -> Long,
        maxEntries: Int = MAX_CACHE_ENTRIES,
        ttlMs: Long = RESOLVE_TTL_MS,
    ) {
        cache.entries.removeAll { (_, value) -> !isResolveCacheFresh(fetchedAtMs(value), nowMs, ttlMs) }
        while (cache.size > maxEntries) {
            val oldest = cache.minByOrNull { fetchedAtMs(it.value) }?.key ?: break
            cache.remove(oldest)
        }
    }
}
