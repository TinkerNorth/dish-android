// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val WORDS = 16
private const val BLOCK_BYTES = 64
private const val TAG_BYTES = 16
private const val DOUBLE_ROUNDS = 10
private val CONSTANTS = intArrayOf(0x61707865, 0x3320646e, 0x79622d32, 0x6b206574)
private val ABOVE_THE_BLOCK = BigInteger.ONE.shiftLeft(TAG_BYTES * Byte.SIZE_BITS)
private val PRIME = BigInteger.ONE.shiftLeft(130) - BigInteger.valueOf(5)
private val CLAMP = BigInteger("0ffffffc0ffffffc0ffffffc0fffffff", 16)

/** ChaCha20-Poly1305 (RFC 8439) for a stand-in, which Android's own ciphers have only from Android 9. */
class ChaChaPoly(
    private val key: ByteArray,
    private val nonce: ByteArray,
) {
    fun seal(
        header: ByteArray,
        text: ByteArray,
    ): ByteArray = mixed(text).let { it + tagOf(header, it) }

    fun open(
        header: ByteArray,
        sealed: ByteArray,
    ): ByteArray {
        val text = sealed.copyOfRange(0, sealed.size - TAG_BYTES)
        check(sealed.copyOfRange(text.size, sealed.size).contentEquals(tagOf(header, text))) { "a datagram that was not sealed for this" }
        return mixed(text)
    }

    private fun mixed(text: ByteArray): ByteArray {
        val out = text.copyOf()
        for (at in text.indices step BLOCK_BYTES) {
            val stream = block(1 + at / BLOCK_BYTES)
            for (n in at until minOf(at + BLOCK_BYTES, text.size)) out[n] = (text[n].toInt() xor stream[n - at].toInt()).toByte()
        }
        return out
    }

    private fun block(counter: Int): ByteArray {
        val from = ByteBuffer.allocate(BLOCK_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        CONSTANTS.forEach(from::putInt)
        from.put(key).putInt(counter).put(nonce)
        val start = IntArray(WORDS) { from.getInt(it * Int.SIZE_BYTES) }
        val words = start.copyOf()
        repeat(DOUBLE_ROUNDS) {
            for (n in 0..3) words.mix(n, 4 + n, 8 + n, 12 + n)
            for (n in 0..3) words.mix(n, 4 + (n + 1) % 4, 8 + (n + 2) % 4, 12 + (n + 3) % 4)
        }
        words.forEachIndexed { n, word -> from.putInt(n * Int.SIZE_BYTES, word + start[n]) }
        return from.array()
    }

    private fun IntArray.mix(
        a: Int,
        b: Int,
        c: Int,
        d: Int,
    ) {
        for ((first, second) in listOf(16 to 12, 8 to 7)) {
            this[a] += this[b]
            this[d] = (this[d] xor this[a]).rotateLeft(first)
            this[c] += this[d]
            this[b] = (this[b] xor this[c]).rotateLeft(second)
        }
    }

    private fun tagOf(
        header: ByteArray,
        text: ByteArray,
    ): ByteArray {
        val once = block(0)
        val lengths = ByteBuffer.allocate(TAG_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        lengths.putLong(header.size.toLong()).putLong(text.size.toLong())
        val factor = little(once.copyOfRange(0, TAG_BYTES)).and(CLAMP)
        val whole = padded(header) + padded(text) + lengths.array()
        var sum = BigInteger.ZERO
        for (at in whole.indices step TAG_BYTES) {
            sum = (sum + little(whole.copyOfRange(at, at + TAG_BYTES)) + ABOVE_THE_BLOCK) * factor % PRIME
        }
        val tag = (sum + little(once.copyOfRange(TAG_BYTES, 2 * TAG_BYTES))).toByteArray().reversedArray()
        return tag.copyOf(TAG_BYTES)
    }

    private fun padded(bytes: ByteArray) = bytes.copyOf((bytes.size + TAG_BYTES - 1) / TAG_BYTES * TAG_BYTES)

    private fun little(bytes: ByteArray) = BigInteger(1, bytes.reversedArray())
}
