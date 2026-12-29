// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.jni

/**
 * The viewers of PCs' screens: each a bound socket behind a handle, with at most one stream on it.
 * Every call is safe from any thread and for a handle already closed, and does nothing for one.
 */
object ScreenNative {
    init {
        System.loadLibrary("satellite")
    }

    // The slots readViewer fills, in screen_jni.cpp's order.
    const val SLOT_PHASE = 0
    const val SLOT_END_REASON = 1
    const val SLOT_CANNOT_CAPTURE = 2
    const val SLOT_DECODER_RUNNING = 3
    const val SLOT_FRAMES_SHOWN = 4
    const val SLOT_FRAMES_LOST = 5
    const val SLOT_FRAMES_REPAIRED = 6
    const val SLOT_ROUND_TRIP_US = 7
    const val SLOT_LATENCY_US = 8
    const val SLOT_BITS_PER_SECOND = 9
    const val SLOT_DECODER_SPENT = 10
    const val SLOT_BEHIND = 11
    const val SLOT_SHOWN_PER_SECOND = 12
    const val SLOT_CAPTURE_US = 13
    const val SLOT_ENCODE_US = 14
    const val SLOT_HOST_QUEUE_US = 15
    const val SLOT_DECODE_US = 16
    const val SLOT_RENDER_US = 17
    const val SLOT_CLIENT_PIPELINE_US = 18
    const val SLOT_JITTER_US = 19
    const val SLOT_LOSS_PER_MILLION = 20
    const val SLOT_HDR10_ACTIVE = 21
    const val SLOT_OUTPUT_WIDTH = 22
    const val SLOT_OUTPUT_HEIGHT = 23
    const val SLOT_SOUND_PLAYING = 24
    const val SLOT_SOUND_CHANNELS = 25
    const val SLOT_SOUND_WAITING_FRAMES = 26
    const val SLOT_SOUND_WANTED_FRAMES = 27
    const val SLOT_SOUND_BURST_FRAMES = 28
    const val SLOT_SOUND_TIMES_DRY = 29
    const val SLOT_COUNT = 30

    // The numbers openStream takes, in screen_jni.cpp's order.
    // OPEN_IS_HEVC carries codec selector: 0 = H.264, 1 = HEVC, 2 = AV1.
    const val OPEN_REPORT_EVERY_FRAMES = 0
    const val OPEN_MAX_FRAME_BYTES = 1
    const val OPEN_IS_HEVC = 2
    const val OPEN_WIDTH = 3
    const val OPEN_HEIGHT = 4
    const val OPEN_FPS = 5
    const val OPEN_IS_AES = 6
    const val OPEN_SOUND_BURST_FRAMES = 7
    const val OPEN_IS_HDR10 = 8
    const val OPEN_ALLOW_HDR10 = 9
    const val OPEN_AUDIO_CHANNELS = 10
    const val OPEN_MAX_WIDTH = 11
    const val OPEN_MAX_HEIGHT = 12
    const val OPEN_COUNT = 13

    const val CODEC_H264 = 0
    const val CODEC_HEVC = 1
    const val CODEC_AV1 = 2

    const val CURSOR_VISIBLE_SLOT = 0
    const val CURSOR_STANDARD_SHAPE_SLOT = 1
    const val CURSOR_STANDARD_SHAPE_ID_SLOT = 2
    const val CURSOR_SHAPE_GEN_SLOT = 3
    const val CURSOR_X_SLOT = 4
    const val CURSOR_Y_SLOT = 5
    const val CURSOR_HOTSPOT_X_SLOT = 6
    const val CURSOR_HOTSPOT_Y_SLOT = 7
    const val CURSOR_WIDTH_SLOT = 8
    const val CURSOR_HEIGHT_SLOT = 9
    const val CURSOR_RGBA_BYTES_SLOT = 10
    const val CURSOR_UPDATE_SEQ_SLOT = 11
    const val CURSOR_SLOT_COUNT = 12

    // Whether this CPU runs AES-256-GCM in hardware, the only way it is ever run.
    external fun hasHardwareAes(): Boolean

    // 0 when no socket could be bound.
    external fun bindViewer(): Int

    external fun viewerPort(handle: Int): Int

    // The viewer's secret, for the request that names the viewer to the PC and for nothing else: never
    // kept, never logged. Null for a handle already closed, as is the tag.
    external fun viewerSalt(handle: Int): String?

    // What a PC writes on the streams it makes for this viewer.
    external fun viewerTag(handle: Int): String?

    // False for a stream that was made for another viewer, that this viewer was given before, or that
    // finds no memory or thread. Ends the stream before it on the same viewer. `numbers` holds the
    // OPEN_ slots; no frame bytes is a stream of sound alone, and then the decoder and the picture's
    // size say nothing. Joins the old stream's threads: not for the main thread.
    external fun openStream(
        handle: Int,
        hostIp: String,
        hostPort: Int,
        streamId: Long,
        pairingKey: ByteArray,
        streamSalt: ByteArray,
        viewerTag: ByteArray,
        decoderName: String,
        numbers: IntArray,
    ): Boolean

    external fun setSound(
        handle: Int,
        on: Boolean,
    )

    // Switches active audio channel layout (2, 6, or 8) mid-stream without tearing down the media lane.
    external fun setAudioChannels(
        handle: Int,
        channels: Int,
    )

    // Updates live frame pacing mode (0 = lowest latency, 1 = balanced, 2 = smooth) via lock-free mailbox.
    external fun setPicturePacing(
        handle: Int,
        pacingCode: Int,
    )

    // Updates live target FPS via lock-free mailbox so decoder restarts keep the latest frame rate.
    external fun setPictureFrameRate(
        handle: Int,
        fps: Int,
    )

    // Stops the picture thread and frees FrameStore buffers on a kept stream that transitioned to
    // sound-only, keeping audio flowing uninterrupted on the same socket.
    external fun dropPicture(handle: Int)

    // With null, returns once the decoder has let go of the surface, whatever becomes of the stream
    // meanwhile, or after a second: what surfaceDestroyed asks of whoever draws on it. It takes an
    // android.view.Surface or null and nothing else: `core` knows no view types, so
    // ScreenViewer.setSurface is where it is typed.
    external fun setSurface(
        handle: Int,
        surface: Any?,
    )

    // Fills `into` (SLOT_COUNT longs); a time not measured yet reads as -1.
    external fun readViewer(
        handle: Int,
        into: LongArray,
    )

    // Returns true when cursor state changed since `lastUpdateSeq`; skips RGBA copy when
    // `shapeGen == lastShapeGen` so 60 Hz position-only polling performs zero pixel copies.
    external fun readCursor(
        handle: Int,
        lastUpdateSeq: Long,
        lastShapeGen: Int,
        metaInto: LongArray,
        rgbaInto: ByteArray?,
    ): Boolean

    external fun closeViewer(handle: Int)
}
