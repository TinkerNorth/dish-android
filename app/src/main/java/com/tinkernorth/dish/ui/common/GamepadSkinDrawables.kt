// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.GamepadSkin

// Loads and holds the skin-specific vector drawables painted by [GamepadPadRenderer].
// Only runs at view construction or when [GamepadTouchView.skin] changes (cold path).
internal class GamepadSkinDrawables {
    var icBtnA: Drawable? = null
        private set
    var icBtnB: Drawable? = null
        private set
    var icBtnX: Drawable? = null
        private set
    var icBtnY: Drawable? = null
        private set
    var icDpad: Drawable? = null
        private set
    var icDpadUp: Drawable? = null
        private set
    var icDpadDown: Drawable? = null
        private set
    var icDpadLeft: Drawable? = null
        private set
    var icDpadRight: Drawable? = null
        private set
    var icLB: Drawable? = null
        private set
    var icRB: Drawable? = null
        private set
    var icLT: Drawable? = null
        private set
    var icRT: Drawable? = null
        private set
    var icStickL: Drawable? = null
        private set
    var icStickR: Drawable? = null
        private set
    var icSelect: Drawable? = null
        private set
    var icStart: Drawable? = null
        private set
    var icHome: Drawable? = null
        private set
    var icMicMute: Drawable? = null
        private set
    var icMicMuteMuted: Drawable? = null
        private set

    fun load(
        context: Context,
        skin: GamepadSkin,
    ) {
        val tint = ContextCompat.getColor(context, R.color.colorOnSurface)
        // Only the DualSense carries one, so only that skin loads the pair. The slashed
        // variant is the muted face; it stays glyph-different from the live one so the two
        // states survive any tint (colour is reinforcement, not the message).
        icMicMute = if (skin.hasMicMute) loadTinted(context, R.drawable.ic_gp_ps5_mic, tint) else null
        icMicMuteMuted = if (skin.hasMicMute) loadTinted(context, R.drawable.ic_gp_ps5_mic_muted, tint) else null
        when (skin) {
            GamepadSkin.PlayStation ->
                loadPlayStationSet(context, tint, R.drawable.ic_gp_ps_share, R.drawable.ic_gp_ps_options)
            GamepadSkin.DualSense ->
                loadPlayStationSet(context, tint, R.drawable.ic_gp_ps5_create, R.drawable.ic_gp_ps5_options)
            GamepadSkin.Switch -> loadSwitchSet(context, tint)
            GamepadSkin.Xbox -> loadXboxSet(context, tint, R.drawable.ic_gp_xbox_view, R.drawable.ic_gp_xbox_menu)
            GamepadSkin.Xbox360 -> loadXboxSet(context, tint, R.drawable.ic_gp_xbox_back, R.drawable.ic_gp_xbox_start)
        }
    }

    // The DualShock and DualSense share every glyph except the pair beside the touchpad:
    // Share/Options on the DS4, Create/Options on the DualSense.
    private fun loadPlayStationSet(
        c: Context,
        tint: Int,
        selectRes: Int,
        startRes: Int,
    ) {
        icBtnA = ContextCompat.getDrawable(c, R.drawable.ic_gp_ps_cross)
        icBtnB = ContextCompat.getDrawable(c, R.drawable.ic_gp_ps_circle)
        icBtnX = ContextCompat.getDrawable(c, R.drawable.ic_gp_ps_square)
        icBtnY = ContextCompat.getDrawable(c, R.drawable.ic_gp_ps_triangle)
        icDpad = loadTinted(c, R.drawable.ic_gp_ps_dpad, tint)
        icDpadUp = ContextCompat.getDrawable(c, R.drawable.ic_gp_ps_dpad_up)
        icDpadDown = ContextCompat.getDrawable(c, R.drawable.ic_gp_ps_dpad_down)
        icDpadLeft = ContextCompat.getDrawable(c, R.drawable.ic_gp_ps_dpad_left)
        icDpadRight = ContextCompat.getDrawable(c, R.drawable.ic_gp_ps_dpad_right)
        icLB = loadTinted(c, R.drawable.ic_gp_ps_l1, tint)
        icRB = loadTinted(c, R.drawable.ic_gp_ps_r1, tint)
        icLT = loadTinted(c, R.drawable.ic_gp_ps_l2, tint)
        icRT = loadTinted(c, R.drawable.ic_gp_ps_r2, tint)
        icStickL = ContextCompat.getDrawable(c, R.drawable.ic_gp_ps_stick_l)
        icStickR = ContextCompat.getDrawable(c, R.drawable.ic_gp_ps_stick_r)
        icSelect = loadTinted(c, selectRes, tint)
        icStart = loadTinted(c, startRes, tint)
        icHome = loadTinted(c, R.drawable.ic_gp_ps_logo, tint)
    }

