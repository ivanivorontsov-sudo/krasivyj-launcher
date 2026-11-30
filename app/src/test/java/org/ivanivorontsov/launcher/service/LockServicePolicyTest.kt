package org.ivanivorontsov.launcher.service

import android.view.accessibility.AccessibilityEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LockServicePolicyTest {
    @Test fun noGlobalEventsWhenStopScreenAndAppTimerAreOff() {
        assertEquals(0, LockServicePolicy.eventTypes(
            stopEnabled = false,
            strictMode = false,
            trackForeground = false
        ))
        assertTrue(
            LockServicePolicy.packageNames(
                stopEnabled = false,
                trackForeground = false,
                blocked = setOf("com.example.blocked"),
                guarded = LockService.GUARDED_PKGS,
                callPackages = emptySet()
            )!!.isEmpty()
        )
    }

    @Test fun basicStopScreenOnlySubscribesToWindowChanges() {
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            LockServicePolicy.eventTypes(stopEnabled = true, strictMode = false, trackForeground = false)
        )
    }

    @Test fun strictModeAddsContentChangesOnlyWhileStopScreenIsEnabled() {
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            LockServicePolicy.eventTypes(stopEnabled = true, strictMode = true, trackForeground = false)
        )
        assertEquals(
            0,
            LockServicePolicy.eventTypes(stopEnabled = false, strictMode = true, trackForeground = false)
        )
    }

    @Test fun appDurationOverlayKeepsOnlyForegroundWindowEventsAndAllPackages() {
        assertEquals(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            LockServicePolicy.eventTypes(stopEnabled = false, strictMode = false, trackForeground = true)
        )
        assertNull(
            LockServicePolicy.packageNames(
                stopEnabled = false,
                trackForeground = true,
                blocked = emptySet(),
                guarded = emptySet(),
                callPackages = emptySet()
            )
        )
    }

    @Test fun stopScreenFiltersEventsToBlockedGuardedAndCallPackages() {
        val packages = LockServicePolicy.packageNames(
            stopEnabled = true,
            trackForeground = false,
            blocked = setOf("com.example.blocked"),
            guarded = setOf("com.android.settings"),
            callPackages = setOf("com.android.phone")
        )!!.toSet()

        assertEquals(setOf("com.example.blocked", "com.android.settings", "com.android.phone"), packages)
    }
}
