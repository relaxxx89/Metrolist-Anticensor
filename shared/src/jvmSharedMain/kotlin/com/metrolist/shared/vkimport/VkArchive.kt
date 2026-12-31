package com.metrolist.shared.vkimport

import com.metrolist.shared.playlistimport.PlaylistDurationFormat
import com.metrolist.shared.playlistimport.PlaylistImportManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

data class VkCollection(
    val id: String,
    val title: String,
    val tracks: List<PlaylistImportManager.CsvTrack>,
    val isLibrary: Boolean = false,
)

object VkArchive {
    fun read(
        file: File,
        libraryName: String,
    ): List<VkCollection> {
        val fallbackTitle = libraryName.trim()
        require(fallbackTitle.isNotEmpty()) { "Library name is required" }
        return if (hasZipHeader(file)) {
            if (file.length() > MAX_ARCHIVE_BYTES) throw IllegalArgumentException("VK archive is too large")
            readZip(file, fallbackTitle)
        } else {
            readStandaloneHtml(file, fallbackTitle)
        }
    }
}

private const val MAIN_COLLECTION_ID = "main"
private const val ALBUM_ID_PREFIX = "album:"
private const val MAX_PAGE_BYTES = 8L * 1024 * 1024
private const val MAX_TOTAL_PAGE_BYTES = 64L * 1024 * 1024
private const val MAX_ARCHIVE_BYTES = 512L * 1024 * 1024
private const val MAX_ARCHIVE_ENTRIES = 4096
private const val MAX_RELEVANT_PAGES = 4096
private const val MAX_TRACKS = PlaylistImportManager.MAX_PLAYLIST_TRACKS
private const val MAX_HTML_NESTING = 128
private val trackRowClasses = setOf("audio", "item", "audio_row", "_audio_row")
private val voidHtmlTags =
    setOf(
        "area",
        "base",
        "br",
        "col",
        "embed",
        "hr",
        "img",
        "input",
        "link",
        "meta",
        "param",
        "source",
        "track",
        "wbr",
    )

private val audioPageName = Regex("""audios(\d*)\.html""", RegexOption.IGNORE_CASE)
private val metaCharset =
    Regex("""<meta\b[^>]*?charset\s*=\s*["']?\s*([A-Za-z0-9._-]+)""", RegexOption.IGNORE_CASE)
private val titleSeparator = Regex("""\s*(?:—|–)\s*|\s+-\s+""")
private val entityPattern = Regex("""&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z][a-zA-Z0-9]+);""")
private val windows1251: Charset = Charset.forName("windows-1251")

private val namedEntities =
    mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to " ",
        "mdash" to "—",
        "ndash" to "–",
        "minus" to "−",
        "hellip" to "…",
        "laquo" to "«",
        "raquo" to "»",
        "lsquo" to "‘",
        "rsquo" to "’",
        "ldquo" to "“",
        "rdquo" to "”",
        "copy" to "©",
        "reg" to "®",
        "trade" to "™",
        "times" to "×",
        "middot" to "·",
        "bull" to "•",
    )

private sealed interface CollectionKey {
    data object Library : CollectionKey

    data class Album(
        val id: String,
    ) : CollectionKey
}

private data class StandardPage(
    val prefix: String,
    val key: CollectionKey,
)

private class ParsedPage(
    val tracks: List<PlaylistImportManager.CsvTrack>,
    val lastCrumb: String?,
)

private sealed interface PageEvent {
    val text: String
    val rowId: Long?

    data class Title(
        override val text: String,
        override val rowId: Long?,
    ) : PageEvent

    data class Duration(
        override val text: String,
        override val rowId: Long?,
    ) : PageEvent

    data class Crumb(
        override val text: String,
    ) : PageEvent {
        override val rowId: Long? = null
    }
}

private class EventGroup(
    val rowId: Long?,
    val events: MutableList<PageEvent>,
)

