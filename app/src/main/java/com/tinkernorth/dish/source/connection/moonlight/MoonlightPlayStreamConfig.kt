// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.StreamChromaPreference
import com.tinkernorth.dish.core.model.StreamCodecPreference
import com.tinkernorth.dish.core.model.StreamDisplayStrategyPreference
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.net.moonlight.MoonlightAnnounceConfig
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import com.tinkernorth.dish.core.net.moonlight.SS_ENC_AUDIO
import com.tinkernorth.dish.core.net.moonlight.SS_ENC_CONTROL_V2
import com.tinkernorth.dish.source.screen.DecoderFacts
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.store.MoonlightHostFacts

/**
 * Translates D-103 [ResolvedStreamSettings] plus live host & device capabilities into a
 * [MoonlightPlayStreamRequest] with zero arbitrary 120 Hz clamping.
 */
internal fun buildMoonlightPlayStreamRequest(
    host: MoonlightHost,
    serverInfo: MoonlightHostFacts?,
    appId: String,
    appName: String,
    resolved: ResolvedStreamSettings,
    device: ViewerDeviceSource,
): MoonlightPlayStreamRequest {
    val panel = device.panel()
    val decoders = device.decoders(panel)
    val selectedDecoder = pickMoonlightDecoder(resolved.effective.codec, decoders, serverInfo)
    val codec = selectedDecoder?.codec ?: VideoCodec.H264
    val allowHdr10 = panel.hdr10 && selectedDecoder?.hdr10 == true && hostSupportsHdr(codec, serverInfo)
    val hdr10 = resolved.hdr10Enabled && allowHdr10
    val chroma444 =
        resolved.effective.chroma == StreamChromaPreference.YUV_444 &&
            selectedDecoder?.chroma444 == true &&
            serverInfo?.supportsYuv444 == true
    val bitrateKbps =
        resolved.bitrateKbps.takeIf { it > 0 }
            ?: defaultAutoMoonlightBitrateKbps(
                width = resolved.targetWidth,
                height = resolved.targetHeight,
                fps = resolved.targetRefreshHz,
                hdr10 = hdr10,
                codec = codec,
            )
    val announce =
        MoonlightAnnounceConfig(
            width = resolved.targetWidth,
            height = resolved.targetHeight,
            fps = resolved.targetRefreshHz,
            bitrateKbps = bitrateKbps,
            bitStreamFormat = bitStreamFormatFor(codec),
            hdr10 = hdr10,
            chroma444 = chroma444,
            audioChannels = resolved.resolvedAudioChannels,
            doubleRefresh = serverInfo?.supportsDoubleRefresh == true && resolved.targetRefreshHz <= 120,
            encryptionFlags = SS_ENC_CONTROL_V2 or SS_ENC_AUDIO,
        )
    return MoonlightPlayStreamRequest(
        appId = appId,
        appName = appName,
        announce = announce,
        decoderName = selectedDecoder?.name.orEmpty(),
        soundBurstFrames = device.soundBurstFrames(),
        allowHdr10 = allowHdr10,
        useVirtualDisplay = resolveVirtualDisplay(resolved.effective.displayStrategy, serverInfo, host),
        pacingCode = resolved.effective.pacing.nativeCode,
    )
}

private fun bitStreamFormatFor(codec: VideoCodec): Int =
    when (codec) {
        VideoCodec.AV1 -> 2
        VideoCodec.HEVC -> 1
        VideoCodec.H264 -> 0
    }

private fun hostSupportsHdr(
    codec: VideoCodec,
    serverInfo: MoonlightHostFacts?,
): Boolean =
    when (codec) {
        VideoCodec.AV1 -> serverInfo?.supportsAv1Hdr10 != false
        VideoCodec.HEVC -> serverInfo?.supportsHevcHdr10 != false
        VideoCodec.H264 -> false
    }

private fun resolveVirtualDisplay(
    strategy: StreamDisplayStrategyPreference,
    serverInfo: MoonlightHostFacts?,
    host: MoonlightHost,
): Boolean =
    when (strategy) {
        StreamDisplayStrategyPreference.VIRTUAL -> true
        StreamDisplayStrategyPreference.PHYSICAL -> false
        StreamDisplayStrategyPreference.AUTO ->
            serverInfo?.supportsVirtualDisplay == true ||
                host.vendor == MoonlightVendor.APOLLO ||
                host.vendor == MoonlightVendor.VIBEPOLLO
    }

private fun pickMoonlightDecoder(
    preference: StreamCodecPreference,
    decoders: List<DecoderFacts>,
    serverInfo: MoonlightHostFacts?,
): DecoderFacts? {
    val hostAv1 = serverInfo == null || serverInfo.supportsAv1
    val hostHevc = serverInfo == null || serverInfo.supportsHevc
    val preferred =
        when (preference) {
            StreamCodecPreference.AV1 -> decoders.firstOrNull { it.codec == VideoCodec.AV1 && hostAv1 }
            StreamCodecPreference.HEVC -> decoders.firstOrNull { it.codec == VideoCodec.HEVC && hostHevc }
            StreamCodecPreference.H264 -> decoders.firstOrNull { it.codec == VideoCodec.H264 }
            StreamCodecPreference.AUTO, StreamCodecPreference.PYROWAVE -> null
        }
    return preferred
        ?: decoders.firstOrNull { it.codec == VideoCodec.AV1 && hostAv1 }
        ?: decoders.firstOrNull { it.codec == VideoCodec.HEVC && hostHevc }
        ?: decoders.firstOrNull { it.codec == VideoCodec.H264 }
        ?: decoders.firstOrNull()
}

internal fun defaultAutoMoonlightBitrateKbps(
    width: Int,
    height: Int,
    fps: Int,
    hdr10: Boolean,
    codec: VideoCodec,
): Int {
    val pixelsPerSecond = width.toLong() * height.toLong() * fps.coerceAtLeast(1).toLong()
    val baseKbps =
        when {
            pixelsPerSecond >= 3840L * 2160L * 120L -> 120_000
            pixelsPerSecond >= 3840L * 2160L * 60L -> 80_000
            pixelsPerSecond >= 2560L * 1440L * 120L -> 65_000
            pixelsPerSecond >= 2560L * 1440L * 60L -> 45_000
            pixelsPerSecond >= 1920L * 1080L * 120L -> 40_000
            pixelsPerSecond >= 1920L * 1080L * 60L -> 25_000
            else -> 15_000
        }
    val hdrBoost = if (hdr10) 1.15 else 1.0
    val codecScale =
        when (codec) {
            VideoCodec.AV1 -> 0.85
            VideoCodec.HEVC -> 0.95
            VideoCodec.H264 -> 1.15
        }
    return (baseKbps * hdrBoost * codecScale).toInt().coerceIn(5_000, 250_000)
}
