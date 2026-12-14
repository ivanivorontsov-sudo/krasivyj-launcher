package org.ivanivorontsov.launcher.core

/**
 * Full, «без Мудрости» and «Лёгкий» are the same launcher with different modules.
 * Theme, custom style and home layout travel as one snapshot; the newest revision wins.
 */
data class FlavorSnapshot(
    val revision: Long,
    val themeJson: String,
    val customJson: String?,
    val configJson: String,
    val hasWallpaper: Boolean,
)

object FlavorPackages {
    const val BASE = "org.ivanivorontsov.launcher"

    /** The three sideload packages. Play shares [BASE] with Full. */
    fun all(applicationId: String): List<String> {
        val debug = applicationId.endsWith(".debug")
        return listOf(BASE, "$BASE.nowisdom", "$BASE.light").map { if (debug) "$it.debug" else it }
    }

    fun siblings(applicationId: String): List<String> = all(applicationId).filter { it != applicationId }

    fun authority(applicationId: String): String = "$applicationId.theme.sync"
}

object FlavorSync {
    /**
     * Picks the snapshot to show. A higher [FlavorSnapshot.revision] is a later edit.
     * Equal revisions keep [local] so two legacy installs do not swap themes at random.
     */
    fun choose(local: FlavorSnapshot, remotes: List<FlavorSnapshot>): FlavorSnapshot {
        var best = local
        for (remote in remotes) {
            if (remote.revision > best.revision && remote.themeJson.isNotBlank()) best = remote
        }
        return best
    }
}
