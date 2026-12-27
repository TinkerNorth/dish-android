// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val TOUCH_DATA_SIZE = 32
private const val PEN_DATA_SIZE = 32

internal fun writeTouchEvent(
    dst: ByteBuffer,
    eventType: Int,
    pointerId: Int,
    x: Float,
    y: Float,
    pressureOrDistance: Float,
    contactAreaMajor: Float = 0f,
    contactAreaMinor: Float = 0f,
    rotationDeg: Int = 0xFFFF,
) {
    dst.clear()
    dst.order(ByteOrder.LITTLE_ENDIAN)
    dst.putShort(CTRL_INPUT_DATA.toShort())
    dst.putShort((TOUCH_EVENT_LEN - CONTROL_HEADER_LEN).toShort())
    putIntBE(dst, TOUCH_DATA_SIZE)
    dst.putInt(INPUT_TOUCH)
    dst.put((eventType and 0xFF).toByte())
    dst.put(0)
    dst.putShort(rotationDeg.toShort())
    dst.putInt(pointerId)
    dst.putFloat(x)
    dst.putFloat(y)
    dst.putFloat(pressureOrDistance)
    dst.putFloat(contactAreaMajor)
    dst.putFloat(contactAreaMinor)
    dst.flip()
}

/** Multi-touch contact event (0x55000001). */
fun touchEvent(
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
    return buf.toByteArray()
}

internal fun writePenEvent(
    dst: ByteBuffer,
    eventType: Int,
    toolType: Int,
    penButtons: Int,
    x: Float,
    y: Float,
    pressureOrDistance: Float,
    rotationDeg: Int = 0xFFFF,
    tiltDeg: Int = 0xFF,
) {
    dst.clear()
    dst.order(ByteOrder.LITTLE_ENDIAN)
    dst.putShort(CTRL_INPUT_DATA.toShort())
    dst.putShort((PEN_EVENT_LEN - CONTROL_HEADER_LEN).toShort())
    putIntBE(dst, PEN_DATA_SIZE)
    dst.putInt(INPUT_PEN)
    dst.put((eventType and 0xFF).toByte())
    dst.put((toolType and 0xFF).toByte())
    dst.put((penButtons and 0xFF).toByte())
    dst.put(0)
    dst.putFloat(x)
    dst.putFloat(y)
    dst.putFloat(pressureOrDistance)
    dst.putFloat(0f)
    dst.putFloat(0f)
    dst.putShort(rotationDeg.toShort())
    dst.put((tiltDeg and 0xFF).toByte())
    dst.put(0)
    dst.flip()
}

/** Stylus / S-Pen event (0x55000002). */
fun penEvent(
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
    return buf.toByteArray()
}
