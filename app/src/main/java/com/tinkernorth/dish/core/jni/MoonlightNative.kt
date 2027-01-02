// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.jni

/**
 * Native bridge for clean-room GameStream / Sunshine / Apollo / Wolf cryptography and RTP video +
 * audio playback. Keeps control AES-128-GCM sealing/opening lock-free with pre-expanded round keys
 * and routes RTP video/audio straight into MediaCodec + AAudio.
 */
object MoonlightNative {
    @Volatile
    private var loaded: Boolean = false

    init {
        loaded = tryLoadLibrary()
    }

    private fun tryLoadLibrary(): Boolean =
        try {
            System.loadLibrary("satellite")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }

    fun isLoaded(): Boolean = loaded

    const val ML_VIDEO_PORT = 0
    const val ML_AUDIO_PORT = 1
    const val ML_CODEC = 2
    const val ML_WIDTH = 3
    const val ML_HEIGHT = 4
    const val ML_FPS = 5
    const val ML_MAX_FRAME_BYTES = 6
    const val ML_AUDIO_CHANNELS = 7
    const val ML_SOUND_BURST_FRAMES = 8
    const val ML_IS_HDR10 = 9
    const val ML_ALLOW_HDR10 = 10
    const val ML_ENCRYPT_AUDIO = 11
    const val ML_RI_KEY_ID = 12
    const val ML_OPEN_COUNT = 13

    const val ML_PHASE = 0
    const val ML_DECODER_RUNNING = 1
    const val ML_DECODER_SPENT = 2
    const val ML_BEHIND = 3
    const val ML_FRAMES_SHOWN = 4
    const val ML_FRAMES_LOST = 5
    const val ML_FRAMES_REPAIRED = 6
    const val ML_BITS_PER_SECOND = 7
    const val ML_SHOWN_PER_SECOND = 8
    const val ML_DECODE_US = 9
    const val ML_RENDER_US = 10
    const val ML_HDR10_ACTIVE = 11
    const val ML_OUTPUT_WIDTH = 12
    const val ML_OUTPUT_HEIGHT = 13
    const val ML_READING_COUNT = 14

    const val ML_LOSS_HAS = 0
    const val ML_LOSS_NEEDS_IDR = 1
    const val ML_LOSS_START_FRAME = 2
    const val ML_LOSS_END_FRAME = 3
    const val ML_LOSS_LAST_COMPLETE = 4
    const val ML_LOSS_COUNT = 5

    external fun createCipher(aesKey: ByteArray): Int

    external fun destroyCipher(handle: Int)

    external fun openControlSocket(
        addrBytes: ByteArray,
        scopeId: Int,
        port: Int,
    ): Int

    external fun sendControlSocket(
        handle: Int,
        datagram: ByteArray,
        length: Int,
    ): Int

    external fun receiveControlSocket(
        handle: Int,
        dst: ByteArray,
        maxLen: Int,
        timeoutMs: Int,
    ): Int

    external fun wakeControlSocket(handle: Int)

    external fun closeControlSocket(handle: Int)

    external fun sealControlGcm(
        handle: Int,
        seq: Long,
        v2Iv: Boolean,
        plain: ByteArray,
        plainLen: Int,
        outBuf: ByteArray,
        outOffset: Int,
    ): Int

    external fun openControlGcm(
        handle: Int,
        seq: Long,
        v2Iv: Boolean,
        cipherAndTag: ByteArray,
        offset: Int,
        totalLen: Int,
        plainOut: ByteArray,
    ): Int

    external fun openViewer(
        hostIp: String,
        decoderName: String,
        aesKey: ByteArray,
        videoPing: ByteArray?,
        audioPing: ByteArray?,
        numbers: IntArray,
    ): Int

    external fun setSurface(
        handle: Int,
        surface: Any?,
    )

    external fun setSound(
        handle: Int,
        on: Boolean,
    )

    external fun setPicturePacing(
        handle: Int,
        pacingCode: Int,
    )

    external fun setHdrMode(
        handle: Int,
        enabled: Boolean,
        hdrStaticInfo25: ByteArray?,
    )

    external fun readViewer(
        handle: Int,
        into: LongArray,
    )

    external fun pollLossFeedback(
        handle: Int,
        into: LongArray,
    )

    external fun closeViewer(handle: Int)
}
