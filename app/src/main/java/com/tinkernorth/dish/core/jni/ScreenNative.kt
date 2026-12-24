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
    const val SLOT_COUNT = 10

    // The numbers openStream takes, in screen_jni.cpp's order.
    const val OPEN_REPORT_EVERY_FRAMES = 0
    const val OPEN_MAX_FRAME_BYTES = 1
    const val OPEN_IS_HEVC = 2
    const val OPEN_WIDTH = 3
    const val OPEN_HEIGHT = 4
    const val OPEN_FPS = 5
    const val OPEN_COUNT = 6

    // Whether this CPU runs AES-256-GCM in hardware, the only way it is ever run.
    external fun hasHardwareAes(): Boolean

    // 0 when no socket could be bound.
    external fun bindViewer(): Int

    external fun viewerPort(handle: Int): Int

    // Ends the stream before it on the same viewer. `numbers` holds the OPEN_ slots; no frame bytes is
    // a stream of sound alone, and then the decoder and the picture's size say nothing. Joins the old stream's threads: not for
    // the main thread.
    external fun openStream(
        handle: Int,
        hostIp: String,
        hostPort: Int,
        streamId: Long,
        pairingKey: ByteArray,
        streamSalt: ByteArray,
        aes: Boolean,
        decoderName: String,
        numbers: IntArray,
    ): Boolean

    external fun setSound(
        handle: Int,
        on: Boolean,
    )

    // With null, returns once the decoder has let go of the surface, or after 100 ms: what
    // surfaceDestroyed asks of whoever draws on it. It takes an android.view.Surface or null and
    // nothing else: `core` knows no view types, so ScreenViewer.setSurface is where it is typed.
    external fun setSurface(
        handle: Int,
        surface: Any?,
    )

    // Fills `into` (SLOT_COUNT longs); a time not measured yet reads as -1.
    external fun readViewer(
        handle: Int,
        into: LongArray,
    )

    external fun closeViewer(handle: Int)
}
