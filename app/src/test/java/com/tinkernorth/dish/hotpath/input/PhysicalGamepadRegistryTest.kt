// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.hotpath.input

import android.content.Context
import android.hardware.input.InputManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.view.InputDevice
import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.freshAppInstanceOf
import com.tinkernorth.dish.source.usb.DirectClaimFailure
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.function.LongSupplier

class PhysicalGamepadRegistryTest {
    @Test
    fun `device with SOURCE_GAMEPAD bit is accepted`() {
        assertTrue(isGamepadDeviceFromCapabilities(InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_KEYBOARD))
    }

    @Test
    fun `device with SOURCE_JOYSTICK bit is accepted`() {
        assertTrue(isGamepadDeviceFromCapabilities(InputDevice.SOURCE_JOYSTICK))
    }

    @Test
    fun `device with the exact mask seen in the Generic USB Joystick bug is accepted`() {
        assertTrue(isGamepadDeviceFromCapabilities(0x1000111))
    }

    @Test
    fun `device with both SOURCE_GAMEPAD and SOURCE_JOYSTICK is accepted`() {
        assertTrue(isGamepadDeviceFromCapabilities(InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK))
    }

    @Test
    fun `a controller that also carries a keyboard is accepted on its gamepad bit`() {
        assertTrue(
            isGamepadDeviceFromCapabilities(
                InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_KEYBOARD or InputDevice.SOURCE_DPAD,
            ),
        )
    }

    @Test
    fun `a joystick that also carries a keyboard is accepted on its joystick bit`() {
        assertTrue(isGamepadDeviceFromCapabilities(InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_KEYBOARD))
    }

    @Test
    fun `pure keyboard with no gamepad-source bits is rejected`() {
        assertFalse(isGamepadDeviceFromCapabilities(InputDevice.SOURCE_KEYBOARD))
    }

    @Test
    fun `touchscreen device is rejected`() {
        assertFalse(isGamepadDeviceFromCapabilities(InputDevice.SOURCE_TOUCHSCREEN))
    }

    @Test
    fun `mouse device is rejected`() {
        assertFalse(isGamepadDeviceFromCapabilities(InputDevice.SOURCE_MOUSE))
    }

    @Test
    fun `dpad-only device without GAMEPAD or JOYSTICK is rejected`() {
        assertFalse(isGamepadDeviceFromCapabilities(InputDevice.SOURCE_DPAD))
    }

    @Test
    fun `zero source mask is rejected`() {
        assertFalse(isGamepadDeviceFromCapabilities(0))
    }

    @Test
    fun `partial source bits without a full GAMEPAD class are rejected`() {
        val incomplete = InputDevice.SOURCE_GAMEPAD and 0x400.inv()
        assertFalse(isGamepadDeviceFromCapabilities(incomplete))
    }

    @Test
    fun `a virtual device is never listed among the ignored devices`() {
        assertFalse(isListableIgnoredDevice(isVirtual = true, isExternal = true, vendorId = 0x3537, productId = 0x1010))
    }

    @Test
    fun `where Android says whether a device is external, that decides the listing`() {
        assertTrue(isListableIgnoredDevice(isVirtual = false, isExternal = true, vendorId = 0, productId = 0))
        assertFalse(isListableIgnoredDevice(isVirtual = false, isExternal = false, vendorId = 0x3537, productId = 0x1010))
    }

    @Test
    fun `where Android cannot say, a vendor or product id stands in for external`() {
        assertTrue(isListableIgnoredDevice(isVirtual = false, isExternal = null, vendorId = 0x3537, productId = 0))
        assertTrue(isListableIgnoredDevice(isVirtual = false, isExternal = null, vendorId = 0, productId = 0x1010))
        assertFalse(isListableIgnoredDevice(isVirtual = false, isExternal = null, vendorId = 0, productId = 0))
    }

    private fun buildRegistry(): PhysicalGamepadRegistry {
        val ctx = mockk<Context>()
        every { ctx.getSystemService(Context.INPUT_SERVICE) } returns mockk<InputManager>(relaxed = true)
        every { ctx.getSystemService(Context.USB_SERVICE) } returns mockk<UsbManager>(relaxed = true)
        return PhysicalGamepadRegistry(ctx, CoroutineScope(SupervisorJob()), mockk(relaxed = true), mockk(relaxed = true))
    }

