// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

/** Full stream negotiation parameters for Moonlight / Sunshine / Apollo / Vibepollo / Wolf RTSP ANNOUNCE. */
data class MoonlightAnnounceConfig(
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateKbps: Int = MIN_BITRATE_KBPS,
    // 0 = H.264, 1 = HEVC, 2 = AV1
    val bitStreamFormat: Int = 0,
    val hdr10: Boolean = false,
    val chroma444: Boolean = false,
    val audioChannels: Int = 2,
    // Apollo/Vibepollo double_refresh: doubles clientRefreshRateX100 for ultra-low frame pacing jitter.
    val doubleRefresh: Boolean = false,
    val encryptionFlags: Int = 0,
)

internal fun announceSdp(
    width: Int,
    height: Int,
    fps: Int,
): String = announceSdp(MoonlightAnnounceConfig(width = width, height = height, fps = fps))

internal fun announceSdp(config: MoonlightAnnounceConfig): String {
    val refreshRateX100 = config.fps * FPS_HUNDREDTHS * if (config.doubleRefresh) 2 else 1
    val cscMode = if (config.hdr10) 2 else 1
    val channelMask =
        when (config.audioChannels) {
            6 -> 0x3F
            8 -> 0x63F
            else -> 0x03
        }
    val surroundEnable = if (config.audioChannels > 2) 1 else 0
    val packetSize = if (config.bitrateKbps > MIN_BITRATE_KBPS) 1392 else 1024
    val lines =
        buildList {
            add("v=0")
            add("o=android 0 14 IN IPv4 0.0.0.0")
            add("s=NVIDIA Streaming Client")
            add("a=x-nv-video[0].clientViewportWd:${config.width}")
            add("a=x-nv-video[0].clientViewportHt:${config.height}")
            add("a=x-nv-video[0].maxFPS:${config.fps}")
            add("a=x-nv-video[0].packetSize:$packetSize")
            add("a=x-nv-video[0].rateControlMode:4")
            add("a=x-nv-video[0].timeoutLengthMs:7000")
            add("a=x-nv-video[0].framesWithInvalidRefThreshold:0")
            add("a=x-nv-video[0].refPicInvalidation:1")
            add("a=x-nv-video[0].encoderCscMode:$cscMode")
            add("a=x-nv-video[0].dynamicRangeMode:${if (config.hdr10) 1 else 0}")
            if (config.chroma444) add("a=x-nv-video[0].chromaSamplingType:1")
            add("a=x-nv-video[0].maxNumReferenceFrames:1")
            add("a=x-nv-video[0].videoEncoderSlicesPerFrame:1")
            add("a=x-nv-video[0].clientRefreshRateX100:$refreshRateX100")
            add("a=x-nv-vqos[0].bitStreamFormat:${config.bitStreamFormat}")
            add("a=x-nv-vqos[0].bw.minimumBitrateKbps:${config.bitrateKbps}")
            add("a=x-nv-vqos[0].bw.maximumBitrateKbps:${config.bitrateKbps}")
            add("a=x-nv-vqos[0].fec.enable:1")
            add("a=x-nv-vqos[0].fec.minRequiredFecPackets:2")
            add("a=x-nv-vqos[0].fec.repairPercent:20")
            add("a=x-nv-vqos[0].drc.enable:0")
            add("a=x-nv-vqos[0].videoQualityScoreUpdateTime:5000")
            add("a=x-nv-vqos[0].qosTrafficType:5")
            add("a=x-nv-aqos.qosTrafficType:4")
            add("a=x-nv-aqos.packetDuration:5")
            add("a=x-nv-audio.surround.numChannels:${config.audioChannels}")
            add("a=x-nv-audio.surround.channelMask:$channelMask")
            add("a=x-nv-audio.surround.enable:$surroundEnable")
            add("a=x-nv-audio.surround.AudioQuality:${if (config.bitrateKbps > MIN_BITRATE_KBPS) 1 else 0}")
            add("a=x-nv-general.useReliableUdp:13")
            add("a=x-nv-general.featureFlags:167")
            add("a=x-ml-general.featureFlags:3")
            add("a=x-ss-general.encryptionEnabled:${config.encryptionFlags}")
            add("t=0 0")
        }
    return lines.joinToString("") { it + CRLF }
}

private const val FPS_HUNDREDTHS = 100
private const val MIN_BITRATE_KBPS = 500