    // Nintendo swaps A/B and X/Y positions vs Xbox: south=B, east=A, west=Y, north=X.
    private fun loadSwitchSet(
        c: Context,
        tint: Int,
    ) {
        icBtnA = ContextCompat.getDrawable(c, R.drawable.ic_gp_switch_b)
        icBtnB = ContextCompat.getDrawable(c, R.drawable.ic_gp_switch_a)
        icBtnX = ContextCompat.getDrawable(c, R.drawable.ic_gp_switch_y)
        icBtnY = ContextCompat.getDrawable(c, R.drawable.ic_gp_switch_x)
        icDpad = loadTinted(c, R.drawable.ic_gp_switch_dpad, tint)
        icDpadUp = ContextCompat.getDrawable(c, R.drawable.ic_gp_switch_dpad_up)
        icDpadDown = ContextCompat.getDrawable(c, R.drawable.ic_gp_switch_dpad_down)
        icDpadLeft = ContextCompat.getDrawable(c, R.drawable.ic_gp_switch_dpad_left)
        icDpadRight = ContextCompat.getDrawable(c, R.drawable.ic_gp_switch_dpad_right)
        icLB = loadTinted(c, R.drawable.ic_gp_switch_l, tint)
        icRB = loadTinted(c, R.drawable.ic_gp_switch_r, tint)
        icLT = loadTinted(c, R.drawable.ic_gp_switch_zl, tint)
        icRT = loadTinted(c, R.drawable.ic_gp_switch_zr, tint)
        icStickL = ContextCompat.getDrawable(c, R.drawable.ic_gp_switch_stick_l)
        icStickR = ContextCompat.getDrawable(c, R.drawable.ic_gp_switch_stick_r)
        icSelect = loadTinted(c, R.drawable.ic_gp_switch_minus, tint)
        icStart = loadTinted(c, R.drawable.ic_gp_switch_plus, tint)
        icHome = loadTinted(c, R.drawable.ic_gp_switch_home, tint)
    }

    // The 360 pad carries Back/Start where the One/Series pads carry View/Menu;
    // everything else is shared.
    private fun loadXboxSet(
        c: Context,
        tint: Int,
        selectRes: Int,
        startRes: Int,
    ) {
        icBtnA = ContextCompat.getDrawable(c, R.drawable.ic_gp_xbox_a)
        icBtnB = ContextCompat.getDrawable(c, R.drawable.ic_gp_xbox_b)
        icBtnX = ContextCompat.getDrawable(c, R.drawable.ic_gp_xbox_x)
        icBtnY = ContextCompat.getDrawable(c, R.drawable.ic_gp_xbox_y)
        icDpad = loadTinted(c, R.drawable.ic_gp_xbox_dpad, tint)
        icDpadUp = ContextCompat.getDrawable(c, R.drawable.ic_gp_xbox_dpad_up)
        icDpadDown = ContextCompat.getDrawable(c, R.drawable.ic_gp_xbox_dpad_down)
        icDpadLeft = ContextCompat.getDrawable(c, R.drawable.ic_gp_xbox_dpad_left)
        icDpadRight = ContextCompat.getDrawable(c, R.drawable.ic_gp_xbox_dpad_right)
        icLB = loadTinted(c, R.drawable.ic_gp_xbox_lb, tint)
        icRB = loadTinted(c, R.drawable.ic_gp_xbox_rb, tint)
        icLT = loadTinted(c, R.drawable.ic_gp_xbox_lt, tint)
        icRT = loadTinted(c, R.drawable.ic_gp_xbox_rt, tint)
        icStickL = ContextCompat.getDrawable(c, R.drawable.ic_gp_xbox_stick_l)
        icStickR = ContextCompat.getDrawable(c, R.drawable.ic_gp_xbox_stick_r)
        icSelect = loadTinted(c, selectRes, tint)
        icStart = loadTinted(c, startRes, tint)
        icHome = loadTinted(c, R.drawable.ic_gp_xbox_guide, tint)
    }

    private fun loadTinted(
        c: Context,
        id: Int,
        tint: Int,
    ): Drawable? = ContextCompat.getDrawable(c, id)?.mutate()?.apply { setTint(tint) }
}
