// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.input

import android.os.Build
import android.view.InputDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// The registry's two InputDevice-coupled decisions, lifted so every branch runs on the JVM, where
// Build.VERSION.SDK_INT is 0 and the real callbacks never get past the API gate.
class PhysicalGamepadRegistryProbeTest {
    private val padSources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK

    private fun sibling(
        id: Int,
        sources: Int = InputDevice.SOURCE_MOUSE,
        isGamepad: Boolean = false,
        vid: Int = VID,
        pid: Int = PID,
    ) = SiblingDevice(id = id, sources = sources, isGamepad = isGamepad, vendorId = vid, productId = pid)

    private fun noSiblings(): List<SiblingDevice> = throw AssertionError("the siblings must not be enumerated")

    private fun resolve(
        sdkInt: Int = POINTER_CAPTURE_SDK,
        sources: Int = padSources,
        vid: Int = VID,
        pid: Int = PID,
        siblings: () -> List<SiblingDevice> = ::noSiblings,
    ) = resolveTouchpadSurface(sdkInt, PAD_ID, sources, vid, pid, siblings)

    @Test
    fun `below 26 there is no surface, and the siblings are never enumerated`() {
        assertNull(resolve(sdkInt = Build.VERSION_CODES.N_MR1, sources = padSources or InputDevice.SOURCE_MOUSE))
    }

    @Test
    fun `a merged pad is its own surface`() {
        assertEquals(PAD_ID, resolve(sources = padSources or InputDevice.SOURCE_MOUSE))
    }

    @Test
    fun `a pad with no identity has no surface`() {
        assertNull(resolve(vid = 0, pid = 0))
    }

    @Test
    fun `a pointer sibling of the same model is the surface`() {
        assertEquals(SURFACE_ID, resolve(siblings = { listOf(sibling(SURFACE_ID)) }))
    }

    @Test
    fun `a sibling that is itself a gamepad is not a surface`() {
        assertNull(resolve(siblings = { listOf(sibling(SURFACE_ID, sources = padSources or InputDevice.SOURCE_MOUSE, isGamepad = true)) }))
    }

    @Test
    fun `a sibling of another model is not a surface`() {
        assertNull(resolve(siblings = { listOf(sibling(SURFACE_ID, pid = OTHER_PID)) }))
    }

    @Test
    fun `a sibling without a pointer source is not a surface`() {
        assertNull(resolve(siblings = { listOf(sibling(SURFACE_ID, sources = InputDevice.SOURCE_KEYBOARD)) }))
    }

    @Test
    fun `the pad's own id is never taken as its sibling`() {
        assertNull(resolve(siblings = { listOf(sibling(PAD_ID)) }))
    }

    @Test
    fun `the first matching sibling wins`() {
        val siblings = listOf(sibling(SURFACE_ID, pid = OTHER_PID), sibling(SURFACE_ID + 1), sibling(SURFACE_ID + 2))
        assertEquals(SURFACE_ID + 1, resolve(siblings = { siblings }))
    }

    // ---- what a re-probe has to find before the card is republished ----

    private fun card(
        name: String = NAME,
        countingDown: Int? = null,
        hasGyro: Boolean = false,
        hasRumble: Boolean = false,
        hasLightbar: Boolean = false,
        surface: Int? = null,
        transport: Transport = Transport.Usb,
    ) = PhysicalGamepadRegistry.Device(
        id = PAD_ID,
        name = name,
        disconnectingTimeLeftSec = countingDown,
        hasGyro = hasGyro,
        hasRumble = hasRumble,
        hasLightbar = hasLightbar,
        touchpadDeviceId = surface,
        transport = transport,
    )

    private fun probed(
        hasGyro: Boolean = false,
        hasRumble: Boolean = false,
        hasLightbar: Boolean = false,
        surface: Int? = null,
        transport: Transport = Transport.Usb,
    ) = ProbedCapabilities(
        hasGyro = hasGyro,
        hasRumble = hasRumble,
        hasLightbar = hasLightbar,
        touchpadDeviceId = surface,
        transport = transport,
    )

    @Test
    fun `a pad the registry does not hold yet has changed`() {
        assertTrue(frameworkPadChanged(current = null, name = NAME, probed = probed()))
    }

    @Test
    fun `a pad whose re-probe matches its card has not changed`() {
        assertFalse(frameworkPadChanged(card(), NAME, probed()))
    }

    @Test
    fun `a renamed pad has changed`() {
        assertTrue(frameworkPadChanged(card(), "Another name", probed()))
    }

    @Test
    fun `a pad counting down a disconnect has changed`() {
        assertTrue(frameworkPadChanged(card(countingDown = 3), NAME, probed()))
    }

