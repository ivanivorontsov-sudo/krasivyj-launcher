package org.ivanivorontsov.launcher.ui

import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.zIndex
import org.ivanivorontsov.launcher.core.AnimGuard
import org.ivanivorontsov.launcher.core.PageEffect
import org.ivanivorontsov.launcher.core.PageFxMath
import org.ivanivorontsov.launcher.core.PageFxTuning
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Page-turn effects (1.2). Everything is computed in graphics layers from the pager's scroll position, so a
 * swipe only re-draws layers (no recomposition, no relayout) and stays smooth at 144 Hz.
 *
 * Page-level effects (cube, flip, rotate, zoom, stack) transform the whole page. The cylinder and the wave are
 * per item: every icon column is mapped onto a vertical cylinder whose radius grows to infinity at rest, so the
 * page is perfectly flat when it stops and curves away at the edges while it is moving — the neighbouring
 * pages wrap around the back of the cylinder (mirrored and smaller), like realme/OPPO «Цилиндр» or Nova «Carousel».
 *
 * 1.4.9: STACK/DEPTH z-order is directional so a backward swipe no longer freezes the incoming page;
 * every layer resets its transforms at rest; cylinder columns get a 2% seam overlap and are depth-sorted.
 * 1.4.12: off-screen pages (offset ±1 and leftovers) are fully hidden (alpha 0, translationX off-screen,
 * z-index below); settled pages always get an identity layer so a cancelled or repeated swipe cannot leave two pages on screen.
 */
class PageFx(val effect: PageEffect, val pager: PagerState, val page: Int)

/** The current theme's page effect (provided by LauncherRoot). */
val LocalPageEffect = compositionLocalOf { PageEffect.NONE }

val LocalPageFx = compositionLocalOf<PageFx?> { null }

/** Landscape home pages swipe vertically (tablet-style). */
val LocalVerticalPages = compositionLocalOf { false }

internal fun PagerState.position() = currentPage + currentPageOffsetFraction

/** Whole-page transform. Apply to the root of a pager page. */
fun Modifier.pageEffect(effect: PageEffect, pager: PagerState, page: Int, itemsDoIt: Boolean = false): Modifier = composed {
    val fx = AnimGuard.safeEffect(effect)
    if (fx == PageEffect.NONE) this
    else {
        val vertical = LocalVerticalPages.current
        // In landscape, cylinder/wave fall back to a page-level vertical slide (no per-icon bend).
        when {
            fx.perItem() && itemsDoIt && !vertical -> this.zIndexFor(pager, page, fx)
            fx == PageEffect.WAVE && !vertical -> this
            else -> this.zIndexFor(pager, page, fx).graphicsLayer {
                val offset = page - pager.position()
                if (fx == PageEffect.ACCORDION) {
                    // Accordion's transform is trivial; write the RenderNode properties directly.
                    // This avoids allocating a PageTransform object for every page on every frame.
                    applyAccordionLayer(offset, vertical)
                } else {
                    applyTransform(PageFxMath.pageTransform(fx, offset, size.width, size.height, vertical))
                }
            }
        }
    }
}

/**
 * 1.3.2: z-order from the *continuous* scroll position, read only in the placement phase. Before, it used
 * pager.currentPage, which is an integer that flips at the half-way point: when swiping back the incoming
 * (lower-index) page sat under the current one and then popped on top mid-swipe — the "поддёргивание".
 * Reading currentPage also recomposed the page on every flip.
 *
 * 1.4.9: STACK and DEPTH use signed z-order (−o), so the card that follows the finger stays on top
 * when swiping backwards as well as forwards.
 */
