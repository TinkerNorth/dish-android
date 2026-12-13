// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.MAX_SIZE_PERCENT
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.PadPoint
import com.tinkernorth.dish.core.model.padOrientationFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The geometry every hit-test and every draw call depends on: which row each control lands on
// per skin, what the centre cluster holds, and how the safe area moves it all.
class GamepadLayoutTest {
    private fun layoutFor(
        skin: GamepadSkin,
        trackpad: Boolean = false,
        height: Int = HEIGHT,
        insets: EdgeInsets = NO_INSETS,
    ): GamepadLayout = computeGamepadLayout(WIDTH, height, DENSITY, insets, skin, trackpad)

    @Test
    fun `the PlayStation skins put the d-pad on the top row and the left stick below`() {
        for (skin in listOf(GamepadSkin.PlayStation, GamepadSkin.DualSense)) {
            val l = layoutFor(skin)
            assertTrue("$skin", l.dpadRect.centerY < l.leftStick.cy)
        }
    }

    @Test
    fun `the Xbox and Switch skins keep the left stick on the top row`() {
        for (skin in listOf(GamepadSkin.Xbox, GamepadSkin.Xbox360, GamepadSkin.Switch)) {
            val l = layoutFor(skin)
            assertTrue("$skin", l.leftStick.cy < l.dpadRect.centerY)
        }
    }

    @Test
    fun `the right stick sits below the face buttons on every skin`() {
        for (skin in GamepadSkin.entries) {
            val l = layoutFor(skin)
            assertTrue("$skin", l.abxyRect.centerY < l.rightStick.cy)
        }
    }

    @Test
    fun `only a PlayStation skin with a trackpad gets a trackpad rect`() {
        assertNotNull(layoutFor(GamepadSkin.PlayStation, trackpad = true).trackpadRect)
        assertNotNull(layoutFor(GamepadSkin.DualSense, trackpad = true).trackpadRect)
        assertNull(layoutFor(GamepadSkin.PlayStation, trackpad = false).trackpadRect)
        assertNull(layoutFor(GamepadSkin.Xbox, trackpad = true).trackpadRect)
    }

    @Test
    fun `the trackpad keeps the DualShock aspect at the top of the content band, centred`() {
        val l = layoutFor(GamepadSkin.PlayStation, trackpad = true)
        val tp = l.trackpadRect ?: error("no trackpad")
        assertEquals(TRACKPAD_ASPECT, tp.width / tp.height, EPSILON)
        assertEquals(l.ltRect.top, tp.top, EPSILON)
        assertEquals(l.home.cx, tp.centerX, EPSILON)
    }

    @Test
    fun `select and start flank the trackpad when it exists`() {
        val l = layoutFor(GamepadSkin.PlayStation, trackpad = true)
        val tp = l.trackpadRect ?: error("no trackpad")
        assertTrue(l.select.cx + l.select.radius < tp.left)
        assertTrue(tp.right < l.start.cx - l.start.radius)
    }

    @Test
    fun `select and start straddle the centre when there is no trackpad`() {
        val l = layoutFor(GamepadSkin.Xbox)
        assertTrue(l.select.cx < l.home.cx)
        assertTrue(l.home.cx < l.start.cx)
        assertEquals(l.home.cx - l.select.cx, l.start.cx - l.home.cx, EPSILON)
    }

    @Test
    fun `the home button drops below the trackpad, else hangs under the centre pair`() {
        val withTrackpad = layoutFor(GamepadSkin.PlayStation, trackpad = true)
        val tp = withTrackpad.trackpadRect ?: error("no trackpad")
        assertTrue(tp.bottom < withTrackpad.home.cy - withTrackpad.home.radius)

        val without = layoutFor(GamepadSkin.Xbox)
        assertTrue(without.select.cy < without.home.cy)
    }

    @Test
    fun `only the DualSense carries a mic-mute rect`() {
        assertNotNull(layoutFor(GamepadSkin.DualSense, trackpad = true).micMuteRect)
        assertNull(layoutFor(GamepadSkin.PlayStation, trackpad = true).micMuteRect)
        assertNull(layoutFor(GamepadSkin.Xbox).micMuteRect)
    }

