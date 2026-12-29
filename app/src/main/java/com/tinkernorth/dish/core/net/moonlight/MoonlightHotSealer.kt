// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.core.jni.MoonlightNative
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Hot-path sealer for the Moonlight control stream. On Android devices, delegates AES-128-GCM to
 * the pre-expanded native C++ context ([MoonlightNative]), eliminating per-packet JCA
 * `GCMParameterSpec` / `Cipher.init` allocations and stalls. On host JVM tests without the native
 * library, falls back transparently to a reused JCA [Cipher].
 *
 * Supports both legacy 16-byte GameStream IV (`[seq & 0xFF, 0..0]`) and Sunshine/Apollo/Wolf
 * `SS_ENC_CONTROL_V2` 12-byte IV (`[seq LE u32]['C'][0..0]`).
 */
class MoonlightHotSealer(
    gcmKey: ByteArray,
    private val useV2Iv: Boolean = false,
) : AutoCloseable {
    private val nativeHandle: Int =
        if (MoonlightNative.isLoaded() && gcmKey.size == AES128_KEY_BYTES) {
            MoonlightNative.createCipher(gcmKey)
        } else {
            0
        }

    private val keySpec = SecretKeySpec(gcmKey, "AES")
    private val cipher: Cipher? = if (nativeHandle == 0) Cipher.getInstance("AES/GCM/NoPadding") else null
    private val openCipher: Cipher? = if (nativeHandle == 0) Cipher.getInstance("AES/GCM/NoPadding") else null

    private val plaintext = ByteBuffer.allocate(HOT_PLAINTEXT_CAPACITY).order(ByteOrder.LITTLE_ENDIAN)
    private val plaintextWriter = ControllerMultiWriter(plaintext)
    private val cipherOut = ByteArray(HOT_PLAINTEXT_CAPACITY + GCM_TAG_LEN)
    private val iv = ByteArray(if (useV2Iv) GCM_IV_V2_LEN else GCM_IV_LEGACY_LEN)
    private val openIv = ByteArray(if (useV2Iv) GCM_IV_V2_LEN else GCM_IV_LEGACY_LEN)
    private var openScratch = ByteArray(INITIAL_OPEN_SCRATCH)
    private val framed =
        ByteBuffer
            .allocate(FRAME_HEADER_LEN + SEQ_LEN + HOT_PLAINTEXT_CAPACITY + GCM_TAG_LEN)
            .order(ByteOrder.LITTLE_ENDIAN)

    private var seq = 0

    val nextSeq: Int get() = seq

    fun sealControllerMulti(
        controllerNumber: Int,
        activeMask: Int,
        buttons: Int,
        leftTrigger: Int,
        rightTrigger: Int,
        leftStickX: Int,
        leftStickY: Int,
        rightStickX: Int,
        rightStickY: Int,
    ): ByteArray {
        plaintextWriter.encode(
            controllerNumber,
            activeMask,
            buttons,
            leftTrigger,
            rightTrigger,
            leftStickX,
            leftStickY,
            rightStickX,
            rightStickY,
        )
        return sealPlaintextScratch()
    }

    fun sealMouseMoveRel(
        deltaX: Int,
        deltaY: Int,
    ): ByteArray {
        writeMouseMoveRel(plaintext, deltaX, deltaY)
        return sealPlaintextScratch()
    }

    fun sealMouseMoveAbs(
        x: Int,
        y: Int,
        referenceWidth: Int,
        referenceHeight: Int,
    ): ByteArray {
        writeMouseMoveAbs(plaintext, x, y, referenceWidth, referenceHeight)
        return sealPlaintextScratch()
    }

    fun sealMouseButton(
        down: Boolean,
        button: Int,
    ): ByteArray {
        writeMouseButton(plaintext, down, button)
        return sealPlaintextScratch()
    }

    fun sealMouseScroll(amount: Int): ByteArray {
        writeMouseScroll(plaintext, amount)
        return sealPlaintextScratch()
    }

    fun sealMouseHScroll(amount: Int): ByteArray {
        writeMouseHScroll(plaintext, amount)
        return sealPlaintextScratch()
    }

    fun sealKeyEvent(
        down: Boolean,
        virtualKeyCode: Int,
        modifiers: Int,
        flags: Int = 0,
    ): ByteArray {
        writeKeyEvent(plaintext, down, virtualKeyCode, modifiers, flags)
        return sealPlaintextScratch()
    }

    fun sealControllerTouch(
        controllerNumber: Int,
        eventType: Int,
        pointerId: Int,
        x: Float,
        y: Float,
        pressure: Float,
    ): ByteArray {
        writeControllerTouch(plaintext, controllerNumber, eventType, pointerId, x, y, pressure)
        return sealPlaintextScratch()
    }

    fun sealControllerMotion(
        controllerNumber: Int,
        motionType: Int,
        x: Float,
        y: Float,
        z: Float,
    ): ByteArray {
        writeControllerMotion(plaintext, controllerNumber, motionType, x, y, z)
        return sealPlaintextScratch()
    }

    fun sealTouchEvent(
        eventType: Int,
        pointerId: Int,
        x: Float,
        y: Float,
        pressureOrDistance: Float,
    ): ByteArray {
        writeTouchEvent(plaintext, eventType, pointerId, x, y, pressureOrDistance)
        return sealPlaintextScratch()
    }

    fun sealPenEvent(
        eventType: Int,
        toolType: Int,
        penButtons: Int,
        x: Float,
        y: Float,
        pressureOrDistance: Float,
    ): ByteArray {
        writePenEvent(plaintext, eventType, toolType, penButtons, x, y, pressureOrDistance)
        return sealPlaintextScratch()
    }

    fun seal(plaintextBytes: ByteArray): ByteArray {
        val currentSeq = seq
        val packet = sealWithSeq(currentSeq, plaintextBytes)
        if (packet.isNotEmpty()) seq = currentSeq + 1
        return packet
    }

    internal fun sealWithSeq(
        currentSeq: Int,
        plaintextBytes: ByteArray,
    ): ByteArray {
        val written =
            if (nativeHandle != 0 && plaintextBytes.size <= NATIVE_MAX_PLAIN) {
                val scratch = ByteArray(plaintextBytes.size + GCM_TAG_LEN)
                val n =
                    MoonlightNative.sealControlGcm(
                        handle = nativeHandle,
                        seq = currentSeq.toLong() and 0xFFFF_FFFFL,
                        v2Iv = useV2Iv,
                        plain = plaintextBytes,
                        plainLen = plaintextBytes.size,
                        outBuf = scratch,
                        outOffset = 0,
                    )
                if (n >= GCM_TAG_LEN) return frameTagFirst(currentSeq, scratch, n)
                sealJvm(currentSeq, plaintextBytes, plaintextBytes.size)
            } else {
                sealJvm(currentSeq, plaintextBytes, plaintextBytes.size)
            }
        return if (written.size < GCM_TAG_LEN) EMPTY_BYTES else frameTagFirst(currentSeq, written, written.size)
    }

    fun open(packet: ByteArray): ByteArray? {
        val len = validEncryptedPayloadLen(packet) ?: return null
        val packetSeq = readI32LE(packet, FRAME_HEADER_LEN)
        val payloadLen = len - SEQ_LEN
        val ctLen = payloadLen - GCM_TAG_LEN
        if (openScratch.size < payloadLen) openScratch = ByteArray(payloadLen)
        val tagOffset = FRAME_HEADER_LEN + SEQ_LEN
        System.arraycopy(packet, tagOffset + GCM_TAG_LEN, openScratch, 0, ctLen)
        System.arraycopy(packet, tagOffset, openScratch, ctLen, GCM_TAG_LEN)
        return decryptOpenScratch(packetSeq, payloadLen, ctLen)
    }

    private fun validEncryptedPayloadLen(packet: ByteArray): Int? {
        if (packet.size < FRAME_HEADER_LEN + SEQ_LEN + GCM_TAG_LEN) return null
        if (readU16LE(packet, 0) != PACKET_TYPE_ENCRYPTED) return null
        val len = readU16LE(packet, 2)
        return if (len >= SEQ_LEN + GCM_TAG_LEN && packet.size - FRAME_HEADER_LEN >= len) len else null
    }

    private fun decryptOpenScratch(
        packetSeq: Int,
        payloadLen: Int,
        ctLen: Int,
    ): ByteArray {
        val out = ByteArray(ctLen)
        if (nativeHandle != 0 && ctLen <= NATIVE_MAX_PLAIN) {
            val n =
                MoonlightNative.openControlGcm(
                    handle = nativeHandle,
                    seq = packetSeq.toLong() and 0xFFFF_FFFFL,
                    v2Iv = useV2Iv,
                    cipherAndTag = openScratch,
                    offset = 0,
                    totalLen = payloadLen,
                    plainOut = out,
                )
            if (n < 0) throw AEADBadTagException("Tag mismatch")
            return out
        }
        val jca = openCipher ?: Cipher.getInstance("AES/GCM/NoPadding")
        fillControlIv(openIv, packetSeq, directionByte = 'H'.code.toByte())
        jca.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, openIv))
        jca.doFinal(openScratch, 0, payloadLen, out, 0)
        return out
    }

    override fun close() {
        if (nativeHandle != 0) MoonlightNative.destroyCipher(nativeHandle)
    }

    private fun sealPlaintextScratch(): ByteArray {
        val currentSeq = seq
        val plainLen = plaintext.limit()
        val written =
            if (nativeHandle != 0) {
                MoonlightNative.sealControlGcm(
                    handle = nativeHandle,
                    seq = currentSeq.toLong() and 0xFFFF_FFFFL,
                    v2Iv = useV2Iv,
                    plain = plaintext.array(),
                    plainLen = plainLen,
                    outBuf = cipherOut,
                    outOffset = 0,
                )
            } else {
                val jca = cipher ?: Cipher.getInstance("AES/GCM/NoPadding")
                initJvmCipher(jca, currentSeq)
                jca.doFinal(plaintext.array(), 0, plainLen, cipherOut, 0)
            }
        return finishScratchSeal(currentSeq, written)
    }

    // Validated commit helper so any native/cipher error (< GCM_TAG_LEN) neither throws
    // IndexOutOfBoundsException nor burns the monotonically increasing control sequence.
    internal fun finishScratchSeal(
        currentSeq: Int,
        written: Int,
    ): ByteArray {
        if (written < GCM_TAG_LEN || written > cipherOut.size) return EMPTY_BYTES
        seq = currentSeq + 1
        return frameScratchTagFirst(currentSeq, written)
    }

    private fun sealJvm(
        currentSeq: Int,
        input: ByteArray,
        len: Int,
    ): ByteArray {
        val jca = cipher ?: Cipher.getInstance("AES/GCM/NoPadding")
        initJvmCipher(jca, currentSeq)
        return jca.doFinal(input, 0, len)
    }

    private fun frameScratchTagFirst(
        currentSeq: Int,
        written: Int,
    ): ByteArray {
        val ctLen = written - GCM_TAG_LEN
        val len = SEQ_LEN + written
        framed.clear()
        framed.putShort(PACKET_TYPE_ENCRYPTED.toShort())
        framed.putShort(len.toShort())
        framed.putInt(currentSeq)
        framed.put(cipherOut, ctLen, GCM_TAG_LEN)
        framed.put(cipherOut, 0, ctLen)
        framed.flip()
        val out = ByteArray(framed.remaining())
        framed.get(out)
        return out
    }

    private fun frameTagFirst(
        currentSeq: Int,
        ctThenTag: ByteArray,
        written: Int,
    ): ByteArray {
        val ctLen = written - GCM_TAG_LEN
        val len = SEQ_LEN + written
        val out = ByteBuffer.allocate(FRAME_HEADER_LEN + len).order(ByteOrder.LITTLE_ENDIAN)
        out.putShort(PACKET_TYPE_ENCRYPTED.toShort())
        out.putShort(len.toShort())
        out.putInt(currentSeq)
        out.put(ctThenTag, ctLen, GCM_TAG_LEN)
        out.put(ctThenTag, 0, ctLen)
        return out.array()
    }

    private fun initJvmCipher(
        jca: Cipher,
        currentSeq: Int,
    ) {
        fillControlIv(iv, currentSeq, directionByte = 'C'.code.toByte())
        jca.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
    }

    private fun fillControlIv(
        target: ByteArray,
        currentSeq: Int,
        directionByte: Byte,
    ) {
        target.fill(0)
        if (useV2Iv) {
            target[0] = (currentSeq and 0xFF).toByte()
            target[1] = ((currentSeq ushr 8) and 0xFF).toByte()
            target[2] = ((currentSeq ushr 16) and 0xFF).toByte()
            target[3] = ((currentSeq ushr 24) and 0xFF).toByte()
            target[4] = directionByte
        } else {
            target[0] = (currentSeq and 0xFF).toByte()
        }
    }

    private companion object {
        const val AES128_KEY_BYTES = 16
        const val GCM_IV_LEGACY_LEN = 16
        const val GCM_IV_V2_LEN = 12
        const val GCM_TAG_BITS = 128
        const val FRAME_HEADER_LEN = 4
        const val SEQ_LEN = 4
        const val HOT_PLAINTEXT_CAPACITY = 64
        const val INITIAL_OPEN_SCRATCH = 256
        const val NATIVE_MAX_PLAIN = 2048
        val EMPTY_BYTES = ByteArray(0)
    }
}

private fun readU16LE(
    bytes: ByteArray,
    offset: Int,
): Int = (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

private fun readI32LE(
    bytes: ByteArray,
    offset: Int,
): Int =
    (bytes[offset].toInt() and 0xFF) or
        ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
        ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
        ((bytes[offset + 3].toInt() and 0xFF) shl 24)
