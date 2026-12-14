package org.ivanivorontsov.launcher.data

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import org.ivanivorontsov.launcher.LauncherApp
import org.ivanivorontsov.launcher.core.FlavorSnapshot
import java.io.File

/** Read-only snapshot of this install. Other SuperSmart packages read it with the signature permission. */
class FlavorSyncProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val snap = readSnapshot() ?: return MatrixCursor(COLUMNS)
        return MatrixCursor(COLUMNS).apply {
            addRow(arrayOf(snap.revision, snap.themeJson, snap.customJson, snap.configJson, if (snap.hasWallpaper) 1 else 0))
        }
    }

    override fun getType(uri: Uri): String? = "vnd.android.cursor.item/vnd.supersmart.theme"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (uri.lastPathSegment != "wallpaper") return null
        val path = wallpaperPath() ?: return null
        val file = File(path)
        if (!file.isFile) return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private fun readSnapshot(): FlavorSnapshot? {
        val app = context?.applicationContext as? LauncherApp ?: return null
        if (!app.storeReady) return null
        return app.store.snapshot()
    }

    private fun wallpaperPath(): String? {
        val app = context?.applicationContext as? LauncherApp ?: return null
        if (!app.storeReady) return null
        return app.store.theme.value.customWallpaperPath
    }

    companion object {
        val COLUMNS = arrayOf("revision", "theme", "custom", "config", "hasWallpaper")
    }
}