    @Test
    fun `the mic-mute rect hangs under the home button when the screen has room`() {
        val l = layoutFor(GamepadSkin.DualSense, trackpad = true, height = TALL_HEIGHT)
        val rect = l.micMuteRect ?: error("no mic-mute rect")
        assertEquals(l.home.cy + l.home.radius + MIC_MUTE_GAP_DP * DENSITY, rect.top, EPSILON)
        assertEquals(l.home.cx, rect.centerX, EPSILON)
    }

    @Test
    fun `the mic-mute rect is clamped inside the content band on a short screen`() {
        val l = layoutFor(GamepadSkin.DualSense, trackpad = true, height = SHORT_HEIGHT)
        val rect = l.micMuteRect ?: error("no mic-mute rect")
        assertEquals(l.ltRect.bottom, rect.bottom, EPSILON)
        assertTrue(rect.top < l.home.cy + l.home.radius + MIC_MUTE_GAP_DP * DENSITY)
    }

    @Test
    fun `the safe insets push every edge control inward`() {
        val insets = EdgeInsets(left = 40, top = 30, right = 50, bottom = 20)
        val l = layoutFor(GamepadSkin.Xbox, insets = insets)
        val cushion = SAFE_AREA_CUSHION_DP * DENSITY
        assertEquals(insets.top + cushion, l.lbRect.top, EPSILON)
        assertEquals(insets.left + cushion, l.ltRect.left, EPSILON)
        assertEquals(WIDTH - insets.right - cushion, l.rtRect.right, EPSILON)
        assertEquals(HEIGHT - insets.bottom - cushion, l.ltRect.bottom, EPSILON)
    }

    @Test
    fun `the shoulders sit above the content band and clear of the centre`() {
        val l = layoutFor(GamepadSkin.Xbox)
        assertTrue(l.lbRect.bottom < l.ltRect.top)
        assertTrue(l.lbRect.right < l.home.cx)
        assertTrue(l.home.cx < l.rbRect.left)
        assertEquals(l.home.cx - l.lbRect.right, l.rbRect.left - l.home.cx, EPSILON)
    }

    @Test
    fun `the stick clicks sit beside their sticks, L3 outward and R3 inward`() {
        val l = layoutFor(GamepadSkin.Xbox)
        val reach = l.leftStick.radius + l.l3Stick.radius + L3_STICK_GAP_DP * DENSITY
        assertEquals(l.leftStick.cx + reach, l.l3Stick.cx, EPSILON)
        assertEquals(l.rightStick.cx - reach, l.r3Stick.cx, EPSILON)
        assertEquals(l.leftStick.cy, l.l3Stick.cy, EPSILON)
        assertEquals(l.rightStick.cy, l.r3Stick.cy, EPSILON)
        assertEquals(l.leftStick.radius * L3_STICK_RADIUS_FRACTION, l.l3Stick.radius, EPSILON)
    }

    // ── arranged by a person (#225) ─────────────────────────────────────

    private val safe = padSafeArea(WIDTH, HEIGHT, DENSITY, NO_INSETS)

    private fun skinOwn(skin: GamepadSkin = GamepadSkin.DualSense): GamepadLayout = layoutFor(skin, trackpad = true)

    private fun arranged(
        arrangement: PadArrangement,
        skin: GamepadSkin = GamepadSkin.DualSense,
    ): GamepadLayout = computeGamepadLayout(WIDTH, HEIGHT, DENSITY, NO_INSETS, skin, trackpad = true, arrangement = arrangement)

    @Test
    fun `the safe area is the view less its insets and the cushion`() {
        val insets = EdgeInsets(left = 40, top = 30, right = 50, bottom = 20)
        val cushion = SAFE_AREA_CUSHION_DP * DENSITY

        val area = padSafeArea(WIDTH, HEIGHT, DENSITY, insets)

        assertEquals(Box(40 + cushion, 30 + cushion, WIDTH - 50 - cushion, HEIGHT - 20 - cushion), area)
    }

    @Test
    fun `an arrangement nobody changed lays the pad out as the skin does`() {
        assertEquals(skinOwn(), arranged(PadArrangement()))
    }

