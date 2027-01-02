// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import java.nio.ByteBuffer

// Allocating ByteArray wrappers over the zero-allocation production ByteBuffer encoders, kept in
// the test source set so unit tests can assert byte-for-byte wire layouts against the live writers.

internal fun controllerMulti(
    controllerNumber: Int,
    activeMask: Int,
    buttons: Int,
    leftTrigger: Int,
    rightTrigger: Int,
    leftStickX: Int,
    leftStickY: Int,
    rightStickX: Int,
    rightStickY: Int,
): ByteArray {
    val buf = ByteBuffer.allocate(CONTROLLER_MULTI_LEN)
    ControllerMultiWriter(buf).encode(
        controllerNumber,
        activeMask,
        buttons,
        leftTrigger,
        rightTrigger,
        leftStickX,
        leftStickY,
        rightStickX,
        rightStickY,
    )
    return buf.toTestByteArray()
}

internal fun controllerMotion(
    controllerNumber: Int,
    motionType: Int,
    x: Float,
    y: Float,
    z: Float,
): ByteArray {
    val buf = ByteBuffer.allocate(CONTROLLER_MOTION_LEN)
    writeControllerMotion(buf, controllerNumber, motionType, x, y, z)
    return buf.toTestByteArray()
}

internal fun mouseMoveRel(
    deltaX: Int,
    deltaY: Int,
): ByteArray {
    val buf = ByteBuffer.allocate(MOUSE_MOVE_REL_LEN)
    writeMouseMoveRel(buf, deltaX, deltaY)
    return buf.toTestByteArray()
}

internal fun mouseButton(
    down: Boolean,
    button: Int,
): ByteArray {
    val buf = ByteBuffer.allocate(MOUSE_BUTTON_LEN)
    writeMouseButton(buf, down, button)
    return buf.toTestByteArray()
}

internal fun mouseScroll(amount: Int): ByteArray {
    val buf = ByteBuffer.allocate(MOUSE_SCROLL_LEN)
    writeMouseScroll(buf, amount)
    return buf.toTestByteArray()
}

internal fun controllerTouch(
    controllerNumber: Int,
    eventType: Int,
    pointerId: Int,
    x: Float,
    y: Float,
    pressure: Float,
): ByteArray {
    val buf = ByteBuffer.allocate(CONTROLLER_TOUCH_LEN)
    writeControllerTouch(buf, controllerNumber, eventType, pointerId, x, y, pressure)
    return buf.toTestByteArray()
}

internal fun keyEvent(
    down: Boolean,
    virtualKeyCode: Int,
    modifiers: Int,
    flags: Int = 0,
): ByteArray {
    val buf = ByteBuffer.allocate(KEY_EVENT_LEN)
    writeKeyEvent(buf, down, virtualKeyCode, modifiers, flags)
    return buf.toTestByteArray()
}

internal fun mouseMoveAbs(
    x: Int,
    y: Int,
    referenceWidth: Int,
    referenceHeight: Int,
): ByteArray {
    val buf = ByteBuffer.allocate(MOUSE_MOVE_ABS_LEN)
    writeMouseMoveAbs(buf, x, y, referenceWidth, referenceHeight)
    return buf.toTestByteArray()
}

internal fun mouseHScroll(amount: Int): ByteArray {
    val buf = ByteBuffer.allocate(MOUSE_HSCROLL_LEN)
    writeMouseHScroll(buf, amount)
    return buf.toTestByteArray()
}

internal fun touchEvent(
    eventType: Int,
    pointerId: Int,
    x: Float,
    y: Float,
    pressureOrDistance: Float,
    contactAreaMajor: Float = 0f,
    contactAreaMinor: Float = 0f,
    rotationDeg: Int = 0xFFFF,
): ByteArray {
    val buf = ByteBuffer.allocate(TOUCH_EVENT_LEN)
    writeTouchEvent(
        buf,
        eventType,
        pointerId,
        x,
        y,
        pressureOrDistance,
        contactAreaMajor,
        contactAreaMinor,
        rotationDeg,
    )
    return buf.toTestByteArray()
}

internal fun penEvent(
    eventType: Int,
    toolType: Int,
    penButtons: Int,
    x: Float,
    y: Float,
    pressureOrDistance: Float,
    rotationDeg: Int = 0xFFFF,
    tiltDeg: Int = 0xFF,
): ByteArray {
    val buf = ByteBuffer.allocate(PEN_EVENT_LEN)
    writePenEvent(buf, eventType, toolType, penButtons, x, y, pressureOrDistance, rotationDeg, tiltDeg)
    return buf.toTestByteArray()
}

private fun ByteBuffer.toTestByteArray(): ByteArray {
    if (position() != 0) flip()
    val out = ByteArray(remaining())
    get(out)
    return out
}
