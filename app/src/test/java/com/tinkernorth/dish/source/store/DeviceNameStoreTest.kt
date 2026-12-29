// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.core.model.DimTimeout
import com.tinkernorth.dish.core.model.RemapButton
import com.tinkernorth.dish.core.model.StickDeadzones
import com.tinkernorth.dish.core.model.UsbDefaultPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceNameStoreTest {
    @Test
    fun `falls back to sanitized hardware model when custom name is blank or missing`() {
        val store = DeviceNameStore(prefs = null, fallbackModel = "  Pixel 9 Pro \n")
        assertEquals("Pixel 9 Pro", store.currentName())
        assertEquals("Pixel 9 Pro", store.defaultName)

        store.setName("   ")
        assertEquals("Pixel 9 Pro", store.currentName())
    }

    @Test
    fun `sanitizes control characters caps at 64 chars and supports reset`() {
        val store = DeviceNameStore(prefs = null, fallbackModel = "Pixel 9")
        val longName = "Living\tRoom\n" + "A".repeat(80)
        store.setName(longName)
        assertEquals(DeviceNameStore.MAX_NAME_LENGTH, store.currentName().length)
        assertEquals("Living Room " + "A".repeat(52), store.currentName())

        store.resetToDefault()
        assertEquals("Pixel 9", store.currentName())
    }

    @Test
    fun `dim timeout store defaults to 15s and supports Never`() {
        val store = DimTimeoutStore(prefs = null)
        assertEquals(DimTimeout.SEC_15, store.state.value)
        assertEquals(15_000L, store.state.value.delayMs)

        store.setTimeout(DimTimeout.NEVER)
        assertEquals(DimTimeout.NEVER, store.state.value)
        assertNull(store.state.value.delayMs)
    }

    @Test
    fun `deadzone store clamps between 0 and 40 percent and resets cleanly`() {
        val store = ControllerDeadzoneStore(prefs = null)
        assertEquals(StickDeadzones.DEFAULT_DEADZONE, store.deadzonesFor("pad-1").left, 0.0001f)

        store.setDeadzones("pad-1", left = -0.5f, right = 0.9f)
        assertEquals(StickDeadzones.MIN_DEADZONE, store.deadzonesFor("pad-1").left, 0.0001f)
        assertEquals(StickDeadzones.MAX_DEADZONE, store.deadzonesFor("pad-1").right, 0.0001f)

        store.reset("pad-1")
        assertEquals(StickDeadzones.DEFAULT_DEADZONE, store.deadzonesFor("pad-1").right, 0.0001f)
    }

    @Test
    fun `button remap store persists swaps drops identity entries and resets`() {
        val store = ButtonRemapStore(prefs = null)
        store.setMapping("pad-1", RemapButton.SOUTH, RemapButton.EAST)
        assertEquals(mapOf(RemapButton.SOUTH to RemapButton.EAST), store.mapFor("pad-1"))

        store.setMapping("pad-1", RemapButton.SOUTH, RemapButton.SOUTH)
        assertEquals(emptyMap<RemapButton, RemapButton>(), store.mapFor("pad-1"))

        val encoded = encodeRemap(mapOf(RemapButton.L1 to RemapButton.R1, RemapButton.NORTH to RemapButton.WEST))
        assertEquals(mapOf(RemapButton.L1 to RemapButton.R1, RemapButton.NORTH to RemapButton.WEST), decodeRemap(encoded))
    }

    @Test
    fun `usb default path store updates default path and auto-claim`() {
        val store = UsbDefaultPathStore(prefs = null)
        assertEquals(UsbDefaultPath.DIRECT, store.state.value.defaultPath)
        assertEquals(true, store.state.value.autoClaim)

        store.setDefaultPath(UsbDefaultPath.STANDARD)
        store.setAutoClaim(false)
        assertEquals(UsbDefaultPath.STANDARD, store.state.value.defaultPath)
        assertEquals(false, store.state.value.autoClaim)
    }
}
