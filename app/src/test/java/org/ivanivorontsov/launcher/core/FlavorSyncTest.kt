package org.ivanivorontsov.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FlavorSyncTest {
    private fun snap(revision: Long, theme: String = """{"id":"tiles"}""") =
        FlavorSnapshot(revision, theme, null, "{}", hasWallpaper = false)

    @Test fun newerSiblingReplacesLocal() {
        val local = snap(10, """{"id":"cupertino"}""")
        val remote = snap(11, """{"id":"tiles"}""")
        assertEquals(remote, FlavorSync.choose(local, listOf(remote)))
    }

    @Test fun olderSiblingDoesNotResetLocal() {
        val local = snap(20, """{"id":"glass"}""")
        val remote = snap(4, """{"id":"tiles"}""")
        assertEquals(local, FlavorSync.choose(local, listOf(remote, snap(19))))
    }

    @Test fun equalRevisionKeepsLocal() {
        val local = snap(1, """{"id":"light"}""")
        val remote = snap(1, """{"id":"tiles"}""")
        assertEquals(local, FlavorSync.choose(local, listOf(remote)))
    }

    @Test fun blankRemoteIsIgnored() {
        val local = snap(1)
        val blank = FlavorSnapshot(99, "", null, "{}", false)
        assertEquals(local, FlavorSync.choose(local, listOf(blank)))
    }

    @Test fun packageListCoversTheThreeSideloadBuilds() {
        assertEquals(
            listOf(
                "org.ivanivorontsov.launcher",
                "org.ivanivorontsov.launcher.nowisdom",
                "org.ivanivorontsov.launcher.light",
            ),
            FlavorPackages.all("org.ivanivorontsov.launcher"),
        )
        assertFalse(FlavorPackages.siblings("org.ivanivorontsov.launcher.light").contains("org.ivanivorontsov.launcher.light"))
        assertEquals(
            "org.ivanivorontsov.launcher.nowisdom.debug.theme.sync",
            FlavorPackages.authority("org.ivanivorontsov.launcher.nowisdom.debug"),
        )
    }
}
