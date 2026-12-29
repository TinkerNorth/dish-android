// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import android.content.Context
import com.tinkernorth.dish.R
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Test

private const val EXT_BUTTONS_KNOWN_MASK = 0x1FFF
private const val WHEEL_NOTCH_DOWN = -120

// The layout gamepad_input_test pins in PackDeviceState.PacksEveryFieldInTheDocumentedLayout.
private val NATIVE_SNAPSHOT =
    intArrayOf(
        4112,
        12,
        255,
        -32768,
        32767,
        -1,
        1,
        1,
        10,
        -20,
        30,
        -40,
        50,
        -60,
        1,
        1,
        7,
        -100,
        200,
        0,
        8,
        0,
        0,
        1,
        18,
        1,
        -120,
    )

class InputSnapshotTest {
    private val context =
        mockk<Context> {
            every { getString(any()) } answers { "s${firstArg<Int>()}" }
            every { getString(R.string.inspector_pressed, *anyVararg()) } answers { "pressed ${secondArg<Array<Any?>>().first()}" }
            every { getString(R.string.inspector_wheel, *anyVararg()) } answers { "wheel ${secondArg<Array<Any?>>().first()}" }
        }

    @Test
    fun `a snapshot reads the extended-buttons word, the pointer's right button and its wheel`() {
        val snapshot = inputSnapshotFromNative(NATIVE_SNAPSHOT)
        val leftPaddleAndMisc = ExtendedButton.LEFT_PADDLE1.bit or ExtendedButton.MISC1.bit
        assertEquals(leftPaddleAndMisc, snapshot?.extButtons)
        assertEquals(true, snapshot?.rightClick)
        assertEquals(WHEEL_NOTCH_DOWN, snapshot?.wheel)
    }

    @Test
    fun `the extended buttons are the protocol 4 bits, one bit each`() {
        val bits = ExtendedButton.entries.map { it.bit }
        val everyBit = bits.reduce(Int::or)
        assertEquals(EXT_BUTTONS_KNOWN_MASK, everyBit)
        assertEquals(bits.size, Integer.bitCount(everyBit))
    }

    @Test
    fun `each extended button has its own name`() {
        val names = ExtendedButton.entries.map { it.label }.toSet()
        assertEquals(ExtendedButton.entries.size, names.size)
    }

    @Test
    fun `each wire button has its own name`() {
        val names = WireButton.entries.map { it.label }.toSet()
        assertEquals(WireButton.entries.size, names.size)
    }

    @Test
    fun `a pad holding nothing reads none`() {
        assertEquals("pressed s${R.string.inspector_none}", context.pressedText(InputSnapshot()))
    }

    @Test
    fun `the pressed readout names Start, Back and Guide in the context's language, not in English`() {
        val snapshot = InputSnapshot(buttons = WireButton.START.bit or WireButton.BACK.bit or WireButton.GUIDE.bit)
        val start = "s${R.string.inspector_button_start}"
        val back = "s${R.string.inspector_button_back}"
        val guide = "s${R.string.inspector_button_guide}"
        assertEquals("pressed $start · $back · $guide", context.pressedText(snapshot))
    }

    @Test
    fun `the pressed readout names the extended buttons after the wire buttons`() {
        val snapshot =
            InputSnapshot(
                buttons = WireButton.A.bit,
                extButtons = ExtendedButton.LEFT_PADDLE1.bit or ExtendedButton.MISC1.bit,
            )
        val wire = "s${R.string.inspector_button_a}"
        val extended = "s${R.string.inspector_ext_left_paddle_1} · s${R.string.inspector_ext_misc_1}"
        assertEquals("pressed $wire · $extended", context.pressedText(snapshot))
    }

    @Test
    fun `a path with no touch data says so under the pad`() {
        assertEquals("s${R.string.inspector_touch_missing}", context.touchHintText(InputSnapshot(touchValid = false)))
    }

    @Test
    fun `a touch frame with the pointer idle leaves the line under the pad empty`() {
        assertEquals("", context.touchHintText(InputSnapshot(touchValid = true)))
    }

    @Test
    fun `the pointer's right button and a wheel turn read under the pad`() {
        val snapshot = InputSnapshot(touchValid = true, rightClick = true, wheel = WHEEL_NOTCH_DOWN)
        assertEquals("s${R.string.inspector_right_click} · wheel $WHEEL_NOTCH_DOWN", context.touchHintText(snapshot))
    }
}
