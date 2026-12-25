// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

private const val US_PER_SECOND = 1_000_000L
private const val DECODES_KEPT = 4
private const val DECODES_LIVE_US = 2 * US_PER_SECOND
private const val FIRST_WAIT_US = US_PER_SECOND
private const val LONGEST_WAIT_US = 32 * US_PER_SECOND
private const val KEPT_AFTER_US = 5 * US_PER_SECOND
private const val FRAMES_AT_A_START = 8
private const val APART_AT_A_START_US = 50_000L
private const val MOST_REPEATS = 16

/** When a PC orders its next frame, by the contract's rules for a viewer that is behind or starting. */
class HostPace(
    private val streamIntervalUs: Double,
) {
    private class Decode(
        val atUs: Long,
        val tookUs: Long,
    )

    private val decodes = ArrayDeque<Decode>()
    private var intervalUs = streamIntervalUs
    private var waitUs = FIRST_WAIT_US
    private var tryAtUs = 0L
    private var triedAtUs: Long? = null
    private var startFrame = 0
    private var startOrders = 0
    private var orderedAtUs = Long.MIN_VALUE / 2
    private var movedAtUs: Long? = null
    private var isMovedBehind = false
    private var ackFrame = 0
    private var isBehind = false

    /** Whether the decoder has yet to return its first picture. */
    val isStarting: Boolean get() = ackFrame < startFrame

    fun hear(
        report: ScreenReport,
        nowUs: Long,
    ) {
        forgetOldDecodes(nowUs)
        if (report.ackFrame > ackFrame) noteAPicture(report, nowUs)
        if (report.isBehind == isBehind) return
        isBehind = report.isBehind
        if (isBehind) turnBehind(nowUs) else catchUp(nowUs)
    }

    fun mayOrder(nowUs: Long): Boolean {
        forgetOldDecodes(nowUs)
        if (!isBehind && intervalUs > streamIntervalUs && nowUs >= tryAtUs) tryTheStreamsRate(nowUs)
        val sinceUs = nowUs - orderedAtUs
        val isHeldBack = isStarting && startOrders >= FRAMES_AT_A_START && sinceUs < APART_AT_A_START_US
        return !isBehind && !isHeldBack && sinceUs >= intervalUs
    }

    // The stream's first frame starts a decoder, and so does a keyframe the viewer asked for.
    fun ordered(
        frame: Int,
        startsADecoder: Boolean,
        nowUs: Long,
    ) {
        if (startsADecoder) {
            startFrame = frame
            startOrders = 0
        }
        startOrders++
        orderedAtUs = nowUs
    }

    private fun noteAPicture(
        report: ScreenReport,
        nowUs: Long,
    ) {
        val before = movedAtUs
        if (before != null && isMovedBehind) decodes.addLast(Decode(nowUs, nowUs - before))
        if (decodes.size > DECODES_KEPT) decodes.removeFirst()
        ackFrame = report.ackFrame
        movedAtUs = nowUs
        isMovedBehind = report.isBehind
    }

    private fun forgetOldDecodes(nowUs: Long) {
        while (decodes.isNotEmpty() && nowUs - decodes.first().atUs > DECODES_LIVE_US) decodes.removeFirst()
    }

    private fun turnBehind(nowUs: Long) {
        val triedAt = triedAtUs ?: return
        waitUs = if (nowUs - triedAt < KEPT_AFTER_US) minOf(waitUs * 2, LONGEST_WAIT_US) else FIRST_WAIT_US
        triedAtUs = null
    }

    private fun catchUp(nowUs: Long) {
        if (decodes.isNotEmpty()) intervalUs = maxOf(decodes.map { it.tookUs }.average() * 1.1, streamIntervalUs)
        tryAtUs = nowUs + waitUs
    }

    private fun tryTheStreamsRate(nowUs: Long) {
        intervalUs = streamIntervalUs
        triedAtUs = nowUs
    }
}

/** Whether a PC whose picture stands still sends it once more. */
fun repeatsAStillPicture(
    lastChange: Int,
    ackFrame: Int,
    repeated: Int,
): Boolean = ackFrame < lastChange && repeated < MOST_REPEATS
