// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reference Frame Invalidation (0x0301) requesting recovery from [firstLostFrame] through [lastLostFrame]. */
fun requestRfi(
    firstLostFrame: Long,
    lastLostFrame: Long,
): ByteArray {
    val buf = ByteBuffer.allocate(RFI_REQUEST_LEN).order(ByteOrder.LITTLE_ENDIAN)
    buf.putShort(CTRL_REQUEST_RFI.toShort())
    buf.putShort((RFI_REQUEST_LEN - CONTROL_HEADER_LEN).toShort())
    buf.putLong(firstLostFrame)
    buf.putLong(lastLostFrame)
    return buf.array()
}

/** Immediate IDR keyframe request (0x0302). */
fun requestIdrFrame(): ByteArray {
    val buf = ByteBuffer.allocate(IDR_REQUEST_LEN).order(ByteOrder.LITTLE_ENDIAN)
    buf.putShort(CTRL_REQUEST_IDR.toShort())
    buf.putShort((IDR_REQUEST_LEN - CONTROL_HEADER_LEN).toShort())
    buf.putInt(0)
    return buf.array()
}

/** Frame FEC status notification (0x5502). */
fun frameFecStatus(
    frameIndex: Int,
    highestReceivedSeq: Int,
    nextContiguousSeq: Int,
    missingPacketsBeforeHighest: Int,
    nonzeroFrameIndex: Int,
    frameCompleteTimeMs: Int,
): ByteArray {
    val buf = ByteBuffer.allocate(FEC_STATUS_LEN).order(ByteOrder.LITTLE_ENDIAN)
    buf.putShort(CTRL_FRAME_FEC_STATUS.toShort())
    buf.putShort((FEC_STATUS_LEN - CONTROL_HEADER_LEN).toShort())
    buf.putInt(frameIndex)
    buf.putShort(highestReceivedSeq.toShort())
    buf.putShort(nextContiguousSeq.toShort())
    buf.putShort(missingPacketsBeforeHighest.toShort())
    buf.putShort(nonzeroFrameIndex.toShort())
    buf.putLong(frameCompleteTimeMs.toLong())
    return buf.array()
}