private class RawTrack(
    val displayTitle: String,
    val durationText: String?,
)

private data class OpenTag(
    val name: String,
    val rowId: Long?,
)

private class ElementText(
    val text: String,
    val nextIndex: Int,
)

private fun hasZipHeader(file: File): Boolean =
    file.inputStream().use { input ->
        val header = ByteArray(2)
        var read = 0
        while (read < header.size) {
            val count = input.read(header, read, header.size - read)
            if (count < 0) break
            read += count
        }
        read == 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
    }

private fun readZip(
    file: File,
    fallbackTitle: String,
): List<VkCollection> =
    ZipFile(file).use { zip ->
        val pagesByCollection = linkedMapOf<CollectionKey, LinkedHashMap<Long, ZipEntry>>()
        val prefixes = mutableSetOf<String>()
        var relevantPages = 0
        var entryCount = 0
        var fallbackEntry: ZipEntry? = null
        var fallbackCount = 0

        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            entryCount++
            if (entryCount > MAX_ARCHIVE_ENTRIES) throw IllegalArgumentException("VK archive has too many entries")
            if (entry.isDirectory) continue
            val segments = entrySegments(entry.name)
            val filename = segments.lastOrNull() ?: continue
            val match = audioPageName.matchEntire(filename) ?: continue
            val pageIndex = parsePageIndex(match.groupValues[1])
            val standardPage = standardPage(segments)
            if (standardPage == null) {
                if (segments.size == 1 && filename.equals("audios.html", ignoreCase = true)) {
                    fallbackCount++
                    if (fallbackCount == 1) fallbackEntry = entry
                }
                continue
            }
            relevantPages++
            if (relevantPages > MAX_RELEVANT_PAGES) throw IllegalArgumentException("VK archive has too many music pages")
            prefixes += standardPage.prefix
            if (prefixes.size > 1) throw IllegalArgumentException("VK archive has conflicting music paths")
            val pages = pagesByCollection.getOrPut(standardPage.key) { linkedMapOf() }
            if (pages.put(pageIndex, entry) != null) throw IllegalArgumentException("VK archive has duplicate music pages")
        }

        if (pagesByCollection.isEmpty()) {
            if (fallbackCount != 1) {
                throw IllegalArgumentException(
                    if (fallbackCount == 0) "VK archive has no music pages" else "VK archive has ambiguous music pages",
                )
            }
            val entry = checkNotNull(fallbackEntry)
            val bytes = readZipEntry(zip, entry, minOf(MAX_PAGE_BYTES, MAX_TOTAL_PAGE_BYTES))
            val page = parsePage(bytes, MAX_TRACKS)
            if (page.tracks.isEmpty()) throw IllegalArgumentException("VK archive has no tracks")
            return@use listOf(
                VkCollection(
                    id = MAIN_COLLECTION_ID,
                    title = fallbackTitle,
                    tracks = page.tracks,
                    isLibrary = true,
                ),
            )
        }

        val orderedKeys =
            buildList {
                if (CollectionKey.Library in pagesByCollection) add(CollectionKey.Library)
                addAll(pagesByCollection.keys.filterIsInstance<CollectionKey.Album>().sortedBy { it.id })
            }
        val collections = mutableListOf<VkCollection>()
        var totalBytes = 0L
        var totalTracks = 0
        for (key in orderedKeys) {
            val pages = pagesByCollection.getValue(key)
            var title: String? = null
            val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()
            for ((_, entry) in pages.entries.sortedBy { it.key }) {
                val remainingBytes = MAX_TOTAL_PAGE_BYTES - totalBytes
                if (remainingBytes <= 0L) throw IllegalArgumentException("VK archive music pages are too large")
                val bytes = readZipEntry(zip, entry, minOf(MAX_PAGE_BYTES, remainingBytes))
                totalBytes += bytes.size
                val page = parsePage(bytes, MAX_TRACKS - totalTracks)
                if (key is CollectionKey.Album && title == null) title = page.lastCrumb
                if (page.tracks.isNotEmpty()) {
                    tracks += page.tracks
                    totalTracks += page.tracks.size
                }
            }
            if (tracks.isEmpty()) continue
            val resolvedTitle = title ?: fallbackTitle
            val id =
                when (key) {
                    CollectionKey.Library -> MAIN_COLLECTION_ID
                    is CollectionKey.Album -> "$ALBUM_ID_PREFIX${key.id}"
                }
            collections +=
                VkCollection(
                    id = id,
                    title = resolvedTitle,
                    tracks = tracks,
                    isLibrary = key is CollectionKey.Library,
                )
        }
        if (collections.isEmpty()) throw IllegalArgumentException("VK archive has no tracks")
        collections
    }

