// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.tinkernorth.dish.databinding.DiagnosticsEmptyRowBinding
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

class DiagnosticsCardRowsTest {
    private fun fakeTextView(): TextView {
        var storedTag: Any? = null
        var storedText: CharSequence = ""
        return mockk<TextView>(relaxed = true) {
            every { tag } answers { storedTag }
            every { tag = any() } answers { storedTag = firstArg() }
            every { text } answers { storedText }
            every { text = any() } answers { storedText = firstArg() }
        }
    }

    private fun fakeContainer(children: MutableList<View>): ViewGroup =
        mockk<ViewGroup>(relaxed = true) {
            every { context } returns mockk<Context>(relaxed = true)
            every { childCount } answers { children.size }
            every { getChildAt(any()) } answers { children[firstArg()] }
            every { indexOfChild(any()) } answers { children.indexOf(firstArg()) }
            every { removeViewAt(any()) } answers {
                val index = firstArg<Int>()
                children.subList(index, index + 1).clear()
            }
            every { addView(any<View>(), any<Int>()) } answers {
                children.add(secondArg(), firstArg())
            }
        }

    @Test
    fun `reconcileKeyedCards consumes matched tags once so duplicate keys never throw IndexOutOfBoundsException`() {
        val children = mutableListOf<View>()
        val container = fakeContainer(children)
        mockkStatic(LayoutInflater::class)
        mockkStatic(DiagnosticsEmptyRowBinding::class)
        try {
            every { LayoutInflater.from(any()) } returns mockk(relaxed = true)
            every { DiagnosticsEmptyRowBinding.inflate(any(), any(), any()) } answers {
                mockk<DiagnosticsEmptyRowBinding> { every { root } returns fakeTextView() }
            }

            container.renderKeyedCards(
                listOf(DiagCardSpec(key = "dup", title = "First", isHeader = true)),
            )
            assertEquals(1, children.size)

            container.renderKeyedCards(
                listOf(
                    DiagCardSpec(key = "dup", title = "First", isHeader = true),
                    DiagCardSpec(key = "dup", title = "Second", isHeader = true),
                ),
            )
            assertEquals(2, children.size)
            assertNotSame(children[0], children[1])
            assertEquals("First", (children[0] as TextView).text)
            assertEquals("Second", (children[1] as TextView).text)

            container.renderKeyedCards(
                listOf(
                    DiagCardSpec(key = "other", title = "Other", isHeader = true),
                    DiagCardSpec(key = "dup", title = "A", isHeader = true),
                    DiagCardSpec(key = "dup", title = "B", isHeader = true),
                ),
            )
            assertEquals(3, children.size)
            assertEquals(3, children.distinct().size)
            assertEquals(listOf("Other", "A", "B"), children.map { (it as TextView).text.toString() })
        } finally {
            unmockkStatic(DiagnosticsEmptyRowBinding::class)
            unmockkStatic(LayoutInflater::class)
        }
    }
}
