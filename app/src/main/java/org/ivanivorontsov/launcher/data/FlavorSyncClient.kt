package org.ivanivorontsov.launcher.data

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.ivanivorontsov.launcher.BuildConfig
import org.ivanivorontsov.launcher.LauncherApp
import org.ivanivorontsov.launcher.core.FlavorPackages
import org.ivanivorontsov.launcher.core.FlavorSnapshot
import org.ivanivorontsov.launcher.core.FlavorSync
import org.ivanivorontsov.launcher.ui.bumpWallpaperEpoch
import java.io.File

/**
 * Copies the newer theme between Full, «без Мудрости» and «Лёгкий».
 * Each package keeps its own data; opening one reads the others and applies the later edit.
 */
object FlavorSyncClient {
    private val main = Handler(Looper.getMainLooper())

    /**
     * Reads sibling packages off the main thread. A query from Application.onCreate on the
     * main thread can deadlock: each process would be inside onCreate waiting for the other's provider.
     */
    fun pull(context: Context) {
        val app = context.applicationContext as? LauncherApp ?: return
        if (!app.storeReady) return
        val appContext = app.applicationContext
        Thread({
            val store = app.store
            // Stamp an existing install before comparing, or a fresh sibling with any revision would replace it.
            store.adoptLegacyRevision(prefsStamp(appContext))
            val local = store.snapshot()
            val remotes = FlavorPackages.siblings(BuildConfig.APPLICATION_ID).mapNotNull { pkg ->
                read(appContext, pkg)?.let { pkg to it }
            }
            var best = local
            var from: String? = null
            for ((pkg, remote) in remotes) {
                val chosen = FlavorSync.choose(best, listOf(remote))
                if (chosen.revision > best.revision) {
                    best = chosen
                    from = pkg
                }
            }
            val source = from ?: return@Thread
            if (best.revision <= local.revision) return@Thread
            val wallpaper = if (best.hasWallpaper) copyWallpaper(appContext, source) else null
            val winner = best
            main.post {
                if (!app.storeReady || winner.revision <= app.store.revision) return@post
                val before = app.store.theme.value
                if (!app.store.applyRemote(winner, wallpaper)) return@post
                if (app.store.theme.value != before) {
                    app.icons.clear()
                    bumpWallpaperEpoch()
                }
            }
        }, "theme-sync").start()
    }

    private fun prefsStamp(context: Context): Long {
        val file = File(context.applicationInfo.dataDir, "shared_prefs/uyut.xml")
        return if (file.isFile) file.lastModified().coerceAtLeast(1L) else 1L
    }

    private fun read(context: Context, packageName: String): FlavorSnapshot? = try {
        val uri = Uri.parse("content://${FlavorPackages.authority(packageName)}/snapshot")
        context.contentResolver.query(uri, FlavorSyncProvider.COLUMNS, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return null
            val theme = c.getString(1) ?: return null
            if (theme.isBlank()) return null
            FlavorSnapshot(
                revision = c.getLong(0),
                themeJson = theme,
                customJson = c.getString(2)?.takeIf { it.isNotBlank() },
                configJson = c.getString(3) ?: "{}",
                hasWallpaper = c.getInt(4) == 1,
            )
        }
    } catch (_: Throwable) { null }

    private fun copyWallpaper(context: Context, packageName: String): String? = try {
        val uri = Uri.parse("content://${FlavorPackages.authority(packageName)}/wallpaper")
        context.contentResolver.openInputStream(uri)?.use { input ->
            val dest = File(context.filesDir, "synced_wallpaper.jpg")
            dest.outputStream().use { input.copyTo(it) }
            dest.absolutePath
        }
    } catch (_: Throwable) { null }
}