private fun readStandaloneHtml(
    file: File,
    fallbackTitle: String,
): List<VkCollection> {
    val bytes = file.inputStream().use { input -> readBounded(input, MAX_PAGE_BYTES) }
    val page = parsePage(bytes, MAX_TRACKS)
    if (page.tracks.isEmpty()) throw IllegalArgumentException("VK music page has no tracks")
    return listOf(
        VkCollection(
            id = MAIN_COLLECTION_ID,
            title = fallbackTitle,
            tracks = page.tracks,
            isLibrary = true,
        ),
    )
}

private fun entrySegments(name: String): List<String> {
    val segments = mutableListOf<String>()
    for (part in name.replace('\\', '/').split('/')) {
        when (part) {
            "", "." -> continue
            ".." -> throw IllegalArgumentException("VK archive has an invalid entry path")
            else -> segments += part
        }
    }
    return segments
}

private fun parsePageIndex(digits: String): Long {
    if (digits.isEmpty()) return -1L
    return digits.toLongOrNull() ?: throw IllegalArgumentException("VK archive has an invalid music page name")
}

private fun standardPage(segments: List<String>): StandardPage? {
    val size = segments.size
    if (size >= 4 &&
        segments[size - 4].equals("audio", ignoreCase = true) &&
        segments[size - 3].equals("audio-albums", ignoreCase = true)
    ) {
        val albumId = segments[size - 2]
        if (albumId.isBlank()) return null
        return StandardPage(
            prefix = segments.subList(0, size - 4).joinToString("/"),
            key = CollectionKey.Album(albumId),
        )
    }
    if (size >= 2 && segments[size - 2].equals("audio", ignoreCase = true)) {
        return StandardPage(
            prefix = segments.subList(0, size - 2).joinToString("/"),
            key = CollectionKey.Library,
        )
    }
    return null
}

private fun readZipEntry(
    zip: ZipFile,
    entry: ZipEntry,
    limit: Long,
): ByteArray {
    if (entry.size > limit) throw IllegalArgumentException("VK music page is too large")
    return zip.getInputStream(entry).use { input -> readBounded(input, limit) }
}

private fun readBounded(
    input: InputStream,
    limit: Long,
): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > limit) throw IllegalArgumentException("VK music page is too large")
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}

