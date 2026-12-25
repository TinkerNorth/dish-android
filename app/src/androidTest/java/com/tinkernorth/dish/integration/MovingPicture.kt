// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import java.nio.ByteBuffer

private const val WAIT_US = 10_000L
private const val BIT_RATE = 4_000_000
private const val BRIGHT = 220
private const val DARK = 30
private const val NO_COLOR: Byte = -128

/**
 * A bright bar that moves one step to the right with every frame, in H.264 as a PC would send it:
 * one frame in, one frame out, and in front of every keyframe the parameter sets, which say that
 * nothing is reordered.
 */
interface MovingPicture : AutoCloseable {
    class Encoded(
        val bytes: ByteArray,
        val isKeyframe: Boolean,
    )

    // What the last keyframe said of reordering.
    val limits: ReorderLimits?

    fun startAgain()

    // Every frame that is ready once this picture went in; often one, sometimes none. One that does
    // not change is the last one again, as a new frame.
    fun next(changes: Boolean = true): List<Encoded>

    companion object {
        const val WIDTH = 640
        const val HEIGHT = 480
        const val FPS = 60
        const val BAR_WIDTH = 64
        const val STEP = 8
    }
}

fun movingPicture(
    width: Int = MovingPicture.WIDTH,
    height: Int = MovingPicture.HEIGHT,
): MovingPicture = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) WrittenPicture(width, height) else EncodedPicture(width, height)

/** The picture as the platform's own encoder makes it. */
private class EncodedPicture(
    private val width: Int,
    private val height: Int,
) : MovingPicture {
    private val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private var parameterSets = ByteArray(0)
    private var drawn = 0
    private var place = 0

    override var limits: ReorderLimits? = null
        private set
    private val colorless = ByteArray(width * height / 2) { NO_COLOR }

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        format.setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, MovingPicture.FPS)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 3600)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
    }

    override fun startAgain() = encoder.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })

    override fun next(changes: Boolean): List<MovingPicture.Encoded> {
        val input = encoder.dequeueInputBuffer(WAIT_US)
        if (input >= 0) {
            if (changes) place++
            draw(requireNotNull(encoder.getInputBuffer(input)), place)
            encoder.queueInputBuffer(input, 0, width * height * 3 / 2, drawn * 1_000_000L / MovingPicture.FPS, 0)
            drawn++
        }
        return generateSequence(::takeOutput).toList()
    }

    private fun draw(
        into: ByteBuffer,
        n: Int,
    ) {
        val left = n * MovingPicture.STEP % (width - MovingPicture.BAR_WIDTH)
        val row = ByteArray(width) { x -> (if (x in left until left + MovingPicture.BAR_WIDTH) BRIGHT else DARK).toByte() }
        into.clear()
        repeat(height) { into.put(row) }
        into.put(colorless)
    }

    private fun takeOutput(): MovingPicture.Encoded? {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val output = encoder.dequeueOutputBuffer(info, WAIT_US)
            if (output == MediaCodec.INFO_TRY_AGAIN_LATER) return null
            if (output < 0) continue
            val bytes = ByteArray(info.size)
            requireNotNull(encoder.getOutputBuffer(output)).apply { position(info.offset) }.get(bytes)
            encoder.releaseOutputBuffer(output, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                parameterSets = bytes
                continue
            }
            val isKeyframe = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            if (!isKeyframe) return MovingPicture.Encoded(bytes, false)
            val whole = sayingNothingIsReordered(parameterSets + bytes)
            limits = reorderLimitsOf(whole)
            return MovingPicture.Encoded(whole, true)
        }
    }

    override fun close() {
        // Without `stop`, which throws when an emulator's encoder has already failed.
        encoder.release()
    }
}
