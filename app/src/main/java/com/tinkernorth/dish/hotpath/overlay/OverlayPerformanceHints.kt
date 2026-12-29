// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.hotpath.overlay

import android.view.InputDevice
import android.view.MotionEvent
import com.tinkernorth.dish.hotpath.input.KnownPadIds

internal fun isJoystickMotionSource(source: Int): Boolean = (source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK

internal fun shouldRequestUnbufferedJoystick(
    isJoystick: Boolean,
    alreadyRequested: Boolean,
): Boolean = isJoystick && !alreadyRequested

internal fun isGamepadKeySource(source: Int): Boolean =
    (source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD || isJoystickMotionSource(source)

// Trust the device over event.source: generic HID adapters report BUTTON_* as SOURCE_KEYBOARD, and
// letting such a key fall through turns it into a DPAD_CENTER click on whatever view has focus.
internal fun acceptsGamepadKey(
    source: Int,
    deviceId: Int,
    knownPadIds: KnownPadIds,
): Boolean = isGamepadKeySource(source) || deviceId in knownPadIds

// The joystick fold reads any motion from a pad the registry knows, whatever source bits it carries.
// Inline, so the registry lookup costs no object and runs only when the source bits leave it open.
internal inline fun isJoystickEvent(
    source: Int,
    isKnownPad: () -> Boolean,
): Boolean = isJoystickMotionSource(source) || isKnownPad()

// A touch re-arms the inactivity dim only while the screen is being kept on, and a cancelled one never does.
internal fun shouldResetInactivity(
    keepScreenOn: Boolean,
    actionMasked: Int,
): Boolean = keepScreenOn && actionMasked != MotionEvent.ACTION_CANCEL

internal fun adpfTargetWorkDurationNsForFps(fps: Int?): Long =
    NANOS_PER_SECOND / (fps ?: DEFAULT_ADPF_FPS).coerceAtLeast(MIN_ADPF_FPS).toLong()

internal fun computeAdpfWorkDurationNs(
    frameTimeNanos: Long,
    nowNanos: Long,
    targetDurationNs: Long,
): Long {
    val raw = nowNanos - frameTimeNanos
    if (raw <= 0L) return 0L
    val cap = targetDurationNs.coerceAtLeast(1L) * MAX_ADPF_WORK_MULTIPLIER
    return if (raw > cap) cap else raw
}

private const val NANOS_PER_SECOND = 1_000_000_000L
private const val DEFAULT_ADPF_FPS = 60
private const val MIN_ADPF_FPS = 30
private const val MAX_ADPF_WORK_MULTIPLIER = 4L