private fun parsePage(
    bytes: ByteArray,
    maxTracks: Int,
): ParsedPage {
    val html = decodePage(bytes)
    val events = parseEvents(html)
    val groups = mutableListOf<EventGroup>()
    var lastCrumb: String? = null
    for (event in events) {
        when (event) {
            is PageEvent.Crumb -> {
                if (event.text.isNotBlank()) lastCrumb = event.text
            }

            is PageEvent.Title, is PageEvent.Duration -> {
                if (event.text.isNotBlank()) {
                    val lastGroup = groups.lastOrNull()
                    if (lastGroup != null && lastGroup.rowId == event.rowId) {
                        lastGroup.events += event
                    } else {
                        groups += EventGroup(event.rowId, mutableListOf(event))
                    }
                }
            }
        }
    }
    val rawTracks = mutableListOf<RawTrack>()
    for (group in groups) {
        val titles = group.events.filterIsInstance<PageEvent.Title>()
        val durations = group.events.filterIsInstance<PageEvent.Duration>()
        if (titles.isEmpty()) continue
        if (titles.size == 1) {
            addRawTrack(rawTracks, RawTrack(titles.single().text, durations.singleOrNull()?.text), maxTracks)
        } else {
            for (title in titles) addRawTrack(rawTracks, RawTrack(title.text, null), maxTracks)
        }
    }
    val tracks =
        rawTracks.map { rawTrack ->
            val (artist, title) = splitArtistAndTitle(rawTrack.displayTitle)
            val duration =
                rawTrack.durationText?.takeIf(String::isNotBlank)?.let(PlaylistDurationFormat.CLOCK::parse)
            PlaylistImportManager.CsvTrack(
                title = title,
                artist = artist,
                videoId = null,
                durationSeconds = duration,
            )
        }
    return ParsedPage(tracks, lastCrumb)
}

private fun addRawTrack(
    tracks: MutableList<RawTrack>,
    track: RawTrack,
    maxTracks: Int,
) {
    if (tracks.size >= maxTracks) throw IllegalArgumentException("VK archive has too many tracks")
    tracks += track
}

private fun splitArtistAndTitle(displayTitle: String): Pair<String, String> {
    val match = titleSeparator.find(displayTitle) ?: return "" to displayTitle
    val artist = displayTitle.substring(0, match.range.first).trim()
    val title = displayTitle.substring(match.range.last + 1).trim()
    if (artist.isBlank() || title.isBlank()) return "" to displayTitle
    return artist to title
}

