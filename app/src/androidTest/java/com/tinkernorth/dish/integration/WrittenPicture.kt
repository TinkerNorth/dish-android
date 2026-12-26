// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import java.io.ByteArrayOutputStream
import kotlin.math.abs

private const val BLOCK = 16
private const val DARK_LUMA = 30
private const val BRIGHT_LUMA = 220
private const val GREY = 128
private const val CHROMA_BYTES = 128
private const val QUARTERS = 4

// The kinds of block a keyframe is made of (table 7-11).
private const val FROM_ABOVE = 1
private const val FROM_BESIDE = 3
private const val RAW = 25
private const val FRAME_NUMBERS = 1 shl 16

// What a macroblock that is not predicted counts as for its neighbours (H.264, 9.2.1).
private const val RAW_COEFFICIENTS = 16

/**
 * The same picture written by hand (H.264, 7.3 and 9.2), for devices whose encoder cannot be used:
 * the one in the Android 7 arm64 emulator crashes on the first frame that refers to another. What
 * changed is taken from another place in the picture before, so a frame is a few hundred bytes.
 */
class WrittenPicture(
    private val width: Int,
    private val height: Int,
) : MovingPicture {
    private val columns = (width + BLOCK - 1) / BLOCK
    private val rows = (height + BLOCK - 1) / BLOCK
    private val parameterSets = sayingNothingIsReordered(unit(0x67, sequence()) + unit(0x68, picture()))
    private var place = 0
    private var shownPlace = 0
    private var frameNumber = 0
    private var keyframes = 0
    private var isKeyframeDue = true

    override var limits: ReorderLimits? = null
        private set

    override fun startAgain() {
        isKeyframeDue = true
    }

    override fun next(changes: Boolean): List<MovingPicture.Encoded> {
        if (changes) place++
        val isKeyframe = isKeyframeDue
        val frame = if (isKeyframe) parameterSets + unit(0x65, keyframe()) else unit(0x41, change())
        if (isKeyframe) limits = reorderLimitsOf(frame)
        isKeyframeDue = false
        shownPlace = place
        frameNumber = (frameNumber + 1) % FRAME_NUMBERS
        return listOf(MovingPicture.Encoded(frame, isKeyframe))
    }

    override fun close() = Unit

    private fun sequence() =
        BitWriter().apply {
            bits(66, 8)
            bits(0xC0, 8)
            bits(42, 8)
            coded(0)
            coded(12)
            // The order of the pictures is the order of the frames.
            coded(2)
            coded(1)
            bits(0, 1)
            coded(columns - 1)
            coded(rows - 1)
            bits(3, 2)
            val below = rows * BLOCK - height
            bits(if (below > 0) 1 else 0, 1)
            if (below > 0) listOf(0, 0, 0, below / 2).forEach(::coded)
            bits(0, 1)
        }

    private fun picture() =
        BitWriter().apply {
            repeat(2) { coded(0) }
            bits(0, 2)
            repeat(3) { coded(0) }
            bits(0, 3)
            repeat(3) { coded(0) }
            // The filter that softens edges may be turned off, and is.
            bits(4, 3)
        }

    private fun keyframe() =
        BitWriter().apply {
            frameNumber = 0
            coded(0)
            coded(7)
            coded(0)
            bits(0, 16)
            coded(keyframes++ % 2)
            bits(0, 2)
            endOfHeader()
            for (n in 0 until rows * columns) wholeBlock(n % columns, n / columns)
        }

    // Raw in the top row: the first one, the bar, and the one behind it, which must not take the bar's
    // colour. Every other one is as the one beside it, and in the rows below as the one above.
    private fun isRaw(
        column: Int,
        row: Int,
    ): Boolean {
        val left = barAt(place) / BLOCK
        return row == 0 && (column == 0 || column in left..left + MovingPicture.BAR_WIDTH / BLOCK + 1)
    }

    private fun BitWriter.wholeBlock(
        column: Int,
        row: Int,
    ) {
        if (isRaw(column, row)) {
            coded(RAW)
            align()
            repeat(BLOCK) { bytes(lineOf(column * BLOCK, barAt(place))) }
            bytes(ByteArray(CHROMA_BYTES) { GREY.toByte() })
            return
        }
        coded(if (row == 0) FROM_BESIDE else FROM_ABOVE)
        bits(3, 2)
        val beside = listOfNotNull(if (column > 0) isRaw(column - 1, row) else null, if (row > 0) isRaw(column, row - 1) else null)
        val coefficients = beside.count { it } * RAW_COEFFICIENTS
        nothingLeft((coefficients + beside.size - 1) / beside.size)
    }

    // Every block that changed is a piece of the picture before, taken from further along its row.
    private fun change() =
        BitWriter().apply {
            coded(0)
            coded(5)
            coded(0)
            bits(frameNumber, 16)
            bits(0, 3)
            endOfHeader()
            val from = List(columns, ::shiftOf)
            var skipped = 0
            for (n in 0 until rows * columns) {
                val column = n % columns
                if (from[column] == 0) {
                    skipped++
                    continue
                }
                coded(skipped)
                skipped = 0
                coded(0)
                signed(QUARTERS * (from[column] - expectedShift(from, column, n / columns)))
                signed(0)
                coded(0)
            }
            if (skipped > 0) coded(skipped)
        }

    private fun shiftOf(column: Int): Int {
        val wanted = lineOf(column * BLOCK, barAt(place))
        val shifts = (-column * BLOCK..width - (column + 1) * BLOCK step MovingPicture.STEP).sortedBy(::abs)
        return shifts.first { lineOf(column * BLOCK + it, barAt(shownPlace)).contentEquals(wanted) }
    }

    // What a decoder expects from the blocks around it (8.4.1.3).
    private fun expectedShift(
        from: List<Int>,
        column: Int,
        row: Int,
    ): Int {
        val before = from.getOrElse(column - 1) { 0 }
        if (row == 0) return before
        val behind = from.getOrElse(column + 1) { before }
        return listOf(before, from[column], behind).sorted()[1]
    }

    private fun BitWriter.endOfHeader() {
        coded(0)
        coded(1)
    }

    // The code for "no coefficients", by how many the neighbours have (table 9-5).
    private fun BitWriter.nothingLeft(besides: Int) =
        when (besides) {
            in 0..1 -> bits(1, 1)
            in 2..3 -> bits(3, 2)
            in 4..7 -> bits(15, 4)
            else -> bits(3, 6)
        }

    // With room on both sides, so that either edge of the bar can always be taken from the picture before.
    private fun barAt(place: Int) = BLOCK + place * MovingPicture.STEP % (width - MovingPicture.BAR_WIDTH - 2 * BLOCK)

    private fun lineOf(
        start: Int,
        left: Int,
    ) = ByteArray(BLOCK) { x -> (if (start + x in left until left + MovingPicture.BAR_WIDTH) BRIGHT_LUMA else DARK_LUMA).toByte() }

    private fun unit(
        header: Int,
        content: BitWriter,
    ): ByteArray = START_CODE + header.toByte() + escaped(content.ended())
}

private class BitWriter {
    private val out = ByteArrayOutputStream()
    private var held = 0
    private var count = 0

    fun bits(
        value: Int,
        length: Int,
    ) {
        for (n in length - 1 downTo 0) {
            held = held shl 1 or (value shr n and 1)
            if (++count == 8) flush()
        }
    }

    fun coded(value: Int) {
        val length = Int.SIZE_BITS - (value + 1).countLeadingZeroBits()
        bits(0, length - 1)
        bits(value + 1, length)
    }

    fun signed(value: Int) = coded(if (value > 0) 2 * value - 1 else -2 * value)

    fun align() {
        while (count != 0) bits(0, 1)
    }

    fun bytes(values: ByteArray) = out.write(values)

    fun ended(): ByteArray {
        bits(1, 1)
        align()
        return out.toByteArray()
    }

    private fun flush() {
        out.write(held)
        held = 0
        count = 0
    }
}
