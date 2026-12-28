// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.view.Surface
import com.tinkernorth.dish.core.jni.ScreenNative
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.model.endReasonOf
import com.tinkernorth.dish.core.net.hexToBytes
import javax.inject.Inject
import javax.inject.Singleton

/** The viewers of the native media lane (app/src/main/cpp/screen_viewer.h). */
@Singleton
class NativeScreenViewers
    @Inject
    constructor() : ScreenViewers {
        override val hasHardwareAes: Boolean by lazy { ScreenNative.hasHardwareAes() }

        override fun bind(): ScreenViewer? = ScreenNative.bindViewer().takeIf { it != 0 }?.let(::NativeScreenViewer)
    }

private class NativeScreenViewer(
    private val handle: Int,
) : ScreenViewer {
    @Volatile
    private var decoderName: String = ""

    override val port: Int = ScreenNative.viewerPort(handle)

    override val tag: String = ScreenNative.viewerTag(handle).orEmpty()

    override fun saltForThePc(): ViewerSalt? = ScreenNative.viewerSalt(handle)?.let(::ViewerSalt)

    override fun open(offer: ViewerOffer): Boolean {
        val stream = offer.stream
        decoderName = offer.decoderName
        return ScreenNative.openStream(
            handle = handle,
            hostIp = offer.hostIp,
            hostPort = stream.port,
            streamId = stream.id,
            pairingKey = offer.pairingKey,
            streamSalt = hexToBytes(stream.saltHex),
            viewerTag = hexToBytes(stream.viewerTag),
            decoderName = offer.decoderName,
            numbers = openingNumbersOf(stream, offer.soundBurstFrames, offer.allowHdr10),
        )
    }

    override fun setSound(on: Boolean) = ScreenNative.setSound(handle, on)

    override fun setPicturePacing(pacingCode: Int) = ScreenNative.setPicturePacing(handle, pacingCode)

    override fun setPictureFrameRate(fps: Int) = ScreenNative.setPictureFrameRate(handle, fps)

    override fun dropPicture() = ScreenNative.dropPicture(handle)

    override fun setSurface(surface: Surface?) = ScreenNative.setSurface(handle, surface)

    override fun status(): ViewerStatus {
        val reading = LongArray(ScreenNative.SLOT_COUNT)
        ScreenNative.readViewer(handle, reading)
        return viewerStatusOf(reading, decoderName)
    }

    override fun readCursorInto(
        into: HardwareCursorState,
        rgbaScratch: ByteArray?,
    ): Boolean {
        val meta = into.metaScratch
        val changed =
            ScreenNative.readCursor(
                handle = handle,
                lastUpdateSeq = into.updateSeq,
                lastShapeGen = into.lastShapeGen,
                metaInto = meta,
                rgbaInto = rgbaScratch,
            )
        if (!changed) return false
        val seq = meta[ScreenNative.CURSOR_UPDATE_SEQ_SLOT]
        if (seq <= 0L) return false
        into.visible = meta[ScreenNative.CURSOR_VISIBLE_SLOT] != 0L
        into.standardShape = meta[ScreenNative.CURSOR_STANDARD_SHAPE_SLOT] != 0L
        into.standardShapeId = meta[ScreenNative.CURSOR_STANDARD_SHAPE_ID_SLOT].toInt()
        into.shapeGen = meta[ScreenNative.CURSOR_SHAPE_GEN_SLOT].toInt()
        into.x = meta[ScreenNative.CURSOR_X_SLOT].toInt()
        into.y = meta[ScreenNative.CURSOR_Y_SLOT].toInt()
        into.hotspotX = meta[ScreenNative.CURSOR_HOTSPOT_X_SLOT].toInt()
        into.hotspotY = meta[ScreenNative.CURSOR_HOTSPOT_Y_SLOT].toInt()
        into.width = meta[ScreenNative.CURSOR_WIDTH_SLOT].toInt()
        into.height = meta[ScreenNative.CURSOR_HEIGHT_SLOT].toInt()
        into.rgbaBytes = meta[ScreenNative.CURSOR_RGBA_BYTES_SLOT].toInt()
        into.updateSeq = seq
        into.rgba = rgbaScratch
        into.lastShapeGen = if (!into.standardShape && into.rgbaBytes > 0) into.shapeGen else -1
        return true
    }

    override fun close() = ScreenNative.closeViewer(handle)
}

