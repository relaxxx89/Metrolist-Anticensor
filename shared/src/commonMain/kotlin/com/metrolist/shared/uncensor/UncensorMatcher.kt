/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * Artist, title and version matching adapted from Fluorouacil/spicetify-uncensor
 * (backend/src/matcher.rs and database.rs, b62023c). MIT license and attribution:
 * shared/src/commonMain/composeResources/files/licenses/spicetify-uncensor/LICENSE.txt
 */

package com.metrolist.shared.uncensor

import com.metrolist.shared.model.SongItem
import kotlin.math.abs

data class UncensorAudioTags(
    val artist: String? = null,
    val title: String? = null,
    val seconds: Long? = null,
)

data class UncensorRecording(
    val key: String,
    val name: String,
    val identity: UncensorMatcher.Identity,
    val explicit: Boolean,
    val seconds: Long?,
)

object UncensorMatcher {
    private val punctuation = Regex("""[^\p{L}\p{N}]+""")
    private val artistSeparator = Regex("""(?i)\s+(?:feat(?:uring)?|ft)\.?\s+|\s+[xх]\s+|[,;&/]""")
    private val featured =
        Regex(
            """(?i)(?:\s*[(\[]\s*(?:feat(?:uring)?|ft)\.?\s+[^()\[\]]*[)\]])|(?:\s+(?:feat(?:uring)?|ft)\.?\s+[^()\[\]]*)""",
        )
    private val edition = Regex("""(?:^| )(?:без цензуры|нецензурная версия|оригинал|uncensored|explicit|no censor|original version)$""")
    private val clean = Regex("""(?:^| )(?:clean(?: version)?|censored|radio edit|цензурная версия|с цензурой)$""")
    private val separator = Regex("""\s+[-–—]\s+""")
    private val number = Regex("""^\d{1,3}[.) -]+""")
    private val uncensoredMarkers =
        listOf(
            "нецензурная версия",
            "без цензуры",
            "без ценз",
            "полная версия",
            "старая версия",
            "no censorship",
            "no censor",
            "full version",
            "old version",
            "нецензурная",
            "uncensored",
            "uncensor",
            "оригинал",
            "original",
            "перезалив",
            "reupload",
            "explicit",
            "orig",
            "full",
            "слив",
            "leak",
        )
    private val unwantedMarkers =
        listOf(
            "bass boosted",
            "type beat",
            "speed up",
            "sped up",
            "nightcore",
            "slowed",
            "reverb",
            "remix",
            "rmx",
            "cover",
            "кавер",
            "instrumental",
            "инструментал",
            "minus",
            "минус",
            "karaoke",
            "караоке",
            "mashup",
            "мэшап",
            "acapella",
            "акапелла",
            "piano",
            "guitar",
            "snippet",
            "сниппет",
            "teaser",
            "концерт",
            "pitch",
            "clean",
            "censored",
            "цензура",
            "цензурная",
            "зацензурено",
            "8d",
            "live",
        )
    private val transliteration =
        "абвгдежзийклмнопрстуфхцчшщъыьэюя"
            .toList()
            .zip(
                listOf(
                    "a",
                    "b",
                    "v",
                    "g",
                    "d",
                    "e",
                    "zh",
                    "z",
                    "i",
                    "i",
                    "k",
                    "l",
                    "m",
                    "n",
                    "o",
                    "p",
                    "r",
                    "s",
                    "t",
                    "u",
                    "f",
                    "h",
                    "ts",
                    "ch",
                    "sh",
                    "shch",
                    "",
                    "y",
                    "",
                    "e",
                    "yu",
                    "ya",
                ),
            ).toMap()

    private fun normalize(text: String): String =
        normalizeUnicodeCompatibility(text)
            .lowercase()
            .replace('ё', 'е')
            .replace(punctuation, " ")
            .trim()

    private fun alias(text: String): String =
        if (text.length < 3) {
            text
        } else {
            buildString {
                for (letter in text) append(transliteration[letter] ?: letter.toString())
            }.ifBlank { text }
        }

    private fun artistSet(values: List<String>): Set<String> =
        values
            .flatMap { artistSeparator.split(it) }
            .map(::normalize)
            .filter(String::isNotBlank)
            .toSet()

    private fun baseTitle(title: String): String = normalize(title.replace(featured, " "))

    private fun artistNameMatches(
        left: String,
        right: String,
    ): Boolean = left == right || alias(left) == alias(right)

    private fun title(value: String): String {
        val raw = baseTitle(value)
        return raw
            .replace(edition, "")
            .replace(clean, "")
            .trim()
            .ifEmpty { raw }
    }

    class Identity(
        val title: String,
        val artists: Set<String>,
        val primaryArtist: String? = null,
    ) {
        val lookup = alias(title)
        private val artistAliases = artists.map(::alias).toSet()
        private val primary =
            primaryArtist?.let(::normalize)?.takeIf(String::isNotBlank) ?: artists.firstOrNull()

        private fun primaryMatches(other: Identity): Boolean {
            val left = primary ?: return true
            val right = other.primary ?: return true
            return artistNameMatches(left, right)
        }

        private fun exactArtistsMatch(other: Identity): Boolean {
            val left = primary
            val right = other.primary
            if (left != null && right != null && left != right) return false
            return artists.any { it in other.artists }
        }

        fun matches(other: Identity): Boolean =
            lookup == other.lookup &&
                primaryMatches(other) &&
                artistAliases.any { it in other.artistAliases }

        fun exact(other: Identity): Boolean = title == other.title && exactArtistsMatch(other)

        fun artistMatches(value: String): Boolean {
            val parts = artistSet(listOf(value)).toList()
            if (parts.isEmpty()) return false
            val required = primary
            if (required != null && !artistNameMatches(parts.first(), required)) return false
            return parts.any { it in artists || alias(it) in artistAliases }
        }
    }

