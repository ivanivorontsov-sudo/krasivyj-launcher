package org.ivanivorontsov.launcher.data

import android.app.Activity
import android.content.pm.ActivityInfo
import org.ivanivorontsov.launcher.LauncherApp

/**
 * «Автоповорот» used to be applied only on the home activity, and only after the first
 * frame (a coroutine started in onCreate). The manifest orientation is unspecified, so
 * opening settings — or the first frame of home — still followed the sensor. The window
 * then rotated back to portrait. That rebuilds the wallpaper at the new size and misses
 * the icon cache: a 4-column grid uses larger bitmaps than a 5-column one, so both sizes
 * stayed resident and the next page swipe uploaded textures again.
 */
object OrientationLock {
    fun applies(activity: Activity): Boolean =
        activity.javaClass.name.startsWith("org.ivanivorontsov.launcher.")

    fun apply(activity: Activity) {
        val app = try { LauncherApp.instance } catch (_: Throwable) { return }
        if (!app.storeReady) return
        val want = if (app.store.config.value.autoRotate) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (activity.requestedOrientation != want) activity.requestedOrientation = want
    }
}
