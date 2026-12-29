// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

private const val US_PER_SECOND = 1_000_000L
private const val FIRST_WAIT_US = US_PER_SECOND
private const val LONGEST_WAIT_US = 32 * US_PER_SECOND
private const val KEPT_AFTER_US = 5 * US_PER_SECOND
internal const val FRAMES_AT_A_START = 8
private const val APART_AT_A_START_US = 50_000L
private const val MOST_REPEATS = 16
private const val WINDOW_BUCKETS = 10
private const val WINDOW_BUCKET_US = US_PER_SECOND
private const val PATH_HOLD_MIN_US = 25_000L
private const val SATURATED_16 = 0xFFFF

/** When a PC orders its next frame, by the contract's rules for a slow path, a slow decoder or a starting one. */
class HostPace(
    private val streamIntervalUs: Double,
) {
    private val bucketSlots = LongArray(WINDOW_BUCKETS)
    private val bucketMins = LongArray(WINDOW_BUCKETS)
    private val flightShards = HashMap<Int, Int>()
    private var delayOrigin: Int? = null
    private var lastFlightUs = 0L
    private var lastSentPacket: Int? = null
    private var heldAtLatenessUs = 0L

    private var intervalUs = streamIntervalUs
    private var waitUs = FIRST_WAIT_US
    private var tryAtUs = 0L
    private var triedAtUs: Long? = null
    private var startFrame = 0
    private var startOrders = 0
    private var orderedAtUs = Long.MIN_VALUE / 2
    private var ackFrame = 0
    private var behindDecodeUs = 0L

    /** Whether the decoder has yet to return its first picture. */
    val isStarting: Boolean get() = ackFrame < startFrame

    var isBehind = false
        private set
    var isPathHeld = false
        private set
    var pathHolds = 0
        private set
    var latenessUs = 0L
        private set

    fun hear(
        report: ScreenReport,
        nowUs: Long,
    ) {
        if (report.ackFrame > ackFrame) ackFrame = report.ackFrame
        notePath(report, nowUs)
        if (report.isBehind && !isBehind) {
            isBehind = true
            behindDecodeUs = 0L
            turnBehind(nowUs)
        }
        if ((isBehind || report.isBehind) && report.decode10us != 0) {
            behindDecodeUs = report.decode10us * 10L
        }
        if (!report.isBehind && isBehind) {
            isBehind = false
            catchUp(nowUs)
        }
    }

    fun mayOrder(nowUs: Long): Boolean {
        if (!isBehind && intervalUs > streamIntervalUs && nowUs >= tryAtUs) tryTheStreamsRate(nowUs)
        val sinceUs = nowUs - orderedAtUs
        val isHeldBack = isStarting && startOrders >= FRAMES_AT_A_START && sinceUs < APART_AT_A_START_US
        return !isPathHeld && !isBehind && !isHeldBack && sinceUs >= intervalUs
    }

    // The stream's first frame starts a decoder, and so does a keyframe the viewer asked for.
    fun ordered(
        frame: Int,
        startsADecoder: Boolean,
        nowUs: Long,
        totalShards: Int = 0,
    ) {
        if (startsADecoder) {
            startFrame = frame
            startOrders = 0
        }
        if (totalShards > 0) {
            flightShards[frame] = totalShards
            flightShards.remove(frame - 64)
        }
        startOrders++
        orderedAtUs = nowUs
    }

    fun sentThrough(packetNumber: Int) {
        lastSentPacket = packetNumber
    }

    private fun notePath(
        report: ScreenReport,
        nowUs: Long,
    ) {
        report.timings.firstOrNull()?.let { timing ->
            lastFlightUs = flightDurationUs(timing)
        }
        if (report.hasEcho) {
            val offset = report.echoArrivalUs - report.echoSendTimeUs
            val origin = delayOrigin ?: offset.also { delayOrigin = it }
            val delay = (offset - origin).toLong()
            addWindowMin(delay, nowUs)
            latenessUs = maxOf(0L, delay - readWindowMin(nowUs, delay))
        }
        val holdThresholdUs = maxOf((streamIntervalUs * 2.0).toLong(), PATH_HOLD_MIN_US)
        val allArrived = lastSentPacket?.let { (report.highestPacket - it) >= 0 } == true
        if (!isPathHeld) {
            if (latenessUs > holdThresholdUs && lastFlightUs > streamIntervalUs.toLong()) {
                isPathHeld = true
                heldAtLatenessUs = latenessUs
                pathHolds++
            }
        } else if (latenessUs * 2L <= heldAtLatenessUs || allArrived) {
            isPathHeld = false
        }
    }

    private fun flightDurationUs(timing: ReportTiming): Long {
        if (timing.spanUs == SATURATED_16) return SATURATED_16.toLong()
        val total = flightShards[timing.frame]
        if (total != null && timing.packets > 1) {
            return timing.spanUs.toLong() * total / (timing.packets - 1)
        }
        return timing.spanUs.toLong()
    }

    private fun addWindowMin(
        value: Long,
        nowUs: Long,
    ) {
        val slot = nowUs / WINDOW_BUCKET_US + 1L
        val index = (slot % WINDOW_BUCKETS).toInt()
        if (bucketSlots[index] != slot) {
            bucketSlots[index] = slot
            bucketMins[index] = value
        } else {
            bucketMins[index] = minOf(bucketMins[index], value)
        }
    }

    private fun readWindowMin(
        nowUs: Long,
        fallback: Long,
    ): Long {
        val newest = nowUs / WINDOW_BUCKET_US + 1L
        var smallest: Long? = null
        for (i in 0 until WINDOW_BUCKETS) {
            val slot = bucketSlots[i]
            if (slot == 0L || slot + WINDOW_BUCKETS <= newest) continue
            smallest = smallest?.let { minOf(it, bucketMins[i]) } ?: bucketMins[i]
        }
        return smallest ?: fallback
    }

    private fun turnBehind(nowUs: Long) {
        val triedAt = triedAtUs ?: return
        waitUs = if (nowUs - triedAt < KEPT_AFTER_US) minOf(waitUs * 2, LONGEST_WAIT_US) else FIRST_WAIT_US
        triedAtUs = null
    }

    private fun catchUp(nowUs: Long) {
        if (behindDecodeUs > 0L) intervalUs = maxOf(behindDecodeUs * 1.1, streamIntervalUs)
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
