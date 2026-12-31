package org.ivanivorontsov.launcher.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure math for page-turn effects, so transforms and z-order can be unit-tested
 * without Compose. Keep this allocation-free on the hot path: [pageTransform]
 * returns a data class (one object per frame per page), not collections.
 */
object PageFxMath {
    /**
     * Offsets this close to an integer page are treated as settled / fully off-screen.
     * Catches spring leftovers, cancelled flings and float error so a neighbour is never
     * left with a mid-swipe translation after the gesture ends.
     */
    const val SETTLE_EPS = 1e-3f

    /** How "bent" the cylinder is: 0 at rest, 1 half-way through a swipe. */
    fun bend(pos: Float): Float {
        val f = abs(pos - pos.roundToInt())
        val t = (f * 4f).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** True when this page must not be drawn (neighbour or further, including tiny overshoot). */
    fun isOffscreen(o: Float): Boolean = abs(o) >= 1f - SETTLE_EPS

    /** True when the page is the settled current page (offset 0, or a leftover fraction). */
    fun isSettled(o: Float): Boolean = abs(o) <= SETTLE_EPS

    /**
     * Whether this page is the front one. The value only changes at the halfway point,
     * so a pager can use it as z-order without placing the whole page on every frame.
     * Continuous z such as −|offset| has the same order but invalidates layout at 144 Hz,
     * which is what made «Куб внутри» hitch — worse with a full-screen wallpaper and with
     * the larger bitmaps of a 4-column grid.
     */
    fun drawsInFront(o: Float): Boolean = !isOffscreen(o) && abs(o) <= 0.5f

    /** Threshold above which a folded Accordion page is hidden to avoid near-singular scaleX -> 0 rasterization. */
    const val ACCORDION_HIDE_THRESHOLD = 0.985f

    /** Continuous Accordion progress: it reaches 1 at the viewport edge and stays there beyond it. */
    fun accordionProgress(o: Float): Float =
        if (isSettled(o)) 0f else abs(o).coerceAtMost(1f)

    /** True while a page still occupies a column on the 360° vertical cylinder drum (front or back). */
    fun isCylinder3DVisible(o: Float): Boolean = abs(o) < 1.85f

    /** Back-face alpha on the 360° cylinder drum (mirrored icons seen through the drum). */
    fun cylinder3DBackAlpha(theta: Float): Float {
        val backFactor = (-cos(theta)).coerceIn(0f, 1f)
        return 0.28f + 0.30f * backFactor
    }

    /**
     * Gentle wallpaper parallax and 3D sway for the 360° cylindrical carousel, clamped so edges never show
     * when the wallpaper is pre-scaled to 1.12x. Returns (translationX, rotationYDeg).
     */
    fun wallpaperCylinderShift(pos: Float, pageCount: Int, width: Float): Pair<Float, Float> {
        if (width <= 0f || pageCount <= 1) return 0f to 0f
        val maxShift = width * 0.048f
        val norm = ((pos / (pageCount - 1).coerceAtLeast(1)) - 0.5f) * 2f
        val tx = (-norm.coerceIn(-1f, 1f)) * maxShift
        val frac = pos - pos.roundToInt()
        val sway = (-frac * 5.5f).coerceIn(-2.8f, 2.8f)
        return tx to sway
    }

    /**
     * Sibling draw order for a page at signed offset [o] = page - pagerPosition.
     *
     * [PageEffect.STACK] and [PageEffect.DEPTH] keep the card that follows the finger
     * (o ≤ 0) on top. Using −|o| made both pages equal at mid-swipe, so when going
     * backwards the incoming page sat behind the leaving one and appeared to freeze.
     * Fully off-screen pages are pushed far below so a stale layer cannot overdraw.
     */
    /**
     * Stable sibling order for Accordion, Stack and Depth pages. Their dynamic z-index
     * is position - page, so the common scroll position cancels when comparing siblings.
     * This static value avoids a placement pass for every pointer movement.
     */
    fun stablePageZIndex(page: Int): Float = -page.toFloat()

    fun zIndex(effect: PageEffect, o: Float): Float {
        if (isOffscreen(o)) return -100f - abs(o)
        return when (effect) {
            PageEffect.STACK, PageEffect.DEPTH, PageEffect.ACCORDION -> -o
            else -> -abs(o)
        }
    }

    /**
     * Camera-facing depth of a cylinder column (higher = closer = drawn on top).
     * [cx] is the column centre relative to the page centre, [pageOffset] is page − position.
     */
    fun cylinderDepth(cx: Float, pageOffset: Float, pageW: Float, bend: Float): Float {
        if (bend <= 0.001f || pageW <= 0f) return 0f
        val x = cx + pageOffset * pageW
        // 1.4.29: same radius as cylinderColumn (realme-style «Цилиндр»).
        val theta = x * bend / (pageW * CYLINDER_RADIUS_FRACTION)
        if (abs(theta) > PI.toFloat()) return -1f
        return cos(theta)
    }

    /**
     * 1.4.29: cylinder depth (−1..1) → translationZ in px. Positive Z moves a layer towards the camera,
     * so the front columns (depth ≈ 1) draw above the back ones (depth < 0) of the 360° drum.
     */
    const val CYLINDER_DEPTH_Z_PX = 24f

    /**
     * 1.4.29 realme-style «Цилиндр». One icon column = one flat card on a vertical cylinder.
     * All values are floats derived from the continuous pager position (no rounding).
     */
    data class CylinderColumn(
        val visible: Boolean,
        val translationX: Float = 0f,
        val rotationY: Float = 0f,
        val scaleX: Float = 1f,
        val scaleY: Float = 1f,
        val alpha: Float = 1f,
        val depth: Float = 0f,
        val back: Boolean = false,
    )

    /** Cylinder radius at full bend, as a fraction of the page width (screen edge ≈ 80°). */
    const val CYLINDER_RADIUS_FRACTION = 0.358f
    /** Viewer distance in front of the cylinder surface, in page widths. */
    const val CYLINDER_VIEWER_FRACTION = 1.6f

    /**
     * Bend amount for «Цилиндр»: 0 on a settled page, 1 from a quarter of the swipe on.
     * Continuous and symmetric for both directions.
     */
    fun cylinderBend(pos: Float): Float = bend(pos)

    /**
     * Transform of the column whose centre is [cx] (relative to its page centre) on the page at
     * signed offset [o] = page − position.
     *
     * Geometry: the un-bent strip position x = cx + o·w is the arc length on the cylinder,
     * θ = x / r. The card is rotated by θ around its vertical axis, its centre goes to
     * r·sin θ, and the perspective divide uses the depth r·(cos θ − 1) (≤ 0, away from the viewer).
     * The horizontal foreshortening cos θ comes from rotationY itself, so scaleX only carries the
     * perspective factor; the old code also used a camera 9× farther than the default, which made
     * the rotation look almost orthographic only in depth, while the back side was hidden.
     */
    fun cylinderColumn(cx: Float, o: Float, w: Float, bend: Float): CylinderColumn {
        if (w <= 0f) return CylinderColumn(true)
        if (bend <= 0.001f) {
            return if (isSettled(o)) CylinderColumn(true) else CylinderColumn(false, alpha = 0f)
        }
        if (abs(o) >= 2.2f) return CylinderColumn(false, alpha = 0f)
        val x = cx + o * w
        val r = (w * CYLINDER_RADIUS_FRACTION) / bend
        val theta = x / r
        val at = abs(theta)
        if (at >= PI.toFloat() * 0.97f) return CylinderColumn(false, alpha = 0f)
        val sx = r * kotlin.math.sin(theta)
        val z = r * (cos(theta) - 1f)
        val d = CYLINDER_VIEWER_FRACTION * w
        val p = d / (d - z)
        val back = at > PI.toFloat() / 2f
        val half = PI.toFloat() / 2f
        val alpha = if (!back) {
            // Front: full opacity until ~55°, then fades towards the silhouette at 90°.
            val t = ((at - 0.96f) / (half - 0.96f)).coerceIn(0f, 1f)
            1f - 0.45f * t * t
        } else {
            // Back: 50 % just behind the edge, down to ~30 % at the far side.
            val t = ((at - half) / (PI.toFloat() * 0.97f - half)).coerceIn(0f, 1f)
            0.50f - 0.20f * t
        }
        val seam = 1.02f
        return CylinderColumn(
            visible = true,
            translationX = sx * p - x,
            rotationY = theta * 180f / PI.toFloat(),
            scaleX = p * seam,
            scaleY = p,
            alpha = alpha,
            depth = cos(theta),
            back = back,
        )
    }

    /** Slight horizontal scale so neighbouring columns overlap by ~2% and hide 1 px seams. */
    fun seamScale(perspective: Float): Float = perspective * 1.02f

    /**
     * Immutable graphics-layer values for a page at signed offset [o] = page − position.
     * At settled offsets 0, ±1 (and within [SETTLE_EPS]) exactly one page is visible and
     * it has the identity transform; neighbours are hidden (alpha 0, translation off-screen).
     * The same rule applies after a cancelled swipe, a fling back, a fast repeated swipe
     * or a page-count change — the function only depends on [o] and [pageWidth].
     */
    data class PageTransform(
        val alpha: Float = 1f,
        val translationX: Float = 0f,
        val translationY: Float = 0f,
        val scaleX: Float = 1f,
        val scaleY: Float = 1f,
        val rotationX: Float = 0f,
        val rotationY: Float = 0f,
        val rotationZ: Float = 0f,
        val originX: Float = 0.5f,
        val originY: Float = 0.5f,
        val shadowElevation: Float = 0f,
        val modulateAlpha: Boolean = false,
        val cameraDistanceFactor: Float = 24f,
        /**
         * 1.4.26 hint: render this page into one offscreen texture while it turns.
         * Since 1.4.27 it is used only when the diagnostic «старый слой страницы» switch is on
         * (see [compositing]); by default the page is drawn directly with a constant strategy.
         */
        val flatten: Boolean = false,
    ) {
        val visible: Boolean get() = alpha > 0f
        val identity: Boolean get() =
            alpha == 1f &&
                translationX == 0f && translationY == 0f &&
                scaleX == 1f && scaleY == 1f &&
                rotationX == 0f && rotationY == 0f && rotationZ == 0f
    }

    val Identity = PageTransform()

    /** How a page layer is composited. Mirrors Compose's CompositingStrategy without depending on it. */
    enum class Compositing { AUTO, MODULATE_ALPHA, OFFSCREEN }

    /**
     * 1.4.27 compositing policy for page-level effects.
     *
     * Default (smooth): always [Compositing.MODULATE_ALPHA], at rest, while moving and when hidden.
     *  - The strategy never changes during a swipe, so the render thread never allocates or frees
     *    a full-screen offscreen texture when a gesture starts or a neighbour page appears
     *    (the FBO churn that AOSP-based launchers removed from Launcher3 page swipes).
     *  - A translucent page (stack, zoom, depth, wheel, carousel, spin, fade) is not redrawn into
     *    a temporary full-screen saveLayer every frame: alpha is applied to each draw op instead.
     *    At alpha 1 this is exactly the same as Auto.
     *
     * [legacy] = true reproduces 1.4.26 (Offscreen while a cube / accordion page turns) for A/B
     * comparison from «Диагностика фризов».
     */
    fun compositing(t: PageTransform, legacy: Boolean): Compositing = when {
        !legacy -> Compositing.MODULATE_ALPHA
        t.modulateAlpha -> Compositing.MODULATE_ALPHA
        t.flatten -> Compositing.OFFSCREEN
        else -> Compositing.AUTO
    }

    /** Accordion variant of [compositing]; [fraction] is [accordionProgress]. */
    fun accordionCompositing(fraction: Float, legacy: Boolean): Compositing = when {
        !legacy -> Compositing.MODULATE_ALPHA
        fraction == 0f || fraction >= 1f -> Compositing.AUTO
        else -> Compositing.OFFSCREEN
    }

    /**
     * Continuous Accordion fold. At |offset| >= 1 the page has zero width and remains on
     * its hinge; it is not switched to a second hidden/translated state. ModulateAlpha is
     * deliberate even at rest so the compositing strategy never changes at either boundary.
     */
    /**
     * Scale-only fold. Alpha stays 1 and compositing stays Auto: a fading accordion used
     * ModulateAlpha, which allocates a full-screen buffer and blends it with the wallpaper
     * on every frame. That buffer is what lagged, especially on generated wallpapers and
     * on 4-column grids (larger icons than 5 columns).
     */
    fun accordionTransform(o: Float, vertical: Boolean = false): PageTransform {
        val fraction = accordionProgress(o)
        if (fraction == 0f) return Identity
        val moving = fraction < 1f
        return if (vertical) {
            PageTransform(
                scaleY = 1f - fraction,
                originX = 0.5f,
                originY = if (o < 0f) 1f else 0f,
                flatten = moving,
            )
        } else {
            PageTransform(
                scaleX = 1f - fraction,
                originX = if (o < 0f) 1f else 0f,
                originY = 0.5f,
                flatten = moving,
            )
        }
    }

    /**
     * While the finger moves, the card under the finger stays put and the other slides.
     * Once the page is off-screen it is fully hidden: a parked neighbour that stayed
     * opaque was pulled back onto the current page and the screens stacked after the swipe.
     */
    fun stackTransform(o: Float, extent: Float, vertical: Boolean): PageTransform {
        if (isSettled(o)) return Identity
        if (isOffscreen(o)) return hidden(o, extent, vertical)
        if (o > 0f) {
            val c = o.coerceAtMost(1f)
            val s = 1f - 0.14f * c
            val shift = -o * extent
            return if (vertical) PageTransform(translationY = shift, scaleX = s, scaleY = s, alpha = 1f - 0.35f * c)
            else PageTransform(translationX = shift, scaleX = s, scaleY = s, alpha = 1f - 0.35f * c)
        }
        return Identity
    }

    fun hidden(o: Float, pageWidth: Float, vertical: Boolean = false): PageTransform {
        val e = max(pageWidth, 1f)
        val t = when {
            o > 0f -> e
            o < 0f -> -e
            else -> 0f
        }
        return if (vertical) PageTransform(alpha = 0f, translationY = t)
        else PageTransform(alpha = 0f, translationX = t)
    }

    fun pageTransform(effect: PageEffect, o: Float, pageWidth: Float, pageHeight: Float = pageWidth, vertical: Boolean = false): PageTransform {
        val extent = if (vertical) pageHeight else pageWidth
        if (effect == PageEffect.ACCORDION) return accordionTransform(o, vertical)
        if (effect == PageEffect.STACK) return stackTransform(o, extent, vertical)
        if (effect == PageEffect.NONE) return if (isOffscreen(o)) hidden(o, extent, vertical) else Identity
        if (isOffscreen(o)) return hidden(o, extent, vertical)
        if (isSettled(o)) return Identity
        if (vertical) return verticalTransform(effect, o, pageHeight)
        val a = abs(o)
        val w = pageWidth
        return when (effect) {
            PageEffect.CUBE -> PageTransform(
                originX = if (o < 0f) 1f else 0f,
                originY = 0.5f,
                rotationY = 90f * o.coerceIn(-1f, 1f),
                flatten = true,
            )
            PageEffect.FLIP -> PageTransform(
                translationX = -o * w,
                rotationY = 180f * o.coerceIn(-1f, 1f),
                alpha = if (a >= 0.5f) 0f else 1f,
            )
            PageEffect.ROTATE -> PageTransform(
                originX = 0.5f,
                originY = 1.6f,
                rotationZ = 22f * o,
            )
            PageEffect.ZOOM -> {
                val s = 1f - 0.22f * a.coerceAtMost(1f)
                PageTransform(scaleX = s, scaleY = s, alpha = 1f - 0.6f * a.coerceAtMost(1f))
            }
            PageEffect.STACK -> if (o > 0f) {
                val c = o.coerceAtMost(1f)
                val s = 1f - 0.14f * c
                PageTransform(
                    translationX = -o * w,
                    scaleX = s,
                    scaleY = s,
                    alpha = 1f - 0.35f * c,
                )
            } else Identity
            PageEffect.CUBE_IN -> PageTransform(
                originX = if (o < 0f) 1f else 0f,
                originY = 0.5f,
                rotationY = -90f * o.coerceIn(-1f, 1f),
                flatten = true,
            )
            PageEffect.CAROUSEL -> {
                val c = a.coerceAtMost(1f)
                val s = 1f - 0.24f * c
                PageTransform(
                    rotationY = 55f * o.coerceIn(-1f, 1f),
                    translationX = -o * w * 0.28f,
                    scaleX = s,
                    scaleY = s,
                    alpha = 1f - 0.4f * c,
                )
            }
            PageEffect.TILT -> {
                val s = 1f - 0.08f * a.coerceAtMost(1f)
                PageTransform(
                    rotationY = -28f * o.coerceIn(-1f, 1f),
                    rotationX = 6f * a.coerceAtMost(1f),
                    scaleX = s,
                    scaleY = s,
                )
            }
            PageEffect.ZOOM_IN -> {
                val c = a.coerceAtMost(1f)
                val s = if (o < 0f) 1f + 0.35f * c else 1f - 0.25f * c
                PageTransform(scaleX = s, scaleY = s, alpha = 1f - c)
            }
            PageEffect.DEPTH -> if (o > 0f) {
                val c = o.coerceAtMost(1f)
                val s = 0.75f + 0.25f * (1f - c)
                PageTransform(
                    translationX = -o * w,
                    scaleX = s,
                    scaleY = s,
                    alpha = 1f - 0.5f * c,
                )
            } else Identity
            PageEffect.ACCORDION -> PageTransform(
                originX = if (o < 0f) 1f else 0f,
                originY = 0.5f,
                scaleX = (1f - a).coerceIn(0f, 1f),
                alpha = 1f - 0.3f * a.coerceAtMost(1f),
            )
            PageEffect.SPIN -> {
                val c = a.coerceAtMost(1f)
                val s = 1f - 0.45f * c
                PageTransform(
                    rotationZ = 90f * o.coerceIn(-1f, 1f),
                    scaleX = s,
                    scaleY = s,
                    alpha = 1f - c,
                )
            }
            PageEffect.FADE -> PageTransform(
                modulateAlpha = true,
                translationX = -o * w,
                alpha = (1f - a.coerceAtMost(1f)).coerceIn(0f, 1f),
            )
            PageEffect.WHEEL -> PageTransform(
                originX = 0.5f,
                originY = -1.1f,
                rotationZ = -24f * o.coerceIn(-1f, 1f),
                alpha = 1f - 0.3f * a.coerceAtMost(1f),
            )
            PageEffect.CYLINDER -> {
                val b = bend(o)
                val s = 1f - 0.12f * a.coerceAtMost(1f)
                PageTransform(
                    originX = if (o < 0f) 1f else 0f,
                    originY = 0.5f,
                    rotationY = 70f * o.coerceIn(-1f, 1f) * (0.4f + 0.6f * b),
                    scaleX = s,
                    scaleY = s,
                )
            }
            else -> Identity
        }
    }

    /**
     * Landscape pages swipe vertically. Stack / fade / depth / zoom keep their character
     * with X mapped to Y; cube-like effects use rotationX; everything else is a clean slide.
     */
    private fun verticalTransform(effect: PageEffect, o: Float, pageHeight: Float): PageTransform {
        val a = abs(o)
        val h = pageHeight
        return when (effect) {
            PageEffect.STACK -> if (o > 0f) {
                val c = o.coerceAtMost(1f)
                val s = 1f - 0.14f * c
                PageTransform(translationY = -o * h, scaleX = s, scaleY = s, alpha = 1f - 0.35f * c)
            } else Identity
            PageEffect.DEPTH -> if (o > 0f) {
                val c = o.coerceAtMost(1f)
                val s = 0.75f + 0.25f * (1f - c)
                PageTransform(translationY = -o * h, scaleX = s, scaleY = s, alpha = 1f - 0.5f * c)
            } else Identity
            PageEffect.FADE -> PageTransform(
                modulateAlpha = true,
                translationY = -o * h,
                alpha = (1f - a.coerceAtMost(1f)).coerceIn(0f, 1f),
            )
            PageEffect.ZOOM -> {
                val s = 1f - 0.22f * a.coerceAtMost(1f)
                PageTransform(scaleX = s, scaleY = s, alpha = 1f - 0.6f * a.coerceAtMost(1f))
            }
            PageEffect.ZOOM_IN -> {
                val c = a.coerceAtMost(1f)
                val s = if (o < 0f) 1f + 0.35f * c else 1f - 0.25f * c
                PageTransform(scaleX = s, scaleY = s, alpha = 1f - c)
            }
            PageEffect.SPIN -> {
                val c = a.coerceAtMost(1f)
                val s = 1f - 0.45f * c
                PageTransform(rotationZ = 90f * o.coerceIn(-1f, 1f), scaleX = s, scaleY = s, alpha = 1f - c)
            }
            PageEffect.CUBE -> PageTransform(
                originX = 0.5f,
                originY = if (o < 0f) 1f else 0f,
                rotationX = -90f * o.coerceIn(-1f, 1f),
                flatten = true,
            )
            PageEffect.CUBE_IN -> PageTransform(
                originX = 0.5f,
                originY = if (o < 0f) 1f else 0f,
                rotationX = 90f * o.coerceIn(-1f, 1f),
                flatten = true,
            )
            PageEffect.FLIP -> PageTransform(
                translationY = -o * h,
                rotationX = 180f * o.coerceIn(-1f, 1f),
                alpha = if (a >= 0.5f) 0f else 1f,
            )
            PageEffect.ACCORDION -> PageTransform(
                originX = 0.5f,
                originY = if (o < 0f) 1f else 0f,
                scaleY = (1f - a).coerceIn(0f, 1f),
                alpha = 1f - 0.3f * a.coerceAtMost(1f),
            )
            else -> PageTransform(translationY = -o * h)
        }
    }
}
