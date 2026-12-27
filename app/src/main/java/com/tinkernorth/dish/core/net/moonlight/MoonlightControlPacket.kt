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
 * Encrypted control-stream packet framing (`[type u16 = 0x0001][len u16][seq u32][tag 16B][ct]`).
 * Uses native pre-expanded AES-128-GCM ([MoonlightNative]) when available on Android and falls
 * back to reused JCA [Cipher] on host JVM tests.
 */
class MoonlightControlPacket(
    private val gcmKey: ByteArray,
    private val useV2Iv: Boolean = false,
) : AutoCloseable {
    private val nativeHandle: Int =
        if (MoonlightNative.isLoaded() && gcmKey.size == AES128_KEY_BYTES) {
            MoonlightNative.createCipher(gcmKey)
        } else {
            0
        }

    private val keySpec = SecretKeySpec(gcmKey, "AES")
    private val openCipher: Cipher? = if (nativeHandle == 0) Cipher.getInstance("AES/GCM/NoPadding") else null
    private val openIv = ByteArray(if (useV2Iv) CONTROL_IV_V2_LEN else CONTROL_IV_LEN)
    private var openScratch = ByteArray(INITIAL_OPEN_SCRATCH)

    private var sendSeq = 0

    fun seal(plaintext: ByteArray): ByteArray {
        val seq = sendSeq
        sendSeq += 1
        return sealWithSeq(seq, plaintext)
    }

    fun sealWithSeq(
        seq: Int,
        plaintext: ByteArray,
    ): ByteArray {
        val tagThenCt = controlSeal(gcmKey, seq, plaintext)
        val len = SEQ_LEN + tagThenCt.size
        val buf = ByteBuffer.allocate(HEADER_LEN + len).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(PACKET_TYPE_ENCRYPTED.toShort())
        buf.putShort(len.toShort())
        buf.putInt(seq)
        buf.put(tagThenCt)
        return buf.array()
    }

    fun open(packet: ByteArray): ByteArray? {
        val len = validEncryptedPayloadLen(packet) ?: return null
        val seq = readI32LE(packet, HEADER_LEN)
        val payloadLen = len - SEQ_LEN
        val ctLen = payloadLen - GCM_TAG_LEN
        if (openScratch.size < payloadLen) {
            openScratch = ByteArray(payloadLen)
        }
        val tagOffset = HEADER_LEN + SEQ_LEN
        System.arraycopy(packet, tagOffset + GCM_TAG_LEN, openScratch, 0, ctLen)
        System.arraycopy(packet, tagOffset, openScratch, ctLen, GCM_TAG_LEN)
        return decryptScratch(seq, payloadLen, ctLen)
    }

    private fun validEncryptedPayloadLen(packet: ByteArray): Int? {
        if (packet.size < HEADER_LEN + SEQ_LEN + GCM_TAG_LEN) return null
        if (readU16LE(packet, 0) != PACKET_TYPE_ENCRYPTED) return null
        val len = readU16LE(packet, 2)
        return if (len >= SEQ_LEN + GCM_TAG_LEN && packet.size - HEADER_LEN >= len) len else null
    }

    private fun decryptScratch(
        seq: Int,
        payloadLen: Int,
        ctLen: Int,
    ): ByteArray {
        val out = ByteArray(ctLen)
        if (nativeHandle != 0 && ctLen <= NATIVE_MAX_PLAIN) {
            val n =
                MoonlightNative.openControlGcm(
                    handle = nativeHandle,
                    seq = seq.toLong() and 0xFFFF_FFFFL,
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
        openIv.fill(0)
        if (useV2Iv) {
            openIv[0] = (seq and BYTE_MASK).toByte()
            openIv[1] = ((seq ushr 8) and BYTE_MASK).toByte()
            openIv[2] = ((seq ushr 16) and BYTE_MASK).toByte()
            openIv[3] = ((seq ushr 24) and BYTE_MASK).toByte()
            openIv[4] = 'H'.code.toByte()
        } else {
            openIv[0] = (seq and BYTE_MASK).toByte()
        }
        jca.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, openIv))
        jca.doFinal(openScratch, 0, payloadLen, out, 0)
        return out
    }

    override fun close() {
        if (nativeHandle != 0) MoonlightNative.destroyCipher(nativeHandle)
    }

    companion object {
        private const val AES128_KEY_BYTES = 16
        private const val HEADER_LEN = 4
        private const val SEQ_LEN = 4
        private const val CONTROL_IV_LEN = 16
        private const val CONTROL_IV_V2_LEN = 12
        private const val GCM_TAG_BITS = 128
        private const val INITIAL_OPEN_SCRATCH = 256
        private const val NATIVE_MAX_PLAIN = 2048
        private const val BYTE_MASK = 0xFF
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