private fun Modifier.zIndexFor(pager: PagerState, page: Int, effect: PageEffect): Modifier {
    // For Accordion, Stack and Depth, zIndex = position - page. The shared position term
    // cannot change the relative order of sibling pages, so use static parent data and skip
    // the placement pass on every pointer movement.
    if (effect == PageEffect.ACCORDION || effect == PageEffect.STACK || effect == PageEffect.DEPTH) {
        return this.zIndex(PageFxMath.stablePageZIndex(page))
    }
    // Cube and the other page effects only swap order at the halfway point. Reading the
    // continuous offset inside layout {} placed every icon on every frame — the hitch in
    // «Куб внутри», louder with a generated wallpaper and with 4-column (larger) icons.
    //
    // 1.4.27: the derived "front" flag used to be read during composition, so at the halfway
    // point of every cube swipe the whole page (and its icons) recomposed in the middle of the
    // animation — a single long frame at 144 Hz (6.9 ms budget). Now it is read only in the
    // placement phase of a tiny layout modifier (a deferred state read, see «Jetpack Compose
    // phases»): the halfway flip re-places one node and never recomposes the page.
    return composed {
        val front = remember(effect, page, pager) {
            derivedStateOf { PageFxMath.drawsInFront(page - pager.position()) }
        }
        this.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) {
                placeable.place(0, 0, zIndex = if (front.value) 1f else 0f)
            }
        }
    }
}

/** Identity + a far camera, so a settled page never keeps a leftover rotation or scale. */
private fun GraphicsLayerScope.resetLayer() {
    translationX = 0f
    translationY = 0f
    scaleX = 1f
    scaleY = 1f
    rotationX = 0f
    rotationY = 0f
    rotationZ = 0f
    alpha = 1f
    shadowElevation = 0f
    transformOrigin = TransformOrigin.Center
    cameraDistance = 24f * density
    compositingStrategy = CompositingStrategy.Auto
}

private fun PageFxMath.Compositing.toStrategy(): CompositingStrategy = when (this) {
    PageFxMath.Compositing.AUTO -> CompositingStrategy.Auto
    PageFxMath.Compositing.MODULATE_ALPHA -> CompositingStrategy.ModulateAlpha
    PageFxMath.Compositing.OFFSCREEN -> CompositingStrategy.Offscreen
}

private fun GraphicsLayerScope.applyTransform(t: PageFxMath.PageTransform) {
    translationX = t.translationX
    translationY = t.translationY
    scaleX = t.scaleX
    scaleY = t.scaleY
    rotationX = t.rotationX
    rotationY = t.rotationY
    rotationZ = t.rotationZ
    alpha = t.alpha
    shadowElevation = t.shadowElevation
    transformOrigin = TransformOrigin(t.originX, t.originY)
    cameraDistance = t.cameraDistanceFactor * density
    compositingStrategy = PageFxMath.compositing(t, PageFxTuning.legacyOffscreen).toStrategy()
}

/** Allocation-free hot path for the full-screen accordion page effect (1.4.28). */
private fun GraphicsLayerScope.applyAccordionLayer(offset: Float, vertical: Boolean) {
    val fraction = PageFxMath.accordionProgress(offset)
    // Write every RenderNode property exactly once with its final value (avoiding the Auto ->
    // ModulateAlpha double-write on every frame) and hide pages past 98.5% fold so Mali/HWUI
    // never rasterizes a near-singular scaleX -> 0 matrix.
    translationX = 0f
    translationY = 0f
    rotationX = 0f
    rotationY = 0f
    rotationZ = 0f
    shadowElevation = 0f
    cameraDistance = 24f * density
    compositingStrategy = PageFxMath.accordionCompositing(fraction, PageFxTuning.legacyOffscreen).toStrategy()
    if (fraction == 0f) {
        scaleX = 1f
        scaleY = 1f
        alpha = 1f
        transformOrigin = TransformOrigin.Center
        return
    }
    if (fraction >= PageFxMath.ACCORDION_HIDE_THRESHOLD) {
        scaleX = 1f
        scaleY = 1f
        alpha = 0f
        transformOrigin = TransformOrigin.Center
        return
    }
    alpha = 1f
    if (vertical) {
        transformOrigin = TransformOrigin(0.5f, if (offset < 0f) 1f else 0f)
        scaleX = 1f
        scaleY = 1f - fraction
    } else {
        transformOrigin = TransformOrigin(if (offset < 0f) 1f else 0f, 0.5f)
        scaleX = 1f - fraction
        scaleY = 1f
    }
}
internal fun GraphicsLayerScope.pageLayer(effect: PageEffect, o: Float) {
    applyTransform(PageFxMath.pageTransform(effect, o, size.width))
}

