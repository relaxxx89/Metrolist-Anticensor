package com.metrolist.shared.repository

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class LyricsTranslationSourceHashTest {
    @Test
    fun translationSourceHashUsesVersionedSha256() {
        val hash = lyricsTranslationSourceHash(listOf("Hello", "world"))
        assertEquals("sha256:46e0ea795802f17d0b340983ca7d7068c94d7d9172ee4daea37a1ab1168649ec", hash)
        assertEquals(hash, lyricsTranslationSourceHash(listOf("Hello", "world")))
        assertNotEquals(hash, lyricsTranslationSourceHash(listOf("Hello", "World")))
        assertNotEquals(hash, listOf("Hello", "world").joinToString("\n").hashCode().toString())
    }
}
