// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.HostDisplayStrategy
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ViewerStatus
import java.util.Locale
import kotlin.math.roundToLong

enum class PlayHudAudioState {
    SOUND_ON,
    SOUND_OFF,
    SOUND_ELSEWHERE,
    NO_SOUND,
}

data class PlayHudLabels(
    val virtualStrategy: String,
    val mirrorStrategy: String,
    val soundOn: String,
    val soundOff: String,
    val soundElsewhere: String,
    val noSound: String,
)

/**
 * Rolling 2-second window computing packet/frame-loss percentage from monotonically increasing
 * `(framesShown, framesLost)` counters at the 2 Hz HUD refresh rate (D-96).
 */
class TelemetryLossWindow(
    private val windowMs: Long = LOSS_WINDOW_MS,
) {
    private val times = LongArray(CAPACITY)
    private val shown = LongArray(CAPACITY)
    private val lost = LongArray(CAPACITY)
    private var head = 0
    private var count = 0

    fun reset() {
        head = 0
        count = 0
    }

    fun recordAndPercent(
        nowMs: Long,
        framesShown: Long,
        framesLost: Long,
    ): Double {
        if (count > 0) {
            val prevIdx = (head + count - 1) % CAPACITY
            if (framesShown < shown[prevIdx] || framesLost < lost[prevIdx]) {
                reset()
            }
        }
        val insertIdx = (head + count) % CAPACITY
        if (count == CAPACITY) {
            head = (head + 1) % CAPACITY
        } else {
            count++
        }
        times[insertIdx] = nowMs
        shown[insertIdx] = framesShown
        lost[insertIdx] = framesLost

        while (count > 1 && nowMs - times[head] > windowMs) {
            head = (head + 1) % CAPACITY
            count--
        }
        if (count <= 1) return 0.0
        val shownDelta = (framesShown - shown[head]).coerceAtLeast(0L)
        val lostDelta = (framesLost - lost[head]).coerceAtLeast(0L)
        val total = shownDelta + lostDelta
        if (total <= 0L) return 0.0
        return (lostDelta.toDouble() * 100.0 / total.toDouble()).coerceIn(0.0, 100.0)
    }

    private companion object {
        const val LOSS_WINDOW_MS = 2_000L
        const val CAPACITY = 8
    }
}

fun resolvePlayHudCaptureStrategy(
    stream: ScreenStream?,
    features: HostFeatureSet?,
): String? {
    val explicit = stream?.captureStrategy?.takeIf { it.isNotBlank() }
    if (explicit != null) return explicit
    val displayStrategy =
        stream?.video?.displayMode
            ?: stream?.telemetry?.strategyActive
            ?: stream?.telemetry?.displayMode
            ?: features?.screenPipeline?.displayStrategyActive
            ?: return null
    return when (displayStrategy) {
        HostDisplayStrategy.VIRTUAL_DRIVER_ENCODE,
        HostDisplayStrategy.VIRTUAL_CAPTURE,
        -> "virtual"
        HostDisplayStrategy.PHYSICAL_MIRROR -> "mirror"
    }
}

fun resolvePlayHudAudioState(
    screen: PcScreen?,
    features: HostFeatureSet?,
): PlayHudAudioState {
    if (features?.sound == false) return PlayHudAudioState.NO_SOUND
    if (screen?.viewing?.sound == true) return PlayHudAudioState.SOUND_ON
    val audio = screen?.state?.audio
    return when {
        audio?.route == SoundRoute.OFF -> PlayHudAudioState.SOUND_OFF
        audio?.on == ScreenPlace.AnotherDevice || audio?.on is ScreenPlace.Cast -> PlayHudAudioState.SOUND_ELSEWHERE
        else -> PlayHudAudioState.SOUND_OFF
    }
}

/**
 * Formats the D-96 Live Telemetry HUD in tabular monospace (`Locale.ROOT` numbers):
 * - Full 4-line layout (tablet, landscape, Google TV):
 *   1. `1920×1080 · 60 fps`
 *   2. `HEVC · Virtual`
 *   3. `14 ms · RTT 2 ms · dec 3 ms` (unmeasured sub-fields omitted)
 *   4. `24.5 Mbps · 0.0% loss · Sound on`
 * - Condensed 2-line layout (phone portrait):
 *   1. `1920×1080 · 60 fps · HEVC`
 *   2. `14 ms · 24.5 Mbps · 0.0% loss · Sound on`
 */