    @Test
    fun `a gyro that enumerated late has changed`() {
        assertTrue(frameworkPadChanged(card(), NAME, probed(hasGyro = true)))
    }

    @Test
    fun `a rumble motor that enumerated late has changed`() {
        assertTrue(frameworkPadChanged(card(), NAME, probed(hasRumble = true)))
    }

    @Test
    fun `a light bar that enumerated late has changed`() {
        assertTrue(frameworkPadChanged(card(), NAME, probed(hasLightbar = true)))
    }

    @Test
    fun `a touch surface that enumerated late has changed`() {
        assertTrue(frameworkPadChanged(card(), NAME, probed(surface = SURFACE_ID)))
    }

    @Test
    fun `a touch surface that went away has changed`() {
        assertTrue(frameworkPadChanged(card(surface = SURFACE_ID), NAME, probed()))
    }

    @Test
    fun `a transport flip from Bluetooth to Usb has changed`() {
        assertTrue(frameworkPadChanged(card(transport = Transport.Bluetooth), NAME, probed(transport = Transport.Usb)))
        assertFalse(frameworkPadChanged(card(transport = Transport.Bluetooth), NAME, probed(transport = Transport.Bluetooth)))
    }

    @Test
    fun `mergeSyncedDevices preserves synthetics, avoids resurrecting superseded USB framework, and keeps distinct or BT pads`() {
        val synth =
            PhysicalGamepadRegistry.Device(
                id = -1,
                name = NAME,
                descriptor = "usb-a",
                isUsbSynthetic = true,
                vendorId = VID,
                productId = PID,
                transport = Transport.Usb,
            )
        val supersededFw =
            PhysicalGamepadRegistry.Device(
                id = 7,
                name = NAME,
                descriptor = "usb-a",
                vendorId = VID,
                productId = PID,
                transport = Transport.Usb,
            )
        val secondUsbPad =
            PhysicalGamepadRegistry.Device(
                id = 8,
                name = NAME,
                descriptor = "usb-b",
                vendorId = VID,
                productId = PID,
                transport = Transport.Usb,
            )
        val btSameModel =
            PhysicalGamepadRegistry.Device(
                id = 9,
                name = NAME,
                descriptor = "bt-a",
                vendorId = VID,
                productId = PID,
                transport = Transport.Bluetooth,
            )

        val merged =
            mergeSyncedDevices(
                existing = mapOf(-1 to synth),
                enumerated = mapOf(7 to supersededFw, 8 to secondUsbPad, 9 to btSameModel),
                usbModelCounts = mapOf((VID to PID) to 2),
            )

        assertEquals(setOf(-1, 8, 9), merged.keys)
    }

    @Test
    fun `mergeSyncedDevices preserves a second identical USB pad at cold start when Pad 1 claimed Direct with blank descriptor`() {
        val coldSynth =
            PhysicalGamepadRegistry.Device(
                id = -1,
                name = NAME,
                descriptor = "",
                isUsbSynthetic = true,
                vendorId = VID,
                productId = PID,
                transport = Transport.Usb,
            )
        val pad1Lingering =
            PhysicalGamepadRegistry.Device(
                id = 7,
                name = NAME,
                descriptor = "usb-a",
                vendorId = VID,
                productId = PID,
                transport = Transport.Usb,
            )
        val pad2Standard =
            PhysicalGamepadRegistry.Device(
                id = 8,
                name = NAME,
                descriptor = "usb-b",
                vendorId = VID,
                productId = PID,
                transport = Transport.Usb,
            )

        // Pad 1 kernel HID already detached: enumerated holds only Pad 2. Pad 2 MUST be preserved.
        val detachedMerged =
            mergeSyncedDevices(
                existing = mapOf(-1 to coldSynth),
                enumerated = mapOf(8 to pad2Standard),
                usbModelCounts = mapOf((VID to PID) to 2),
            )
        assertEquals(setOf(-1, 8), detachedMerged.keys)

        // Pad 1 kernel HID still lingering: suppress exactly 1 excess duplicate, keep Pad 2.
        val lingeringMerged =
            mergeSyncedDevices(
                existing = mapOf(-1 to coldSynth),
                enumerated = mapOf(7 to pad1Lingering, 8 to pad2Standard),
                usbModelCounts = mapOf((VID to PID) to 2),
            )
        assertEquals(setOf(-1, 8), lingeringMerged.keys)

        // Single physical USB pad with lingering framework: suppress it so it is not resurrected.
        val singlePadMerged =
            mergeSyncedDevices(
                existing = mapOf(-1 to coldSynth),
                enumerated = mapOf(7 to pad1Lingering),
                usbModelCounts = mapOf((VID to PID) to 1),
            )
        assertEquals(setOf(-1), singlePadMerged.keys)
    }

