// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.HostScreenPipeline
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.ScreenTelemetrySnapshot
import com.tinkernorth.dish.core.model.StreamHdrProfile
import com.tinkernorth.dish.core.model.StreamTelemetry
import com.tinkernorth.dish.core.model.ViewerNumbers
import com.tinkernorth.dish.core.model.ViewerStatus

internal fun screenTelemetrySnapshotOf(
    status: ViewerStatus?,
    stream: ScreenStream?,
    pipeline: HostScreenPipeline? = null,
): ScreenTelemetrySnapshot {
    val numbers = status?.numbers
    val rest = stream?.telemetry
    return ScreenTelemetrySnapshot(
        captureUs = pickLive(numbers?.captureUs, rest?.captureUs),
        encodeUs = pickLive(numbers?.encodeUs, rest?.encodeUs),
        hostQueueUs = pickLive(numbers?.hostQueueUs, rest?.hostQueueUs),
        networkRttUs = pickLive(numbers?.roundTripUs, rest?.networkRttUs),
        clientDecodeUs = pickLive(numbers?.decodeUs, rest?.clientDecodeUs),
        clientPipelineUs = pickLive(numbers?.clientPipelineUs, rest?.clientPipelineUs),
        fps = resolveSnapshotFps(numbers, rest),
        bitrateBps = resolveSnapshotBitrate(numbers, rest),
        lossPerMillion = numbers?.lossPerMillion ?: rest?.lossPerMillion,
        codec = resolveSnapshotCodec(stream, rest),
        hdr = resolveSnapshotHdr(status, stream),
        displayMode = resolveSnapshotDisplayMode(stream, rest, pipeline),
        strategyActive = resolveSnapshotStrategy(stream, rest, pipeline),
        soundStrategyActive = resolveSnapshotSoundStrategy(stream, rest, pipeline),
        clientPresentUs = numbers?.renderUs ?: 0L,
        jitterUs = numbers?.jitterUs ?: 0L,
        framesLost = numbers?.framesLost ?: 0L,
        framesRepaired = numbers?.framesRepaired ?: 0L,
        virtualRefreshHz = stream?.video?.virtualRefreshHz ?: 0,
        encoderName = rest?.encoderName ?: pipeline?.encoderName,
        softwareEncoder = rest?.softwareEncoder ?: pipeline?.softwareEncoder ?: false,
    )
}

private fun pickLive(
    live: Long?,
    fallback: Long?,
): Long = live ?: fallback ?: 0L

private fun resolveSnapshotFps(
    numbers: ViewerNumbers?,
    rest: StreamTelemetry?,
): Int {
    val live = numbers?.shownPerSecond?.toInt() ?: 0
    return if (live > 0) live else rest?.fps ?: 0
}

private fun resolveSnapshotBitrate(
    numbers: ViewerNumbers?,
    rest: StreamTelemetry?,
): Long {
    val live = numbers?.bitsPerSecond ?: 0L
    return if (live > 0L) live else rest?.bitrateBps ?: 0L
}

private fun resolveSnapshotCodec(
    stream: ScreenStream?,
    rest: StreamTelemetry?,
): String = stream?.video?.codec?.wire ?: rest?.codec?.wire ?: ""

private fun resolveSnapshotHdr(
    status: ViewerStatus?,
    stream: ScreenStream?,
): String =
    when {
        status?.hdr10Active == true -> StreamHdrProfile.HDR10.wire
        stream?.video?.hdr != null -> stream.video.hdr.wire
        stream?.telemetry?.hdr != null -> stream.telemetry.hdr.wire
        stream?.video != null -> StreamHdrProfile.SDR.wire
        else -> ""
    }

private fun resolveSnapshotDisplayMode(
    stream: ScreenStream?,
    rest: StreamTelemetry?,
    pipeline: HostScreenPipeline?,
): String =
    stream?.video?.displayMode?.wire
        ?: rest?.displayMode?.wire
        ?: pipeline?.displayStrategyActive?.wire
        ?: ""

private fun resolveSnapshotStrategy(
    stream: ScreenStream?,
    rest: StreamTelemetry?,
    pipeline: HostScreenPipeline?,
): String =
    rest?.strategyActive?.wire
        ?: stream?.video?.displayMode?.wire
        ?: pipeline?.displayStrategyActive?.wire
        ?: ""

private fun resolveSnapshotSoundStrategy(
    stream: ScreenStream?,
    rest: StreamTelemetry?,
    pipeline: HostScreenPipeline?,
): String =
    stream?.soundStrategy?.wire
        ?: rest?.soundStrategyActive?.wire
        ?: pipeline?.soundStrategyActive?.wire
        ?: ""
