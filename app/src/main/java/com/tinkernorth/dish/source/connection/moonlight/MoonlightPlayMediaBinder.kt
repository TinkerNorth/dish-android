// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamHdrProfile
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.net.moonlight.MoonlightAnnounceConfig
import com.tinkernorth.dish.core.net.moonlight.MoonlightEvent
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightLaunchOptions
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import com.tinkernorth.dish.core.net.moonlight.SS_ENC_AUDIO
import com.tinkernorth.dish.core.net.moonlight.randomBytes

private const val RIKEY_LEN = 16

internal interface MoonlightSessionCallbacks {
    fun publishSessionHosts()

    fun rememberLiveSession(
        host: MoonlightHost,
        appId: String,
        appName: String,
    )
}

internal data class MoonlightPlayStreamRequest(
    val appId: String,
    val appName: String,
    val announce: MoonlightAnnounceConfig,
    val decoderName: String,
    val soundBurstFrames: Int,
    val allowHdr10: Boolean,
    val useVirtualDisplay: Boolean? = null,
    val pacingCode: Int = StreamFramePacing.BALANCED.nativeCode,
)

internal class MoonlightControlEventAdapter(
    private val launcher: MoonlightSessionLauncher,
    private val conn: MoonlightConnection,
    private val host: MoonlightHost,
) {
    fun onEvent(event: MoonlightEvent) = launcher.onControlEvent(conn, host, event)
}

internal fun moonlightLaunchOptionsFor(
    host: MoonlightHost,
    request: MoonlightPlayStreamRequest,
): MoonlightLaunchOptions {
    val announce = request.announce
    val defaultVirtual = host.vendor == MoonlightVendor.APOLLO || host.vendor == MoonlightVendor.VIBEPOLLO
    val useVirtualDisplay = request.useVirtualDisplay ?: defaultVirtual
    val rateX100 = announce.fps * 100 * if (announce.doubleRefresh) 2 else 1
    return MoonlightLaunchOptions(
        audioChannels = announce.audioChannels,
        localAudioPlayMode = 0,
        hdr = announce.hdr10,
        virtualDisplay = useVirtualDisplay,
        refreshRateX100 = rateX100,
    )
}

internal fun attachMoonlightPlayMedia(
    conn: MoonlightConnection,
    host: MoonlightHost,
    request: MoonlightPlayStreamRequest,
    rtsp: MoonlightRtspClient.StreamPorts,
    rikey: ByteArray,
    rikeyId: Int,
) {
    val announce = request.announce
    val codec =
        when (announce.bitStreamFormat) {
            2 -> VideoCodec.AV1
            1 -> VideoCodec.HEVC
            else -> VideoCodec.H264
        }
    val nativeViewer =
        openNativeMoonlightViewer(
            MoonlightViewerLaunchParams(
                hostIp = host.address,
                videoPort = rtsp.videoPort,
                audioPort = rtsp.audioPort,
                codec = codec,
                decoderName = request.decoderName,
                width = announce.width,
                height = announce.height,
                fps = announce.fps,
                audioChannels = announce.audioChannels,
                soundBurstFrames = request.soundBurstFrames,
                hdr10 = announce.hdr10,
                allowHdr10 = request.allowHdr10,
                encryptAudio = (announce.encryptionFlags and SS_ENC_AUDIO) != 0,
                aesKey = rikey,
                riKeyId = rikeyId,
                videoPing = rtsp.videoPingPayload.toByteArray(Charsets.ISO_8859_1).takeIf { it.size == RIKEY_LEN },
                audioPing = rtsp.audioPingPayload.toByteArray(Charsets.ISO_8859_1).takeIf { it.size == RIKEY_LEN },
            ),
        )
    if (nativeViewer != null) {
        nativeViewer.setPicturePacing(request.pacingCode)
        val streamVideo =
            StreamVideo(
                codec = codec,
                width = announce.width,
                height = announce.height,
                fps = announce.fps,
                hdr = if (announce.hdr10) StreamHdrProfile.HDR10 else StreamHdrProfile.SDR,
            )
        conn.attachMediaViewer(nativeViewer, streamVideo, announce.audioChannels)
    } else {
        runCatching { UdpMediaPinger(host.address, rtsp.videoPort, rtsp.audioPort, rtsp.pingPayload) }
            .onSuccess(conn::startMediaPings)
    }
}

internal fun randomMoonlightRiKeyId(): Int =
    randomBytes(4).let {
        (it[0].toInt() and 0xFF) or ((it[1].toInt() and 0xFF) shl 8) or
            ((it[2].toInt() and 0xFF) shl 16) or ((it[3].toInt() and 0xFF) shl 24)
    }