    @Test
    fun `addUsbSynthetic publishes a Direct-mode device with the supplied fields`() {
        val registry = buildRegistry()
        registry.addUsbSynthetic(
            deviceId = -1000,
            name = "DualSense",
            hasGyro = true,
            pollRateHz = 250,
            vendorId = 0x054C,
            productId = 0x0CE6,
        )
        val d = registry.devices.value.getValue(-1000)
        assertEquals("DualSense", d.name)
        assertTrue(d.isUsbSynthetic)
        assertTrue(d.hasGyro)
        assertEquals(250, d.pollRateHz)
        assertEquals(0x054C, d.vendorId)
        assertEquals(0x0CE6, d.productId)
    }

    @Test
    fun `removeUsbSynthetic drops the entry`() {
        val registry = buildRegistry()
        registry.addUsbSynthetic(-1000, "Pad", false, 0, 1, 2)
        registry.removeUsbSynthetic(-1000)
        assertNull(registry.devices.value[-1000])
    }

    @Test
    fun `forgetSupersededFramework drops the device without the disconnect grace, so a re-enumerated card never doubles it`() {
        val registry = buildRegistry()
        registry.addUsbSynthetic(-1000, "Pad", false, 0, 1, 2)
        registry.forgetSupersededFramework(-1000)
        assertNull(registry.devices.value[-1000])
    }

    @Test
    fun `adding a second synthetic preserves the existing synthetic entry`() {
        val registry = buildRegistry()
        registry.addUsbSynthetic(-1000, "A", false, 250, 1, 2)
        registry.addUsbSynthetic(-1001, "B", false, 0, 3, 4)
        assertEquals(2, registry.devices.value.size)
        assertEquals(250, registry.devices.value[-1000]?.pollRateHz)
        assertEquals(0, registry.devices.value[-1001]?.pollRateHz)
    }

    @Test
    fun `markDirectFailed records the cause for the model but not on a synthetic of it`() {
        val registry = buildRegistry()
        registry.addUsbSynthetic(-1000, "Pad", false, 0, vendorId = 1, productId = 2)
        registry.markDirectFailed(1, 2, DirectClaimFailure.Busy)
        assertEquals(DirectClaimFailure.Busy, registry.directFailureFor(1, 2))
        assertNull(registry.devices.value[-1000]?.directFailure)
    }

    @Test
    fun `clearDirectFailed forgets the recorded cause`() {
        val registry = buildRegistry()
        registry.markDirectFailed(1, 2, DirectClaimFailure.InitFailed)
        registry.clearDirectFailed(1, 2)
        assertNull(registry.directFailureFor(1, 2))
    }

    @Test
    fun `markRestoreStuck flips the held synthetic to an actionable card`() {
        val registry = buildRegistry()
        registry.addUsbSynthetic(-1000, "Pad", false, 0, vendorId = 1, productId = 2)
        registry.markRestoreStuck(1, 2)
        val d = registry.devices.value.getValue(-1000)
        assertTrue(d.restoreStuck)
        assertFalse(d.transitioning)
    }

    @Test
    fun `isSyntheticId treats negative ids as synthetic and non-negative as framework`() {
        assertTrue(isSyntheticId(-1000))
        assertTrue(isSyntheticId(-1))
        assertFalse(isSyntheticId(0))
        assertFalse(isSyntheticId(42))
    }

    // ---- the pad's own touch surface ----

    @Test
    fun `a touch surface in system-mouse mode reads as a pointer source`() {
        assertTrue(hasPointerSource(InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_MOUSE))
        assertTrue(hasPointerSource(InputDevice.SOURCE_TOUCHPAD))
    }

    @Test
    fun `a plain pad has no pointer source`() {
        assertFalse(hasPointerSource(InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK))
        assertFalse(hasPointerSource(InputDevice.SOURCE_KEYBOARD))
        // The pointer class bit alone (a joystick shares it) is not a mouse.
        assertFalse(hasPointerSource(InputDevice.SOURCE_CLASS_POINTER))
    }

    // ---- a device without a USB service ----

    private fun buildRegistry(
        usb: UsbManager?,
        scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    ): PhysicalGamepadRegistry {
        val ctx = mockk<Context>()
        every { ctx.getSystemService(Context.INPUT_SERVICE) } returns mockk<InputManager>(relaxed = true)
        every { ctx.getSystemService(Context.USB_SERVICE) } returns usb
        return PhysicalGamepadRegistry(ctx, scope, mockk(relaxed = true), mockk(relaxed = true))
    }

