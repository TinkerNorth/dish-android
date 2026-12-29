// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.Drawable
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withClip
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.PadControl
import kotlin.math.min

// Draws the on-screen gamepad surface onto a Canvas with pre-allocated Paints and Paths
// so steady-state frame rendering stays allocation-free.
internal class GamepadPadRenderer(
    context: Context,
    private val drawables: GamepadSkinDrawables,
) {
    private val surfaceColor = ContextCompat.getColor(context, R.color.colorSurface)

    private val paintBg =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = surfaceColor
        }
    private val paintStickBg =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.colorSurfaceDim)
        }
    private val paintPressed =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color =
                ColorUtils.setAlphaComponent(
                    ContextCompat.getColor(context, R.color.colorPrimary),
                    0x40,
                )
        }
    private val paintStickRing =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = ContextCompat.getColor(context, R.color.colorPrimaryDark)
        }
    private val paintStickDir =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color =
                ColorUtils.setAlphaComponent(
                    ContextCompat.getColor(context, R.color.colorPrimary),
                    0x80,
                )
            strokeCap = Paint.Cap.ROUND
        }
    private val paintStickThumb =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.colorOnSurface)
        }
    private val paintStickThumbActive =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.colorPrimary)
        }
    private val paintStickLabel =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.colorBackground)
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
    private val paintPillBg =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.colorSurfaceDim)
        }
    private val paintPillPressed =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.colorPrimary)
        }
    private val paintPillMicMuted =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color =
                ColorUtils.setAlphaComponent(
                    ContextCompat.getColor(context, R.color.colorWarning),
                    0x40,
                )
        }
    private val dpadDarkenPaint =
        Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DARKEN) }
    private val paintLightbar =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val paintLedOn =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.colorPrimary)
        }
    private val paintLedOff =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color =
                ColorUtils.setAlphaComponent(
                    ContextCompat.getColor(context, R.color.colorOnSurface),
                    0x30,
                )
        }
    private val paintTriggerEffect =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = ContextCompat.getColor(context, R.color.colorPrimary)
        }
    private val paintSelection =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = ContextCompat.getColor(context, R.color.colorPrimary)
        }
    private val paintTriggerFill =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color =
                ColorUtils.setAlphaComponent(
                    ContextCompat.getColor(context, R.color.colorPrimary),
                    0x40,
                )
        }
    private val paintTriggerDivider =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            color =
                ColorUtils.setAlphaComponent(
                    ContextCompat.getColor(context, R.color.colorOnSurfaceVariant),
                    0xB0,
                )
        }
    private val paintOverlayHalo =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = ContextCompat.getColor(context, R.color.dish_pad_overlay_halo)
        }
    private val paintOverlayStroke =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = ContextCompat.getColor(context, R.color.dish_pad_overlay_stroke)
        }
    private val paintOverlayFill =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ContextCompat.getColor(context, R.color.dish_pad_overlay_fill)
        }
    private val paintOverlayActiveFill =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = ContextCompat.getColor(context, R.color.dish_pad_overlay_active_fill)
        }
    private val triggerClipPath = Path()

    fun draw(
        canvas: Canvas,
        view: GamepadTouchView,
        layout: GamepadLayout?,
        recognizer: GamepadGestureRecognizer,
        density: Float,
        trackpadClickFlash: Boolean,
    ) {
        drawBackground(canvas, view)
        val l = layout ?: return
        val s = recognizer.state
        val overVideoLayer =
            if (view.overPicture) {
                val baseOpacity = if (view.arranging) maxOf(view.overlayOpacity, ARRANGE_MIN_OPACITY) else view.overlayOpacity
                val alphaInt = (baseOpacity * FULL_ALPHA_BYTE).toInt().coerceIn(MIN_OVERLAY_ALPHA_BYTE, FULL_ALPHA_BYTE)
                canvas.saveLayerAlpha(0f, 0f, view.width.toFloat(), view.height.toFloat(), alphaInt)
            } else {
                -1
            }
        for (control in PAD_DRAW_ORDER) {
            if (shouldSkipHybridRightControl(view, control)) continue
            drawPlaced(canvas, view, l, recognizer, s, control, density, trackpadClickFlash)
        }
        drawPlayerLeds(canvas, view.playerLedMask, l, density, paintLedOn, paintLedOff)
        if (overVideoLayer >= 0) {
            canvas.restoreToCount(overVideoLayer)
            drawOverPictureHaloAccents(canvas, view, l, s, density)
        }
        if (view.arranging) drawSelection(canvas, view.selected, l, density)
    }

    private fun shouldSkipHybridRightControl(
        view: GamepadTouchView,
        control: PadControl,
    ): Boolean {
        val hybridActive = view.overPicture && view.hybridLeftOnly && !view.arranging
        return hybridActive && isRightSideHybridControl(control)
    }

    // Draws high-contrast dual-layer translucent halo + active highlight over live video using
    // synced Wave 0 DishPadOverlayColors tokens so controls stay legible over snow & night frames.
    private fun drawOverPictureHaloAccents(
        c: Canvas,
        view: GamepadTouchView,
        l: GamepadLayout,
        s: GamepadTouchView.GamepadState,
        density: Float,
    ) {
        val activeAlpha =
            ((view.overlayOpacity + OVERLAY_ACTIVE_BOOST).coerceAtMost(OVERLAY_ACTIVE_MAX) * FULL_ALPHA_BYTE).toInt()
        paintOverlayHalo.strokeWidth = OVERLAY_HALO_STROKE_DP * density
        paintOverlayStroke.strokeWidth = OVERLAY_RING_STROKE_DP * density
        paintOverlayActiveFill.alpha = activeAlpha
        paintOverlayFill.alpha = (view.overlayOpacity * FULL_ALPHA_BYTE).toInt()
        if (l.shows(PadControl.LEFT_STICK)) {
            val lx = if (view.leftStickTracker.active) view.leftStickTracker.originX else l.leftStick.cx
            val ly = if (view.leftStickTracker.active) view.leftStickTracker.originY else l.leftStick.cy
            c.drawCircle(lx, ly, l.leftStick.radius, paintOverlayHalo)
            c.drawCircle(lx, ly, l.leftStick.radius, paintOverlayStroke)
            if (view.leftStickTracker.active) c.drawCircle(lx, ly, l.leftStick.radius, paintOverlayActiveFill)
        }
        if (!view.hybridLeftOnly && l.shows(PadControl.RIGHT_STICK)) {
            val rx = if (view.rightStickTracker.active) view.rightStickTracker.originX else l.rightStick.cx
            val ry = if (view.rightStickTracker.active) view.rightStickTracker.originY else l.rightStick.cy
            c.drawCircle(rx, ry, l.rightStick.radius, paintOverlayHalo)
            c.drawCircle(rx, ry, l.rightStick.radius, paintOverlayStroke)
            if (view.rightStickTracker.active) c.drawCircle(rx, ry, l.rightStick.radius, paintOverlayActiveFill)
        }
        if (s.buttons != 0) {
            paintOverlayFill.alpha = activeAlpha
        }
    }

    // A pad with a light bar tints its whole surface towards the bar's colour, which is the
    // only way a flat drawing can show a light the phone does not have. When drawn over a PC's
    // picture, skip the opaque background fill so the SurfaceView shines through cleanly (D-91).
    private fun drawBackground(
        canvas: Canvas,
        view: GamepadTouchView,
    ) {
        if (view.overPicture) return
        paintBg.color =
            view.lightbarColor
                ?.takeIf { view.skin.hasLightbar }
                ?.let { ColorUtils.blendARGB(surfaceColor, it, LIGHTBAR_BG_BLEND_FRACTION) }
                ?: surfaceColor
        canvas.drawRect(0f, 0f, view.width.toFloat(), view.height.toFloat(), paintBg)
    }

    private fun drawPlaced(
        canvas: Canvas,
        view: GamepadTouchView,
        l: GamepadLayout,
        recognizer: GamepadGestureRecognizer,
        s: GamepadTouchView.GamepadState,
        control: PadControl,
        density: Float,
        trackpadClickFlash: Boolean,
    ) {
        when {
            l.shows(control) -> drawControl(canvas, view, l, recognizer, s, control, density, trackpadClickFlash)
            view.arranging -> drawGhost(canvas, view, l, recognizer, s, control, density, trackpadClickFlash)
        }
    }

    private fun drawControl(
        c: Canvas,
        view: GamepadTouchView,
        l: GamepadLayout,
        recognizer: GamepadGestureRecognizer,
        s: GamepadTouchView.GamepadState,
        control: PadControl,
        density: Float,
        trackpadClickFlash: Boolean,
    ) {
        when (control) {
            PadControl.DPAD -> drawDpad(c, l, s)
            PadControl.FACE_BUTTONS -> drawAbxy(c, l, s)
            PadControl.LEFT_STICK ->
                drawTrackedStick(c, view, l.leftStick, view.leftStickTracker, recognizer.leftStickDx, recognizer.leftStickDy, "L", density)
            PadControl.RIGHT_STICK ->
                drawTrackedStick(
                    c,
                    view,
                    l.rightStick,
                    view.rightStickTracker,
                    recognizer.rightStickDx,
                    recognizer.rightStickDy,
                    "R",
                    density,
                )
            PadControl.L3 ->
                drawStick(c, l.l3Stick.cx, l.l3Stick.cy, l.l3Stick.radius, recognizer.l3StickDx, recognizer.l3StickDy, "L3", density)
            PadControl.R3 ->
                drawStick(c, l.r3Stick.cx, l.r3Stick.cy, l.r3Stick.radius, recognizer.r3StickDx, recognizer.r3StickDy, "R3", density)
            PadControl.TRACKPAD -> drawTrackpad(c, view, l, recognizer, s, density, trackpadClickFlash)
            PadControl.SELECT -> drawCentreButton(c, drawables.icSelect, l.select, s.buttons and GamepadTouchView.BTN_SELECT != 0)
            PadControl.START -> drawCentreButton(c, drawables.icStart, l.start, s.buttons and GamepadTouchView.BTN_START != 0)
            PadControl.HOME -> drawHomeButton(c, l.home, s.buttons and GamepadTouchView.BTN_HOME != 0)
            PadControl.LB -> drawPillButton(c, l.lbRect, drawables.icLB, s.buttons and GamepadTouchView.BTN_LB != 0)
            PadControl.RB -> drawPillButton(c, l.rbRect, drawables.icRB, s.buttons and GamepadTouchView.BTN_RB != 0)
            PadControl.LT -> drawTrigger(c, l.ltRect, drawables.icLT, s.leftTrigger, view.leftTriggerEffect, view.analogTriggers, density)
            PadControl.RT ->
                drawTrigger(c, l.rtRect, drawables.icRT, s.rightTrigger, view.rightTriggerEffect, view.analogTriggers, density)
            PadControl.MIC_MUTE -> drawMicMute(c, view, l, s, density)
        }
    }

    private fun drawTrackedStick(
        c: Canvas,
        view: GamepadTouchView,
        baseStick: Circle,
        tracker: com.tinkernorth.dish.hotpath.overlay.TetheredStickTracker,
        fallbackDx: Float,
        fallbackDy: Float,
        label: String,
        density: Float,
    ) {
        val floating = view.overPicture && tracker.active
        val cx = if (floating) tracker.originX else baseStick.cx
        val cy = if (floating) tracker.originY else baseStick.cy
        val dx = if (floating) tracker.normDx else fallbackDx
        val dy = if (floating) tracker.normDy else fallbackDy
        drawStick(c, cx, cy, baseStick.radius, dx, dy, label, density)
    }

    private fun drawGhost(
        c: Canvas,
        view: GamepadTouchView,
        l: GamepadLayout,
        recognizer: GamepadGestureRecognizer,
        s: GamepadTouchView.GamepadState,
        control: PadControl,
        density: Float,
        trackpadClickFlash: Boolean,
    ) {
        val bounds = l.boundsOf(control) ?: return
        val margin = GHOST_LAYER_MARGIN_DP * density
        val layer =
            c.saveLayerAlpha(
                bounds.left - margin,
                bounds.top - margin,
                bounds.right + margin,
                bounds.bottom + margin,
                GHOST_ALPHA,
            )
        drawControl(c, view, l, recognizer, s, control, density, trackpadClickFlash)
        c.restoreToCount(layer)
    }

    private fun drawSelection(
        c: Canvas,
        selected: PadControl?,
        l: GamepadLayout,
        density: Float,
    ) {
        val control = selected ?: return
        val bounds = l.boundsOf(control) ?: return
        val gap = SELECTION_OUTLINE_GAP_DP * density
        val corner = SELECTION_OUTLINE_CORNER_DP * density
        paintSelection.strokeWidth = SELECTION_OUTLINE_STROKE_DP * density
        c.drawRoundRect(
            bounds.left - gap,
            bounds.top - gap,
            bounds.right + gap,
            bounds.bottom + gap,
            corner,
            corner,
            paintSelection,
        )
    }

    private fun drawMicMute(
        c: Canvas,
        view: GamepadTouchView,
        l: GamepadLayout,
        s: GamepadTouchView.GamepadState,
        density: Float,
    ) {
        val rect = l.micMuteRect ?: return
        val face = micMutePillFace(pressed = s.buttons and GamepadTouchView.BTN_MIC_MUTE != 0, muted = view.micMuted)
        val corner = min(rect.width, rect.height) * PILL_CORNER_RADIUS_FRACTION
        c.drawRoundBox(rect, corner, if (face == MicPillFace.PRESSED) paintPillPressed else paintPillBg)
        if (face == MicPillFace.MUTED) c.drawRoundBox(rect, corner, paintPillMicMuted)
        drawPillIcon(c, rect, if (view.micMuted) drawables.icMicMuteMuted else drawables.icMicMute)
        val state = view.micMuteLedState
        val alpha = micMuteLampAlpha(state, SystemClock.uptimeMillis())
        if (alpha == 0) return
        val r = min(rect.width, rect.height) * PILL_CORNER_RADIUS_FRACTION
        paintTriggerEffect.strokeWidth = TRIGGER_EFFECT_STROKE_DP * density
        paintTriggerEffect.alpha = alpha
        c.drawRoundBox(rect, r, paintTriggerEffect)
        paintTriggerEffect.alpha = MIC_MUTE_LAMP_ALPHA
        if (state == GamepadTouchView.MIC_LED_STATE_PULSE) view.scheduleMicPulse()
    }

    private fun drawDpad(
        c: Canvas,
        l: GamepadLayout,
        s: GamepadTouchView.GamepadState,
    ) {
        val cx = l.dpadRect.centerX
        val cy = l.dpadRect.centerY
        val size = l.dpadRect.width
        drawDrawable(c, drawables.icDpad, cx, cy, size)

        val first: Drawable?
        val second: Drawable?
        when (s.hatSwitch) {
            GamepadTouchView.HAT_N -> {
                first = drawables.icDpadUp
                second = null
            }
            GamepadTouchView.HAT_NE -> {
                first = drawables.icDpadUp
                second = drawables.icDpadRight
            }
            GamepadTouchView.HAT_E -> {
                first = drawables.icDpadRight
                second = null
            }
            GamepadTouchView.HAT_SE -> {
                first = drawables.icDpadDown
                second = drawables.icDpadRight
            }
            GamepadTouchView.HAT_S -> {
                first = drawables.icDpadDown
                second = null
            }
            GamepadTouchView.HAT_SW -> {
                first = drawables.icDpadDown
                second = drawables.icDpadLeft
            }
            GamepadTouchView.HAT_W -> {
                first = drawables.icDpadLeft
                second = null
            }
            GamepadTouchView.HAT_NW -> {
                first = drawables.icDpadUp
                second = drawables.icDpadLeft
            }
            else -> {
                first = null
                second = null
            }
        }

        if (first == null) return
        drawDrawable(c, first, cx, cy, size)
        if (second == null) return

        val saveCount =
            c.saveLayer(
                l.dpadRect.left,
                l.dpadRect.top,
                l.dpadRect.right,
                l.dpadRect.bottom,
                dpadDarkenPaint,
            )
        drawDrawable(c, second, cx, cy, size)
        c.restoreToCount(saveCount)
    }

    private fun drawAbxy(
        c: Canvas,
        l: GamepadLayout,
        s: GamepadTouchView.GamepadState,
    ) {
        val cx = l.abxyRect.centerX
        val cy = l.abxyRect.centerY
        val sp = l.btnRadius * ABXY_BTN_SPACING_FACTOR
        val sz = l.btnRadius * ABXY_BTN_DRAW_SIZE_FACTOR
        drawIcon(c, drawables.icBtnY, cx, cy - sp, sz, s.buttons and GamepadTouchView.BTN_Y != 0)
        drawIcon(c, drawables.icBtnA, cx, cy + sp, sz, s.buttons and GamepadTouchView.BTN_A != 0)
        drawIcon(c, drawables.icBtnX, cx - sp, cy, sz, s.buttons and GamepadTouchView.BTN_X != 0)
        drawIcon(c, drawables.icBtnB, cx + sp, cy, sz, s.buttons and GamepadTouchView.BTN_B != 0)
    }

    private fun drawDrawable(
        c: Canvas,
        d: Drawable?,
        cx: Float,
        cy: Float,
        size: Float,
    ) {
        d ?: return
        val half = (size / 2).toInt()
        d.setBounds(cx.toInt() - half, cy.toInt() - half, cx.toInt() + half, cy.toInt() + half)
        d.draw(c)
    }

    private fun drawDrawablePressed(
        c: Canvas,
        d: Drawable?,
        cx: Float,
        cy: Float,
        size: Float,
    ) {
        d ?: return
        val half = (size / 2).toInt()
        c.drawCircle(cx, cy, size / 2, paintPressed)
        d.setBounds(cx.toInt() - half, cy.toInt() - half, cx.toInt() + half, cy.toInt() + half)
        d.draw(c)
    }

    private fun drawIcon(
        c: Canvas,
        d: Drawable?,
        cx: Float,
        cy: Float,
        size: Float,
        pressed: Boolean,
    ) {
        if (pressed) {
            drawDrawablePressed(c, d, cx, cy, size)
        } else {
            drawDrawable(c, d, cx, cy, size)
        }
    }

    private fun drawStick(
        c: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        dx: Float,
        dy: Float,
        label: String,
        density: Float,
    ) {
        c.drawCircle(cx, cy, radius, paintStickBg)
        paintStickRing.strokeWidth = STICK_RING_STROKE_DP * density
        c.drawCircle(cx, cy, radius, paintStickRing)

        val travel = radius * STICK_THUMB_TRAVEL_FRACTION
        val thumbCx = cx + dx * travel
        val thumbCy = cy + dy * travel
        val thumbR = radius * STICK_THUMB_RADIUS_FRACTION

        val active = (dx != 0f || dy != 0f)
        if (active) {
            paintStickDir.strokeWidth = thumbR * STICK_DIR_LINE_WIDTH_FRACTION
            c.drawLine(cx, cy, thumbCx, thumbCy, paintStickDir)
        }

        c.drawCircle(thumbCx, thumbCy, thumbR, if (active) paintStickThumbActive else paintStickThumb)
        paintStickRing.strokeWidth = STICK_THUMB_RING_STROKE_DP * density
        c.drawCircle(thumbCx, thumbCy, thumbR, paintStickRing)

        paintStickLabel.textSize =
            thumbR * (if (label.length > 1) STICK_LABEL_SIZE_MULTI else STICK_LABEL_SIZE_SINGLE)
        c.drawText(label, thumbCx, thumbCy + thumbR * STICK_LABEL_BASELINE_FRACTION, paintStickLabel)
    }

    private fun drawCentreButton(
        c: Canvas,
        d: Drawable?,
        button: Circle,
        pressed: Boolean,
    ) {
        val size = button.radius * CENTER_BTN_DRAW_SIZE_FACTOR
        drawIcon(c, d, button.cx, button.cy, size, pressed)
    }

    private fun drawHomeButton(
        c: Canvas,
        button: Circle,
        pressed: Boolean,
    ) {
        val size = button.radius * CENTER_BTN_DRAW_SIZE_FACTOR * HOME_DRAW_SIZE_FACTOR
        drawIcon(c, drawables.icHome, button.cx, button.cy, size, pressed)
    }

    private fun drawTrackpad(
        c: Canvas,
        view: GamepadTouchView,
        l: GamepadLayout,
        recognizer: GamepadGestureRecognizer,
        s: GamepadTouchView.GamepadState,
        density: Float,
        trackpadClickFlash: Boolean,
    ) {
        if (view.trackpadMode == GamepadTouchView.TrackpadMode.NONE) return
        val tp = l.trackpadRect ?: return
        val corner = tp.height * TRACKPAD_CORNER_RADIUS_FRACTION
        c.drawRoundBox(tp, corner, paintStickBg)
        paintStickRing.strokeWidth = TRACKPAD_OUTLINE_STROKE_DP * density
        c.drawRoundBox(tp, corner, paintStickRing)
        view.lightbarColor?.let { color ->
            paintLightbar.color = color
            paintLightbar.strokeWidth = LIGHTBAR_STROKE_DP * density
            c.drawRoundBox(tp, corner, paintLightbar)
        }
        if (trackpadClickFlash || s.buttons and GamepadTouchView.BTN_TOUCHPAD_CLICK != 0) {
            c.drawRoundBox(tp, corner, paintPressed)
        }
        if (view.trackpadMode != GamepadTouchView.TrackpadMode.TOUCH) return
        val touch = recognizer.trackpadState
        if (touch.finger0Active) drawTrackpadFinger(c, tp, touch.finger0X, touch.finger0Y, density, paintStickThumbActive)
        if (touch.finger1Active) drawTrackpadFinger(c, tp, touch.finger1X, touch.finger1Y, density, paintStickThumbActive)
    }

    private fun drawPillButton(
        c: Canvas,
        rect: Box,
        d: Drawable?,
        pressed: Boolean,
    ) {
        val r = min(rect.width, rect.height) * PILL_CORNER_RADIUS_FRACTION
        c.drawRoundBox(rect, r, if (pressed) paintPillPressed else paintPillBg)
        drawPillIcon(c, rect, d)
    }

    private fun drawTrigger(
        c: Canvas,
        rect: Box,
        d: Drawable?,
        value: Int,
        effect: Boolean,
        analogTriggers: Boolean,
        density: Float,
    ) {
        drawTriggerRail(c, rect, d, value, analogTriggers, density)
        if (effect) drawTriggerEffectRing(c, rect, density, paintTriggerEffect)
    }

    private fun drawTriggerRail(
        c: Canvas,
        rect: Box,
        d: Drawable?,
        value: Int,
        analogTriggers: Boolean,
        density: Float,
    ) {
        if (!analogTriggers) {
            drawPillButton(c, rect, d, value > 0)
            return
        }
        val full = value >= TRIGGER_MAX
        drawPillButton(c, rect, d, full)
        val boundaryY = rect.top + rect.height * TRIGGER_FULL_ZONE_FRACTION
        if (!full && value > 0) {
            val r = min(rect.width, rect.height) * PILL_CORNER_RADIUS_FRACTION
            val fillTop = rect.bottom - (rect.bottom - boundaryY) * (value / TRIGGER_MAX.toFloat())
            triggerClipPath.reset()
            triggerClipPath.addRoundRect(rect.left, rect.top, rect.right, rect.bottom, r, r, Path.Direction.CW)
            c.withClip(triggerClipPath) {
                drawRect(rect.left, fillTop, rect.right, rect.bottom, paintTriggerFill)
            }
        }
        val inset = TRIGGER_ZONE_DIVIDER_INSET_DP * density
        paintTriggerDivider.strokeWidth = TRIGGER_ZONE_DIVIDER_STROKE_DP * density
        c.drawLine(rect.left + inset, boundaryY, rect.right - inset, boundaryY, paintTriggerDivider)
    }
}

