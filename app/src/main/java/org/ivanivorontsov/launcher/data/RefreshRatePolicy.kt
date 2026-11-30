package org.ivanivorontsov.launcher.data

/**
 * Stable launcher refresh policy.
 *
 * The launcher is an interactive home screen, so a power-balanced vote that lets the
 * display settle to a lower rate while idle can cause a visible 60 -> 120 Hz transition
 * in the middle of a pager fling. Prefer the selected high mode continuously instead.
 */
internal data class RefreshRateSelection(
    val modeId: Int,
    val rate: Float,
    val powerSavingsBalanced: Boolean,
    val touchBoost: Boolean,
)

internal object RefreshRatePolicy {
    fun select(high: Boolean, modeId: Int, rate: Float): RefreshRateSelection {
        val validHighMode = high && modeId > 0 && rate > 1f
        return RefreshRateSelection(
            modeId = if (validHighMode) modeId else 0,
            rate = if (validHighMode) rate else 0f,
            powerSavingsBalanced = false,
            touchBoost = false,
        )
    }
}
