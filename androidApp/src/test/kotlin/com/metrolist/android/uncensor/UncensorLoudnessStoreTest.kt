package com.metrolist.android.uncensor

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UncensorLoudnessStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun storeFile() = File(temporary.root, "uncensor-loudness.json")

    @Test
    fun roundTripMatchesKeySizeAndModified() {
        val store = UncensorLoudnessStore(storeFile())
        store.put("file:$KEY", 12_345L, 999L, -14.5)

        assertEquals(-14.5, store.get("file:$KEY", 12_345L, 999L)!!, 0.0)
        assertNull(store.get("file:$KEY", 12_346L, 999L))
        assertNull(store.get("file:$KEY", 12_345L, 1_000L))
        assertNull(store.get("file:$OTHER_KEY", 12_345L, 999L))
    }

    @Test
    fun unknownModifiedMatchesOnSizeAndUnknownSizeMatchesAny() {
        val store = UncensorLoudnessStore(storeFile())
        store.put("file:$KEY", 4_096L, 0L, -18.0)
        assertEquals(-18.0, store.get("file:$KEY", 4_096L, 123L)!!, 0.0)
        assertNull(store.get("file:$KEY", 4_097L, 0L))

        store.put("sc:track:180", 0L, 0L, -9.25)
        assertEquals(-9.25, store.get("sc:track:180", 0L, 0L)!!, 0.0)
        assertEquals(-9.25, store.get("sc:track:180", 999L, 42L)!!, 0.0)
    }

    @Test
    fun updatedStampReplacesMeasurementAndRejectsOldStamp() {
        val store = UncensorLoudnessStore(storeFile())
        store.put("file:$KEY", 10L, 100L, -16.0)
        store.put("file:$KEY", 10L, 200L, -12.0)

        assertNull(store.get("file:$KEY", 10L, 100L))
        assertEquals(-12.0, store.get("file:$KEY", 10L, 200L)!!, 0.0)
    }

    @Test
    fun authoritativeEntryIsNotOverwrittenByLivePut() {
        val store = UncensorLoudnessStore(storeFile())
        store.put("file:$KEY", 12_345L, 999L, -14.5, authoritative = true)
        store.put("file:$KEY", 12_345L, 999L, -9.0)

        assertEquals(-14.5, store.get("file:$KEY", 12_345L, 999L)!!, 0.0)
    }

    @Test
    fun authoritativePutOverwritesLiveMeasurement() {
        val store = UncensorLoudnessStore(storeFile())
        store.put("file:$KEY", 12_345L, 999L, -15.0)
        store.put("file:$KEY", 12_345L, 999L, -12.25, authoritative = true)

        assertEquals(-12.25, store.get("file:$KEY", 12_345L, 999L)!!, 0.0)

        store.put("file:$KEY", 12_345L, 999L, -8.0)
        assertEquals(-12.25, store.get("file:$KEY", 12_345L, 999L)!!, 0.0)
    }

    @Test
    fun identicalPutDoesNotRewriteFile() {
        val file = storeFile()
        val store = UncensorLoudnessStore(file)
        store.put("file:$KEY", 12_345L, 999L, -14.5)

        val bytes = file.readBytes()
        assertTrue(file.setLastModified(1_000_000_000_000L))
        val stamp = file.lastModified()
        store.put("file:$KEY", 12_345L, 999L, -14.5)

        assertArrayEquals(bytes, file.readBytes())
        assertEquals(stamp, file.lastModified())
    }

    @Test
    fun legacyEntriesWithoutAuthoritativeFieldRemainWritableByLiveMeasurements() {
        val file = storeFile()
        file.writeText("""[{"key":"file:$KEY","size":12345,"modified":999,"lufs":-14.5}]""")
        val store = UncensorLoudnessStore(file)
        assertEquals(-14.5, store.get("file:$KEY", 12_345L, 999L)!!, 0.0)

        store.put("file:$KEY", 12_345L, 999L, -10.0)
        assertEquals(-10.0, store.get("file:$KEY", 12_345L, 999L)!!, 0.0)
    }

    @Test
    fun invalidValuesAreIgnored() {
        val store = UncensorLoudnessStore(storeFile())
        store.put("nan", 1L, 1L, Double.NaN)
        store.put("infinite", 1L, 1L, Double.POSITIVE_INFINITY)
        store.put("negative", 1L, 1L, Double.NEGATIVE_INFINITY)
        store.put("tooQuiet", 1L, 1L, -70.1)
        store.put("tooLoud", 1L, 1L, 0.1)

        listOf("nan", "infinite", "negative", "tooQuiet", "tooLoud").forEach { key ->
            assertNull(store.get(key, 1L, 1L))
        }

        store.put("min", 1L, 1L, -70.0)
        store.put("max", 1L, 1L, 0.0)
        assertEquals(-70.0, store.get("min", 1L, 1L)!!, 0.0)
        assertEquals(0.0, store.get("max", 1L, 1L)!!, 0.0)
    }

    @Test
    fun measurementsPersistAcrossInstances() {
        val file = storeFile()
        UncensorLoudnessStore(file).put("file:$KEY", 512L, 77L, -11.75)

        val reloaded = UncensorLoudnessStore(file)
        assertEquals(-11.75, reloaded.get("file:$KEY", 512L, 77L)!!, 0.0)
        assertNull(reloaded.get("file:$KEY", 513L, 77L))
    }

    @Test
    fun capEvictsOldestEntries() {
        val store = UncensorLoudnessStore(storeFile())
        for (index in 0 until 1_025) {
            store.put("key-$index", 1L, 1L, -14.0)
        }
        assertNull(store.get("key-0", 1L, 1L))
        assertEquals(-14.0, store.get("key-1", 1L, 1L)!!, 0.0)
        assertEquals(-14.0, store.get("key-1024", 1L, 1L)!!, 0.0)

        assertEquals(-14.0, UncensorLoudnessStore(storeFile()).get("key-1024", 1L, 1L)!!, 0.0)
    }

    private companion object {
        const val KEY = "/storage/emulated/0/Music/track.flac"
        const val OTHER_KEY = "/storage/emulated/0/Music/other.flac"
    }
}
