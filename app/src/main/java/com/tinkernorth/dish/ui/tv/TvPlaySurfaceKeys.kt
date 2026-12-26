// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.tv

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.tinkernorth.dish.composer.PlayPillMenuSpec

/**
 * Pure key classification on a TV's play surface (`docs/platforms/android.md#keys-on-the-play-surface`, D-92).
 * Decided strictly by key code, never by device source: a `KEYCODE_BACK` from a gamepad still
 * leaves, while every `KEYCODE_BUTTON_*` is swallowed so Android never synthesizes Back from B.
 */
enum class TvPlayKeyAction {
    LEAVE,
    OPEN_MENU,
    REVEAL_PILL,
    SWALLOW_GAMEPAD,
    PASS_THROUGH,
}

/** Key classification while the TV Play pill menu is open. */
enum class TvMenuKeyAction {
    CLOSE_MENU,
    LEAVE_SURFACE,
    SWALLOW_GAMEPAD,
    MOVE_FOCUS,
    PASS_THROUGH,
}

/** Rows shown in the TV Play pill menu, in D-92 order (no Controls row on TV). */
enum class TvPlayMenuRow {
    SOUND_HERE,
    PICTURE_FIGURES,
    CLOSE_APP,
}

fun classifyTvPlayKey(keyCode: Int): TvPlayKeyAction =
    when {
        isTvSystemPassThroughKey(keyCode) -> TvPlayKeyAction.PASS_THROUGH
        keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_MEDIA_STOP -> TvPlayKeyAction.LEAVE
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            keyCode == KeyEvent.KEYCODE_ENTER ||
            keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
            keyCode == KeyEvent.KEYCODE_MENU -> TvPlayKeyAction.OPEN_MENU
        isGamepadButtonKeyCode(keyCode) -> TvPlayKeyAction.SWALLOW_GAMEPAD
        else -> TvPlayKeyAction.REVEAL_PILL
    }

fun classifyTvMenuKey(keyCode: Int): TvMenuKeyAction =
    when {
        keyCode == KeyEvent.KEYCODE_BACK -> TvMenuKeyAction.CLOSE_MENU
        keyCode == KeyEvent.KEYCODE_MEDIA_STOP -> TvMenuKeyAction.LEAVE_SURFACE
        isGamepadButtonKeyCode(keyCode) -> TvMenuKeyAction.SWALLOW_GAMEPAD
        keyCode == KeyEvent.KEYCODE_DPAD_UP ||
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> TvMenuKeyAction.MOVE_FOCUS
        else -> TvMenuKeyAction.PASS_THROUGH
    }

/**
 * Pure key-code check matching Android's `KeyEvent.isGamepadButton(keyCode)` so JVM unit tests
 * and runtime behave identically without depending on `android.jar` method stubs.
 */
fun isGamepadButtonKeyCode(keyCode: Int): Boolean =
    keyCode in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE ||
        keyCode in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16

private fun isTvSystemPassThroughKey(keyCode: Int): Boolean =
    when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_MUTE,
        KeyEvent.KEYCODE_POWER,
        KeyEvent.KEYCODE_SLEEP,
        KeyEvent.KEYCODE_WAKEUP,
        KeyEvent.KEYCODE_HOME,
        KeyEvent.KEYCODE_TV_POWER,
        KeyEvent.KEYCODE_TV_INPUT,
        KeyEvent.KEYCODE_ASSIST,
        KeyEvent.KEYCODE_VOICE_ASSIST,
        KeyEvent.KEYCODE_SEARCH,
        -> true
        else -> false
    }

/** Swallows stick, trigger, and gamepad-sourced motion on a TV play surface. */
fun shouldSwallowTvPlayMotion(source: Int): Boolean {
    val isJoystick = (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    val isGamepad = (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
    return isJoystick || isGamepad
}

/** True when a pointing remote or mouse hovers or moves over the TV play surface. */
fun isTvPointerHoverEvent(
    source: Int,
    action: Int,
): Boolean {
    val isPointer = (source and InputDevice.SOURCE_CLASS_POINTER) == InputDevice.SOURCE_CLASS_POINTER
    if (!isPointer) return false
    return action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_HOVER_ENTER
}

/** Computes visible TV Play pill menu rows in exact D-92 / `model/play.py#pill_menu` order. */
fun tvPlayMenuRowsFor(spec: PlayPillMenuSpec): List<TvPlayMenuRow> =
    buildList {
        if (spec.showSoundHere) add(TvPlayMenuRow.SOUND_HERE)
        if (spec.pictureFigures != null) add(TvPlayMenuRow.PICTURE_FIGURES)
        if (spec.closeableApp != null) add(TvPlayMenuRow.CLOSE_APP)
    }

/** One-shot gate for the TV viewing's gamepad hint (`Controllers connect through Dish on your phone.`). */
class TvGamepadNoticeGate {
    private var shown = false

    fun consumeFirstNotice(): Boolean {
        if (shown) return false
        shown = true
        return true
    }
}
