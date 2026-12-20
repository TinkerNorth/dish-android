// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DishPinCellsTest {
    @Test
    fun `same-frame type and backspace dispatches both edits without resurrecting deleted digit`() {
        val bridge = PinTextSyncBridge(initial = "")
        val writes = mutableListOf<String>()

        assertTrue(bridge.onFieldChanged("1"))
        var fieldText = ""
        assertTrue(bridge.onFieldChanged(fieldText))

        // Lagging parent echo for "1" arrives before "" while the field is already empty.
        bridge.reconcile(parentDigits = "1", fieldDigits = fieldText) { next ->
            fieldText = next
            writes.add(next)
        }
        assertEquals("", fieldText)
        assertEquals(emptyList<String>(), writes)

        // Parent catches up with "" cleanly.
        bridge.reconcile(parentDigits = "", fieldDigits = fieldText) { next ->
            fieldText = next
            writes.add(next)
        }
        assertEquals("", fieldText)
        assertEquals(emptyList<String>(), writes)
        assertFalse(bridge.onFieldChanged(""))
    }

    @Test
    fun `rapid keystrokes are not clobbered by lagging parent echo`() {
        val bridge = PinTextSyncBridge(initial = "")
        val writes = mutableListOf<String>()

        assertTrue(bridge.onFieldChanged("1"))
        var fieldText = "12"
        assertTrue(bridge.onFieldChanged(fieldText))

        // Parent recomposes with lagging echo "1" while the field already holds "12".
        bridge.reconcile(parentDigits = "1", fieldDigits = fieldText) { next ->
            fieldText = next
            writes.add(next)
        }
        assertEquals("12", fieldText)
        assertEquals(emptyList<String>(), writes)

        // Parent catches up to "12".
        bridge.reconcile(parentDigits = "12", fieldDigits = fieldText) { next ->
            fieldText = next
            writes.add(next)
        }
        assertEquals("12", fieldText)
        assertEquals(emptyList<String>(), writes)
    }

    @Test
    fun `lagging echo does not clobber uncollected second keystroke`() {
        val bridge = PinTextSyncBridge(initial = "")
        val writes = mutableListOf<String>()

        assertTrue(bridge.onFieldChanged("1"))
        // User types '2' before snapshotFlow collects "12", and parent recomposes with echo "1".
        var fieldText = "12"
        bridge.reconcile(parentDigits = "1", fieldDigits = fieldText) { next ->
            fieldText = next
            writes.add(next)
        }
        assertEquals("12", fieldText)
        assertEquals(emptyList<String>(), writes)

        // snapshotFlow then collects "12" and dispatches it cleanly.
        assertTrue(bridge.onFieldChanged("12"))
        bridge.reconcile(parentDigits = "12", fieldDigits = fieldText) { next ->
            fieldText = next
            writes.add(next)
        }
        assertEquals("12", fieldText)
        assertEquals(emptyList<String>(), writes)
    }

    @Test
    fun `external parent reset snaps field to empty and suppresses feedback echo`() {
        val bridge = PinTextSyncBridge(initial = "1234")
        var fieldText = "1234"
        val writes = mutableListOf<String>()

        bridge.reconcile(parentDigits = "", fieldDigits = fieldText) { next ->
            fieldText = next
            writes.add(next)
        }
        assertEquals("", fieldText)
        assertEquals(listOf(""), writes)
        assertFalse(bridge.onFieldChanged(""))
        assertTrue(bridge.onFieldChanged("9"))
    }

    @Test
    fun `same-frame clear in onComplete snaps field back to empty`() {
        val bridge = PinTextSyncBridge(initial = "")
        var fieldText = "1234"
        val writes = mutableListOf<String>()

        assertTrue(bridge.onFieldChanged("1234"))
        // Parent processed onValueChange("1234") + onComplete("1234") and reset value back to "".
        bridge.reconcile(parentDigits = "", fieldDigits = fieldText) { next ->
            fieldText = next
            writes.add(next)
        }
        assertEquals("", fieldText)
        assertEquals(listOf(""), writes)
        assertFalse(bridge.onFieldChanged(""))
        assertTrue(bridge.onFieldChanged("1234"))
    }

    @Test
    fun `rejected edit snaps back while unrelated recomposition preserves uncollected keystroke`() {
        val bridge = PinTextSyncBridge(initial = "")
        var fieldText = "1"
        val writes = mutableListOf<String>()

        // Unrelated recomposition before snapshotFlow collects "1" must not wipe the keystroke.
        bridge.reconcile(parentDigits = "", fieldDigits = fieldText) { next ->
            fieldText = next
            writes.add(next)
        }
        assertEquals("1", fieldText)
        assertEquals(emptyList<String>(), writes)

        // Once dispatched, an in-flight pre-dispatch recomposition does not snap back prematurely.
        val beforeRevision = bridge.dispatchRevision
        assertTrue(bridge.onFieldChanged("1"))
        bridge.reconcile(parentDigits = "", fieldDigits = fieldText, observedRevision = beforeRevision) { next ->
            fieldText = next
            writes.add(next)
        }
        assertEquals("1", fieldText)
        assertEquals(emptyList<String>(), writes)

        // Once the post-dispatch recomposition runs, if parent rejected the edit and stayed "", reconcile snaps back.
        bridge.reconcile(parentDigits = "", fieldDigits = fieldText, observedRevision = bridge.dispatchRevision) { next ->
            fieldText = next
            writes.add(next)
        }
        assertEquals("", fieldText)
        assertEquals(listOf(""), writes)
    }

    @Test
    fun `sanitizePinDigits strips non-digits and caps at four characters`() {
        assertEquals("", sanitizePinDigits("abcd"))
        assertEquals("1234", sanitizePinDigits("1a2-3 456"))
        assertEquals("07", sanitizePinDigits("07"))
    }
}