/**
 * Per-item part of the cylinder / wave. [cx] is the item's centre x relative to the page centre, [w] the
 * page width (px). Called from the page's placement layer block, so it only reads the scroll state at draw.
 */
fun GraphicsLayerScope.itemPageLayer(fx: PageFx, cx: Float, cy: Float, w: Float, h: Float) {
    resetLayer()
    val pos = fx.pager.position()
    val o = fx.page - pos
    val isDrum360 = fx.effect == PageEffect.CYLINDER_3D
    if (isDrum360) {
        val e = PageFxMath.bend(pos)
        if (e <= 0.001f) {
            if (!PageFxMath.isSettled(o)) { applyTransform(PageFxMath.hidden(o, w)); return }
            return
        }
        if (!PageFxMath.isCylinder3DVisible(o)) { applyTransform(PageFxMath.hidden(o, w)); return }
        val x = cx + o * w
        val r = (w * 0.50f) / e
        val theta = x / r
        if (abs(theta) > PI.toFloat()) { alpha = 0f; return }
        val sx = r * sin(theta)
        val z = r * (cos(theta) - 1f)
        val d = 2.6f * w
        val p = d / (d - z)
        translationX = sx * p - x
        cameraDistance = 24f * density
        rotationY = theta * 180f / PI.toFloat()
        compositingStrategy = CompositingStrategy.ModulateAlpha
        if (abs(theta) <= PI.toFloat() / 2f) {
            scaleX = PageFxMath.seamScale(p)
            scaleY = p
            alpha = 1f
        } else {
            // Back half of the 360° cylinder drum: naturally mirrored via rotationY past ±90°,
            // perspective-shrunk and softly translucent behind the front icons.
            scaleX = p
            scaleY = p
            alpha = PageFxMath.cylinder3DBackAlpha(theta)
        }
        return
    }
    if (PageFxMath.isOffscreen(o)) { applyTransform(PageFxMath.hidden(o, w)); return }
    if (PageFxMath.isSettled(o)) return
    when (fx.effect) {
        PageEffect.CYLINDER -> {
            val e = PageFxMath.bend(pos)
            if (e <= 0.001f) return
            val x = cx + o * w                           // screen x relative to the viewport centre
            // Fully bent: the front half of the drum is one screen wide (radius = half the width), so a page
            // covers ~115° — its columns curve away at the edges and the next page shows on the back, mirrored.
            val r = (w / 2f) / e
            val theta = x / r
            if (abs(theta) > PI.toFloat()) { alpha = 0f; return }
            val sx = r * sin(theta)
            val z = r * (cos(theta) - 1f)                // ≤ 0: away from the viewer
            val d = 2.4f * w
            val p = d / (d - z)                          // perspective
            translationX = sx * p - x
            val deg = theta * 180f / PI.toFloat()
            cameraDistance = 24f * density
            if (abs(theta) <= PI.toFloat() / 2f) {
                val s = PageFxMath.seamScale(p)
                scaleX = s; scaleY = p
                rotationY = deg
            } else {
                // 1.3.4: back faces are no longer drawn — they landed behind the current page's icons and
                // showed up as doubled, ghosted labels.
                alpha = 0f
            }
        }
        PageEffect.WAVE -> {
            val e = PageFxMath.bend(pos)
            if (e <= 0.001f) return
            val x = cx + o * w
            val amp = 26f * density
            // Phase from the signed swipe progress (continuous, symmetric for forward/back) — the old
            // absolute "PI * pos" term made the wave jump between page pairs.
            val frac = pos - kotlin.math.floor(pos)
            translationY = amp * e * sin(2f * PI.toFloat() * (x / w) - 2f * PI.toFloat() * frac)
            val s = 1f - 0.08f * e * (0.5f + 0.5f * cos(2f * PI.toFloat() * x / w))
            scaleX = s; scaleY = s
        }
        else -> {}
    }
}

fun PageEffect.perItem() = this == PageEffect.CYLINDER || this == PageEffect.CYLINDER_3D || this == PageEffect.WAVE
