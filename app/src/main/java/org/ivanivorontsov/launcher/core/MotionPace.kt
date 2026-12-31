package org.ivanivorontsov.launcher.core

/**
 * 1.4.29: «Скорость анимаций интерфейса» — Быстро (default) / Обычно (timings of 1.4.28).
 *
 * Read from animation specs and from graphicsLayer / placement blocks, so it is a plain
 * volatile flag (like [PageFxTuning]) instead of Compose state: changing it never adds
 * invalidations to a running animation. Durations stay time-based, and Compose scales every
 * tween/spring by the system animator duration scale (MotionDurationScale), so the
 * developer option «Длительность анимации» and «Удалить анимации» keep working.
 */
object MotionPace {
    const val FAST = 0
    const val NORMAL = 1

    @Volatile var fast: Boolean = true

    fun apply(pace: Int) { fast = pace != NORMAL }

    /** Page snap spring stiffness: settles in ≈ 0.25 s (fast) instead of ≈ 0.45 s (1.4.28). */
    fun pagerSnapStiffness(): Float = if (fast) 1400f else 420f

    /** Drawer open/close spring stiffness. */
    fun drawerStiffness(): Float = if (fast) 1300f else 420f

    /** Unlock replay duration for the linear WAVE / STAGGER styles. */
    fun unlockWaveMs(): Int = if (fast) 340 else 520

    /** Unlock replay duration for the tween styles (FADE, RISE, CENTER…). */
    fun unlockMs(): Int = if (fast) 240 else 300
}
