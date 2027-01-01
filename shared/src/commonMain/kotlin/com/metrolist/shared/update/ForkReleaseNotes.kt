package com.metrolist.shared.update

const val FORK_RELEASE_NOTES_MARKER = "<!-- metrolist-installation -->"
private const val LEGACY_FORK_NOTES_PREFIX = "Automated builds of the Metrolist Anticensor fork"
private const val LEGACY_UPSTREAM_HEADING = "\n## Upstream release notes"
private val TRAILING_RULE = Regex("(?:\\r?\\n)+---\\s*$")
private val PARAGRAPH_SEPARATOR = Regex("\\r?\\n\\s*\\r?\\n")
private val LIST_LINE = Regex("^\\s*[-*]\\s")

/**
 * Keeps the short fork notes from a GitHub release body. New releases place them before the installation marker.
 * Legacy releases only keep their descriptive fork summary, dropping the generated build and upstream details.
 */
fun forkReleaseNotes(body: String): String {
    val trimmed = body.trim()
    if (trimmed.isEmpty()) return ""
    val markerIndex = trimmed.indexOf(FORK_RELEASE_NOTES_MARKER)
    if (markerIndex >= 0) return clean(trimmed.substring(0, markerIndex))
    if (!trimmed.startsWith(LEGACY_FORK_NOTES_PREFIX)) return clean(trimmed)
    val upstreamIndex = trimmed.indexOf(LEGACY_UPSTREAM_HEADING)
    val legacy = if (upstreamIndex >= 0) trimmed.substring(0, upstreamIndex) else trimmed
    val summary =
        legacy
            .split(PARAGRAPH_SEPARATOR)
            .drop(1)
            .filter { paragraph ->
                val lines = paragraph.lines().map(String::trim).filter(String::isNotEmpty)
                lines.any { line -> line != "---" && !LIST_LINE.containsMatchIn(line) }
            }.joinToString("\n\n")
    return clean(summary)
}

private fun clean(markdown: String): String = markdown.trim().replace(TRAILING_RULE, "").trim()
