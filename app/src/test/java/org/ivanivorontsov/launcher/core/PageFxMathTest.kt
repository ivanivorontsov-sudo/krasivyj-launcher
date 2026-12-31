package org.ivanivorontsov.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageFxMathTest {

    @Test fun bendIsZeroAtRestAndOneAtHalfway() {
        assertEquals(0f, PageFxMath.bend(0f), 1e-5f)
        assertEquals(0f, PageFxMath.bend(2f), 1e-5f)
        assertEquals(1f, PageFxMath.bend(0.5f), 1e-5f)
        assertEquals(1f, PageFxMath.bend(1.5f), 1e-5f)
        assertTrue(PageFxMath.bend(0.1f) < PageFxMath.bend(0.25f))
    }

    @Test fun stackZPutsIncomingPageOnTopWhenSwipingBack() {
        // Going from page 1 back to page 0: position 0.5, page 0 has o = -0.5, page 1 has o = +0.5.
        val incoming = PageFxMath.zIndex(PageEffect.STACK, -0.5f)
        val leaving = PageFxMath.zIndex(PageEffect.STACK, 0.5f)
        assertTrue("incoming card must be above the leaving one, got $incoming vs $leaving", incoming > leaving)
        // Forward swipe: leaving page 0 has o = -0.5, incoming page 1 has o = +0.5 — same rule, top card follows the finger.
        assertTrue(PageFxMath.zIndex(PageEffect.STACK, -0.5f) > PageFxMath.zIndex(PageEffect.STACK, 0.5f))
        // Default effects still prefer the closest page, both sides equal at mid-swipe.
        assertEquals(PageFxMath.zIndex(PageEffect.CUBE, -0.5f), PageFxMath.zIndex(PageEffect.CUBE, 0.5f), 0f)
    }

    @Test fun depthUsesTheSameDirectionalRuleAsStack() {
        assertTrue(PageFxMath.zIndex(PageEffect.DEPTH, -0.4f) > PageFxMath.zIndex(PageEffect.DEPTH, 0.4f))
    }

    @Test fun cylinderFrontColumnIsCloserThanEdge() {
        val mid = PageFxMath.cylinderDepth(0f, 0f, 1000f, 1f)
        val edge = PageFxMath.cylinderDepth(400f, 0f, 1000f, 1f)
        assertTrue("front=$mid edge=$edge", mid > edge)
        assertEquals(0f, PageFxMath.cylinderDepth(0f, 0f, 1000f, 0f), 0f)
    }

    @Test fun seamScaleAddsOverlap() {
        assertEquals(1.02f, PageFxMath.seamScale(1f), 1e-5f)
        assertTrue(PageFxMath.seamScale(0.8f) > 0.8f)
    }

    @Test fun settledOffsetsShowExactlyOneIdentityPage() {
        val w = 1080f
        for (effect in PageEffect.entries) {
            val at0 = PageFxMath.pageTransform(effect, 0f, w)
            val atP1 = PageFxMath.pageTransform(effect, 1f, w)
            val atM1 = PageFxMath.pageTransform(effect, -1f, w)
            assertTrue("$effect at 0 must be visible identity, got $at0", at0.visible && at0.identity)
            if (effect == PageEffect.ACCORDION) {
                for (edge in listOf(atP1, atM1)) {
                    assertEquals("Accordion edge must collapse to zero width", 0f, edge.scaleX, 0f)
                    assertEquals("Accordion edge must remain on its hinge", 0f, edge.translationX, 0f)
                    assertEquals("Accordion stays opaque so it does not allocate a fade buffer", 1f, edge.alpha, 0f)
                    assertFalse(edge.modulateAlpha)
                }
                assertFalse(at0.modulateAlpha)
                assertTrue("Accordion stays visible as a zero-width hinge", atP1.visible && atM1.visible)
                val beforeEdge = PageFxMath.pageTransform(effect, 1f - PageFxMath.SETTLE_EPS / 2f, w)
                assertTrue("Accordion approaches the edge continuously", beforeEdge.scaleX in 0f..1f)
            } else {
                assertFalse("$effect at +1 must be hidden, got $atP1", atP1.visible)
                assertFalse("$effect at -1 must be hidden, got $atM1", atM1.visible)
                assertEquals("$effect +1 alpha", 0f, atP1.alpha, 0f)
                assertEquals("$effect -1 alpha", 0f, atM1.alpha, 0f)
                assertTrue("$effect +1 translation off-screen: ${atP1.translationX}", atP1.translationX >= w)
                assertTrue("$effect -1 translation off-screen: ${atM1.translationX}", atM1.translationX <= -w)
                assertEquals(PageFxMath.Identity, PageFxMath.pageTransform(effect, 0f, w))
                // Leftovers after a cancelled fling / spring overshoot still collapse to one page.
                assertFalse(PageFxMath.pageTransform(effect, 1f - PageFxMath.SETTLE_EPS / 2f, w).visible)
                assertFalse(PageFxMath.pageTransform(effect, -1f + PageFxMath.SETTLE_EPS / 2f, w).visible)
            }
            val near0 = PageFxMath.pageTransform(effect, PageFxMath.SETTLE_EPS / 2f, w)
            assertTrue("$effect near 0 must be identity, got $near0", near0.identity && near0.visible)
            assertTrue(PageFxMath.zIndex(effect, 1f) < PageFxMath.zIndex(effect, 0f))
            assertTrue(PageFxMath.zIndex(effect, -1f) < PageFxMath.zIndex(effect, 0f))
        }
    }

    @Test fun stackMidSwipeKeepsUnderCardVisibleThenHidesAtOne() {
        val w = 1080f
        val mid = PageFxMath.pageTransform(PageEffect.STACK, 0.5f, w)
        assertTrue(mid.visible)
        assertTrue("under-card stays centred, tx=${mid.translationX}", kotlin.math.abs(mid.translationX + 0.5f * w) < 0.5f)
        val top = PageFxMath.pageTransform(PageEffect.STACK, -0.5f, w)
        assertTrue(top.visible && top.identity)
        val parked = PageFxMath.pageTransform(PageEffect.STACK, 1f, w)
        val incoming = PageFxMath.pageTransform(PageEffect.STACK, -1f, w)
        assertFalse("a finished swipe must not leave the neighbour on screen", parked.visible)
        assertFalse(incoming.visible)
        assertEquals(0f, parked.alpha, 0f)
        assertTrue(parked.translationX >= w)
        assertTrue(incoming.translationX <= -w)
    }

    @Test fun verticalSettledOffsetsShowExactlyOneIdentityPage() {
        val w = 800f
        val h = 360f
        for (effect in PageEffect.entries) {
            val at0 = PageFxMath.pageTransform(effect, 0f, w, h, vertical = true)
            val atP1 = PageFxMath.pageTransform(effect, 1f, w, h, vertical = true)
            val atM1 = PageFxMath.pageTransform(effect, -1f, w, h, vertical = true)
            assertTrue("$effect vertical 0 must be identity, got $at0", at0.visible && at0.identity)
            if (effect == PageEffect.ACCORDION) {
                for (edge in listOf(atP1, atM1)) {
                    assertEquals("Accordion vertical edge collapses to zero height", 0f, edge.scaleY, 0f)
                    assertEquals("Accordion vertical edge stays on hinge", 0f, edge.translationY, 0f)
                    assertEquals(1f, edge.alpha, 0f)
                    assertFalse(edge.modulateAlpha)
                }
            } else {
                assertFalse("$effect vertical +1 visible $atP1", atP1.visible)
                assertFalse("$effect vertical -1 visible $atM1", atM1.visible)
                assertEquals(0f, atP1.alpha, 0f)
                assertTrue("$effect +1 must move off along Y, ty=${atP1.translationY}", atP1.translationY >= h)
                assertTrue("$effect -1 must move off along Y, ty=${atM1.translationY}", atM1.translationY <= -h)
                assertEquals(0f, atP1.translationX, 0f)
                assertEquals(0f, atM1.translationX, 0f)
            }
        }
    }

    @Test fun verticalStackAndSlideUsePageHeight() {
        val w = 800f
        val h = 360f
        val mid = PageFxMath.pageTransform(PageEffect.STACK, 0.5f, w, h, vertical = true)
        assertTrue(mid.visible)
        assertEquals(0f, mid.translationX, 0f)
        assertTrue("under-card stays centred on Y, ty=${mid.translationY}", kotlin.math.abs(mid.translationY + 0.5f * h) < 0.5f)
        val top = PageFxMath.pageTransform(PageEffect.STACK, -0.5f, w, h, vertical = true)
        assertTrue(top.visible && top.identity)
        val slide = PageFxMath.pageTransform(PageEffect.CYLINDER, 0.4f, w, h, vertical = true)
        assertEquals(0f, slide.translationX, 0f)
        assertTrue("cylinder falls back to a vertical slide, ty=${slide.translationY}", kotlin.math.abs(slide.translationY + 0.4f * h) < 0.5f)
    }
    @Test fun stableSiblingOrderMatchesDynamicOrderForDirectionalPageEffects() {
        val stableOld = PageFxMath.stablePageZIndex(0)
        val stableIncoming = PageFxMath.stablePageZIndex(1)
        assertTrue(stableOld > stableIncoming)

        for (effect in listOf(PageEffect.ACCORDION, PageEffect.STACK, PageEffect.DEPTH)) {
            for (position in listOf(0.05f, 0.2f, 0.5f, 0.8f, 0.95f)) {
                val oldPage = PageFxMath.zIndex(effect, -position)
                val incomingPage = PageFxMath.zIndex(effect, 1f - position)
                assertTrue("$effect static order must match at $position", oldPage > incomingPage)
            }
        }
    }

    @Test fun accordionKeepsDirectionalDepthAtTheMidpoint() {
        val incoming = PageFxMath.zIndex(PageEffect.ACCORDION, -0.5f)
        val outgoing = PageFxMath.zIndex(PageEffect.ACCORDION, 0.5f)
        assertTrue("incoming page must remain above outgoing page", incoming > outgoing)
        assertEquals(0.5f, incoming, 0f)
        assertEquals(-0.5f, outgoing, 0f)
    }

    @Test fun accordionCrossesViewportBoundaryContinuouslyInBothDirections() {
        val w = 1080f
        val beforeRight = PageFxMath.pageTransform(PageEffect.ACCORDION, 0.998f, w)
        val afterRight = PageFxMath.pageTransform(PageEffect.ACCORDION, 1.002f, w)
        val beforeLeft = PageFxMath.pageTransform(PageEffect.ACCORDION, -0.998f, w)
        val afterLeft = PageFxMath.pageTransform(PageEffect.ACCORDION, -1.002f, w)

        assertEquals(0.002f, beforeRight.scaleX, 1e-6f)
        assertEquals(0f, afterRight.scaleX, 0f)
        assertEquals(beforeRight.scaleX, beforeLeft.scaleX, 0f)
        assertEquals(afterRight.scaleX, afterLeft.scaleX, 0f)
        assertEquals(1f, afterRight.alpha, 0f)
        assertEquals(afterRight.alpha, afterLeft.alpha, 0f)
        assertEquals(0f, afterRight.translationX, 0f)
        assertEquals(0f, afterLeft.translationX, 0f)
        assertEquals(0f, beforeRight.originX, 0f)
        assertEquals(1f, beforeLeft.originX, 0f)
        assertFalse(beforeRight.modulateAlpha || afterRight.modulateAlpha || beforeLeft.modulateAlpha || afterLeft.modulateAlpha)
    }

    @Test fun accordionVerticalBoundaryAlsoKeepsAContinuousHinge() {
        val before = PageFxMath.pageTransform(PageEffect.ACCORDION, 0.998f, 800f, 360f, vertical = true)
        val after = PageFxMath.pageTransform(PageEffect.ACCORDION, 1.002f, 800f, 360f, vertical = true)
        val reverse = PageFxMath.pageTransform(PageEffect.ACCORDION, -1.002f, 800f, 360f, vertical = true)

        assertEquals(0.002f, before.scaleY, 1e-6f)
        assertEquals(0f, after.scaleY, 0f)
        assertEquals(1f, after.alpha, 0f)
        assertEquals(0f, after.translationY, 0f)
        assertEquals(0f, after.originY, 0f)
        assertEquals(1f, reverse.originY, 0f)
        assertFalse(before.modulateAlpha || after.modulateAlpha || reverse.modulateAlpha)
    }

    @Test fun cubeInsideDoesNotFadeOverTheWallpaper() {
        val side = PageFxMath.pageTransform(PageEffect.CUBE_IN, 0.4f, 1000f)
        val back = PageFxMath.pageTransform(PageEffect.CUBE_IN, -0.4f, 800f, 400f, vertical = true)
        assertEquals(1f, side.alpha, 0f)
        assertEquals(1f, back.alpha, 0f)
        assertFalse(side.modulateAlpha || back.modulateAlpha)
    }

    @Test fun frontOrderChangesOnlyAtTheHalfwayPoint() {
        assertTrue(PageFxMath.drawsInFront(0.2f))
        assertTrue(PageFxMath.drawsInFront(-0.5f))
        assertFalse(PageFxMath.drawsInFront(0.51f))
        assertFalse(PageFxMath.drawsInFront(1f))
        assertEquals(PageFxMath.drawsInFront(0.1f), PageFxMath.drawsInFront(0.49f))
    }

    @Test fun reverseStackNeighborIsAlreadyDrawn() {
        val prev = PageFxMath.pageTransform(PageEffect.STACK, -1f, 1080f)
        assertFalse(prev.visible)
        assertEquals(0f, prev.alpha, 0f)
        assertTrue(prev.translationX <= -1080f)
        val mid = PageFxMath.pageTransform(PageEffect.STACK, -0.5f, 1080f)
        assertTrue(mid.identity)
    }

    @Test fun cubeFlattensIconsOnlyWhileThePageIsTurning() {
        val moving = PageFxMath.pageTransform(PageEffect.CUBE_IN, 0.4f, 1080f)
        val rest = PageFxMath.pageTransform(PageEffect.CUBE_IN, 0f, 1080f)
        val gone = PageFxMath.pageTransform(PageEffect.CUBE_IN, 1f, 1080f)
        assertTrue(moving.flatten)
        assertFalse(rest.flatten)
        assertFalse(gone.flatten)
        val fold = PageFxMath.pageTransform(PageEffect.ACCORDION, 0.4f, 1080f)
        val foldedAway = PageFxMath.pageTransform(PageEffect.ACCORDION, 1f, 1080f)
        assertTrue(fold.flatten)
        assertEquals(0f, foldedAway.scaleX, 0f)
        assertFalse(foldedAway.flatten)
    }


    @Test fun compositingNeverChangesDuringASwipeByDefault() {
        val effects = PageEffect.values()
        val offsets = floatArrayOf(-1.2f, -1f, -0.7f, -0.5f, -0.2f, -0.0005f, 0f, 0.0005f, 0.3f, 0.5f, 0.9f, 1f, 1.4f)
        for (e in effects) for (vertical in booleanArrayOf(false, true)) for (o in offsets) {
            val t = PageFxMath.pageTransform(e, o, 1080f, 2392f, vertical)
            assertEquals("$e o=$o v=$vertical", PageFxMath.Compositing.MODULATE_ALPHA, PageFxMath.compositing(t, legacy = false))
        }
        for (f in floatArrayOf(0f, 0.01f, 0.5f, 0.99f, 1f)) {
            assertEquals(PageFxMath.Compositing.MODULATE_ALPHA, PageFxMath.accordionCompositing(f, legacy = false))
        }
    }

    @Test fun legacySwitchRestoresOffscreenTurnOf1426() {
        val moving = PageFxMath.pageTransform(PageEffect.CUBE_IN, 0.4f, 1080f)
        val rest = PageFxMath.pageTransform(PageEffect.CUBE_IN, 0f, 1080f)
        assertEquals(PageFxMath.Compositing.OFFSCREEN, PageFxMath.compositing(moving, legacy = true))
        assertEquals(PageFxMath.Compositing.AUTO, PageFxMath.compositing(rest, legacy = true))
        val fade = PageFxMath.pageTransform(PageEffect.FADE, 0.4f, 1080f)
        assertEquals(PageFxMath.Compositing.MODULATE_ALPHA, PageFxMath.compositing(fade, legacy = true))
        assertEquals(PageFxMath.Compositing.OFFSCREEN, PageFxMath.accordionCompositing(0.4f, legacy = true))
        assertEquals(PageFxMath.Compositing.AUTO, PageFxMath.accordionCompositing(0f, legacy = true))
        assertEquals(PageFxMath.Compositing.AUTO, PageFxMath.accordionCompositing(1f, legacy = true))
    }

    @Test fun cylinder3DShowsAdjacentAndOppositePagesAndSoftensBackAlpha() {
        assertTrue(PageFxMath.isCylinder3DVisible(0f))
        assertTrue(PageFxMath.isCylinder3DVisible(1.5f))
        assertTrue(PageFxMath.isCylinder3DVisible(-1.5f))
        assertFalse(PageFxMath.isCylinder3DVisible(2.0f))

        val edgeAlpha = PageFxMath.cylinder3DBackAlpha((Math.PI * 0.55).toFloat())
        val rearAlpha = PageFxMath.cylinder3DBackAlpha(Math.PI.toFloat())
        assertTrue("back alpha near edge: $edgeAlpha", edgeAlpha in 0.25f..0.40f)
        assertTrue("back alpha at rear center: $rearAlpha", rearAlpha in 0.50f..0.62f)
        assertTrue("rear center should be clearer than side edge", rearAlpha > edgeAlpha)
    }

    @Test fun wallpaperCylinderShiftStaysBoundedInsideScaleMargin() {
        val (tx0, sway0) = PageFxMath.wallpaperCylinderShift(0f, 4, 1080f)
        val (txMid, swayMid) = PageFxMath.wallpaperCylinderShift(1.5f, 4, 1080f)
        val (txEnd, swayEnd) = PageFxMath.wallpaperCylinderShift(3f, 4, 1080f)
        assertTrue("settled page has zero sway", kotlin.math.abs(sway0) < 1e-4f && kotlin.math.abs(swayEnd) < 1e-4f)
        assertTrue("mid-swipe has gentle sway", kotlin.math.abs(swayMid) > 0.5f && kotlin.math.abs(swayMid) <= 2.8f)
        assertTrue("parallax never exceeds 5% of width", kotlin.math.abs(tx0) <= 1080f * 0.05f && kotlin.math.abs(txEnd) <= 1080f * 0.05f)
        assertTrue("parallax moves opposite to page direction", tx0 > 0f && txEnd < 0f)
    }

    @Test fun accordionHideThresholdIsCloseToFullFold() {
        assertTrue(PageFxMath.ACCORDION_HIDE_THRESHOLD in 0.97f..0.995f)
    }

    // 1.4.29 realme-style «Цилиндр»
    @Test fun cylinderIsFlatAndIdentityAtRest() {
        val c = PageFxMath.cylinderColumn(-400f, 0f, 1000f, 0f)
        assertTrue(c.visible)
        assertEquals(0f, c.translationX, 0f)
        assertEquals(0f, c.rotationY, 0f)
        assertEquals(1f, c.alpha, 0f)
        assertFalse(PageFxMath.cylinderColumn(0f, 1f, 1000f, 0f).visible)
    }

    @Test fun cylinderEdgeColumnsTurnAndForeshorten() {
        val mid = PageFxMath.cylinderColumn(0f, 0.5f, 1000f, 1f)
        val edge = PageFxMath.cylinderColumn(380f, 0.5f, 1000f, 1f)
        assertTrue(mid.visible && edge.visible)
        assertTrue("edge turns more: ${edge.rotationY} vs ${mid.rotationY}", kotlin.math.abs(edge.rotationY) > kotlin.math.abs(mid.rotationY) + 30f)
        assertTrue("edge is farther", edge.depth < mid.depth)
        assertTrue("edge fades", edge.alpha < mid.alpha || edge.back)
    }

    @Test fun cylinderShowsMirroredTranslucentBackSide() {
        // Next page's column on the far side of the drum.
        val back = PageFxMath.cylinderColumn(380f, 0.5f, 1000f, 1f)
        assertTrue(back.visible)
        assertTrue(back.back)
        assertTrue("mirrored by rotation past 90°, rot=${back.rotationY}", kotlin.math.abs(back.rotationY) > 90f)
        assertTrue("back alpha ${back.alpha}", back.alpha in 0.29f..0.51f)
        assertTrue(back.depth < 0f)
    }

    @Test fun cylinderMotionIsContinuousInScrollPosition() {
        var prev = PageFxMath.cylinderColumn(-125f, 0.2f, 1000f, PageFxMath.cylinderBend(0.2f))
        var p = 0.2f
        while (p < 0.8f) {
            p += 0.002f
            val cur = PageFxMath.cylinderColumn(-125f, 0.2f - (p - 0.2f), 1000f, PageFxMath.cylinderBend(p))
            if (prev.visible && cur.visible) {
                assertTrue("jump at $p", kotlin.math.abs(cur.translationX - prev.translationX) < 12f)
                assertTrue("rotation jump at $p", kotlin.math.abs(cur.rotationY - prev.rotationY) < 3f)
            }
            prev = cur
        }
    }

    @Test fun fastPaceUsesShorterMotion() {
        org.ivanivorontsov.launcher.core.MotionPace.apply(0)
        assertTrue(org.ivanivorontsov.launcher.core.MotionPace.pagerSnapStiffness() > 420f)
        org.ivanivorontsov.launcher.core.MotionPace.apply(1)
        assertEquals(420f, org.ivanivorontsov.launcher.core.MotionPace.pagerSnapStiffness(), 0f)
        org.ivanivorontsov.launcher.core.MotionPace.apply(0)
    }
}
