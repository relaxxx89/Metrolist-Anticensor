package com.metrolist.desktop.storage

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UncensorLoudnessStoreTest {
    private fun createStoreFile(): File {
        val path = Files.createTempFile("uncensor-loudness", ".json")
        Files.delete(path)
        return path.toFile()
    }

    @Test
    fun roundTripsEntryAndRejectsStampMismatch() {
        val file = createStoreFile()
        try {
            val store = UncensorLoudnessStore(file)
            store.put("file:/music/track.flac", 1024L, 42L, -11.5)
            assertEquals(-11.5, store.get("file:/music/track.flac", 1024L, 42L))
            assertNull(store.get("file:/music/track.flac", 2048L, 42L))
            assertNull(store.get("file:/music/track.flac", 1024L, 43L))
            assertNull(store.get("missing", 0L, 0L))
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }

    @Test
    fun treatsZeroStampsAsExactOnDesktop() {
        val file = createStoreFile()
        try {
            val store = UncensorLoudnessStore(file)
            store.put("file:/music/track.flac", 4096L, 0L, -18.0)
            assertNull(store.get("file:/music/track.flac", 4096L, 123L))
            assertNull(store.get("file:/music/track.flac", 4097L, 0L))
            assertEquals(-18.0, store.get("file:/music/track.flac", 4096L, 0L))

            store.put("sc:song:180", 0L, 0L, -9.25)
            assertNull(store.get("sc:song:180", 999L, 42L))
            assertNull(store.get("sc:song:180", 0L, 42L))
            assertEquals(-9.25, store.get("sc:song:180", 0L, 0L))
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }

    @Test
    fun ignoresInvalidLoudnessValues() {
        val file = createStoreFile()
        try {
            val store = UncensorLoudnessStore(file)
            for (lufs in listOf(Double.NaN, 5.0, -71.0)) {
                store.put("file:/music/track.flac", 1024L, 42L, lufs)
            }
            assertNull(store.get("file:/music/track.flac", 1024L, 42L))
            store.put("file:/music/track.flac", 1024L, 42L, -10.0)
            store.put("file:/music/track.flac", 1024L, 42L, Double.NaN)
            assertEquals(-10.0, store.get("file:/music/track.flac", 1024L, 42L))
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }

    @Test
    fun persistsAcrossStoreInstances() {
        val file = createStoreFile()
        try {
            UncensorLoudnessStore(file).put("sc:song:180", 0L, 0L, -12.25)
            val reopened = UncensorLoudnessStore(file)
            assertEquals(-12.25, reopened.get("sc:song:180", 0L, 0L))
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }

    @Test
    fun getEntryReportsAuthoritativeFlag() {
        val file = createStoreFile()
        try {
            val store = UncensorLoudnessStore(file)
            store.put("file:/music/live.flac", 1024L, 42L, -12.0)
            store.put("file:/music/tagged.flac", 2048L, 43L, -9.5, authoritative = true)
            val live = store.getEntry("file:/music/live.flac", 1024L, 42L)
            assertEquals(-12.0, live?.lufs)
            assertEquals(false, live?.authoritative)
            val tagged = store.getEntry("file:/music/tagged.flac", 2048L, 43L)
            assertEquals(-9.5, tagged?.lufs)
            assertEquals(true, tagged?.authoritative)
            assertNull(store.getEntry("file:/music/tagged.flac", 2048L, 44L))
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }

    @Test
    fun authoritativePutOverwritesLiveEstimate() {
        val file = createStoreFile()
        try {
            val store = UncensorLoudnessStore(file)
            store.put("file:/music/track.flac", 1024L, 42L, -12.0)
            store.put("file:/music/track.flac", 1024L, 42L, -9.5, authoritative = true)
            assertEquals(-9.5, store.get("file:/music/track.flac", 1024L, 42L))
            assertEquals(true, store.getEntry("file:/music/track.flac", 1024L, 42L)?.authoritative)
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }

    @Test
    fun livePutDoesNotOverwriteAuthoritativeMeasurement() {
        val file = createStoreFile()
        try {
            val store = UncensorLoudnessStore(file)
            store.put("file:/music/track.flac", 1024L, 42L, -9.5, authoritative = true)
            store.put("file:/music/track.flac", 1024L, 42L, -15.0)
            assertEquals(-9.5, store.get("file:/music/track.flac", 1024L, 42L))
            assertEquals(true, store.getEntry("file:/music/track.flac", 1024L, 42L)?.authoritative)
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }

    @Test
    fun identicalPutLeavesCacheFileUnchanged() {
        val file = createStoreFile()
        try {
            val store = UncensorLoudnessStore(file)
            store.put("file:/music/track.flac", 1024L, 42L, -11.5, authoritative = true)
            val before = file.readBytes()
            store.put("file:/music/track.flac", 1024L, 42L, -11.5, authoritative = true)
            assertContentEquals(before, file.readBytes())
            store.put("sc:track", 0L, 0L, -12.25)
            val beforeLive = file.readBytes()
            store.put("sc:track", 0L, 0L, -12.25)
            assertContentEquals(beforeLive, file.readBytes())
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }

    @Test
    fun evictsOldestEntriesBeyondCapacity() {
        val file = createStoreFile()
        try {
            val store = UncensorLoudnessStore(file)
            for (index in 0 until 1030) {
                store.put("key-$index", index.toLong(), index.toLong(), -10.0 - (index % 5))
            }
            assertNull(store.get("key-0", 0L, 0L))
            assertNull(store.get("key-5", 5L, 5L))
            assertEquals(-11.0, store.get("key-6", 6L, 6L))
            assertEquals(-14.0, store.get("key-1029", 1029L, 1029L))
        } finally {
            Files.deleteIfExists(file.toPath())
        }
    }
}