private fun decodePage(bytes: ByteArray): String {
    if (bytes.isEmpty()) throw IllegalArgumentException("VK music page is empty")
    if (bytes.size >= 3 &&
        bytes[0] == 0xEF.toByte() &&
        bytes[1] == 0xBB.toByte() &&
        bytes[2] == 0xBF.toByte()
    ) {
        return decodeStrict(bytes, 3, Charsets.UTF_8)
    }
    if (bytes.size >= 2 &&
        (
            (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())
        )
    ) {
        throw IllegalArgumentException("VK music page uses an unsupported charset")
    }
    val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
    val declared =
        metaCharset
            .find(head)
            ?.groupValues
            ?.get(1)
            ?.lowercase()
    if (declared != null) {
        return when (declared) {
            "utf-8", "utf8" -> decodeStrict(bytes, 0, Charsets.UTF_8)
            "windows-1251", "cp1251", "cp-1251", "x-cp1251" -> decodeStrict(bytes, 0, windows1251)
            else -> throw IllegalArgumentException("VK music page uses an unsupported charset")
        }
    }
    return try {
        decodeStrict(bytes, 0, Charsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        decodeStrict(bytes, 0, windows1251)
    }
}

private fun decodeStrict(
    bytes: ByteArray,
    offset: Int,
    charset: Charset,
): String {
    val decoder =
        charset
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
    return try {
        decoder.decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
    } catch (_: CharacterCodingException) {
        throw IllegalArgumentException("VK music page has malformed text encoding")
    }
}

private fun parseEvents(html: String): List<PageEvent> {
    val events = mutableListOf<PageEvent>()
    val openTags = mutableListOf<OpenTag>()
    var currentRowId: Long? = null
    var nextRowId = 0L
    var index = 0
    while (index < html.length) {
        val tagStart = html.indexOf('<', index)
        if (tagStart < 0) break
        if (html.startsWith("<!--", tagStart)) {
            val commentEnd = html.indexOf("-->", tagStart + 4)
            if (commentEnd < 0) throw malformedHtml()
            index = commentEnd + 3
            continue
        }
        if (html.startsWith("<!", tagStart) || html.startsWith("<?", tagStart)) {
            index = findTagEnd(html, tagStart) + 1
            continue
        }
        val tagEnd = findTagEnd(html, tagStart)
        val raw = html.substring(tagStart + 1, tagEnd).trim()
        index = tagEnd + 1
        if (raw.isEmpty() || raw.startsWith("!") || raw.startsWith("?")) continue
        if (raw.startsWith("/")) {
            val closingName = closingTagName(raw)
            val openIndex = openTags.indexOfLast { it.name == closingName }
            if (openIndex >= 0) {
                while (openTags.size > openIndex) openTags.removeAt(openTags.lastIndex)
                currentRowId = openTags.lastOrNull { it.rowId != null }?.rowId
            }
            continue
        }
        val nameEnd = tagNameEnd(raw)
        val tagName = raw.substring(0, nameEnd).lowercase()
        if (tagName.isEmpty()) continue
        val selfClosing = isSelfClosing(raw)
        if (tagName == "script" || tagName == "style") {
            if (!selfClosing) {
                val closeStart = html.indexOf("</$tagName", index, ignoreCase = true)
                if (closeStart < 0) throw malformedHtml()
                index = findTagEnd(html, closeStart) + 1
            }
            continue
        }
        val classValue = classAttribute(raw, nameEnd)
        val classes = classValue?.split(' ', '\t', '\n', '\r', '\u000C')?.filter(String::isNotBlank).orEmpty()
        val kind =
            when {
                "audio__title" in classes -> PageEventKind.Title
                "audio__duration" in classes -> PageEventKind.Duration
                "ui_crumb" in classes -> PageEventKind.Crumb
                else -> null
            }
        val rowId = if (!selfClosing && classes.any { it in trackRowClasses }) ++nextRowId else null
        if (kind != null) {
            if (selfClosing) continue
            val element = readElementText(html, index, tagName)
            index = element.nextIndex
            val text = normalizeText(element.text)
            val eventRowId = rowId ?: currentRowId
            events +=
                when (kind) {
                    PageEventKind.Title -> PageEvent.Title(text, eventRowId)
                    PageEventKind.Duration -> PageEvent.Duration(text, eventRowId)
                    PageEventKind.Crumb -> PageEvent.Crumb(text)
                }
            continue
        }
        if (selfClosing || tagName in voidHtmlTags) continue
        if (openTags.size >= MAX_HTML_NESTING) throw IllegalArgumentException("VK music page is too deeply nested")
        openTags += OpenTag(tagName, rowId)
        if (rowId != null) currentRowId = rowId
    }
    return events
}

private enum class PageEventKind {
    Title,
    Duration,
    Crumb,
}

private fun readElementText(
    html: String,
    startIndex: Int,
    tagName: String,
): ElementText {
    val output = StringBuilder()
    var index = startIndex
    var depth = 1
    while (index < html.length) {
        val tagStart = html.indexOf('<', index)
        if (tagStart < 0) break
        if (tagStart > index) output.append(html, index, tagStart)
        if (html.startsWith("<!--", tagStart)) {
            val commentEnd = html.indexOf("-->", tagStart + 4)
            if (commentEnd < 0) throw malformedHtml()
            index = commentEnd + 3
            continue
        }
        if (html.startsWith("<!", tagStart) || html.startsWith("<?", tagStart)) {
            index = findTagEnd(html, tagStart) + 1
            continue
        }
        val tagEnd = findTagEnd(html, tagStart)
        val raw = html.substring(tagStart + 1, tagEnd).trim()
        index = tagEnd + 1
        if (raw.isEmpty()) continue
        if (raw.startsWith("/")) {
            if (closingTagName(raw) == tagName) {
                depth--
                if (depth == 0) return ElementText(decodeEntities(output.toString()), index)
            }
            continue
        }
        val nameEnd = tagNameEnd(raw)
        val name = raw.substring(0, nameEnd).lowercase()
        val selfClosing = isSelfClosing(raw)
        if (name == "script" || name == "style") {
            if (!selfClosing) {
                val closeStart = html.indexOf("</$name", index, ignoreCase = true)
                if (closeStart < 0) throw malformedHtml()
                index = findTagEnd(html, closeStart) + 1
            }
        } else if (name == "br") {
            output.append(' ')
        } else if (name == tagName && !selfClosing) {
            depth++
        }
    }
    throw malformedHtml()
}

private fun findTagEnd(
    html: String,
    tagStart: Int,
): Int {
    var index = tagStart + 1
    var quote: Char? = null
    while (index < html.length) {
        val char = html[index]
        if (quote != null) {
            if (char == quote) quote = null
        } else if (char == '"' || char == '\'') {
            quote = char
        } else if (char == '>') {
            return index
        }
        index++
    }
    throw malformedHtml()
}

private fun tagNameEnd(raw: String): Int {
    var index = 0
    while (index < raw.length) {
        val char = raw[index]
        if (char.isWhitespace() || char == '/' || char == '>') break
        index++
    }
    return index
}

private fun closingTagName(raw: String): String {
    var start = 1
    while (start < raw.length && raw[start].isWhitespace()) start++
    var end = start
    while (end < raw.length && !raw[end].isWhitespace() && raw[end] != '/') end++
    return raw.substring(start, end).lowercase()
}

private fun isSelfClosing(raw: String): Boolean = raw.trimEnd().endsWith("/")

private fun classAttribute(
    raw: String,
    startIndex: Int,
): String? {
    var index = startIndex
    while (index < raw.length) {
        while (index < raw.length && raw[index].isWhitespace()) index++
        if (index >= raw.length) break
        val current = raw[index]
        if (current == '/' || current == '>') break
        val nameStart = index
        while (index < raw.length) {
            val char = raw[index]
            if (char.isWhitespace() || char == '=' || char == '/' || char == '>') break
            index++
        }
        if (index == nameStart) {
            index++
            continue
        }
        val name = raw.substring(nameStart, index)
        while (index < raw.length && raw[index].isWhitespace()) index++
        var value = ""
        if (index < raw.length && raw[index] == '=') {
            index++
            while (index < raw.length && raw[index].isWhitespace()) index++
            if (index < raw.length && (raw[index] == '"' || raw[index] == '\'')) {
                val quote = raw[index]
                index++
                val valueStart = index
                while (index < raw.length && raw[index] != quote) index++
                value = raw.substring(valueStart, index)
                if (index < raw.length) index++
            } else {
                val valueStart = index
                while (index < raw.length && !raw[index].isWhitespace() && raw[index] != '>') index++
                value = raw.substring(valueStart, index).trimEnd('/')
            }
        }
        if (name.equals("class", ignoreCase = true)) return value
    }
    return null
}

private fun normalizeText(value: String): String {
    val output = StringBuilder(value.length)
    var pendingSpace = false
    for (char in value) {
        if (char.isWhitespace() ||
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

private fun decodeEntities(value: String): String {
    if ('&' !in value) return value
    return entityPattern.replace(value) { match ->
        val entity = match.groupValues[1]
        when {
            entity.startsWith("#x", ignoreCase = true) -> {
                codePoint(entity.substring(2), 16) ?: match.value
            }

            entity.startsWith("#") -> {
                codePoint(entity.substring(1), 10) ?: match.value
            }

            else -> {
                namedEntities[entity.lowercase()] ?: match.value
            }
        }
    }
}

private fun codePoint(
    digits: String,
    radix: Int,
): String? {
    if (digits.isEmpty() || digits.length > 7) return null
    val code = digits.toIntOrNull(radix) ?: return null
    if (code !in 0..0x10FFFF || code in 0xD800..0xDFFF) return null
    return String(Character.toChars(code))
}

private fun malformedHtml(): IllegalArgumentException = IllegalArgumentException("Malformed VK music page")
