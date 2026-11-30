package org.ivanivorontsov.launcher.stop

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenUsageCalcTest {
    @Test fun countsOnlyInteractiveAndUnlockedIntervals() {
        val events = listOf(
            ScreenUsageCalc.Event(-10, ScreenUsageCalc.SCREEN_INTERACTIVE),
            ScreenUsageCalc.Event(-5, ScreenUsageCalc.KEYGUARD_HIDDEN),
            ScreenUsageCalc.Event(100, ScreenUsageCalc.KEYGUARD_SHOWN),
            ScreenUsageCalc.Event(200, ScreenUsageCalc.KEYGUARD_HIDDEN),
            ScreenUsageCalc.Event(300, ScreenUsageCalc.SCREEN_NON_INTERACTIVE),
        )

        assertEquals(200L, ScreenUsageCalc.totalMs(events, 0, 400))
    }

    @Test fun startsCountingOnlyAfterScreenTurnsOnAndUnlocks() {
        val events = listOf(
            ScreenUsageCalc.Event(-20, ScreenUsageCalc.SCREEN_NON_INTERACTIVE),
            ScreenUsageCalc.Event(100, ScreenUsageCalc.SCREEN_INTERACTIVE),
            ScreenUsageCalc.Event(120, ScreenUsageCalc.KEYGUARD_HIDDEN),
            ScreenUsageCalc.Event(250, ScreenUsageCalc.SCREEN_NON_INTERACTIVE),
        )

        assertEquals(130L, ScreenUsageCalc.totalMs(events, 0, 400))
    }

    @Test fun closesOpenIntervalAtQueryEnd() {
        val events = listOf(
            ScreenUsageCalc.Event(-100, ScreenUsageCalc.SCREEN_INTERACTIVE),
            ScreenUsageCalc.Event(-90, ScreenUsageCalc.KEYGUARD_HIDDEN),
        )

        assertEquals(500L, ScreenUsageCalc.totalMs(events, 0, 500))
    }

    @Test fun usesLiveStateWhenNoTransitionsAreAvailable() {
        assertEquals(
            750L,
            ScreenUsageCalc.totalMs(
                events = emptyList(),
                begin = 100,
                end = 850,
                fallbackInteractive = true,
                fallbackKeyguardLocked = false
            )
        )
        assertEquals(
            0L,
            ScreenUsageCalc.totalMs(
                events = emptyList(),
                begin = 100,
                end = 850,
                fallbackInteractive = true,
                fallbackKeyguardLocked = true
            )
        )
    }

    @Test fun doesNotCountLockedScreenEvenWhenInteractive() {
        val events = listOf(
            ScreenUsageCalc.Event(-50, ScreenUsageCalc.SCREEN_INTERACTIVE),
            ScreenUsageCalc.Event(-40, ScreenUsageCalc.KEYGUARD_SHOWN),
            ScreenUsageCalc.Event(300, ScreenUsageCalc.KEYGUARD_HIDDEN),
        )

        assertEquals(200L, ScreenUsageCalc.totalMs(events, 0, 500))
    }
    @Test fun infersActiveStateWhenFirstObservedTransitionTurnsScreenOff() {
        val events = listOf(
            ScreenUsageCalc.Event(-10, ScreenUsageCalc.KEYGUARD_HIDDEN),
            ScreenUsageCalc.Event(300, ScreenUsageCalc.SCREEN_NON_INTERACTIVE),
            ScreenUsageCalc.Event(450, ScreenUsageCalc.KEYGUARD_SHOWN)
        )
        assertEquals(300L, ScreenUsageCalc.totalMs(events, 0, 500))
    }

    @Test fun infersLockedStateWhenFirstObservedKeyguardTransitionIsHidden() {
        val events = listOf(
            ScreenUsageCalc.Event(-50, ScreenUsageCalc.SCREEN_INTERACTIVE),
            ScreenUsageCalc.Event(250, ScreenUsageCalc.KEYGUARD_HIDDEN)
        )
        assertEquals(250L, ScreenUsageCalc.totalMs(events, 0, 500))
    }

}
