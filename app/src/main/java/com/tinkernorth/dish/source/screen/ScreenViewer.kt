// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.view.Surface
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.ViewerSalt

enum class ViewerPhase {
    // Open, and nothing has arrived yet.
    OPENING,
    STREAMING,

    // Nothing arrived for a second.
    STALLED,

    // Nothing arrived for five: only the PC's own state can say more.
    SILENT,

    // The PC ended the stream.
    ENDED,
}

/** The viewer's own counters, each read on its own: an instant's numbers, not a snapshot. */
data class ViewerNumbers(
    val framesShown: Long = 0,
    val framesLost: Long = 0,
    // Frames that parity or a repair made whole.
    val framesRepaired: Long = 0,
    // The latest round trip, and from the PC capturing a picture to it being shown; null until measured.
    val roundTripUs: Long? = null,
    val latencyUs: Long? = null,
    val bitsPerSecond: Long = 0,
    // Pictures shown in the last second.
    val shownPerSecond: Long = 0,
    // Additive Protocol 6 per-stage timings in microseconds (0 = unmeasured/legacy).
    val captureUs: Long = 0,
    val encodeUs: Long = 0,
    val hostQueueUs: Long = 0,
    val decodeUs: Long = 0,
    val renderUs: Long = 0,
    val clientPipelineUs: Long = 0,
    val jitterUs: Long = 0,
    // Packet loss in parts per million over the last second; null until measured.
    val lossPerMillion: Long? = null,
    // Lock-free local audio output health counters (48 kHz frames).
    val soundPlaying: Boolean = false,
    val soundChannels: Int = 0,
    val soundWaitingFrames: Int = 0,
    val soundWantedFrames: Int = 0,
    val soundBurstFrames: Int = 0,
    val soundTimesDry: Int = 0,
)

data class ViewerStatus(
    val phase: ViewerPhase,
    // Set once the PC ended the stream.
    val endReason: EndReason? = null,
    // The PC is showing a screen that cannot be captured: a lock screen or a secure desktop.
    val hostHidesItsScreen: Boolean = false,
    val decoderName: String? = null,
    // No way of starting the decoder showed a picture: this stream will show none.
    val decoderSpent: Boolean = false,
    // The decoder is slower than the stream, and the PC sends fewer pictures for it.
    val isBehind: Boolean = false,
    val numbers: ViewerNumbers = ViewerNumbers(),
    // True when the most recent completed video frame carried VIDEO_FLAG_HDR10.
    val hdr10Active: Boolean = false,
    // Live decoded output dimensions reported by MediaCodec onFormat (0 until reported).
    val outputWidth: Int = 0,
    val outputHeight: Int = 0,
)

class HardwareCursorState {
    var visible: Boolean = false
    var standardShape: Boolean = false
    var standardShapeId: Int = 0
    var shapeGen: Int = 0
    var x: Int = 0
    var y: Int = 0
    var hotspotX: Int = 0
    var hotspotY: Int = 0
    var width: Int = 0
    var height: Int = 0
    var rgbaBytes: Int = 0
    var updateSeq: Long = 0
    var rgba: ByteArray? = null
    internal var lastShapeGen: Int = -1
    internal val metaScratch: LongArray = LongArray(CURSOR_META_SLOTS)

    fun reset() {
        visible = false
        standardShape = false
        standardShapeId = 0
        shapeGen = 0
        x = 0
        y = 0
        hotspotX = 0
        hotspotY = 0
        width = 0
        height = 0
        rgbaBytes = 0
        updateSeq = 0L
        rgba = null
        lastShapeGen = -1
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HardwareCursorState) return false
        return visible == other.visible &&
            standardShape == other.standardShape &&
            standardShapeId == other.standardShapeId &&
            shapeGen == other.shapeGen &&
            x == other.x &&
            y == other.y &&
            updateSeq == other.updateSeq
    }

    override fun hashCode(): Int = updateSeq.hashCode()

    private companion object {
        const val CURSOR_META_SLOTS = 12
    }
}

/** Everything a stream opens with. */
class ViewerOffer(
    val hostIp: String,
    val pairingKey: ByteArray,
    val stream: ScreenStream,
    // The hardware decoder of the stream's codec; empty for a stream that carries only sound.
    val decoderName: String,
    // What the sound device's fast path takes at once, 0 when the system does not say.
    val soundBurstFrames: Int = 0,
    // True when both this device's display and hardware decoder support 10-bit PQ HDR10.
    val allowHdr10: Boolean = false,
    // Adaptive Playback decoder ceiling (RES-8); 0 defaults to stream initial dimensions.
    val maxDecoderWidth: Int = 0,
    val maxDecoderHeight: Int = 0,
)

/**
 * The native end of the media lane: one bound socket, and at most one stream on it at a time. The
 * socket outlives a stream, because the PC sends a replacement to the port the viewer first named.
 */
interface ScreenViewer {
    val port: Int

    // What a PC writes on the streams it makes for this viewer.
    val tag: String

    // For the request that names this viewer to the PC, and for nothing else. Null once closed.
    fun saltForThePc(): ViewerSalt?

    // False when the native side could not or may not open it: a decoder that is gone, memory that is
    // not there, a stream made for another viewer or opened before.
    fun open(offer: ViewerOffer): Boolean

    fun setSound(on: Boolean)

    // Switches active audio channel layout (2, 6, or 8) mid-stream without restarting the stream.
    fun setAudioChannels(channels: Int) = Unit

    // Updates live picture pacing (0..2) and/or target FPS (> 0) without recreating the viewer.
    fun configurePicture(
        pacingCode: Int = -1,
        fps: Int = -1,
    ) = Unit

    // Releases video buffers and stops the picture thread when a kept stream drops its picture
    // while continuing sound-only playback.
    fun dropPicture() = Unit

    // Null takes the picture off the screen; the stream lives on without one.
    fun setSurface(surface: Surface?)

    fun status(): ViewerStatus

    fun readCursorInto(
        into: HardwareCursorState,
        rgbaScratch: ByteArray? = null,
    ): Boolean = false

    fun close()
}

fun ScreenViewer.setPicturePacing(pacingCode: Int) = configurePicture(pacingCode = pacingCode)

fun ScreenViewer.setPictureFrameRate(fps: Int) = configurePicture(fps = fps)

fun ScreenViewer.readCursor(rgbaScratch: ByteArray? = null): HardwareCursorState? {
    val state = HardwareCursorState()
    return if (readCursorInto(state, rgbaScratch)) state else null
}

interface ScreenViewers {
    // Whether this CPU runs AES-256-GCM in hardware, which is when it may be offered.
    val hasHardwareAes: Boolean

    // Null when no socket could be bound.
    fun bind(): ScreenViewer?
}
