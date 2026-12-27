// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.tv

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlayOverlaySpec
import com.tinkernorth.dish.composer.PlayPillMenuSpec

/**
 * Pure key classification on a TV's play surface (D-96 amending D-92):
 * - At rest (zero chrome over video): `KEYCODE_BACK`, `DPAD_CENTER`, `ENTER`, `NUMPAD_ENTER`,
 *   `KEYCODE_MENU`, `KEYCODE_GUIDE`, and D-pad directional keys summon the Command Overlay
 *   with initial focus safely on `Leave stream` (NEVER silently killing the stream on one Back).
 * - `KEYCODE_MEDIA_STOP` leaves the stream immediately.
 * - Every `KEYCODE_BUTTON_*` is swallowed with the one-shot phone-controller hint.
 */
enum class TvPlayKeyAction {
    LEAVE,
    SUMMON_OVERLAY,
    SWALLOW_GAMEPAD,
    PASS_THROUGH,
}

/** Key classification while the TV Command Overlay is open. */
enum class TvMenuKeyAction {
    CLOSE_MENU,
    LEAVE_SURFACE,
    SWALLOW_GAMEPAD,
    MOVE_FOCUS,
    PASS_THROUGH,
}

/** Legacy row enum retained for focus reconciliation unit coverage. */
enum class TvPlayMenuRow {
    SOUND_HERE,
    PICTURE_FIGURES,
    CLOSE_APP,
}

fun classifyTvPlayKey(keyCode: Int): TvPlayKeyAction =
    when {
        isTvSystemPassThroughKey(keyCode) -> TvPlayKeyAction.PASS_THROUGH
        keyCode == KeyEvent.KEYCODE_MEDIA_STOP -> TvPlayKeyAction.LEAVE
        isGamepadButtonKeyCode(keyCode) -> TvPlayKeyAction.SWALLOW_GAMEPAD
        else -> TvPlayKeyAction.SUMMON_OVERLAY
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

/** Computes the D-96 TV Command Overlay horizontal action bar and initial focus (`Leave stream`). */
fun tvOverlayActionsFor(spec: PlayOverlaySpec): List<PlayOverlayAction> = spec.actions.filter { it != PlayOverlayAction.CONTROLS }

/** Moves horizontal D-pad focus along the TV Command Overlay bar without wrapping into Close app accidentally. */
fun nextTvOverlayAction(
    actions: List<PlayOverlayAction>,
    current: PlayOverlayAction?,
    keyCode: Int,
): PlayOverlayAction? {
    if (actions.isEmpty()) return null
    val idx = actions.indexOf(current).let { if (it < 0) actions.indexOf(PlayOverlayAction.LEAVE_STREAM).coerceAtLeast(0) else it }
    val nextIdx =
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> (idx - 1).coerceAtLeast(0)
            KeyEvent.KEYCODE_DPAD_RIGHT -> (idx + 1).coerceAtMost(actions.lastIndex)
            else -> idx
        }
    return actions[nextIdx]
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
