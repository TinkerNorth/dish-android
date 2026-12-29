// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.source.store.PlayTelemetryHudMode

private const val DEFAULT_AUDIO_CHANNELS = 2

data class PlayTelemetryInput(
    val screen: PcScreen?,
    val features: HostFeatureSet?,
    val mediaSnapshot: PlayOverlayMediaSnapshot?,
    val status: ViewerStatus?,
    val telemetryMode: PlayTelemetryHudMode,
    val localMuted: Boolean,
    val condensed: Boolean,
    val labels: PlayHudLabels,
    val nowMs: Long,
)

data class PlayTelemetryOutput(
    val lossPercent: Double,
    val sustainedCongestion: Boolean,
    val diagnostic: StreamingDiagnosticKind?,
    val hudText: String?,
)

/**
 * Pure Layer-3 tracker aggregating live packet-loss windows, congestion detection, streaming
 * diagnostics, and HUD formatting with injected timestamps (zero `android.*` dependencies).
 */
class PlayTelemetryTracker(
    private var openingStartedAtMs: Long = 0L,
) {
    private val lossWindow = TelemetryLossWindow()
    private val congestionTracker = CongestionWindowTracker()
    private var lastLossPercent: Double = 0.0

    fun reset(startedAtMs: Long) {
        openingStartedAtMs = startedAtMs
        lastLossPercent = 0.0
    }

    fun update(input: PlayTelemetryInput): PlayTelemetryOutput {
        val numbers = input.status?.numbers
        val lossPct =
            if (numbers != null) {
                lossWindow.recordAndPercent(input.nowMs, numbers.framesShown, numbers.framesLost)
            } else {
                0.0
            }
        lastLossPercent = lossPct
        val sustainedCongestion = congestionTracker.update(input.nowMs, lossPct)
        val activeCodec = (input.screen?.viewing?.picture ?: input.mediaSnapshot?.video)?.codec
        val diagnostic =
            diagnoseStreamingIssue(
                status = input.status,
                activeCodec = activeCodec,
                openingElapsedMs = (input.nowMs - openingStartedAtMs).coerceAtLeast(0L),
                sustainedCongestion = sustainedCongestion,
            )
        val hudText = formatHudOrNull(input, lossPct)
        return PlayTelemetryOutput(
            lossPercent = lossPct,
            sustainedCongestion = sustainedCongestion,
            diagnostic = diagnostic,
            hudText = hudText,
        )
    }

    fun formatCurrentHud(input: PlayTelemetryInput): String? = formatHudOrNull(input, lastLossPercent)

    private fun formatHudOrNull(
        input: PlayTelemetryInput,
        lossPct: Double,
    ): String? {
        val video = input.screen?.viewing?.picture ?: input.mediaSnapshot?.video
        if (input.telemetryMode == PlayTelemetryHudMode.OFF || video == null) return null
        val audioState =
            if (input.screen == null && input.mediaSnapshot != null) {
                if (input.mediaSnapshot.soundActive) PlayHudAudioState.SOUND_ON else PlayHudAudioState.SOUND_OFF
            } else {
                resolvePlayHudAudioState(input.screen, input.features, localMuted = input.localMuted)
            }
        val strategy = resolvePlayHudCaptureStrategy(input.screen?.state?.stream, input.features)
        val audioChannels =
            input.screen
                ?.state
                ?.stream
                ?.audioChannels ?: input.mediaSnapshot?.audioChannels ?: DEFAULT_AUDIO_CHANNELS
        return formatPlayTelemetryHud(
            video = video,
            captureStrategy = strategy,
            status = input.status,
            lossPercent = lossPct,
            audioState = audioState,
            labels = input.labels,
            condensed = input.condensed,
            mode = input.telemetryMode,
            audioChannels = audioChannels,
        )
    }
}
