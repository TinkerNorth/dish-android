// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The encrypted control-stream packet framing (Wolf control-specs.adoc /
 * control.hpp ControlEncryptedPacket). All little-endian:
 *
 *   [type u16 = 0x0001][len u16][seq u32][GCM tag 16B][ciphertext]
 *
 * `len` = seq(4) + tag(16) + ciphertext. `seq` is monotonically increasing and
 * seeds the AES-GCM IV. The seal is pinned against Wolf's captured session
 * vectors in the unit tests, so any drift is a real interop break.
 *
 * Inbound decryption reuses one [Cipher], [SecretKeySpec], IV buffer and reorder scratch
 * buffer per instance (driven under the session lock on the receive pump) so receiving
 * rumble/LED packets never calls [Cipher.getInstance] per packet.
 */
class MoonlightControlPacket(
    private val gcmKey: ByteArray,
) {
    private val keySpec = SecretKeySpec(gcmKey, "AES")
    private val openCipher: Cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private val openIv = ByteArray(CONTROL_IV_LEN)
    private var openScratch = ByteArray(INITIAL_OPEN_SCRATCH)

    private var sendSeq = 0

    /** Seal [plaintext] into a full encrypted control packet; advances the seq. */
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

    /**
     * Open a received encrypted control packet, returning the decrypted
     * plaintext. Returns null on a short/malformed frame and throws
     * [javax.crypto.AEADBadTagException] on a tampered payload, so a forged
     * packet is dropped, never acted on.
     */
    fun open(packet: ByteArray): ByteArray? {
        if (packet.size < HEADER_LEN + SEQ_LEN + GCM_TAG_LEN) return null
        val type = readU16LE(packet, 0)
        if (type != PACKET_TYPE_ENCRYPTED) return null
        val len = readU16LE(packet, 2)
        if (len < SEQ_LEN + GCM_TAG_LEN || packet.size - HEADER_LEN < len) return null
        val seq = readI32LE(packet, HEADER_LEN)
        val payloadLen = len - SEQ_LEN
        val ctLen = payloadLen - GCM_TAG_LEN
        if (openScratch.size < payloadLen) {
            openScratch = ByteArray(payloadLen)
        }
        // JCA expects ciphertext || tag; Moonlight sends tag || ciphertext after HEADER_LEN + SEQ_LEN.
        val tagOffset = HEADER_LEN + SEQ_LEN
        System.arraycopy(packet, tagOffset + GCM_TAG_LEN, openScratch, 0, ctLen)
        System.arraycopy(packet, tagOffset, openScratch, ctLen, GCM_TAG_LEN)
        openIv.fill(0)
        openIv[0] = (seq and BYTE_MASK).toByte()
        openCipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, openIv))
        val out = ByteArray(ctLen)
        openCipher.doFinal(openScratch, 0, payloadLen, out, 0)
        return out
    }

    companion object {
        private const val HEADER_LEN = 4
        private const val SEQ_LEN = 4
        private const val CONTROL_IV_LEN = 16
        private const val GCM_TAG_BITS = 128
        private const val INITIAL_OPEN_SCRATCH = 256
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
