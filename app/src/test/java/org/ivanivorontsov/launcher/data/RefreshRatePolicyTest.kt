package org.ivanivorontsov.launcher.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RefreshRatePolicyTest {
    @Test
    fun highModeKeepsTheExactDisplayModeAndDoesNotEnableAdaptivePowerSaving() {
        val selected = RefreshRatePolicy.select(high = true, modeId = 7, rate = 144f)

        assertEquals(7, selected.modeId)
        assertEquals(144f, selected.rate, 0f)
        assertFalse(selected.powerSavingsBalanced)
        assertFalse(selected.touchBoost)
    }

    @Test
    fun standardModeClearsTheHighRefreshPreference() {
        val selected = RefreshRatePolicy.select(high = false, modeId = 7, rate = 144f)

        assertEquals(0, selected.modeId)
        assertEquals(0f, selected.rate, 0f)
        assertFalse(selected.powerSavingsBalanced)
        assertFalse(selected.touchBoost)
    }

    @Test
    fun missingDisplayModeFallsBackWithoutInventingAMode() {
        val selected = RefreshRatePolicy.select(high = true, modeId = 0, rate = 0f)

        assertEquals(0, selected.modeId)
        assertEquals(0f, selected.rate, 0f)
        assertFalse(selected.powerSavingsBalanced)
        assertFalse(selected.touchBoost)
    }
}
