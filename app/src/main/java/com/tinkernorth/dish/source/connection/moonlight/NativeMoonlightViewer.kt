// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.view.Surface
import com.tinkernorth.dish.core.jni.MoonlightNative
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.source.screen.ViewerNumbers
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.source.screen.ViewerStatus

data class MoonlightViewerLaunchParams(
    val hostIp: String,
    val videoPort: Int,
    val audioPort: Int,
    val codec: VideoCodec,
    val decoderName: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val maxFrameBytes: Int = DEFAULT_MAX_FRAME_BYTES,
    val audioChannels: Int = 2,
    val soundBurstFrames: Int = 0,
    val hdr10: Boolean = false,
    val allowHdr10: Boolean = false,
    val encryptAudio: Boolean = false,
    val aesKey: ByteArray = ByteArray(16),
    val riKeyId: Int = 0,
    val videoPing: ByteArray? = null,
    val audioPing: ByteArray? = null,
) {
    private companion object {
        const val DEFAULT_MAX_FRAME_BYTES = 2 * 1024 * 1024
    }
}

data class MoonlightLossReport(
    val hasLoss: Boolean,
    val needsIdr: Boolean,
    val startFrame: Long,
    val endFrame: Long,
    val lastCompleteFrame: Long,
)

/**
 * Live clean-room native Moonlight RTP Video + Audio viewer driving MediaCodec + AAudio directly
 * via [MoonlightNative].
 */
class NativeMoonlightViewer internal constructor(
    private val handle: Int,
    private val decoderName: String,
) : AutoCloseable {
    private val readingScratch = LongArray(MoonlightNative.ML_READING_COUNT)
    private val lossScratch = LongArray(MoonlightNative.ML_LOSS_COUNT)

    fun setSurface(surface: Surface?) {
        MoonlightNative.setSurface(handle, surface)
    }

    fun setSound(on: Boolean) {
        MoonlightNative.setSound(handle, on)
    }

    fun setPicturePacing(pacingCode: Int) {
        MoonlightNative.setPicturePacing(handle, pacingCode)
    }

    fun setHdrMode(
        enabled: Boolean,
        hdrStaticInfo25: ByteArray?,
    ) {
        MoonlightNative.setHdrMode(handle, enabled, hdrStaticInfo25)
    }

    fun status(): ViewerStatus {
        val raw = readingScratch
        MoonlightNative.readViewer(handle, raw)
        val phaseIdx = raw[MoonlightNative.ML_PHASE].toInt().coerceIn(0, ViewerPhase.entries.lastIndex)
        return ViewerStatus(
            phase = ViewerPhase.entries[phaseIdx],
            decoderName = decoderName.takeIf { raw[MoonlightNative.ML_DECODER_RUNNING] != 0L },
            decoderSpent = raw[MoonlightNative.ML_DECODER_SPENT] != 0L,
            isBehind = raw[MoonlightNative.ML_BEHIND] != 0L,
            hdr10Active = raw[MoonlightNative.ML_HDR10_ACTIVE] != 0L,
            outputWidth = raw[MoonlightNative.ML_OUTPUT_WIDTH].toInt().coerceAtLeast(0),
            outputHeight = raw[MoonlightNative.ML_OUTPUT_HEIGHT].toInt().coerceAtLeast(0),
            numbers =
                ViewerNumbers(
                    framesShown = raw[MoonlightNative.ML_FRAMES_SHOWN],
                    framesLost = raw[MoonlightNative.ML_FRAMES_LOST],
                    framesRepaired = raw[MoonlightNative.ML_FRAMES_REPAIRED],
                    bitsPerSecond = raw[MoonlightNative.ML_BITS_PER_SECOND],
                    shownPerSecond = raw[MoonlightNative.ML_SHOWN_PER_SECOND],
                    decodeUs = raw[MoonlightNative.ML_DECODE_US],
                    renderUs = raw[MoonlightNative.ML_RENDER_US],
                ),
        )
    }

    fun pollLossFeedback(): MoonlightLossReport {
        val raw = lossScratch
        MoonlightNative.pollLossFeedback(handle, raw)
        if (raw[MoonlightNative.ML_LOSS_HAS] == 0L) return NO_LOSS_REPORT
        return MoonlightLossReport(
            hasLoss = true,
            needsIdr = raw[MoonlightNative.ML_LOSS_NEEDS_IDR] != 0L,
            startFrame = raw[MoonlightNative.ML_LOSS_START_FRAME],
            endFrame = raw[MoonlightNative.ML_LOSS_END_FRAME],
            lastCompleteFrame = raw[MoonlightNative.ML_LOSS_LAST_COMPLETE],
        )
    }

    override fun close() {
        MoonlightNative.closeViewer(handle)
    }

    private companion object {
        val NO_LOSS_REPORT = MoonlightLossReport(false, false, 0L, 0L, 0L)
    }
}

fun openNativeMoonlightViewer(params: MoonlightViewerLaunchParams): NativeMoonlightViewer? {
    if (!MoonlightNative.isLoaded()) return null
    val numbers = IntArray(MoonlightNative.ML_OPEN_COUNT)
    numbers[MoonlightNative.ML_VIDEO_PORT] = params.videoPort
    numbers[MoonlightNative.ML_AUDIO_PORT] = params.audioPort
    numbers[MoonlightNative.ML_CODEC] =
        when (params.codec) {
            VideoCodec.H264 -> 0
            VideoCodec.HEVC -> 1
            VideoCodec.AV1 -> 2
        }
    numbers[MoonlightNative.ML_WIDTH] = params.width
    numbers[MoonlightNative.ML_HEIGHT] = params.height
    numbers[MoonlightNative.ML_FPS] = params.fps
    numbers[MoonlightNative.ML_MAX_FRAME_BYTES] = params.maxFrameBytes
    numbers[MoonlightNative.ML_AUDIO_CHANNELS] = params.audioChannels
    numbers[MoonlightNative.ML_SOUND_BURST_FRAMES] = params.soundBurstFrames
    numbers[MoonlightNative.ML_IS_HDR10] = if (params.hdr10) 1 else 0
    numbers[MoonlightNative.ML_ALLOW_HDR10] = if (params.allowHdr10) 1 else 0
    numbers[MoonlightNative.ML_ENCRYPT_AUDIO] = if (params.encryptAudio) 1 else 0
    numbers[MoonlightNative.ML_RI_KEY_ID] = params.riKeyId
    val handle =
        MoonlightNative.openViewer(
            hostIp = params.hostIp,
            decoderName = params.decoderName,
            aesKey = params.aesKey,
            videoPing = params.videoPing,
            audioPing = params.audioPing,
            numbers = numbers,
        )
    if (handle == 0) return null
    return NativeMoonlightViewer(handle, params.decoderName)
}