    @Test
    fun `a moved stick is centred at its share of the safe area and keeps its size`() {
        val l = arranged(PadArrangement().withCentre(PadControl.LEFT_STICK, PadPoint(0.25f, 0.5f)))

        assertEquals(safe.left + safe.width * 0.25f, l.leftStick.cx, EPSILON)
        assertEquals(safe.top + safe.height * 0.5f, l.leftStick.cy, EPSILON)
        assertEquals(skinOwn().leftStick.radius, l.leftStick.radius, EPSILON)
    }

    @Test
    fun `a moved d-pad keeps its size`() {
        val own = skinOwn().dpadRect

        val l = arranged(PadArrangement().withCentre(PadControl.DPAD, PadPoint(0.5f, 0.5f)))

        assertEquals(safe.centerX, l.dpadRect.centerX, EPSILON)
        assertEquals(safe.centerY, l.dpadRect.centerY, EPSILON)
        assertEquals(own.width, l.dpadRect.width, EPSILON)
        assertEquals(own.height, l.dpadRect.height, EPSILON)
    }

    @Test
    fun `a resized d-pad grows around its own centre`() {
        val own = skinOwn().dpadRect

        val l = arranged(PadArrangement().withSize(PadControl.DPAD, 120))

        assertEquals(own.width * 1.2f, l.dpadRect.width, EPSILON)
        assertEquals(own.centerX, l.dpadRect.centerX, EPSILON)
        assertEquals(own.centerY, l.dpadRect.centerY, EPSILON)
    }

    @Test
    fun `resized face buttons take their buttons along`() {
        val own = skinOwn()

        val l = arranged(PadArrangement().withSize(PadControl.FACE_BUTTONS, 120))

        assertEquals(own.abxyRect.width * 1.2f, l.abxyRect.width, EPSILON)
        assertEquals(own.btnRadius * 1.2f, l.btnRadius, EPSILON)
    }

    @Test
    fun `a shrunk stick keeps its centre`() {
        val own = skinOwn().rightStick

        val l = arranged(PadArrangement().withSize(PadControl.RIGHT_STICK, 50))

        assertEquals(own.radius * 0.5f, l.rightStick.radius, EPSILON)
        assertEquals(own.cx, l.rightStick.cx, EPSILON)
        assertEquals(own.cy, l.rightStick.cy, EPSILON)
    }

    @Test
    fun `a control moved past an edge stays whole inside the safe area`() {
        val l = arranged(PadArrangement().withCentre(PadControl.LEFT_STICK, PadPoint(0f, 0f)))

        assertEquals(safe.left, l.leftStick.bounds.left, EPSILON)
        assertEquals(safe.top, l.leftStick.bounds.top, EPSILON)
    }

    @Test
    fun `a control grown past the safe area is held to the largest size that fits`() {
        val l = arranged(PadArrangement().withSize(PadControl.LT, MAX_SIZE_PERCENT))

        assertEquals(safe.height, l.ltRect.height, EPSILON)
        assertTrue(l.ltRect.top >= safe.top - EPSILON)
        assertTrue(l.ltRect.bottom <= safe.bottom + EPSILON)
        assertTrue(l.ltRect.left >= safe.left - EPSILON)
    }

    @Test
    fun `a grown stick near an edge is pushed back inside`() {
        val l = arranged(PadArrangement().withSize(PadControl.RIGHT_STICK, 150))

        assertEquals(skinOwn().rightStick.radius * 1.5f, l.rightStick.radius, EPSILON)
        assertTrue(l.rightStick.bounds.bottom <= safe.bottom + EPSILON)
    }

    @Test
    fun `every control the pad draws can be moved`() {
        for (control in PadControl.entries) {
            val l = arranged(PadArrangement().withCentre(control, PadPoint(0.5f, 0.5f)))

            val bounds = l.boundsOf(control) ?: error("$control is not drawn")
            assertEquals("$control", safe.centerX, bounds.centerX, EPSILON)
            assertEquals("$control", safe.centerY, bounds.centerY, EPSILON)
        }
    }

