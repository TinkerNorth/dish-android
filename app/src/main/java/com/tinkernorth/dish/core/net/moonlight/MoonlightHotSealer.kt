// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net.moonlight

import com.tinkernorth.dish.core.jni.MoonlightNative
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
 * Outbound sealing writes straight into preallocated [framedBuffer] with zero per-packet heap
 * allocations (serialized under `MoonlightTurnQueue`'s `taken` token). Inbound [open] uses its own
 * independent scratch/IV/cipher buffers so decryption runs strictly outside `taken` without racing
 * outbound sealing. [close] is idempotent, waits out any in-flight [open], zeroes every scratch
 * buffer, and destroys the native cipher context once.
 */
class MoonlightHotSealer
    internal constructor(
        gcmKey: ByteArray,
        private val useV2Iv: Boolean,
        private val aeadOverride: ControlAead?,
    ) : AutoCloseable {
        /** Internal zero-allocation AEAD seam matching [MoonlightNative.sealControlGcm] for allocation-law tests. */
        internal fun interface ControlAead {
            fun sealGcm(
                seq: Int,
                v2Iv: Boolean,
                plain: ByteArray,
                plainLen: Int,
                outBuf: ByteArray,
            ): Int
        }

        constructor(
            gcmKey: ByteArray,
            useV2Iv: Boolean = false,
        ) : this(gcmKey = gcmKey, useV2Iv = useV2Iv, aeadOverride = null)

        internal val hasValidKey: Boolean = aeadOverride != null || gcmKey.size == AES128_KEY_BYTES

        private val nativeHandle =
            AtomicInteger(
                if (aeadOverride == null && MoonlightNative.isLoaded() && gcmKey.size == AES128_KEY_BYTES) {
                    MoonlightNative.createCipher(gcmKey)
                } else {
                    0
                },
            )

        @Volatile private var keySpec: SecretKeySpec? =
            if (aeadOverride == null && gcmKey.size == AES128_KEY_BYTES) SecretKeySpec(gcmKey, "AES") else null

        private var cipher: Cipher? =
            if (aeadOverride == null && nativeHandle.get() == 0 && keySpec != null) {
                Cipher.getInstance("AES/GCM/NoPadding")
            } else {
                null
            }

        private var openCipher: Cipher? =
            if (aeadOverride == null && nativeHandle.get() == 0 && keySpec != null) {
                Cipher.getInstance("AES/GCM/NoPadding")
            } else {
                null
            }

        private val closed = AtomicBoolean(false)
        private val inboundBusy = AtomicBoolean(false)
        private var outboundClosed = false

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

        /** Reused outbound framed packet scratch valid for `[0 until len]` after `seal*IntoFramed`. */
        internal val framedBuffer: ByteArray get() = framed.array()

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
            return copyFramed(sealPlaintextScratchIntoFramed())
        }

        fun sealTouchEvent(
            eventType: Int,
            pointerId: Int,
            x: Float,
            y: Float,
            pressureOrDistance: Float,
        ): ByteArray {
            writeTouchEvent(plaintext, eventType, pointerId, x, y, pressureOrDistance)
            return copyFramed(sealPlaintextScratchIntoFramed())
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
            return copyFramed(sealPlaintextScratchIntoFramed())
        }

        /** Zero-alloc hot-slot encode + seal straight into [framedBuffer]; returns byte length or 0. */
        internal fun sealHotSlotIntoFramed(slot: MoonlightOutboundRing.Slot): Int {
            if (!encodeHotSlot(slot)) return 0
            return sealPlaintextScratchIntoFramed()
        }

        /** Zero-alloc unplug-multi encode + seal straight into [framedBuffer] for atomic replug. */
        internal fun sealUnplugMultiIntoFramed(
            controllerNumber: Int,
            otherPadsMask: Int,
        ): Int {
            plaintextWriter.encode(controllerNumber, otherPadsMask, 0, 0, 0, 0, 0, 0, 0)
            return sealPlaintextScratchIntoFramed()
        }

        /** Seals a small plaintext (<= [HOT_PLAINTEXT_CAPACITY] bytes) directly into [framedBuffer]. */
        internal fun sealSmallPlaintextIntoFramed(plaintextBytes: ByteArray): Int {
            if (!canSealOutbound() || plaintextBytes.size > HOT_PLAINTEXT_CAPACITY) return 0
            plaintext.clear()
            plaintext.put(plaintextBytes)
            plaintext.flip()
            return sealPlaintextScratchIntoFramed()
        }

        fun seal(plaintextBytes: ByteArray): ByteArray {
            if (!canSealOutbound()) return EMPTY_BYTES
            val currentSeq = seq
            val packet = sealWithSeq(currentSeq, plaintextBytes)
            if (packet.isNotEmpty()) seq = currentSeq + 1
            return packet
        }

        internal fun sealWithSeq(
            currentSeq: Int,
            plaintextBytes: ByteArray,
        ): ByteArray {
            if (!canSealOutbound()) return EMPTY_BYTES
            val handle = nativeHandle.get()
            val written =
                if (handle != 0 && plaintextBytes.size <= NATIVE_MAX_PLAIN) {
                    val scratch = ByteArray(plaintextBytes.size + GCM_TAG_LEN)
                    val n =
                        MoonlightNative.sealControlGcm(
                            handle = handle,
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
            if (!hasValidKey || closed.get()) return null
            inboundBusy.set(true)
            return try {
                if (closed.get()) return null
                val len = validEncryptedPayloadLen(packet) ?: return null
                val packetSeq = readI32LE(packet, FRAME_HEADER_LEN)
                val payloadLen = len - SEQ_LEN
                val ctLen = payloadLen - GCM_TAG_LEN
                if (openScratch.size < payloadLen) openScratch = ByteArray(payloadLen)
                val tagOffset = FRAME_HEADER_LEN + SEQ_LEN
                System.arraycopy(packet, tagOffset + GCM_TAG_LEN, openScratch, 0, ctLen)
                System.arraycopy(packet, tagOffset, openScratch, ctLen, GCM_TAG_LEN)
                decryptOpenScratch(packetSeq, payloadLen, ctLen)
            } finally {
                inboundBusy.set(false)
            }
        }

        /** Wipes outbound scratch buffers and blocks further outbound seals (called under `taken`). */
        internal fun closeOutbound() {
            outboundClosed = true
            plaintext.array().fill(0)
            cipherOut.fill(0)
            iv.fill(0)
            framed.array().fill(0)
            cipher = null
        }

        override fun close() {
            closed.set(true)
            while (inboundBusy.get()) {
                Thread.yield()
            }
            closeOutbound()
            openScratch.fill(0)
            openIv.fill(0)
            openCipher = null
            keySpec = null
            val handle = nativeHandle.getAndSet(0)
            if (handle != 0) MoonlightNative.destroyCipher(handle)
        }

        private fun encodeHotSlot(slot: MoonlightOutboundRing.Slot): Boolean {
            when (slot.kind) {
                MoonlightOutboundRing.KIND_CONTROLLER_STATE ->
                    plaintextWriter.encode(
                        slot.i0,
                        slot.i1,
                        slot.i2,
                        slot.i3,
                        slot.i4,
                        slot.i5,
                        slot.i6,
                        slot.i7,
                        slot.i8,
                    )
                MoonlightOutboundRing.KIND_MOUSE_MOVE_REL -> writeMouseMoveRel(plaintext, slot.i0, slot.i1)
                MoonlightOutboundRing.KIND_MOUSE_MOVE_ABS -> writeMouseMoveAbs(plaintext, slot.i0, slot.i1, slot.i2, slot.i3)
                MoonlightOutboundRing.KIND_MOUSE_BUTTON -> writeMouseButton(plaintext, slot.flag, slot.i0)
                MoonlightOutboundRing.KIND_MOUSE_SCROLL -> writeMouseScroll(plaintext, slot.i0)
                MoonlightOutboundRing.KIND_MOUSE_HSCROLL -> writeMouseHScroll(plaintext, slot.i0)
                MoonlightOutboundRing.KIND_KEY_EVENT -> writeKeyEvent(plaintext, slot.flag, slot.i0, slot.i1, slot.i2)
                MoonlightOutboundRing.KIND_TOUCH_EVENT -> writeTouchEvent(plaintext, slot.i0, slot.i1, slot.f0, slot.f1, slot.f2)
                MoonlightOutboundRing.KIND_PEN_EVENT -> writePenEvent(plaintext, slot.i0, slot.i1, slot.i2, slot.f0, slot.f1, slot.f2)
                MoonlightOutboundRing.KIND_CONTROLLER_TOUCH ->
                    writeControllerTouch(plaintext, slot.i0, slot.i1, slot.i2, slot.f0, slot.f1, slot.f2)
                MoonlightOutboundRing.KIND_CONTROLLER_MOTION ->
                    writeControllerMotion(plaintext, slot.i0, slot.i1, slot.f0, slot.f1, slot.f2)
                else -> return false
            }
            return true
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
        ): ByteArray? {
            val out = ByteArray(ctLen)
            val handle = nativeHandle.get()
            if (handle != 0 && ctLen <= NATIVE_MAX_PLAIN) {
                val n =
                    MoonlightNative.openControlGcm(
                        handle = handle,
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
            val spec = keySpec ?: return null
            val jca = openCipher ?: Cipher.getInstance("AES/GCM/NoPadding")
            fillControlIv(openIv, packetSeq, directionByte = 'H'.code.toByte())
            jca.init(Cipher.DECRYPT_MODE, spec, GCMParameterSpec(GCM_TAG_BITS, openIv))
            jca.doFinal(openScratch, 0, payloadLen, out, 0)
            return out
        }

        private fun canSealOutbound(): Boolean = hasValidKey && !outboundClosed && !closed.get()

        private fun sealPlaintextScratchIntoFramed(): Int {
            if (!canSealOutbound()) return 0
            val currentSeq = seq
            val plainLen = plaintext.limit()
            val override = aeadOverride
            val handle = nativeHandle.get()
            val written =
                when {
                    override != null -> override.sealGcm(currentSeq, useV2Iv, plaintext.array(), plainLen, cipherOut)
                    handle != 0 ->
                        MoonlightNative.sealControlGcm(
                            handle = handle,
                            seq = currentSeq.toLong() and 0xFFFF_FFFFL,
                            v2Iv = useV2Iv,
                            plain = plaintext.array(),
                            plainLen = plainLen,
                            outBuf = cipherOut,
                            outOffset = 0,
                        )
                    else -> {
                        val spec = keySpec ?: return 0
                        val jca = cipher ?: Cipher.getInstance("AES/GCM/NoPadding")
                        initJvmCipher(jca, spec, currentSeq)
                        jca.doFinal(plaintext.array(), 0, plainLen, cipherOut, 0)
                    }
                }
            return commitScratchSealIntoFramed(currentSeq, written)
        }

        // Validated commit helper so any native/cipher error (< GCM_TAG_LEN) neither throws
        // IndexOutOfBoundsException nor burns the monotonically increasing control sequence.
        internal fun finishScratchSeal(
            currentSeq: Int,
            written: Int,
        ): ByteArray = copyFramed(commitScratchSealIntoFramed(currentSeq, written))

        private fun commitScratchSealIntoFramed(
            currentSeq: Int,
            written: Int,
        ): Int {
            if (written < GCM_TAG_LEN || written > cipherOut.size) return 0
            seq = currentSeq + 1
            return writeScratchTagFirst(currentSeq, written)
        }

        private fun sealJvm(
            currentSeq: Int,
            input: ByteArray,
            len: Int,
        ): ByteArray {
            val spec = keySpec ?: return EMPTY_BYTES
            val jca = cipher ?: Cipher.getInstance("AES/GCM/NoPadding")
            initJvmCipher(jca, spec, currentSeq)
            return jca.doFinal(input, 0, len)
        }

        private fun writeScratchTagFirst(
            currentSeq: Int,
            written: Int,
        ): Int {
            val ctLen = written - GCM_TAG_LEN
            val len = SEQ_LEN + written
            framed.clear()
            framed.putShort(PACKET_TYPE_ENCRYPTED.toShort())
            framed.putShort(len.toShort())
            framed.putInt(currentSeq)
            framed.put(cipherOut, ctLen, GCM_TAG_LEN)
            framed.put(cipherOut, 0, ctLen)
            framed.flip()
            return framed.limit()
        }

        private fun copyFramed(framedLen: Int): ByteArray {
            if (framedLen <= 0) return EMPTY_BYTES
            val out = ByteArray(framedLen)
            System.arraycopy(framed.array(), 0, out, 0, framedLen)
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
            spec: SecretKeySpec,
            currentSeq: Int,
        ) {
            fillControlIv(iv, currentSeq, directionByte = 'C'.code.toByte())
            jca.init(Cipher.ENCRYPT_MODE, spec, GCMParameterSpec(GCM_TAG_BITS, iv))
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