    @Test
    fun `mergeSyncedDevices preserves transitioning placeholders until a new same-transport framework id arrives`() {
        val placeholder =
            PhysicalGamepadRegistry.Device(
                id = 7,
                name = NAME,
                vendorId = VID,
                productId = PID,
                transport = Transport.Usb,
                transitioning = true,
            )
        val staleSameId = placeholder.copy(transitioning = false)
        val btSameModel = placeholder.copy(id = 9, transport = Transport.Bluetooth, transitioning = false)
        val reenumeratedNewId = placeholder.copy(id = 11, transport = Transport.Usb, transitioning = false)

        val keptPlaceholder = mergeSyncedDevices(existing = mapOf(7 to placeholder), enumerated = mapOf(7 to staleSameId))
        assertTrue(keptPlaceholder.getValue(7).transitioning)

        val keptAlongsideBt = mergeSyncedDevices(existing = mapOf(7 to placeholder), enumerated = mapOf(9 to btSameModel))
        assertEquals(setOf(7, 9), keptAlongsideBt.keys)
        assertTrue(keptAlongsideBt.getValue(7).transitioning)

        val replaced = mergeSyncedDevices(existing = mapOf(7 to placeholder), enumerated = mapOf(11 to reenumeratedNewId))
        assertEquals(setOf(11), replaced.keys)
        assertFalse(replaced.getValue(11).transitioning)
    }

    private fun sampleGamepadFacts(): InputDeviceClassificationFacts =
        InputDeviceClassificationFacts(
            id = 12,
            name = "Xbox Wireless Controller",
            sources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK,
            isVirtual = false,
            isExternal = true,
            vendorId = 0x045E,
            productId = 0x0B13,
            hasJoystickMotionRange = true,
            hasTvOrFunctionKeys = false,
            hasStartOrShoulderKeys = true,
            isTelevision = true,
        )

    @Test
    fun `isPhysicalGamepadDevice preserves real pads handhelds and retro D-pad controllers`() {
        val base = sampleGamepadFacts()
        assertTrue(isPhysicalGamepadDevice(base))
        assertTrue(isPhysicalGamepadDevice(base.copy(name = "Odin Controller", isExternal = false, isTelevision = false)))
        assertTrue(
            isPhysicalGamepadDevice(
                base.copy(
                    name = "8BitDo Zero 2 gamepad",
                    sources = InputDevice.SOURCE_GAMEPAD,
                    hasJoystickMotionRange = false,
                    hasStartOrShoulderKeys = true,
                ),
            ),
        )
    }

    @Test
    fun `isPhysicalGamepadDevice rejects Shield virtual remotes and 0-axis TV remotes`() {
        val base = sampleGamepadFacts()
        assertFalse(isPhysicalGamepadDevice(base.copy(isVirtual = true)))
        assertFalse(isPhysicalGamepadDevice(base.copy(id = -1)))
        assertFalse(isPhysicalGamepadDevice(base.copy(vendorId = 0x18D1, productId = 0x0100)))
        assertFalse(isPhysicalGamepadDevice(base.copy(name = "virtual-search")))
        assertFalse(isPhysicalGamepadDevice(base.copy(name = "shield-ask-remote")))
        assertFalse(isPhysicalGamepadDevice(base.copy(name = "virtual-remote")))
        assertFalse(isPhysicalGamepadDevice(base.copy(name = "CEC Input")))
        assertFalse(isPhysicalGamepadDevice(base.copy(name = "HDMI-CEC Bridge")))
        assertFalse(
            isPhysicalGamepadDevice(
                base.copy(
                    name = "SHIELD Remote",
                    sources = InputDevice.SOURCE_GAMEPAD,
                    isExternal = false,
                    hasJoystickMotionRange = false,
                ),
            ),
        )
        assertFalse(
            isPhysicalGamepadDevice(
                base.copy(
                    name = "Living Room Remote",
                    sources = InputDevice.SOURCE_GAMEPAD,
                    hasJoystickMotionRange = false,
                    hasTvOrFunctionKeys = true,
                ),
            ),
        )
        assertFalse(
            isPhysicalGamepadDevice(
                base.copy(
                    name = "Media Remote",
                    sources = InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_KEYBOARD,
                    hasJoystickMotionRange = false,
                    hasStartOrShoulderKeys = false,
                ),
            ),
        )
    }

    private companion object {
        const val PAD_ID = 7
        const val SURFACE_ID = 31
        const val VID = 0x054C
        const val PID = 0x0CE6
        const val OTHER_PID = 0x09CC
        const val NAME = "Wireless Controller"
    }
}
