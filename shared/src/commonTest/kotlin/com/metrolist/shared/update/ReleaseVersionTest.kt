package com.metrolist.shared.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleaseVersionTest {
    @Test
    fun forkBuildNumbersOrderAfterTheBaseReleaseAndByNumber() {
        val versions = listOf("14.2.1", "v14.2.1-1", "v14.2.1-9", "v14.2.1-10", "v14.2.2", "v14.2.2-1")
        versions.zipWithNext().forEach { (older, newer) ->
            assertTrue(requireNotNull(ReleaseVersion.parse(newer)) > requireNotNull(ReleaseVersion.parse(older)), "$newer > $older")
        }
        val forkBuild = requireNotNull(ReleaseVersion.parse("v14.2.1-10"))
        assertEquals(emptyList(), forkBuild.prerelease)
        assertEquals(10, forkBuild.build)
    }

    @Test
    fun recoveryOffersNewerReleaseCandidatesAndStableReleasesInOrder() {
        val versions = listOf("14.0.0-beta2", "14.0.0-rc6", "14.0.0-rc7", "14.0.0-rc10", "14.0.0", "14.0.1")
        versions.zipWithNext().forEach { (older, newer) ->
            assertTrue(requireNotNull(ReleaseVersion.parse(newer)) > requireNotNull(ReleaseVersion.parse(older)), "$newer > $older")
        }
        assertNull(ReleaseVersion.parse("not a release"))
    }

    @Test
    fun nonNumericSuffixesRemainPrereleases() {
        val prerelease = requireNotNull(ReleaseVersion.parse("14.2.1-10-beta"))
        assertTrue(prerelease.prerelease.isNotEmpty())
        assertEquals(0, prerelease.build)
        assertTrue(requireNotNull(ReleaseVersion.parse("14.2.1-beta")) < requireNotNull(ReleaseVersion.parse("14.2.1")))
    }
}
