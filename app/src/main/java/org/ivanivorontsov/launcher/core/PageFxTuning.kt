package org.ivanivorontsov.launcher.core

/**
 * Runtime switches for page effects that come from settings but are read on the render path
 * (inside graphicsLayer blocks), where reading Compose state would add invalidations.
 */
object PageFxTuning {
    /**
     * «Диагностика фризов → Старый слой страницы (1.4.26)». Off by default: pages are drawn
     * directly with a constant compositing strategy. On: a cube / accordion page is rendered
     * into a full-screen offscreen texture while it turns, as in 1.4.26. Takes effect on the
     * next swipe.
     */
    @Volatile var legacyOffscreen: Boolean = false
}