internal fun openingNumbersOf(
    stream: ScreenStream,
    soundBurstFrames: Int,
    allowHdr10: Boolean = false,
): IntArray {
    val numbers = IntArray(ScreenNative.OPEN_COUNT)
    numbers[ScreenNative.OPEN_REPORT_EVERY_FRAMES] = stream.reportEveryFrames
    numbers[ScreenNative.OPEN_IS_AES] = if (stream.cipher == MediaCipher.AES_256_GCM) 1 else 0
    numbers[ScreenNative.OPEN_SOUND_BURST_FRAMES] = soundBurstFrames
    numbers[ScreenNative.OPEN_AUDIO_CHANNELS] = stream.audioChannels
    val video = stream.video ?: return numbers
    numbers[ScreenNative.OPEN_MAX_FRAME_BYTES] = stream.maxFrameBytes
    numbers[ScreenNative.OPEN_IS_HEVC] =
        when (video.codec) {
            VideoCodec.AV1 -> ScreenNative.CODEC_AV1
            VideoCodec.HEVC -> ScreenNative.CODEC_HEVC
            VideoCodec.H264 -> ScreenNative.CODEC_H264
        }
    numbers[ScreenNative.OPEN_WIDTH] = video.width
    numbers[ScreenNative.OPEN_HEIGHT] = video.height
    numbers[ScreenNative.OPEN_FPS] = video.fps
    numbers[ScreenNative.OPEN_IS_HDR10] = if (video.isHdr10) 1 else 0
    numbers[ScreenNative.OPEN_ALLOW_HDR10] = if (allowHdr10) 1 else 0
    return numbers
}

// What the native side read off its counters. The decoder is named only while it runs.
internal fun viewerStatusOf(
    reading: LongArray,
    decoderName: String,
): ViewerStatus {
    val phase = ViewerPhase.entries[reading[ScreenNative.SLOT_PHASE].toInt()]
    return ViewerStatus(
        phase = phase,
        endReason = if (phase == ViewerPhase.ENDED) endReasonOf(reading[ScreenNative.SLOT_END_REASON].toInt()) else null,
        hostHidesItsScreen = reading[ScreenNative.SLOT_CANNOT_CAPTURE] != 0L,
        decoderName = decoderName.takeIf { reading[ScreenNative.SLOT_DECODER_RUNNING] != 0L },
        decoderSpent = reading[ScreenNative.SLOT_DECODER_SPENT] != 0L,
        isBehind = reading[ScreenNative.SLOT_BEHIND] != 0L,
        hdr10Active = reading[ScreenNative.SLOT_HDR10_ACTIVE] != 0L,
        outputWidth = reading[ScreenNative.SLOT_OUTPUT_WIDTH].toInt().coerceAtLeast(0),
        outputHeight = reading[ScreenNative.SLOT_OUTPUT_HEIGHT].toInt().coerceAtLeast(0),
        numbers =
            ViewerNumbers(
                framesShown = reading[ScreenNative.SLOT_FRAMES_SHOWN],
                framesLost = reading[ScreenNative.SLOT_FRAMES_LOST],
                framesRepaired = reading[ScreenNative.SLOT_FRAMES_REPAIRED],
                roundTripUs = measured(reading[ScreenNative.SLOT_ROUND_TRIP_US]),
                latencyUs = measured(reading[ScreenNative.SLOT_LATENCY_US]),
                bitsPerSecond = reading[ScreenNative.SLOT_BITS_PER_SECOND],
                shownPerSecond = reading[ScreenNative.SLOT_SHOWN_PER_SECOND],
                captureUs = reading[ScreenNative.SLOT_CAPTURE_US],
                encodeUs = reading[ScreenNative.SLOT_ENCODE_US],
                hostQueueUs = reading[ScreenNative.SLOT_HOST_QUEUE_US],
                decodeUs = reading[ScreenNative.SLOT_DECODE_US],
                renderUs = reading[ScreenNative.SLOT_RENDER_US],
                clientPipelineUs = reading[ScreenNative.SLOT_CLIENT_PIPELINE_US],
                jitterUs = reading[ScreenNative.SLOT_JITTER_US],
                lossPerMillion = measured(reading[ScreenNative.SLOT_LOSS_PER_MILLION]),
                soundPlaying = reading.size > ScreenNative.SLOT_SOUND_PLAYING && reading[ScreenNative.SLOT_SOUND_PLAYING] != 0L,
                soundChannels =
                    if (reading.size > ScreenNative.SLOT_SOUND_CHANNELS) {
                        reading[ScreenNative.SLOT_SOUND_CHANNELS].toInt().coerceAtLeast(0)
                    } else {
                        0
                    },
                soundWaitingFrames =
                    if (reading.size > ScreenNative.SLOT_SOUND_WAITING_FRAMES) {
                        reading[ScreenNative.SLOT_SOUND_WAITING_FRAMES].toInt().coerceAtLeast(0)
                    } else {
                        0
                    },
                soundWantedFrames =
                    if (reading.size > ScreenNative.SLOT_SOUND_WANTED_FRAMES) {
                        reading[ScreenNative.SLOT_SOUND_WANTED_FRAMES].toInt().coerceAtLeast(0)
                    } else {
                        0
                    },
                soundBurstFrames =
                    if (reading.size > ScreenNative.SLOT_SOUND_BURST_FRAMES) {
                        reading[ScreenNative.SLOT_SOUND_BURST_FRAMES].toInt().coerceAtLeast(0)
                    } else {
                        0
                    },
                soundTimesDry =
                    if (reading.size > ScreenNative.SLOT_SOUND_TIMES_DRY) {
                        reading[ScreenNative.SLOT_SOUND_TIMES_DRY].toInt().coerceAtLeast(0)
                    } else {
                        0
                    },
            ),
    )
}

private fun measured(us: Long): Long? = us.takeIf { it >= 0 }