private fun drawTrackpadFinger(
    c: Canvas,
    tp: Box,
    x: Short,
    y: Short,
    density: Float,
    paint: Paint,
) {
    val px = tp.left + ((x.toInt() + HALF_INT16).toFloat() / NORM_INT16_SPAN) * tp.width
    val py = tp.top + ((y.toInt() + HALF_INT16).toFloat() / NORM_INT16_SPAN) * tp.height
    c.drawCircle(px, py, TRACKPAD_FINGER_DOT_RADIUS_DP * density, paint)
}

private fun drawPillIcon(
    c: Canvas,
    rect: Box,
    d: Drawable?,
) {
    d ?: return
    val iconSize = (min(rect.width, rect.height) * PILL_ICON_SIZE_FRACTION).toInt()
    val half = iconSize / 2
    val cx = rect.centerX.toInt()
    val cy = rect.centerY.toInt()
    d.setBounds(cx - half, cy - half, cx + half, cy + half)
    d.draw(c)
}

private fun drawTriggerEffectRing(
    c: Canvas,
    rect: Box,
    density: Float,
    paintTriggerEffect: Paint,
) {
    val r = min(rect.width, rect.height) * PILL_CORNER_RADIUS_FRACTION
    paintTriggerEffect.strokeWidth = TRIGGER_EFFECT_STROKE_DP * density
    c.drawRoundBox(rect, r, paintTriggerEffect)
}