    fun song(item: SongItem): Identity {
        val names = (item.canonicalArtists ?: item.artists).map { it.name }
        val parsed = artistSet(names)
        return Identity(title(item.canonicalTitle ?: item.title), parsed, parsed.firstOrNull())
    }

    private fun phoneticEquivalent(
        left: String,
        right: String,
    ): Boolean {
        val normalizedLeft = normalize(left)
        val normalizedRight = normalize(right)
        return normalizedLeft.isNotBlank() && normalizedRight.isNotBlank() &&
            (normalizedLeft == normalizedRight || (normalizedLeft.length >= 3 && alias(normalizedLeft) == alias(normalizedRight)))
    }

    private fun containsPhrase(
        spaced: String,
        phrase: String,
    ): Boolean = " $spaced ".contains(" $phrase ")

    fun hasUncensoredTag(value: String): Boolean {
        val spaced = normalize(value)
        return spaced.isNotBlank() &&
            (uncensoredMarkers.any { containsPhrase(spaced, it) } || spaced.endsWith(" og"))
    }

    private fun stripUncensoredMarkers(value: String): String {
        val spaced = normalize(value)
        if (spaced.isBlank()) return ""
        var padded = " $spaced "
        for (marker in uncensoredMarkers.sortedByDescending(String::length)) {
            val needle = " $marker "
            while (padded.contains(needle)) padded = padded.replace(needle, " ")
        }
        var stripped = padded.trim()
        while (stripped.endsWith(" og")) stripped = stripped.removeSuffix(" og")
        return stripped
    }

    fun soundCloudExact(
        item: SongItem,
        candidateTitle: String,
        hints: List<String>,
    ): Boolean {
        val target = song(item)
        val rawTitle = item.canonicalTitle ?: item.title

        fun titleMatches(candidate: String): Boolean =
            phoneticEquivalent(candidate, rawTitle) ||
                phoneticEquivalent(candidate, target.title) ||
                phoneticEquivalent(baseTitle(candidate), target.title)

        if (titleMatches(candidateTitle) && hints.any(target::artistMatches)) return true
        val parts = separator.split(candidateTitle, limit = 2)
        if (parts.size == 2) {
            if (target.artistMatches(parts[0]) && titleMatches(parts[1])) return true
            if (target.artistMatches(parts[1]) && titleMatches(parts[0])) return true
        }
        return false
    }

    fun soundCloudReupload(
        item: SongItem,
        candidateTitle: String,
        hints: List<String>,
    ): Boolean {
        val stripped = stripUncensoredMarkers(candidateTitle)
        if (stripped.isBlank()) return false
        val targetTitle = normalize(item.canonicalTitle ?: item.title)
        if (unwantedMarkers.any { containsPhrase(stripped, it) && !containsPhrase(targetTitle, it) }) return false
        if (soundCloudExact(item, stripped, hints)) return true

        val target = song(item)
        val artistNames = (item.canonicalArtists ?: item.artists).map { it.name }
        val artistForms =
            listOf(normalize(artistNames.joinToString(" ")), target.primaryArtist)
                .filterNotNull()
                .filter(String::isNotBlank)
                .distinct()
        val titleForms = listOf(targetTitle, target.title).filter(String::isNotBlank).distinct()
        return artistForms.any { artist ->
            titleForms.any { title ->
                phoneticEquivalent(stripped, "$artist $title") || phoneticEquivalent(stripped, "$title $artist")
            }
        }
    }

    fun catalog(text: String): Map<String, List<Identity>> =
        text
            .lineSequence()
            .mapNotNull { line ->
                val fields = line.split('\t', limit = 2)
                if (fields.size != 2) return@mapNotNull null
                artistSet(listOf(fields[0]))
                    .let { parsed -> Identity(title(fields[1]), parsed, parsed.firstOrNull()) }
                    .takeIf { it.title.isNotBlank() && it.artists.isNotEmpty() }
            }.groupBy { it.lookup }

    fun recording(
        key: String,
        name: String,
        tags: UncensorAudioTags?,
    ): UncensorRecording? {
        val baseName = name.substringBeforeLast('.')
        val parts = separator.split(baseName, limit = 2)
        val artist = tags?.artist ?: parts.takeIf { it.size == 2 }?.first()?.replaceFirst(number, "") ?: return null
        val track = tags?.title ?: parts.last().replaceFirst(number, "")
        val raw = baseTitle(track)
        val fileTitle = baseTitle(baseName)
        if (clean.containsMatchIn(raw) || clean.containsMatchIn(fileTitle)) return null
        val artists = artistSet(listOf(artist))
        val identity = Identity(title(track), artists, artists.firstOrNull())
        if (identity.title.isBlank() || identity.artists.isEmpty()) return null
        return UncensorRecording(
            key = key,
            name = name,
            identity = identity,
            explicit = edition.containsMatchIn(raw) || edition.containsMatchIn(fileTitle),
            seconds = tags?.seconds,
        )
    }

    fun best(
        target: Identity,
        seconds: Long?,
        candidates: List<UncensorRecording>,
        isAudio: (UncensorRecording) -> Boolean = { true },
    ): UncensorRecording? {
        val matched =
            candidates.filter { candidate ->
                target.matches(candidate.identity) &&
                    (seconds == null || seconds <= 0 || candidate.seconds == null || abs(seconds - candidate.seconds) <= 5) &&
                    isAudio(candidate)
            }
        val exact = matched.filter { target.exact(it.identity) }.ifEmpty { matched }
        return exact
            .filter { it.explicit }
            .ifEmpty { exact }
            .singleOrNull()
    }
}
