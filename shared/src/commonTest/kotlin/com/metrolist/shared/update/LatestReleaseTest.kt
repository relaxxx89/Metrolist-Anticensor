package com.metrolist.shared.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LatestReleaseTest {
    private fun response(tag: String) =
        """{"tag_name":"$tag","html_url":"https://github.com/relaxxx89/Metrolist-Anticensor/releases/tag/$tag","assets":[]}"""

    @Test
    fun reportsOnlyANewerParseableRelease() {
        assertEquals("14.0.1", newerLatestRelease(response("v14.0.1"), "14.0.0")?.version)
        assertEquals("14.0.0", newerLatestRelease(response("v14.0.0"), "14.0.0-rc8")?.version)
        assertNull(newerLatestRelease(response("v14.0.0"), "14.0.0"))
        assertNull(newerLatestRelease(response("v13.7.0"), "14.0.0"))
        assertNull(newerLatestRelease(response("nightly"), "14.0.0"))
    }

    @Test
    fun reportsForkBuildReleasesAgainstTheBaseAppVersion() {
        val release = newerLatestRelease(response("v14.2.1-10"), "14.2.1")
        assertEquals("14.2.1-10", release?.version)
        assertEquals("https://github.com/relaxxx89/Metrolist-Anticensor/releases/tag/v14.2.1-10", release?.htmlUrl)
        assertNull(newerLatestRelease(response("v14.2.1-10"), "14.2.1-10"))
        assertNull(newerLatestRelease(response("v14.2.1-9"), "14.2.1-10"))
    }

    @Test
    fun releaseNotesShowOnlyForkChangesBeforeInstallationDetails() {
        val fresh =
            """
            Fixed playback trimming.

            <!-- metrolist-installation -->

            Upstream: [v14.2.1](https://example.invalid)
            <details><summary>Installation</summary></details>
            """.trimIndent()
        assertEquals("Fixed playback trimming.", forkReleaseNotes(fresh))

        val legacy =
            """
            Automated builds of the Metrolist Anticensor fork for Linux, Arch Linux, Windows, Android and iOS.

            - Upstream release: [v14.2.1](https://example.invalid)
            - Fork version: 14.2.1
            - Linux: `Metrolist-Anticensor-linux-x64-14.2.1-10.AppImage`

            The fork adds uncensored playback.

            ---

            ## Upstream release notes

            # Winter SMP and Mix
            """.trimIndent()
        assertEquals("The fork adds uncensored playback.", forkReleaseNotes(legacy))

        val legacyWithoutSummary =
            """
            Automated builds of the Metrolist Anticensor fork for Linux.

            - Fork version: 14.2.1

            ---

            ## Upstream release notes

            # Winter SMP and Mix
            """.trimIndent()
        assertEquals("", forkReleaseNotes(legacyWithoutSummary))
        assertEquals("Plain upstream notes", forkReleaseNotes("Plain upstream notes"))
        assertTrue(forkReleaseNotes("  ").isEmpty())
    }
}
