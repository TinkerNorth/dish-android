// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.source.screen.ViewerStatus

/**
 * Actionable, single-fix streaming diagnostics (D-102). Surfaces plain-language diagnosis with
 * exactly one concrete next action for the four most common LAN streaming failures.
 */
enum class StreamingDiagnosticKind {
    /** Media UDP port 9880 received zero packets after stream start while HTTPS succeeded. */
    MEDIA_UDP_BLOCKED,

    /** PC display is off/asleep and no virtual display driver is active. */
    HEADLESS_MONITOR_OFF,

    /** Sustained Wi-Fi packet loss (> 5% for >= 5 seconds). */
    WIFI_CONGESTION,

    /** Hardware AV1/HEVC decoder exhausted its startup ladder; offer one-tap H.264 fallback. */
    DECODER_FAILED_FALLBACK_H264,
}

/** Tracks sustained packet loss duration (> 5% for 5 s) so brief blips never trigger a warning. */
class CongestionWindowTracker(
    private val lossThresholdPercent: Double = CONGESTION_LOSS_THRESHOLD_PERCENT,
    private val sustainedMs: Long = CONGESTION_SUSTAINED_MS,
) {
    private var highLossSinceMs: Long? = null

    fun reset() {
        highLossSinceMs = null
    }

    fun update(
        nowMs: Long,
        lossPercent: Double,
    ): Boolean {
        if (lossPercent > lossThresholdPercent) {
            val start = highLossSinceMs ?: nowMs.also { highLossSinceMs = it }
            return nowMs - start >= sustainedMs
        }
        highLossSinceMs = null
        return false
    }

    companion object {
        const val CONGESTION_LOSS_THRESHOLD_PERCENT = 5.0
        const val CONGESTION_SUSTAINED_MS = 5_000L
    }
}

fun diagnoseStreamingIssue(
    status: ViewerStatus?,
    activeCodec: VideoCodec?,
    openingElapsedMs: Long,
    sustainedCongestion: Boolean,
): StreamingDiagnosticKind? =
    when {
        status == null -> null
        status.decoderSpent && activeCodec != VideoCodec.H264 -> StreamingDiagnosticKind.DECODER_FAILED_FALLBACK_H264
        status.endReason == EndReason.CAPTURE_FAILED || status.hostHidesItsScreen ->
            StreamingDiagnosticKind.HEADLESS_MONITOR_OFF
        status.phase == ViewerPhase.OPENING && status.numbers.framesShown == 0L && openingElapsedMs >= UDP_BLOCKED_AFTER_MS ->
            StreamingDiagnosticKind.MEDIA_UDP_BLOCKED
        status.phase == ViewerPhase.STREAMING && sustainedCongestion -> StreamingDiagnosticKind.WIFI_CONGESTION
        else -> null
    }

private const val UDP_BLOCKED_AFTER_MS = 4_000L