fun formatPlayTelemetryHud(
    video: StreamVideo,
    captureStrategy: String?,
    status: ViewerStatus?,
    lossPercent: Double,
    audioState: PlayHudAudioState,
    labels: PlayHudLabels,
    condensed: Boolean = false,
): String {
    val numbers = status?.numbers
    val fpsText =
        if (numbers != null && numbers.shownPerSecond > 0) {
            String.format(Locale.ROOT, "%d fps", numbers.shownPerSecond)
        } else {
            String.format(Locale.ROOT, "%d fps", video.fps)
        }
    val resLine = String.format(Locale.ROOT, "%d\u00D7%d \u00B7 %s", video.width, video.height, fpsText)
    val codecLabel = codecDisplayName(video.codec)
    val strategyLabel = strategyDisplayName(captureStrategy, labels)
    val codecLine = if (strategyLabel != null) "$codecLabel \u00B7 $strategyLabel" else codecLabel

    val e2eMs = usToMsOrNull(numbers?.latencyUs)
    val rttMs = usToMsOrNull(numbers?.roundTripUs)
    val decMs = usToMsOrNull(numbers?.decodeUs?.takeIf { it > 0L })
    val latencyLine = formatLatencyLine(e2eMs, rttMs, decMs)

    val mbps = numbers?.bitsPerSecond?.takeIf { it > 0L }?.let { it.toDouble() / BITS_PER_MEGABIT }
    val lossText = String.format(Locale.ROOT, "%.1f%% loss", lossPercent.coerceIn(0.0, 100.0))
    val audioText = audioLabelFor(audioState, labels)
    val bitrateLine = formatBitrateLine(mbps, lossText, audioText)

    return if (condensed) {
        val line1 = "$resLine \u00B7 $codecLine"
        val line2Parts =
            buildList {
                if (e2eMs != null) add(String.format(Locale.ROOT, "%d ms", e2eMs))
                if (mbps != null) add(String.format(Locale.ROOT, "%.1f Mbps", mbps))
                add(lossText)
                add(audioText)
            }
        "$line1\n${line2Parts.joinToString(separator = " \u00B7 ")}"
    } else {
        "$resLine\n$codecLine\n$latencyLine\n$bitrateLine"
    }
}

private fun codecDisplayName(codec: VideoCodec): String =
    when (codec) {
        VideoCodec.HEVC -> "HEVC"
        VideoCodec.H264 -> "H.264"
    }

private fun strategyDisplayName(
    captureStrategy: String?,
    labels: PlayHudLabels,
): String? =
    when (captureStrategy?.lowercase(Locale.ROOT)) {
        "virtual" -> labels.virtualStrategy
        "mirror" -> labels.mirrorStrategy
        else -> null
    }

private fun usToMsOrNull(us: Long?): Long? {
    if (us == null || us < 0L) return null
    return (us.toDouble() / US_PER_MS).roundToLong()
}

private fun formatLatencyLine(
    e2eMs: Long?,
    rttMs: Long?,
    decMs: Long?,
): String {
    val parts =
        buildList {
            if (e2eMs != null) add(String.format(Locale.ROOT, "%d ms", e2eMs))
            if (rttMs != null) add(String.format(Locale.ROOT, "RTT %d ms", rttMs))
            if (decMs != null) add(String.format(Locale.ROOT, "dec %d ms", decMs))
        }
    return if (parts.isEmpty()) "-- ms" else parts.joinToString(separator = " \u00B7 ")
}

private fun formatBitrateLine(
    mbps: Double?,
    lossText: String,
    audioText: String,
): String {
    val parts =
        buildList {
            if (mbps != null) add(String.format(Locale.ROOT, "%.1f Mbps", mbps))
            add(lossText)
            add(audioText)
        }
    return parts.joinToString(separator = " \u00B7 ")
}

private fun audioLabelFor(
    state: PlayHudAudioState,
    labels: PlayHudLabels,
): String =
    when (state) {
        PlayHudAudioState.SOUND_ON -> labels.soundOn
        PlayHudAudioState.SOUND_OFF -> labels.soundOff
        PlayHudAudioState.SOUND_ELSEWHERE -> labels.soundElsewhere
        PlayHudAudioState.NO_SOUND -> labels.noSound
    }

private const val US_PER_MS = 1_000.0
private const val BITS_PER_MEGABIT = 1_000_000.0
