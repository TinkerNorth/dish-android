// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadControl

// Skin-neutral names: the arranger keeps one set of words whichever style it shows.
@StringRes
fun padControlNameRes(control: PadControl): Int =
    when (control) {
        PadControl.LEFT_STICK -> R.string.pad_control_left_stick
        PadControl.RIGHT_STICK -> R.string.pad_control_right_stick
        PadControl.L3 -> R.string.pad_control_left_stick_click
        PadControl.R3 -> R.string.pad_control_right_stick_click
        PadControl.DPAD -> R.string.pad_control_dpad
        PadControl.FACE_BUTTONS -> R.string.pad_control_face_buttons
        PadControl.LB -> R.string.pad_control_left_shoulder
        PadControl.RB -> R.string.pad_control_right_shoulder
        PadControl.LT -> R.string.pad_control_left_trigger
        PadControl.RT -> R.string.pad_control_right_trigger
        PadControl.SELECT -> R.string.pad_control_select
        PadControl.START -> R.string.pad_control_start
        PadControl.HOME -> R.string.pad_control_home
        PadControl.TRACKPAD -> R.string.pad_control_touchpad
        PadControl.MIC_MUTE -> R.string.pad_control_mic_mute
    }

@StringRes
fun padSkinNameRes(skin: GamepadSkin): Int =
    when (skin) {
        GamepadSkin.Xbox -> R.string.pad_skin_xbox
        GamepadSkin.Xbox360 -> R.string.pad_skin_xbox_360
        GamepadSkin.PlayStation -> R.string.pad_skin_playstation
        GamepadSkin.DualSense -> R.string.pad_skin_dualsense
        GamepadSkin.Switch -> R.string.pad_skin_switch
    }
