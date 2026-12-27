// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import java.nio.ByteBuffer
import java.nio.ByteOrder

// Clean-room encoders for extended Moonlight ENet control messages: keyboard (0x00000003/4),
// absolute mouse (0x00000005), horizontal scroll (0x55000003), UTF-8 text (0x00000017),
// multi-touch (0x55000001), pen (0x55000002), RFI (0x0301), IDR (0x0302), and FEC status (0x5502).

const val KEY_EVENT_LEN = 18
const val MOUSE_MOVE_ABS_LEN = 22
const val MOUSE_HSCROLL_LEN = 14
const val TOUCH_EVENT_LEN = 40
const val PEN_EVENT_LEN = 40
const val RFI_REQUEST_LEN = 20
const val IDR_REQUEST_LEN = 8
const val FEC_STATUS_LEN = 24

private const val KEY_DATA_SIZE = 10
private const val MOUSE_ABS_DATA_SIZE = 14
private const val MOUSE_HSCROLL_DATA_SIZE = 6
private const val TOUCH_DATA_SIZE = 32
private const val PEN_DATA_SIZE = 32

internal fun writeKeyEvent(
    dst: ByteBuffer,
    down: Boolean,
    virtualKeyCode: Int,
    modifiers: Int,
    flags: Int = 0,
) {
    dst.clear()
    dst.order(ByteOrder.LITTLE_ENDIAN)
    dst.putShort(CTRL_INPUT_DATA.toShort())
    dst.putShort((KEY_EVENT_LEN - CONTROL_HEADER_LEN).toShort())
    putIntBE(dst, KEY_DATA_SIZE)
    dst.putInt(if (down) INPUT_KEY_DOWN else INPUT_KEY_UP)
    dst.put((flags and 0xFF).toByte())
    // Moonlight encodes Win32 VK codes with high byte 0x80 for extended keys.
    dst.putShort((virtualKeyCode and 0xFFFF).toShort())
    dst.put((modifiers and 0xFF).toByte())
    dst.putShort(0) // zero padding
    dst.flip()
}

fun keyEvent(
    down: Boolean,
    virtualKeyCode: Int,
    modifiers: Int,
    flags: Int = 0,
): ByteArray {
    val buf = ByteBuffer.allocate(KEY_EVENT_LEN)
    writeKeyEvent(buf, down, virtualKeyCode, modifiers, flags)
    return buf.toByteArray()
}

internal fun writeMouseMoveAbs(
    dst: ByteBuffer,
    x: Int,
    y: Int,
    referenceWidth: Int,
    referenceHeight: Int,
) {
    dst.clear()
    dst.order(ByteOrder.LITTLE_ENDIAN)
    dst.putShort(CTRL_INPUT_DATA.toShort())
    dst.putShort((MOUSE_MOVE_ABS_LEN - CONTROL_HEADER_LEN).toShort())
    putIntBE(dst, MOUSE_ABS_DATA_SIZE)
    dst.putInt(INPUT_MOUSE_MOVE_ABS)
    putShortBE(dst, x)
    putShortBE(dst, y)
    dst.putShort(0) // unused
    putShortBE(dst, referenceWidth)
    putShortBE(dst, referenceHeight)
    dst.flip()
}

fun mouseMoveAbs(
    x: Int,
    y: Int,
    referenceWidth: Int,
    referenceHeight: Int,
): ByteArray {
    val buf = ByteBuffer.allocate(MOUSE_MOVE_ABS_LEN)
    writeMouseMoveAbs(buf, x, y, referenceWidth, referenceHeight)
    return buf.toByteArray()
}

internal fun writeMouseHScroll(
    dst: ByteBuffer,
    amount: Int,
) {
    dst.clear()
    dst.order(ByteOrder.LITTLE_ENDIAN)
    dst.putShort(CTRL_INPUT_DATA.toShort())
    dst.putShort((MOUSE_HSCROLL_LEN - CONTROL_HEADER_LEN).toShort())
    putIntBE(dst, MOUSE_HSCROLL_DATA_SIZE)
    dst.putInt(INPUT_MOUSE_HSCROLL)
    putShortBE(dst, amount)
    dst.flip()
}

fun mouseHScroll(amount: Int): ByteArray {
    val buf = ByteBuffer.allocate(MOUSE_HSCROLL_LEN)
    writeMouseHScroll(buf, amount)
    return buf.toByteArray()
}

/** Splits arbitrary UTF-8 strings into <= 32-byte Moonlight INPUT_UTF8_TEXT packets. */
fun utf8TextPackets(text: String): List<ByteArray> {
    if (text.isEmpty()) return emptyList()
    val bytes = text.toByteArray(Charsets.UTF_8)
    val packets = ArrayList<ByteArray>()
    var offset = 0
    while (offset < bytes.size) {
        var end = minOf(offset + MOONLIGHT_MAX_UTF8_TEXT_BYTES, bytes.size)
        // Never split inside a multi-byte UTF-8 sequence (continuation bytes 10xxxxxx).
        while (end < bytes.size && (bytes[end].toInt() and 0xC0) == 0x80 && end > offset) {
            end--
        }
        if (end == offset) end = minOf(offset + MOONLIGHT_MAX_UTF8_TEXT_BYTES, bytes.size)
        val chunkLen = end - offset
        val totalLen = CONTROL_HEADER_LEN + 8 + chunkLen
        val buf = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(CTRL_INPUT_DATA.toShort())
        buf.putShort((totalLen - CONTROL_HEADER_LEN).toShort())
        putIntBE(buf, 4 + chunkLen)
        buf.putInt(INPUT_UTF8_TEXT)
        buf.put(bytes, offset, chunkLen)
        packets.add(buf.array())
        offset = end
    }
    return packets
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
    val buf = ByteBuffer.allocate(TOUCH_EVENT_LEN).order(ByteOrder.LITTLE_ENDIAN)
    buf.putShort(CTRL_INPUT_DATA.toShort())
    buf.putShort((TOUCH_EVENT_LEN - CONTROL_HEADER_LEN).toShort())
    putIntBE(buf, TOUCH_DATA_SIZE)
    buf.putInt(INPUT_TOUCH)
    buf.put((eventType and 0xFF).toByte())
    buf.put(0)
    buf.putShort(rotationDeg.toShort())
    buf.putInt(pointerId)
    buf.putFloat(x)
    buf.putFloat(y)
    buf.putFloat(pressureOrDistance)
    buf.putFloat(contactAreaMajor)
    buf.putFloat(contactAreaMinor)
    return buf.array()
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
    val buf = ByteBuffer.allocate(PEN_EVENT_LEN).order(ByteOrder.LITTLE_ENDIAN)
    buf.putShort(CTRL_INPUT_DATA.toShort())
    buf.putShort((PEN_EVENT_LEN - CONTROL_HEADER_LEN).toShort())
    putIntBE(buf, PEN_DATA_SIZE)
    buf.putInt(INPUT_PEN)
    buf.put((eventType and 0xFF).toByte())
    buf.put((toolType and 0xFF).toByte())
    buf.put((penButtons and 0xFF).toByte())
    buf.put(0)
    buf.putFloat(x)
    buf.putFloat(y)
    buf.putFloat(pressureOrDistance)
    buf.putFloat(0f)
    buf.putFloat(0f)
    buf.putShort(rotationDeg.toShort())
    buf.put((tiltDeg and 0xFF).toByte())
    buf.put(0)
    return buf.array()
}
