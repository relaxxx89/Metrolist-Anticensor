/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.playback.ffmpeg

import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.global.avformat.avformat_close_input
import org.bytedeco.ffmpeg.global.avformat.avformat_find_stream_info
import org.bytedeco.ffmpeg.global.avformat.avformat_open_input
import org.bytedeco.ffmpeg.global.avutil.AVMEDIA_TYPE_AUDIO
import org.bytedeco.ffmpeg.global.avutil.AV_TIME_BASE
import org.bytedeco.ffmpeg.global.avutil.av_dict_free
import org.bytedeco.ffmpeg.global.avutil.av_dict_get
import org.bytedeco.ffmpeg.global.avutil.av_dict_set
import org.bytedeco.javacpp.PointerPointer
import java.io.File

class LocalAudioTags(
    val artist: String?,
    val title: String?,
    val seconds: Long?,
    /** Integrated loudness in LUFS derived from R128/ReplayGain tags, when present and valid. */
    val perceptualLoudnessDb: Double? = null,
)

private const val MIN_LUFS = -70.0
private const val MAX_LUFS = 0.0

// ReplayGain's reference level corresponds to about -18 LUFS integrated loudness. ReplayGain
// gain is the adjustment needed to reach that reference, so the track's loudness is the
// reference minus its gain. Peak tags are deliberately not used to adjust the result: they
// describe headroom, not measured loudness, and applying them would corrupt the estimate.
private const val REPLAYGAIN_REFERENCE_LUFS = -18.0
private const val R128_REFERENCE_LUFS = -23.0

internal fun parseR128LoudnessDb(value: String?): Double? {
    // RFC 7845: R128_TRACK_GAIN is a signed 16-bit integer in Q7.8 fixed point (1/256 dB
    // units); the gain needed to reach the -23 LUFS reference, so LUFS = -23 - gain/256.
    val gain256: Int = value?.trim()?.toIntOrNull() ?: return null
    if (gain256 !in Short.MIN_VALUE.toInt()..Short.MAX_VALUE.toInt()) return null
    return (R128_REFERENCE_LUFS - gain256 / 256.0).takeIf { it in MIN_LUFS..MAX_LUFS }
}

internal fun parseReplayGainLoudnessDb(gainValue: String?): Double? {
    var text = gainValue?.trim() ?: return null
    if (text.endsWith("dB", ignoreCase = true)) text = text.dropLast(2).trim()
    val gain =
        text.toDoubleOrNull()?.takeIf { it.isFinite() && it in -60.0..60.0 } ?: return null
    return (REPLAYGAIN_REFERENCE_LUFS - gain).takeIf { it in MIN_LUFS..MAX_LUFS }
}

internal fun localTagLoudnessDb(tag: (String) -> String?): Double? {
    parseR128LoudnessDb(tag("R128_TRACK_GAIN"))?.let { return it }
    parseReplayGainLoudnessDb(tag("REPLAYGAIN_TRACK_GAIN"))?.let { return it }
    return parseReplayGainLoudnessDb(tag("REPLAYGAIN_ALBUM_GAIN"))
}

/** Read container and stream tags without opening a decoder or following playlist/network URLs. */
fun readLocalAudioTags(file: File): LocalAudioTags? {
    val context = AVFormatContext(null)
    val options = AVDictionary(null)
    try {
        av_dict_set(options, "protocol_whitelist", "file", 0)
        av_dict_set(options, "format_whitelist", "mp3,flac,ogg,wav,mov,matroska,aac", 0)
        av_dict_set(options, "probesize", "1048576", 0)
        av_dict_set(options, "analyzeduration", "1000000", 0)
        if (avformat_open_input(context, file.absolutePath, null, options) < 0) return null
        if (avformat_find_stream_info(context, null as PointerPointer<*>?) < 0) return null
        val index =
            (0 until context.nb_streams()).firstOrNull {
                context.streams(it).codecpar().codec_type() == AVMEDIA_TYPE_AUDIO
            } ?: return null
        val stream = context.streams(index)

        fun tag(name: String): String? =
            sequenceOf(context.metadata(), stream.metadata()).filterNotNull().firstNotNullOfOrNull { metadata ->
                // FFmpeg dictionary lookup is case-insensitive for the built-in tags, but container
                // writers vary in casing, so try the name as given and lowercased.
                sequenceOf(name, name.lowercase())
                    .firstNotNullOfOrNull { candidate ->
                        av_dict_get(metadata, candidate, null, 0)
                            ?.value()
                            ?.string
                            ?.trim()
                            ?.takeIf(String::isNotEmpty)
                    }
            }
        val seconds = context.duration().takeIf { it > 0 }?.div(AV_TIME_BASE)
        return LocalAudioTags(
            tag("artist") ?: tag("album_artist"),
            tag("title"),
            seconds,
            localTagLoudnessDb(::tag),
        )
    } finally {
        av_dict_free(options)
        if (!context.isNull) avformat_close_input(context)
    }
}