    @Test
    fun `an arrangement adds no control the skin does not have`() {
        val everything =
            PadControl.entries.fold(PadArrangement()) { arrangement, control ->
                arrangement.withCentre(control, PadPoint(0.5f, 0.5f))
            }

        val l = arranged(everything, skin = GamepadSkin.Xbox)

        assertNull(l.trackpadRect)
        assertNull(l.micMuteRect)
        assertNull(l.boundsOf(PadControl.TRACKPAD))
    }

    @Test
    fun `hidden controls are named on the layout`() {
        val l = arranged(PadArrangement().withHidden(PadControl.HOME, hidden = true))

        assertEquals(setOf(PadControl.HOME), l.hidden)
    }

    @Test
    fun `the control under a finger is the one it is on`() {
        val l = skinOwn(GamepadSkin.Xbox)

        assertEquals(PadControl.LEFT_STICK, l.controlAt(l.leftStick.cx, l.leftStick.cy))
        assertEquals(PadControl.DPAD, l.controlAt(l.dpadRect.centerX, l.dpadRect.centerY))
        assertEquals(PadControl.LT, l.controlAt(l.ltRect.centerX, l.ltRect.centerY))
    }

    @Test
    fun `a finger on bare pad is on no control`() {
        val l = skinOwn(GamepadSkin.Xbox)

        assertNull(l.controlAt(WIDTH / 2f, HEIGHT * 0.7f))
    }

    @Test
    fun `a finger inside a stick's square but outside its circle is not on the stick`() {
        val l = skinOwn(GamepadSkin.Xbox)
        val corner = l.leftStick.bounds

        assertNull(l.controlAt(corner.left + 1f, corner.top + 1f))
    }

    @Test
    fun `where two controls overlap, the one drawn on top is the one under the finger`() {
        val own = skinOwn(GamepadSkin.Xbox)
        val onTheStick = PadPoint((own.leftStick.cx - safe.left) / safe.width, (own.leftStick.cy - safe.top) / safe.height)

        val l = arranged(PadArrangement().withCentre(PadControl.SELECT, onTheStick), skin = GamepadSkin.Xbox)

        assertEquals(PadControl.SELECT, l.controlAt(l.leftStick.cx, l.leftStick.cy))
    }

    @Test
    fun `a hidden control can still be found under a finger`() {
        val l = arranged(PadArrangement().withHidden(PadControl.DPAD, hidden = true))

        assertEquals(PadControl.DPAD, l.controlAt(l.dpadRect.centerX, l.dpadRect.centerY))
    }

    // ── D-080 2D viewports: zero overlap, safe-area containment, tablet caps ──

    @Test
    fun `upright layout triggers on portrait and narrow split-screen widths`() {
        assertEquals(PadOrientation.UPRIGHT, padOrientationFor(360 * 2, 800 * 2, DENSITY))
        assertEquals(PadOrientation.UPRIGHT, padOrientationFor(412 * 2, 915 * 2, DENSITY))
        assertEquals(PadOrientation.UPRIGHT, padOrientationFor(673 * 2, 841 * 2, DENSITY))
        assertEquals(PadOrientation.UPRIGHT, padOrientationFor(360 * 2, 400 * 2, DENSITY))
        assertEquals(PadOrientation.UPRIGHT, padOrientationFor(500 * 2, 360 * 2, DENSITY))

        assertEquals(PadOrientation.LANDSCAPE, padOrientationFor(640 * 2, 360 * 2, DENSITY))
        assertEquals(PadOrientation.LANDSCAPE, padOrientationFor(892 * 2, 412 * 2, DENSITY))
        assertEquals(PadOrientation.LANDSCAPE, padOrientationFor(1280 * 2, 800 * 2, DENSITY))
    }