    private fun frameworkPad(
        deviceId: Int,
        vid: Int,
        pid: Int,
    ): InputDevice =
        mockk(relaxed = true) {
            every { id } returns deviceId
            every { name } returns "Pad"
            every { sources } returns (InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK)
            every { keyboardType } returns InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC
            every { vendorId } returns vid
            every { productId } returns pid
        }

    private fun addFrameworkPad(
        registry: PhysicalGamepadRegistry,
        pad: InputDevice,
    ) {
        val deviceId = pad.id
        mockkStatic(InputDevice::class)
        try {
            every { InputDevice.getDevice(deviceId) } returns pad
            registry.onInputDeviceAdded(deviceId)
        } finally {
            unmockkStatic(InputDevice::class)
        }
    }

    @Test
    fun `the registry builds on a device with no USB service`() {
        val registry = buildRegistry(usb = null)
        assertTrue(registry.devices.value.isEmpty())
    }

    @Test
    fun `a framework pad on a device with no USB service is classified as Bluetooth`() {
        val registry = buildRegistry(usb = null)
        addFrameworkPad(registry, frameworkPad(deviceId = 7, vid = 0x054C, pid = 0x0CE6))
        assertEquals(Transport.Bluetooth, registry.devices.value[7]?.transport)
    }

    @Test
    fun `a framework pad the USB service also lists is classified as USB`() {
        val listed =
            mockk<UsbDevice> {
                every { vendorId } returns 0x054C
                every { productId } returns 0x0CE6
            }
        val usb =
            mockk<UsbManager> {
                every { deviceList } returns hashMapOf("d" to listed)
            }
        val registry = buildRegistry(usb)
        addFrameworkPad(registry, frameworkPad(deviceId = 8, vid = 0x054C, pid = 0x0CE6))
        assertEquals(Transport.Usb, registry.devices.value[8]?.transport)
    }

    @Test
    fun `a synthetic pad needs no USB service to register`() {
        val registry = buildRegistry(usb = null)
        registry.addUsbSynthetic(
            deviceId = -1000,
            name = "DualSense",
            hasGyro = true,
            pollRateHz = 250,
            vendorId = 0x054C,
            productId = 0x0CE6,
        )
        assertTrue(
            registry.devices.value
                .getValue(-1000)
                .isUsbSynthetic,
        )
    }

    // ---- a re-enumerated pad replaces the placeholder its own path switch left behind ----

    // The real path: the manager marks the model as switching, the OS then drops the device, and
    // the registry holds the slot as a loader instead of removing the card.
    private fun holdAsPlaceholder(
        registry: PhysicalGamepadRegistry,
        deviceId: Int,
        vid: Int,
        pid: Int,
    ) {
        registry.beginModelTransition(vid, pid)
        mockkStatic(InputDevice::class)
        try {
            every { InputDevice.getDevice(deviceId) } returns null
            registry.onInputDeviceChanged(deviceId)
        } finally {
            unmockkStatic(InputDevice::class)
        }
    }

    @Test
    fun `a device dropped while its model is switching is held as a placeholder`() {
        val registry = buildRegistry(usb = null)
        addFrameworkPad(registry, frameworkPad(deviceId = 7, vid = VID, pid = PID))
        holdAsPlaceholder(registry, deviceId = 7, vid = VID, pid = PID)

        assertTrue("the slot must stay visible while the path switches", registry.devices.value.containsKey(7))
        assertTrue(
            registry.devices.value
                .getValue(7)
                .transitioning,
        )
    }

    @Test
    fun `a re-enumerated pad replaces the held placeholder for the same model`() {
        val registry = buildRegistry(usb = null)
        addFrameworkPad(registry, frameworkPad(deviceId = 7, vid = VID, pid = PID))
        holdAsPlaceholder(registry, deviceId = 7, vid = VID, pid = PID)

        addFrameworkPad(registry, frameworkPad(deviceId = 9, vid = VID, pid = PID))

        assertEquals(
            "the placeholder must give way rather than leaving two cards for one pad",
            setOf(9),
            registry.devices.value.keys,
        )
        assertFalse(
            registry.devices.value
                .getValue(9)
                .transitioning,
        )
    }

    @Test
    fun `a re-enumerated pad leaves a placeholder for a different model alone`() {
        val registry = buildRegistry(usb = null)
        addFrameworkPad(registry, frameworkPad(deviceId = 7, vid = VID, pid = PID))
        holdAsPlaceholder(registry, deviceId = 7, vid = VID, pid = PID)

        addFrameworkPad(registry, frameworkPad(deviceId = 9, vid = VID, pid = OTHER_PID))

        assertEquals(setOf(7, 9), registry.devices.value.keys)
        assertTrue(
            "the other model's placeholder is not ours to drop",
            registry.devices.value
                .getValue(7)
                .transitioning,
        )
    }

