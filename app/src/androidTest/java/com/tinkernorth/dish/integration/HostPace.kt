// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

private const val US_PER_SECOND = 1_000_000L
private const val DECODES_KEPT = 4
private const val DECODES_LIVE_US = 2 * US_PER_SECOND
private const val FIRST_WAIT_US = 2 * US_PER_SECOND
private const val LONGEST_WAIT_US = 32 * US_PER_SECOND
private const val MOST_REPEATS = 16

/** When a PC orders its next frame, by the contract's rules for a viewer that is behind. */
class HostPace(
    private val streamIntervalUs: Double,
) {
    private class Decode(
        val atUs: Long,
        val tookUs: Long,
    )

    private val decodes = ArrayDeque<Decode>()
    private var intervalUs = streamIntervalUs
    private var beforeStepUs = streamIntervalUs
    private var waitUs = FIRST_WAIT_US
    private var stepAtUs = 0L
    private var orderedAtUs = Long.MIN_VALUE / 2
    private var movedAtUs: Long? = null
    private var isMovedBehind = false
    private var ackFrame = 0
    private var isBehind = false

    fun hear(
        report: ScreenReport,
        nowUs: Long,
    ) {
        forgetOldDecodes(nowUs)
        if (report.ackFrame > ackFrame) noteAPicture(report, nowUs)
        if (report.isBehind == isBehind) return
        isBehind = report.isBehind
        if (isBehind) slowDown() else catchUp(nowUs)
    }

    fun mayOrder(nowUs: Long): Boolean {
        forgetOldDecodes(nowUs)
        if (!isBehind && intervalUs > streamIntervalUs && nowUs >= stepAtUs) stepCloser(nowUs)
        return !isBehind && nowUs - orderedAtUs >= intervalUs
    }

    fun ordered(nowUs: Long) {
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

    private fun slowDown() {
        if (intervalUs <= streamIntervalUs) return
        intervalUs = beforeStepUs
        waitUs = minOf(waitUs * 2, LONGEST_WAIT_US)
    }

    private fun catchUp(nowUs: Long) {
        if (decodes.isNotEmpty()) intervalUs = maxOf(decodes.map { it.tookUs }.average() * 1.1, streamIntervalUs)
        beforeStepUs = intervalUs
        stepAtUs = nowUs + waitUs
    }

    private fun stepCloser(nowUs: Long) {
        beforeStepUs = intervalUs
        intervalUs = maxOf(intervalUs * 0.9, streamIntervalUs)
        stepAtUs = nowUs + waitUs
        if (intervalUs <= streamIntervalUs) waitUs = FIRST_WAIT_US
    }

    companion object {
        /** Whether a picture that stands still is sent once more. */
        fun repeats(
            lastChange: Int,
            ackFrame: Int,
            repeated: Int,
        ): Boolean = ackFrame < lastChange && repeated < MOST_REPEATS
    }
}
