package org.ivanivorontsov.launcher.service

import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LockServicePolicyTest {
    @Test fun noGlobalEventsWhenStopScreenAndAppTimerAreOff() {
        assertEquals(0, LockServicePolicy.eventTypes(stopEnabled = false, trackForeground = false))
        assertTrue(LockServicePolicy.packageNames(stopEnabled = false, trackForeground = false)!!.isEmpty())
    }

    @Test fun basicStopScreenSubscribesToWindowChangesWithoutDelay() {
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            LockServicePolicy.eventTypes(stopEnabled = true, trackForeground = false)
        )
        assertEquals(0L, LockServicePolicy.notificationTimeoutMs(stopEnabled = true, trackForeground = false))
    }

    @Test fun appDurationOverlayKeepsWindowEventsAndAllPackages() {
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            LockServicePolicy.eventTypes(stopEnabled = false, trackForeground = true)
        )
        assertNull(LockServicePolicy.packageNames(stopEnabled = false, trackForeground = true))
        assertEquals(250L, LockServicePolicy.notificationTimeoutMs(stopEnabled = false, trackForeground = true))
    }

    @Test fun stopScreenKeepsAllForegroundPackagesForPauseAndCallDetection() {
        assertNull(LockServicePolicy.packageNames(stopEnabled = true, trackForeground = false))
    }

    @Test fun realmeDefaultHomePageIsRecognized() {
        val page = "Приложения по умолчанию Домашнее приложение Системный лаунчер СуперСмарт"
        assertTrue(HomePickerPolicy.isHomePickerPage("com.android.settings", "DefaultAppsActivity", page))
    }

    @Test fun homeRoleResolverIsRecognizedOnlyWhenItsContentIsHomeRelated() {
        assertTrue(
            HomePickerPolicy.isHomePickerPage(
                "com.android.intentresolver",
                "com.android.intentresolver.ResolverActivity",
                "Use as Home app"
            )
        )
        assertFalse(
            HomePickerPolicy.isHomePickerPage(
                "com.android.intentresolver",
                "com.android.intentresolver.ResolverActivity",
                "Share with Bluetooth"
            )
        )
    }

    @Test fun unrelatedSettingsPageIsNotTreatedAsLauncherSelection() {
        assertFalse(
            HomePickerPolicy.isHomePickerPage(
                "com.android.settings",
                "com.android.settings.DisplaySettings",
                "Экран и яркость Главный экран Размер сетки"
            )
        )
        assertFalse(
            HomePickerPolicy.isHomePickerPage(
                "com.whatsapp",
                "HomeAppActivity",
                "Home app"
            )
        )
    }

    @Test fun guardScanSkipsContentEventsWhileLauncherIsInForeground() {
        val onHome = LockServicePolicy.eventTypes(
            stopEnabled = true,
            trackForeground = false,
            guardScan = true,
            launcherInForeground = true,
        )
        assertEquals(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, onHome)

        val inOtherApp = LockServicePolicy.eventTypes(
            stopEnabled = true,
            trackForeground = false,
            guardScan = true,
            launcherInForeground = false,
        )
        assertTrue((inOtherApp and AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) != 0)
        assertTrue((inOtherApp and AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) != 0)
        assertTrue((inOtherApp and AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) != 0)
    }
}