    @Test
    fun `steady-state knownPadIds lookups allocate nothing per input event`() {
        val cycle = freshAppInstanceOf(RegistryKnownPadLookupCycle::class.java)
        val run = cycle as Runnable
        repeat(WARMUP_CYCLES) { run.run() }

        val allocated = fewestAllocatedBytesDuring(MEASURED_RUNS, run::run)

        assertTrue("lookups hit the cached snapshot", (cycle as LongSupplier).asLong > 0)
        assertEquals("expected zero bytes allocated across $KNOWN_ID_LOOKUPS lookups", 0L, allocated)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a finishing disconnect job never removes a live reconnected device`() =
        runTest {
            val registry = buildRegistry(usb = null, scope = this)
            addFrameworkPad(registry, frameworkPad(deviceId = 7, vid = VID, pid = PID))

            registry.onInputDeviceRemoved(7)
            assertTrue(
                registry.devices.value
                    .getValue(7)
                    .isDisconnecting,
            )

            // Replace device 7 with a live non-disconnecting entry without cancelling the prior job,
            // reproducing a reconnect arriving just as the disconnect delay finishes.
            registry.addUsbSynthetic(
                deviceId = 7,
                name = "Reconnected",
                hasGyro = false,
                pollRateHz = 0,
                vendorId = VID,
                productId = PID,
            )
            assertFalse(
                registry.devices.value
                    .getValue(7)
                    .isDisconnecting,
            )

            advanceTimeBy(DISCONNECT_GRACE_MS)
            runCurrent()

            assertTrue("live reconnected device must survive a stale disconnect job", 7 in registry.devices.value)
            assertFalse(
                registry.devices.value
                    .getValue(7)
                    .isDisconnecting,
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `reconnecting during disconnect delay cancels only the current disconnect job cleanly`() =
        runTest {
            val registry = buildRegistry(usb = null, scope = this)
            val pad = frameworkPad(deviceId = 7, vid = VID, pid = PID)
            addFrameworkPad(registry, pad)

            registry.onInputDeviceRemoved(7)
            advanceTimeBy(3_000L)
            runCurrent()

            addFrameworkPad(registry, pad)
            registry.onInputDeviceRemoved(7)
            advanceTimeBy(2_500L)
            runCurrent()
            assertTrue(
                registry.devices.value
                    .getValue(7)
                    .isDisconnecting,
            )

            addFrameworkPad(registry, pad)
            advanceTimeBy(DISCONNECT_GRACE_MS)
            runCurrent()

            assertTrue("reconnected pad must remain registered after prior timers expire", 7 in registry.devices.value)
            assertFalse(
                registry.devices.value
                    .getValue(7)
                    .isDisconnecting,
            )
        }

    private companion object {
        const val VID = 0x054C
        const val PID = 0x0CE6
        const val OTHER_PID = 0x09CC
        const val DISCONNECT_GRACE_MS = 5_000L
        const val WARMUP_CYCLES = 20
        const val MEASURED_RUNS = 3
    }
}

private const val KNOWN_ID_LOOKUPS = 2000

private class RegistryKnownPadLookupCycle :
    Runnable,
    LongSupplier {
    private val registry: PhysicalGamepadRegistry
    private var hits = 0L

    init {
        val inputManager = mockk<InputManager>(relaxed = true)
        val context =
            mockk<Context>(relaxed = true) {
                every { getSystemService(Context.INPUT_SERVICE) } returns inputManager
                every { getSystemService(Context.USB_SERVICE) } returns null
            }
        registry =
            PhysicalGamepadRegistry(
                context,
                CoroutineScope(SupervisorJob()),
                mockk(relaxed = true),
                mockk(relaxed = true),
            )
        registry.addUsbSynthetic(
            deviceId = -1000,
            name = "DualSense",
            hasGyro = true,
            pollRateHz = 250,
            vendorId = 0x054C,
            productId = 0x0CE6,
        )
        // Warm cache once after device attach.
        check(-1000 in registry.knownPadIds())
    }

    override fun run() {
        repeat(KNOWN_ID_LOOKUPS) { i ->
            val probe = if ((i and 1) == 0) -1000 else 42
            if (probe in registry.knownPadIds()) hits++
        }
    }

    override fun getAsLong(): Long = hits
}
