// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.DiagnosticsBodyRowBinding
import com.tinkernorth.dish.databinding.DiagnosticsCardActionsBinding
import com.tinkernorth.dish.databinding.DiagnosticsCardBinding
import com.tinkernorth.dish.databinding.DiagnosticsEmptyRowBinding
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class DiagnosticsCardRowsTest {
    private data class CardRowVector(
        val label: String,
        val spec: DiagCardSpec,
        val hasActionBinder: Boolean,
        val expected: List<DiagCardRow>,
    )

    private data class CardRig(
        val outer: ViewGroup,
        val titleView: TextView,
        val column: LinearLayout,
        val columnChildren: MutableList<View>,
        val cardBinding: DiagnosticsCardBinding,
        val actionsBinding: DiagnosticsCardActionsBinding,
    )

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
            every { removeView(any()) } answers { children.remove(firstArg<View>()) }
            every { removeViewAt(any()) } answers { children.removeAt(firstArg()) }
            every { removeViews(any(), any()) } answers {
                children.subList(firstArg(), firstArg<Int>() + secondArg<Int>()).clear()
            }
            every { addView(any<View>()) } answers { children.add(firstArg()) }
            every { addView(any<View>(), any<Int>()) } answers { children.add(secondArg(), firstArg()) }
        }

    private fun fakeLinearLayout(children: MutableList<View>): LinearLayout =
        mockk<LinearLayout>(relaxed = true) {
            every { context } returns mockk<Context>(relaxed = true)
            every { childCount } answers { children.size }
            every { getChildAt(any()) } answers { children[firstArg()] }
            every { indexOfChild(any()) } answers { children.indexOf(firstArg()) }
            every { removeView(any()) } answers { children.remove(firstArg<View>()) }
            every { removeViewAt(any()) } answers { children.removeAt(firstArg()) }
            every { removeViews(any(), any()) } answers {
                children.subList(firstArg(), firstArg<Int>() + secondArg<Int>()).clear()
            }
            every { addView(any<View>()) } answers { children.add(firstArg()) }
            every { addView(any<View>(), any<Int>()) } answers { children.add(secondArg(), firstArg()) }
        }

    private fun newCardRig(): CardRig {
        val outer = fakeContainer(mutableListOf())
        val titleView = fakeTextView()
        val columnChildren = mutableListOf<View>(titleView)
        val column = fakeLinearLayout(columnChildren)
        var rootTag: Any? = null
        val cardRoot =
            mockk<MaterialCardView>(relaxed = true) {
                every { tag } answers { rootTag }
                every { tag = any() } answers { rootTag = firstArg() }
                every { childCount } returns 1
                every { getChildAt(0) } returns column
            }
        every { column.findViewById<View>(R.id.diagCardColumn) } returns column
        every { column.findViewById<View>(R.id.diagCardTitle) } returns titleView
        val actionsRoot = fakeLinearLayout(mutableListOf())
        val actionsBinding =
            mockk<DiagnosticsCardActionsBinding>(relaxed = true) {
                every { root } returns actionsRoot
            }
        return CardRig(outer, titleView, column, columnChildren, DiagnosticsCardBinding.bind(cardRoot), actionsBinding)
    }

    private fun withMockedCardInflaters(
        rig: CardRig,
        block: () -> Unit,
    ) {
        mockkStatic(LayoutInflater::class)
        mockkStatic(DiagnosticsCardBinding::class)
        mockkStatic(DiagnosticsBodyRowBinding::class)
        mockkStatic(DiagnosticsCardActionsBinding::class)
        try {
            every { LayoutInflater.from(any()) } returns mockk(relaxed = true)
            every { DiagnosticsCardBinding.inflate(any(), any(), any()) } returns rig.cardBinding
            every { DiagnosticsBodyRowBinding.inflate(any(), any(), any()) } answers {
                mockk<DiagnosticsBodyRowBinding> { every { root } returns fakeTextView() }
            }
            every { DiagnosticsCardActionsBinding.inflate(any(), any(), any()) } returns rig.actionsBinding
            block()
        } finally {
            unmockkStatic(DiagnosticsCardActionsBinding::class)
            unmockkStatic(DiagnosticsBodyRowBinding::class)
            unmockkStatic(DiagnosticsCardBinding::class)
            unmockkStatic(LayoutInflater::class)
        }
    }

    private fun textsOf(views: List<View>): List<String> = views.map { (it as TextView).text.toString() }

    @Test
    fun `diagCardRowsFor maps every diagnostics card kind into a complete keyed row list`() {
        for (vector in cardRowVectors) {
            assertEquals(vector.label, vector.expected, diagCardRowsFor(vector.spec, vector.hasActionBinder))
        }
    }

    @Test
    fun `rendering a card twice keeps its title intact on live line updates without counting column children`() {
        val rig = newCardRig()
        withMockedCardInflaters(rig) {
            rig.outer.renderKeyedCards(
                listOf(DiagCardSpec(key = "wifi", title = "Wi-Fi", lines = listOf("Signal: -55 dBm", "Band: 5 GHz"))),
            )
            assertEquals(listOf("Wi-Fi", "Signal: -55 dBm", "Band: 5 GHz"), textsOf(rig.columnChildren))
            val firstBody = rig.columnChildren[1]
            val secondBody = rig.columnChildren[2]

            rig.outer.renderKeyedCards(
                listOf(DiagCardSpec(key = "wifi", title = "Wi-Fi", lines = listOf("Signal: -60 dBm", "Band: 5 GHz"))),
            )
            assertEquals(listOf("Wi-Fi", "Signal: -60 dBm", "Band: 5 GHz"), textsOf(rig.columnChildren))
            assertSame(rig.titleView, rig.columnChildren[0])
            assertSame(firstBody, rig.columnChildren[1])
            assertSame(secondBody, rig.columnChildren[2])
            verify(exactly = 1) { rig.titleView.text = "Wi-Fi" }
            verify(exactly = 0) { rig.column.childCount }
            verify(exactly = 0) { rig.column.getChildAt(any()) }
        }
    }

    @Test
    fun `card with actions keeps title first and actions last as lines update, grow, and shrink`() {
        val rig = newCardRig()
        val boundKeys = mutableListOf<String>()
        withMockedCardInflaters(rig) {
            fun render(
                lines: List<String>,
                title: String = "DualSense",
                sig: String = "true:true",
            ) {
                val spec = DiagCardSpec(key = "slot-1", title = title, lines = lines, hasActions = true, actionSignature = sig)
                rig.outer.renderKeyedCards(listOf(spec)) { _, key -> boundKeys += key }
            }

            render(listOf("250 Hz", "Direct"))
            assertEquals(listOf("DualSense", "250 Hz", "Direct"), textsOf(rig.columnChildren.dropLast(1)))
            assertSame(rig.actionsBinding.root, rig.columnChildren.last())
            assertEquals(1, boundKeys.size)

            render(listOf("249 Hz", "Direct"))
            assertEquals(listOf("DualSense", "249 Hz", "Direct"), textsOf(rig.columnChildren.dropLast(1)))
            assertSame(rig.actionsBinding.root, rig.columnChildren.last())
            assertEquals(1, boundKeys.size)

            render(listOf("249 Hz", "Direct", "Battery: 80%"))
            assertEquals(listOf("DualSense", "249 Hz", "Direct", "Battery: 80%"), textsOf(rig.columnChildren.dropLast(1)))
            assertSame(rig.actionsBinding.root, rig.columnChildren.last())
            assertEquals(1, boundKeys.size)

            render(listOf("Idle"), sig = "false:true")
            assertEquals(listOf("DualSense", "Idle"), textsOf(rig.columnChildren.dropLast(1)))
            assertSame(rig.actionsBinding.root, rig.columnChildren.last())
            assertEquals(2, boundKeys.size)

            render(listOf("Idle"), title = "DualSense Edge", sig = "false:true")
            assertEquals(listOf("DualSense Edge", "Idle"), textsOf(rig.columnChildren.dropLast(1)))
            assertSame(rig.actionsBinding.root, rig.columnChildren.last())
            assertEquals(3, boundKeys.size)
            verify(exactly = 0) { rig.column.childCount }
            verify(exactly = 0) { rig.column.getChildAt(any()) }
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
            assertEquals(listOf("Other", "A", "B"), textsOf(children))
        } finally {
            unmockkStatic(DiagnosticsEmptyRowBinding::class)
            unmockkStatic(LayoutInflater::class)
        }
    }

    private companion object {
        val cardRowVectors =
            listOf(
                CardRowVector(
                    label = "radio card (Wi-Fi)",
                    spec = DiagCardSpec(key = "wifi", title = "Wi-Fi", lines = listOf("Signal: -55 dBm", "Band: 5 GHz")),
                    hasActionBinder = false,
                    expected =
                        listOf(
                            DiagCardRow.Title("Wi-Fi"),
                            DiagCardRow.Body(0, "Signal: -55 dBm"),
                            DiagCardRow.Body(1, "Band: 5 GHz"),
                        ),
                ),
                CardRowVector(
                    label = "controller card with actions",
                    spec =
                        DiagCardSpec(
                            key = "slot-1",
                            title = "DualSense",
                            lines = listOf("250 Hz", "Direct"),
                            hasActions = true,
                            actionSignature = "true:true",
                        ),
                    hasActionBinder = true,
                    expected =
                        listOf(
                            DiagCardRow.Title("DualSense"),
                            DiagCardRow.Body(0, "250 Hz"),
                            DiagCardRow.Body(1, "Direct"),
                            DiagCardRow.Actions(cardKey = "slot-1", title = "DualSense", signature = "true:true"),
                        ),
                ),
                CardRowVector(
                    label = "ignored inputs header",
                    spec = DiagCardSpec(key = "ignored_hdr", title = "Ignored inputs", isHeader = true),
                    hasActionBinder = true,
                    expected = listOf(DiagCardRow.Title("Ignored inputs")),
                ),
                CardRowVector(
                    label = "ignored input card without actions",
                    spec = DiagCardSpec(key = "ignored:7", title = "Fingerprint", lines = listOf("Ignored")),
                    hasActionBinder = true,
                    expected = listOf(DiagCardRow.Title("Fingerprint"), DiagCardRow.Body(0, "Ignored")),
                ),
                CardRowVector(
                    label = "controller database card",
                    spec = DiagCardSpec(key = "controller_db", title = "Controller database", lines = listOf("Bundled: 4")),
                    hasActionBinder = false,
                    expected = listOf(DiagCardRow.Title("Controller database"), DiagCardRow.Body(0, "Bundled: 4")),
                ),
                CardRowVector(
                    label = "connection card with actions",
                    spec = DiagCardSpec(key = "sat-1", title = "Den PC", lines = listOf("Connected"), hasActions = true),
                    hasActionBinder = true,
                    expected =
                        listOf(
                            DiagCardRow.Title("Den PC"),
                            DiagCardRow.Body(0, "Connected"),
                            DiagCardRow.Actions(cardKey = "sat-1", title = "Den PC", signature = ""),
                        ),
                ),
                CardRowVector(
                    label = "host inspector binding card with empty lines",
                    spec = DiagCardSpec(key = "slot-0", title = "On-screen", lines = emptyList(), hasActions = true),
                    hasActionBinder = true,
                    expected =
                        listOf(
                            DiagCardRow.Title("On-screen"),
                            DiagCardRow.Actions(cardKey = "slot-0", title = "On-screen", signature = ""),
                        ),
                ),
                CardRowVector(
                    label = "card requesting actions without a binder omits action row",
                    spec = DiagCardSpec(key = "sat-1", title = "Den PC", lines = listOf("Ready"), hasActions = true),
                    hasActionBinder = false,
                    expected = listOf(DiagCardRow.Title("Den PC"), DiagCardRow.Body(0, "Ready")),
                ),
            )
    }
}
