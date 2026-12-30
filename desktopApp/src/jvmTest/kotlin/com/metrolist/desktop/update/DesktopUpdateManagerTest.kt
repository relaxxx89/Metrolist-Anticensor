package com.metrolist.desktop.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopUpdateManagerTest {
    @Test
    fun forkBuildTagDoesNotStayNewerThanSameBaseAppVersion() {
        assertFalse(isNewerDesktopVersion("14.2.1-10", "14.2.1"))
        assertFalse(isNewerDesktopVersion("14.2.1", "14.2.1"))
        assertTrue(isNewerDesktopVersion("14.2.1-11", "14.2.1-10"))
        assertFalse(isNewerDesktopVersion("14.2.1-10", "14.2.1-11"))
        assertTrue(isNewerDesktopVersion("14.2.2-1", "14.2.1"))
        assertTrue(isNewerDesktopVersion("14.3.0-1", "14.2.1-10"))
        assertTrue(isNewerDesktopVersion("14.2.1", "14.2.1-rc1"))
        assertFalse(isNewerDesktopVersion("14.2.1-rc1", "14.2.1"))
        assertTrue(isNewerDesktopVersion("14.3.0-rc1", "14.2.1"))
        assertEquals(0, compareDesktopVersions("not-a-release", "14.2.1"))
    }

    @Test
    fun forkReleaseLinksToForkPageAndSkipsMissingManagerInstaller() {
        val release =
            GitHubDesktopRelease(
                tagName = "v14.2.1-10",
                draft = false,
                prerelease = false,
                assets = emptyList(),
            )
        assertEquals(
            "https://github.com/relaxxx89/Metrolist-Anticensor/releases/tag/v14.2.1-10",
            release.url,
        )
        assertFalse(release.canInstall(registeredInstallation = true))
    }
}
