package com.metrolist.android.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManagerTest {
    @Test
    fun forkBuildTagDoesNotLoseToSameBaseAppVersion() {
        assertEquals(0, compareStableVersions("14.2.1-10", "14.2.1"))
        assertEquals(0, compareStableVersions("14.2.1", "14.2.1"))
        assertTrue(compareStableVersions("14.2.1", "14.2.1-10") < 0)
        assertTrue(compareStableVersions("14.2.2-1", "14.2.1") > 0)
        assertTrue(compareStableVersions("14.3.0-1", "14.2.1-10") > 0)
        assertTrue(compareStableVersions("14.2.1-11", "14.2.1-10") > 0)
        assertTrue(compareStableVersions("14.2.1-10", "14.2.1-11") < 0)
    }

    @Test
    fun prereleasePrereleaseOrderingIsPreserved() {
        assertTrue(compareStableVersions("14.2.1", "14.2.1-rc1") > 0)
        assertTrue(compareStableVersions("14.2.1-rc1", "14.2.1") < 0)
        assertTrue(compareStableVersions("14.3.0-rc1", "14.2.1") > 0)
        assertEquals(0, compareStableVersions("not-a-release", "14.2.1"))
    }

    @Test
    fun selectsForkAndroidApkAndTreatsForkTagAsStable() {
        val release =
            GitHubRelease(
                tagName = "v14.2.1-10",
                htmlUrl = "https://github.com/relaxxx89/Metrolist-Anticensor/releases/tag/v14.2.1-10",
                assets =
                    listOf(
                        asset("Metrolist-Anticensor-android-14.2.1-10-debug.apk"),
                        asset("Metrolist-Anticensor-android-14.2.1-10.apk"),
                    ),
            )
        assertEquals("Metrolist-Anticensor-android-14.2.1-10.apk", release.apk?.name)
        assertEquals("sha256:${"a".repeat(64)}", release.apk?.digest)
        assertTrue(release.isPublishedStable)
    }

    @Test
    fun keepsSelectingUpstreamAndroidApk() {
        val release =
            GitHubRelease(
                tagName = "v14.2.0",
                htmlUrl = "https://github.com/MetrolistGroup/Metrolist/releases/tag/v14.2.0",
                assets = listOf(asset("Metrolist.apk")),
            )
        assertEquals("Metrolist.apk", release.apk?.name)
        assertTrue(release.isPublishedStable)
    }

    private fun asset(name: String) =
        GitHubReleaseAsset(
            name = name,
            state = "uploaded",
            size = 1024,
            digest = "sha256:${"a".repeat(64)}",
            downloadUrl = "https://example.invalid/$name",
        )
}
