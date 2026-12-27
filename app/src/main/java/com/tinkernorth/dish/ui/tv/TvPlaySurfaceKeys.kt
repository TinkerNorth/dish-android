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
 * Pure key classification on a TV's play surface (D-97 amending D-92/D-96):
 * - Native TV-attached Bluetooth and USB-Direct controllers now forward cleanly to the active PC
 *   session (`FORWARD_GAMEPAD`) instead of being swallowed with a phone-only notice.
 * - TV remote keys (`KEYCODE_BACK`, `DPAD_CENTER`, `ENTER`, `KEYCODE_MENU`, `KEYCODE_GUIDE`, and
 *   non-gamepad D-pad keys) summon the Command Overlay safely focused on `Leave stream`.
 * - `KEYCODE_MEDIA_STOP` leaves the stream immediately.
 * - Controller chords (`LB+RB+Select+Start`, `Hold Select+Start 600 ms`, `Hold Start 800 ms`) are
 *   tracked separately by [PlayChordTracker] without leaking to the PC.
 */
enum class TvPlayKeyAction {
    LEAVE,
    SUMMON_OVERLAY,
    FORWARD_GAMEPAD,
    PASS_THROUGH,
}

/** Key classification while the TV Command Overlay is open. */
enum class TvMenuKeyAction {
    CLOSE_MENU,
    LEAVE_SURFACE,
    ACTIVATE,
    MOVE_FOCUS,
    PASS_THROUGH,
}

/** Legacy row enum retained for focus reconciliation unit coverage. */
enum class TvPlayMenuRow {
    SOUND_HERE,
    PICTURE_FIGURES,
    CLOSE_APP,
}

fun classifyTvPlayKey(
    keyCode: Int,
    source: Int = 0,
): TvPlayKeyAction {
    val isDpad =
        keyCode == KeyEvent.KEYCODE_DPAD_UP ||
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
            keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
    val isGamepadSource =
        (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    return when {
        isTvSystemPassThroughKey(keyCode) -> TvPlayKeyAction.PASS_THROUGH
        keyCode == KeyEvent.KEYCODE_MEDIA_STOP -> TvPlayKeyAction.LEAVE
        isGamepadButtonKeyCode(keyCode) || (isDpad && isGamepadSource) -> TvPlayKeyAction.FORWARD_GAMEPAD
        else -> TvPlayKeyAction.SUMMON_OVERLAY
    }
}

fun classifyTvMenuKey(keyCode: Int): TvMenuKeyAction =
    when (keyCode) {
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B -> TvMenuKeyAction.CLOSE_MENU
        KeyEvent.KEYCODE_MEDIA_STOP -> TvMenuKeyAction.LEAVE_SURFACE
        KeyEvent.KEYCODE_BUTTON_A -> TvMenuKeyAction.ACTIVATE
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        -> TvMenuKeyAction.MOVE_FOCUS
        else -> TvMenuKeyAction.PASS_THROUGH
    }

/**
 * Pure key-code check matching Android's `KeyEvent.isGamepadButton(keyCode)` so JVM unit tests
 * and runtime behave identically without depending on `android.jar` method stubs.
 */
fun isGamepadButtonKeyCode(keyCode: Int): Boolean =
    keyCode in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE ||
        keyCode in KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16

/**
 * True for Android TV remote control and navigation keys that must keep their TV remote behavior
 * (summoning Command Overlay, leaving stream, or system pass-through) rather than being forwarded
 * as physical PC keyboard input on NVIDIA Shield / Android TV.
 */
fun isTvRemoteControlKey(keyCode: Int): Boolean =
    isTvSystemPassThroughKey(keyCode) ||
        when (keyCode) {
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_GUIDE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_INFO,
            KeyEvent.KEYCODE_BOOKMARK,
            KeyEvent.KEYCODE_SETTINGS,
            KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_CHANNEL_DOWN,
            -> true
            else -> false
        }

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

/** Computes the D-96/D-97 TV Command Overlay horizontal action bar and initial focus (`Leave stream`). */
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

/** Keeps focus on the same row or its nearest surviving neighbor when the legacy TV pill menu rows change. */
fun reconcileTvMenuFocus(
    previous: List<TvPlayMenuRow>,
    updated: List<TvPlayMenuRow>,
    focused: TvPlayMenuRow?,
): TvPlayMenuRow? {
    if (updated.isEmpty()) return null
    if (focused != null && focused in updated) return focused
    val prevIdx = if (focused != null) previous.indexOf(focused) else 0
    val targetIdx = prevIdx.coerceIn(0, updated.lastIndex)
    return updated[targetIdx]
}

/** Retained for legacy tests; D-97 forwards TV-attached gamepads directly instead of showing a refusal notice. */
class TvGamepadNoticeGate {
    private var shown = false

    fun consumeFirstNotice(): Boolean {
        if (shown) return false
        shown = true
        return true
    }
}