    @Test
    fun `tablet viewports cap stick radius, face cluster size, and trackpad width ergonomically`() {
        for ((wDp, hDp) in listOf(1024 to 768, 1280 to 800)) {
            val l =
                computeGamepadLayout(
                    width = wDp * 2,
                    height = hDp * 2,
                    density = DENSITY,
                    safeInsets = NO_INSETS,
                    skin = GamepadSkin.DualSense,
                    trackpad = true,
                )
            assertTrue("left stick radius capped on ${wDp}x$hDp", l.leftStick.radius <= MAX_STICK_RADIUS_DP * DENSITY + EPSILON)
            assertTrue("right stick radius capped on ${wDp}x$hDp", l.rightStick.radius <= MAX_STICK_RADIUS_DP * DENSITY + EPSILON)
            assertTrue("dpad cluster capped on ${wDp}x$hDp", l.dpadRect.width <= MAX_CLUSTER_SIZE_DP * DENSITY + EPSILON)
            assertTrue("abxy cluster capped on ${wDp}x$hDp", l.abxyRect.width <= MAX_CLUSTER_SIZE_DP * DENSITY + EPSILON)
            val tp = l.trackpadRect ?: error("expected DualSense trackpad")
            assertTrue("trackpad width capped on ${wDp}x$hDp", tp.width <= MAX_TRACKPAD_WIDTH_DP * DENSITY + EPSILON)
        }
    }

    @Test
    fun `tall upright tablets anchor controls inside a 440 dp bottom thumb-reach band with zero overlap`() {
        val tallTablets =
            listOf(
                ViewportCase("tablet-upright-800x1280", 800, 1280, NO_INSETS),
                ViewportCase("tablet-upright-800x1280-insets", 800, 1280, EdgeInsets(0, 48, 0, 24)),
                ViewportCase("tablet-upright-1024x1366", 1024, 1366, NO_INSETS),
            )
        for (case in tallTablets) {
            assertTallTabletThumbBand(case)
        }

        // Portrait phones, foldables, and narrow Split View continue scaling across full safe bounds.
        for ((wDp, hDp) in listOf(360 to 800, 412 to 915, 673 to 841, 360 to 400)) {
            val widthPx = wDp * DENSITY.toInt()
            val heightPx = hDp * DENSITY.toInt()
            val safeArea = padSafeArea(widthPx, heightPx, DENSITY, NO_INSETS)
            val layout = computeGamepadLayout(widthPx, heightPx, DENSITY, NO_INSETS, GamepadSkin.Xbox)
            assertEquals("${wDp}x$hDp uses full safe top", safeArea.top, layout.ltRect.top, EPSILON)
        }
    }

    private fun assertTallTabletThumbBand(case: ViewportCase) {
        val widthPx = case.widthDp * DENSITY.toInt()
        val heightPx = case.heightDp * DENSITY.toInt()
        val insetsPx =
            EdgeInsets(
                left = case.insetsDp.left * DENSITY.toInt(),
                top = case.insetsDp.top * DENSITY.toInt(),
                right = case.insetsDp.right * DENSITY.toInt(),
                bottom = case.insetsDp.bottom * DENSITY.toInt(),
            )
        assertEquals(case.name, PadOrientation.UPRIGHT, padOrientationFor(widthPx, heightPx, DENSITY))
        val safeArea = padSafeArea(widthPx, heightPx, DENSITY, insetsPx)
        val bandTop = safeArea.bottom - UPRIGHT_TABLET_BAND_HEIGHT_DP * DENSITY

        for (skin in GamepadSkin.entries) {
            for (trackpad in listOf(false, true)) {
                val layout = computeGamepadLayout(widthPx, heightPx, DENSITY, insetsPx, skin, trackpad)
                assertAllControlsContainedAndDisjoint(case.name, skin, trackpad, layout, safeArea)
                assertControlsWithinBottomBand(case.name, skin, trackpad, layout, bandTop)
            }
        }
    }

    private fun assertControlsWithinBottomBand(
        viewportName: String,
        skin: GamepadSkin,
        trackpad: Boolean,
        layout: GamepadLayout,
        bandTop: Float,
    ) {
        val boxes = PadControl.entries.mapNotNull { control -> layout.boundsOf(control)?.let { control to it } }
        for ((control, box) in boxes) {
            assertTrue(
                "$viewportName/$skin(tp=$trackpad) $control top=${box.top} sits above 440 dp bandTop=$bandTop",
                box.top >= bandTop - EPSILON,
            )
        }
    }

