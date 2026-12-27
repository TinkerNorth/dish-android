// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.HostDisplayStrategy
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.HostScreenPipeline
import com.tinkernorth.dish.core.model.HostSoundStrategy
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.StreamHdrProfile
import com.tinkernorth.dish.source.screen.ViewerStatus

internal fun resolveHostPipeline(
    context: Context,
    hostFeatures: HostFeatureSet?,
    stream: ScreenStream?,
    viewerStatus: ViewerStatus?,
): HostPipelineDisplay? {
    val pipeline = hostFeatures?.screenPipeline
    val displayPart = resolvePipelineDisplayLabel(context, stream, pipeline)
    val hdrPart = resolvePipelineHdrLabel(context, stream, pipeline, viewerStatus)
    val soundSupported = hostFeatures?.sound != false
    val soundPart = if (soundSupported) resolvePipelineSoundLabel(context, stream, pipeline) else null
    val softwareEncoder = stream?.telemetry?.softwareEncoder ?: pipeline?.softwareEncoder ?: false
    val parts = listOfNotNull(displayPart, hdrPart, soundPart)
    val summary =
        when {
            parts.isNotEmpty() -> parts.joinToString(" · ")
            softwareEncoder -> context.getString(R.string.dish_software_encoding)
            else -> return null
        }
    val note = if (softwareEncoder) context.getString(R.string.dish_using_software_encoding_on_the_pc) else null
    return HostPipelineDisplay(summary = summary, softwareEncodingNote = note)
}

private fun resolvePipelineDisplayLabel(
    context: Context,
    stream: ScreenStream?,
    pipeline: HostScreenPipeline?,
): String? {
    val strategy =
        stream?.video?.displayMode
            ?: stream?.telemetry?.displayMode
            ?: stream?.telemetry?.strategyActive
            ?: pipeline?.displayStrategyActive
            ?: return null
    val labelRes =
        when (strategy) {
            HostDisplayStrategy.VIRTUAL_DRIVER_ENCODE,
            HostDisplayStrategy.VIRTUAL_CAPTURE,
            -> R.string.dish_virtual_display
            HostDisplayStrategy.PHYSICAL_MIRROR -> R.string.dish_physical_monitor
        }
    return context.getString(labelRes)
}

private fun resolvePipelineHdrLabel(
    context: Context,
    stream: ScreenStream?,
    pipeline: HostScreenPipeline?,
    viewerStatus: ViewerStatus?,
): String? {
    val liveHdr =
        when {
            viewerStatus?.hdr10Active == true -> StreamHdrProfile.HDR10
            stream?.video?.hdr != null -> stream.video.hdr
            stream?.telemetry?.hdr != null -> stream.telemetry.hdr
            else -> null
        }
    val resolved = liveHdr ?: configuredHdrProfileOf(pipeline) ?: return null
    val labelRes =
        when (resolved) {
            StreamHdrProfile.HDR10 -> R.string.dish_hdr10
            StreamHdrProfile.SDR -> R.string.dish_sdr
        }
    return context.getString(labelRes)
}

private fun configuredHdrProfileOf(pipeline: HostScreenPipeline?): StreamHdrProfile? {
    if (pipeline == null) return null
    return when (pipeline.hdrMode) {
        "hdr10" -> StreamHdrProfile.HDR10
        "auto" -> if (pipeline.hdr10Supported) StreamHdrProfile.HDR10 else StreamHdrProfile.SDR
        "sdr" -> StreamHdrProfile.SDR
        else -> if (pipeline.hdr10Supported) StreamHdrProfile.HDR10 else null
    }
}

private fun resolvePipelineSoundLabel(
    context: Context,
    stream: ScreenStream?,
    pipeline: HostScreenPipeline?,
): String? {
    val strategy =
        stream?.soundStrategy
            ?: stream?.telemetry?.soundStrategyActive
            ?: pipeline?.soundStrategyActive
            ?: return null
    val labelRes =
        when (strategy) {
            HostSoundStrategy.VIRTUAL_SINK -> R.string.dish_virtual_sound
            HostSoundStrategy.LOOPBACK_SHARED -> R.string.dish_shared_speakers
        }
    return context.getString(labelRes)
}