private fun drawPlayerLeds(
    c: Canvas,
    playerLedMask: Int,
    l: GamepadLayout,
    density: Float,
    paintLedOn: Paint,
    paintLedOff: Paint,
) {
    if (playerLedMask == 0) return
    val tp = l.trackpadRect
    val cy =
        if (tp != null) {
            tp.bottom + PLAYER_LED_GAP_DP * density
        } else {
            l.home.cy + l.home.radius + PLAYER_LED_GAP_DP * density
        }
    val cx = tp?.centerX ?: l.home.cx
    val radius = PLAYER_LED_RADIUS_DP * density
    val pitch = radius * 2f + PLAYER_LED_PITCH_DP * density
    val count = PLAYER_LED_COUNT
    val startX = cx - pitch * (count - 1) / 2f
    for (i in 0 until count) {
        val on = playerLedMask and (1 shl i) != 0
        c.drawCircle(startX + pitch * i, cy, radius, if (on) paintLedOn else paintLedOff)
    }
}

// The pad's rounded rects have equal corner radii and come from the Android-free layout, so the
// float overload draws them without a RectF of their own.
private fun Canvas.drawRoundBox(
    box: Box,
    radius: Float,
    paint: Paint,
) {
    drawRoundRect(box.left, box.top, box.right, box.bottom, radius, radius, paint)
}

private const val ARRANGE_MIN_OPACITY = 0.65f
private const val FULL_ALPHA_BYTE = 255
private const val MIN_OVERLAY_ALPHA_BYTE = 38
private const val OVERLAY_ACTIVE_BOOST = 0.30f
private const val OVERLAY_ACTIVE_MAX = 0.92f
private const val OVERLAY_HALO_STROKE_DP = 1.5f
private const val OVERLAY_RING_STROKE_DP = 1.0f