    @Test
    fun `all 7 canonical viewports plus cutouts and tablets have zero pairwise control overlap and stay inside safe bounds`() {
        val scenarios =
            listOf(
                ViewportCase("phone-portrait-360x800", 360, 800, EdgeInsets(0, 48, 0, 24)),
                ViewportCase("phone-portrait-412x915", 412, 915, EdgeInsets(0, 48, 0, 24)),
                ViewportCase("phone-landscape-640x360", 640, 360, NO_INSETS),
                ViewportCase("phone-landscape-640x360-cutout", 640, 360, EdgeInsets(48, 0, 48, 0)),
                ViewportCase("phone-landscape-892x412", 892, 412, NO_INSETS),
                ViewportCase("phone-landscape-892x412-cutout", 892, 412, EdgeInsets(48, 0, 48, 0)),
                ViewportCase("foldable-unfolded-673x841", 673, 841, EdgeInsets(0, 32, 0, 24)),
                ViewportCase("split-screen-360x400", 360, 400, NO_INSETS),
                ViewportCase("narrow-landscape-500x360", 500, 360, NO_INSETS),
                ViewportCase("tablet-1024x768", 1024, 768, NO_INSETS),
                ViewportCase("tablet-1280x800", 1280, 800, NO_INSETS),
            )

        for (case in scenarios) {
            val widthPx = case.widthDp * DENSITY.toInt()
            val heightPx = case.heightDp * DENSITY.toInt()
            val insetsPx =
                EdgeInsets(
                    left = case.insetsDp.left * DENSITY.toInt(),
                    top = case.insetsDp.top * DENSITY.toInt(),
                    right = case.insetsDp.right * DENSITY.toInt(),
                    bottom = case.insetsDp.bottom * DENSITY.toInt(),
                )
            val safeArea = padSafeArea(widthPx, heightPx, DENSITY, insetsPx)

            for (skin in GamepadSkin.entries) {
                for (trackpad in listOf(false, true)) {
                    val layout = computeGamepadLayout(widthPx, heightPx, DENSITY, insetsPx, skin, trackpad)
                    assertAllControlsContainedAndDisjoint(case.name, skin, trackpad, layout, safeArea)
                }
            }
        }
    }

    private fun assertAllControlsContainedAndDisjoint(
        viewportName: String,
        skin: GamepadSkin,
        trackpad: Boolean,
        layout: GamepadLayout,
        safeArea: Box,
    ) {
        val boxes = PadControl.entries.mapNotNull { control -> layout.boundsOf(control)?.let { control to it } }
        for ((control, box) in boxes) {
            assertTrue(
                "$viewportName/$skin(tp=$trackpad) $control must have positive size: $box",
                box.width > 0f && box.height > 0f,
            )
            assertTrue(
                "$viewportName/$skin(tp=$trackpad) $control left=${box.left} < safe.left=${safeArea.left}",
                box.left >= safeArea.left - EPSILON,
            )
            assertTrue(
                "$viewportName/$skin(tp=$trackpad) $control top=${box.top} < safe.top=${safeArea.top}",
                box.top >= safeArea.top - EPSILON,
            )
            assertTrue(
                "$viewportName/$skin(tp=$trackpad) $control right=${box.right} > safe.right=${safeArea.right}",
                box.right <= safeArea.right + EPSILON,
            )
            assertTrue(
                "$viewportName/$skin(tp=$trackpad) $control bottom=${box.bottom} > safe.bottom=${safeArea.bottom}",
                box.bottom <= safeArea.bottom + EPSILON,
            )
        }
        for (i in boxes.indices) {
            for (j in i + 1 until boxes.size) {
                val (c1, b1) = boxes[i]
                val (c2, b2) = boxes[j]
                val overlapsX = b1.left < b2.right - EPSILON && b2.left < b1.right - EPSILON
                val overlapsY = b1.top < b2.bottom - EPSILON && b2.top < b1.bottom - EPSILON
                assertTrue(
                    "$viewportName/$skin(tp=$trackpad) overlap between $c1 ($b1) and $c2 ($b2)",
                    !(overlapsX && overlapsY),
                )
            }
        }
    }

    private data class ViewportCase(
        val name: String,
        val widthDp: Int,
        val heightDp: Int,
        val insetsDp: EdgeInsets,
    )

    private companion object {
        const val WIDTH = 2000
        const val HEIGHT = 1000
        const val TALL_HEIGHT = 1600
        const val SHORT_HEIGHT = 350
        const val DENSITY = 2f
        const val EPSILON = 1e-3f
    }
}
