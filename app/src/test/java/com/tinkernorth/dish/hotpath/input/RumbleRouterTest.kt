// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.hotpath.input

import android.content.Context
import android.os.Build
import android.os.CombinedVibration
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.InputDevice
import com.tinkernorth.dish.architecture.testing.fewestAllocatedBytesDuring
import com.tinkernorth.dish.architecture.testing.freshAppInstanceOf
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.lights.LightSource
import com.tinkernorth.dish.source.store.FeedbackActivityStore
import com.tinkernorth.dish.source.store.FeedbackKind
import com.tinkernorth.dish.source.store.GlobalFeatureSettingsStore
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import io.mockk.Called
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.function.LongSupplier

class RumbleRouterTest {
    private fun slot(index: Int) = SatelliteConnection.SlotBinding(controllerIndex = index, controllerType = 0, registered = true)

    @Test
    fun `resolveSlotId returns the slot whose controller index matches`() {
        val slots = mapOf(VIRTUAL_SLOT_ID to slot(0), "1234" to slot(1), "-1000" to slot(2))
        assertEquals(VIRTUAL_SLOT_ID, resolveSlotId(slots, 0))
        assertEquals("1234", resolveSlotId(slots, 1))
        assertEquals("-1000", resolveSlotId(slots, 2))
    }

    @Test
    fun `resolveSlotId returns null when no slot matches or map is empty`() {
        assertNull(resolveSlotId(mapOf(VIRTUAL_SLOT_ID to slot(0)), 3))
        assertNull(resolveSlotId(emptyMap(), 0))
    }

    @Test
    fun `classifyTarget routes the virtual slot to the phone`() {
        assertEquals(RumbleTarget.Phone, classifyTarget(VIRTUAL_SLOT_ID))
    }

    @Test
    fun `classifyTarget routes a framework device id to its own actuator`() {
        assertEquals(RumbleTarget.Framework(1234), classifyTarget("1234"))
        assertEquals(RumbleTarget.Framework(0), classifyTarget("0"))
    }

    @Test
    fun `classifyTarget routes a negative synthetic id to the USB-direct path`() {
        assertEquals(RumbleTarget.DirectUsb(-1000), classifyTarget("-1000"))
        assertEquals(RumbleTarget.DirectUsb(-1), classifyTarget("-1"))
    }

    @Test
    fun `classifyTarget yields None for an unparseable slot id`() {
        assertEquals(RumbleTarget.None, classifyTarget("not-an-int"))
        assertEquals(RumbleTarget.None, classifyTarget(""))
    }

    private fun conn(
        handle: Int,
        connected: Boolean = true,
        slots: Map<String, SatelliteConnection.SlotBinding> = emptyMap(),
    ) = RumbleConnectionSnapshot(connectionId = "c$handle", handle = handle, connected = connected, slots = slots)

    @Test
    fun `connectionForHandle matches the session handle and ignores negative or missing handles`() {
        val snapshot = listOf(conn(handle = 7, slots = mapOf("1234" to slot(0))))
        assertEquals(snapshot.single(), connectionForHandle(snapshot, sessionHandle = 7))
        assertNull(connectionForHandle(snapshot, sessionHandle = 99))
        assertNull(connectionForHandle(emptyList(), sessionHandle = 7))
        assertNull(connectionForHandle(snapshot, sessionHandle = -1))
    }

    @Test
    fun `connectionForHandle prefers the connected connection when two share a handle`() {
        val stale = conn(handle = 7, connected = false, slots = mapOf("1111" to slot(0)))
        val live = conn(handle = 7, connected = true, slots = mapOf("2222" to slot(0)))
        assertEquals(live, connectionForHandle(listOf(stale, live), sessionHandle = 7))
        assertEquals(live, connectionForHandle(listOf(live, stale), sessionHandle = 7))
    }

    @Test
    fun `connectionForHandle falls back to the first match when no sharing connection is connected`() {
        val first = conn(handle = 7, connected = false, slots = mapOf("1111" to slot(0)))
        val second = conn(handle = 7, connected = false, slots = mapOf("2222" to slot(0)))
        assertEquals(first, connectionForHandle(listOf(first, second), sessionHandle = 7))
    }

    @Test
    fun `isRumbleStop is true when both magnitudes are zero or duration is zero`() {
        assertTrue(isRumbleStop(strongMagnitude = 0, weakMagnitude = 0, durationMs = 100))
        assertTrue(isRumbleStop(strongMagnitude = 500, weakMagnitude = 500, durationMs = 0))
    }

    @Test
    fun `isRumbleStop is false when there is a positive magnitude and duration`() {
        assertFalse(isRumbleStop(strongMagnitude = 500, weakMagnitude = 0, durationMs = 100))
        assertFalse(isRumbleStop(strongMagnitude = 0, weakMagnitude = 500, durationMs = 100))
    }

    private class QueuingExecutor : Executor {
        val pending = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            pending.addLast(command)
        }

        fun drainAll() {
            while (pending.isNotEmpty()) {
                pending.removeFirst().run()
            }
        }
    }

    private class DispatchHarness(
        slotId: String,
        controllerIndex: Int,
        rumbleOn: Boolean,
        sdkInt: Int = Build.VERSION_CODES.N,
        hapticExecutor: Executor = DirectHapticExecutor(),
    ) {
        val native = mockk<PhysicalInputNative>(relaxed = true)

        // The phone's single vibrator below 31 and its vibrator manager from 31.
        val vibrator = mockk<Vibrator>(relaxed = true) { every { hasVibrator() } returns true }
        val vibratorManager = mockk<VibratorManager>(relaxed = true) { every { vibratorIds } returns intArrayOf(PHONE_MOTOR) }
        val rumbleEnabled =
            mockk<RumbleEnabledStore> { every { isEnabled(any()) } returns rumbleOn }
        val feedbackActivity = FeedbackActivityStore()

        private val context =
            mockk<Context>(relaxed = true) {
                every { getSystemService(Vibrator::class.java) } returns vibrator
                every { getSystemService(Context.VIBRATOR_MANAGER_SERVICE) } returns vibratorManager
            }
        private val connection =
            mockk<SatelliteConnection> {
                every { id } returns "a"
                every { handle } returns 7
                every { state } returns MutableStateFlow(SatelliteSessionState.Live)
                every { slots } returns
                    MutableStateFlow(
                        mapOf(slotId to SatelliteConnection.SlotBinding(controllerIndex, controllerType = 0, registered = true)),
                    )
            }
        private val satellite =
            mockk<SatelliteConnectionManager> {
                every { connections } returns MutableStateFlow(mapOf("a" to connection))
            }

        val router =
            RumbleRouter(
                context = context,
                satellite = satellite,
                native = native,
                rumbleEnabled = rumbleEnabled,
                feedbackActivity = feedbackActivity,
                sdkInt = sdkInt,
                hapticExecutor = hapticExecutor,
            )
    }

    @Test
    fun `dispatch suppresses the phone vibrator when the virtual slot is rumble-off`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = false)

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 500, durationMs = 100)

        verify { h.rumbleEnabled.isEnabled(VIRTUAL_SLOT_ID) }
        verify { h.vibrator wasNot Called }
        verify(exactly = 0) { h.native.sendUsbRumble(any(), any(), any(), any()) }
    }

    @Test
    fun `dispatch actuates the phone vibrator when the virtual slot is rumble-on`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true)

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 500, durationMs = 100)

        verify { h.rumbleEnabled.isEnabled(VIRTUAL_SLOT_ID) }
        verifyLegacyVibrate(h.vibrator, calls = 1)
    }

    @Test
    fun `rapid phone rumbles coalesce onto one haptic worker drain off the calling thread`() {
        val worker = QueuingExecutor()
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true, hapticExecutor = worker)

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 500, durationMs = 50)
        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 500, durationMs = 120)

        // Nothing touched the Vibrator Binder synchronously on the calling thread.
        verify { h.vibrator wasNot Called }
        assertEquals(1, worker.pending.size)

        worker.drainAll()

        // Only the latest coalesced duration reaches the vibrator.
        verifyLegacyVibrate(h.vibrator, calls = 1, durationMs = 120L)
    }

    @Test
    fun `dispatch suppresses USB rumble when the direct slot is rumble-off`() {
        val h = DispatchHarness(slotId = "-1000", controllerIndex = 0, rumbleOn = false)

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 500, durationMs = 100)

        verify { h.rumbleEnabled.isEnabled("-1000") }
        verify(exactly = 0) { h.native.sendUsbRumble(any(), any(), any(), any()) }
    }

    @Test
    fun `dispatch actuates USB rumble when the direct slot is rumble-on`() {
        val h = DispatchHarness(slotId = "-1000", controllerIndex = 0, rumbleOn = true)

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 250, durationMs = 100)

        verify { h.rumbleEnabled.isEnabled("-1000") }
        verify { h.native.sendUsbRumble(-1000, 500, 250, 100) }
    }

    @Test
    fun `dispatch consults the gate with the framework device id and suppresses when off`() {
        val h = DispatchHarness(slotId = "1234", controllerIndex = 0, rumbleOn = false)

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 500, durationMs = 100)

        // slotIdOf maps a framework target to its device id string; with the gate off nothing actuates.
        verify { h.rumbleEnabled.isEnabled("1234") }
        verify { h.vibrator wasNot Called }
        verify(exactly = 0) { h.native.sendUsbRumble(any(), any(), any(), any()) }
    }

    // ---- the stop path ----

    @Test
    fun `dispatch with zero magnitudes cancels the phone vibrator`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true)

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 0, weakMagnitude = 0, durationMs = 100)

        verify { h.vibrator.cancel() }
        verifyLegacyVibrate(h.vibrator, calls = 0)
    }

    @Test
    fun `dispatch with zero duration sends an immediate USB stop with zero duration`() {
        val h = DispatchHarness(slotId = "-1000", controllerIndex = 0, rumbleOn = true)
        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 250, durationMs = 100)

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 250, durationMs = 0)

        verify(exactly = 1) { h.native.sendUsbRumble(-1000, 500, 250, 100) }
        verify(exactly = 1) { h.native.sendUsbRumble(-1000, 0, 0, 0) }
    }

    // ---- native-timed USB stop ----

    @Test
    fun `usb rumble passes the clamped duration straight to native output worker`() {
        val h = DispatchHarness(slotId = "-1000", controllerIndex = 0, rumbleOn = true)

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 250, durationMs = 5_000)

        verify(exactly = 1) { h.native.sendUsbRumble(-1000, 500, 250, RUMBLE_MAX_MS) }
    }

    // ---- a Direct pad's trigger motors hold a level until native holdMs expires ----

    @Test
    fun `a Direct pad's trigger level forwards its clamped hold duration straight to native`() {
        val h = DispatchHarness(slotId = "-1000", controllerIndex = 0, rumbleOn = true)

        h.router.driveDirectTriggers(deviceId = -1000, leftMagnitude = 100, rightMagnitude = 200, holdMs = TRIGGER_HOLD_MS)

        verify(exactly = 1) { h.native.sendUsbTriggerRumble(-1000, 100, 200, TRIGGER_HOLD_MS) }
    }

    @Test
    fun `a Direct pad's excessive trigger hold clamps to RUMBLE_MAX_MS before native`() {
        val h = DispatchHarness(slotId = "-1000", controllerIndex = 0, rumbleOn = true)

        h.router.driveDirectTriggers(deviceId = -1000, leftMagnitude = 100, rightMagnitude = 200, holdMs = 9_999)

        verify(exactly = 1) { h.native.sendUsbTriggerRumble(-1000, 100, 200, RUMBLE_MAX_MS) }
    }

    @Test
    fun `a trigger stop goes out at once with zero duration`() {
        val h = DispatchHarness(slotId = "-1000", controllerIndex = 0, rumbleOn = true)
        h.router.driveDirectTriggers(deviceId = -1000, leftMagnitude = 100, rightMagnitude = 200, holdMs = TRIGGER_HOLD_MS)

        h.router.driveDirectTriggers(deviceId = -1000, leftMagnitude = 0, rightMagnitude = 0, holdMs = TRIGGER_HOLD_MS)

        verify(exactly = 1) { h.native.sendUsbTriggerRumble(-1000, 100, 200, TRIGGER_HOLD_MS) }
        verify(exactly = 1) { h.native.sendUsbTriggerRumble(-1000, 0, 0, 0) }
    }

    @Test
    fun `cancelSlot stops phone vibrator and stops both main and trigger motors on a Direct USB pad`() {
        val h = DispatchHarness(slotId = "-1000", controllerIndex = 0, rumbleOn = true)
        h.router.dispatchToSlot("-1000", strongMagnitude = 12_000, weakMagnitude = 8_000, durationMs = 500)
        h.router.driveDirectTriggers(deviceId = -1000, leftMagnitude = 5_000, rightMagnitude = 4_000, holdMs = TRIGGER_HOLD_MS)

        h.router.cancelSlot("-1000")
        h.router.cancelSlot(VIRTUAL_SLOT_ID)

        verify(exactly = 1) { h.native.sendUsbRumble(-1000, 0, 0, 0) }
        verify(exactly = 1) { h.native.sendUsbTriggerRumble(-1000, 0, 0, 0) }
        verify(atLeast = 1) { h.vibrator.cancel() }
    }

    @Test
    fun `cancelAll stops phone vibrator, tracked framework pads, and tracked Direct USB pads`() {
        val h = DispatchHarness(slotId = "-1000", controllerIndex = 0, rumbleOn = true)
        val padMotor = mockk<Vibrator>(relaxed = true) { every { hasVibrator() } returns true }
        mockkStatic(InputDevice::class)
        try {
            every { InputDevice.getDevice(42) } returns padWithMotor(padMotor)
            h.router.dispatchToSlot(VIRTUAL_SLOT_ID, strongMagnitude = 9_000, weakMagnitude = 9_000, durationMs = 300)
            h.router.dispatchToSlot("42", strongMagnitude = 9_000, weakMagnitude = 9_000, durationMs = 300)
            h.router.dispatchToSlot("-1000", strongMagnitude = 9_000, weakMagnitude = 9_000, durationMs = 300)
            h.router.driveDirectTriggers(deviceId = -1001, leftMagnitude = 4_000, rightMagnitude = 0, holdMs = TRIGGER_HOLD_MS)

            h.router.cancelAll()

            verify(atLeast = 1) { h.vibrator.cancel() }
            verify(atLeast = 1) { padMotor.cancel() }
            verify(exactly = 1) { h.native.sendUsbRumble(-1000, 0, 0, 0) }
            verify(exactly = 1) { h.native.sendUsbTriggerRumble(-1000, 0, 0, 0) }
            verify(exactly = 1) { h.native.sendUsbRumble(-1001, 0, 0, 0) }
            verify(exactly = 1) { h.native.sendUsbTriggerRumble(-1001, 0, 0, 0) }
        } finally {
            unmockkStatic(InputDevice::class)
        }
    }

    @Test
    fun `forgetDirectUsb frees slots so more than 16 USB replugs remain tracked by cancelAll`() {
        val h = DispatchHarness(slotId = "-1000", controllerIndex = 0, rumbleOn = true)
        for (i in 0 until 24) {
            val id = -1000 - i
            h.router.dispatchToSlot(id.toString(), strongMagnitude = 8_000, weakMagnitude = 4_000, durationMs = 200)
            h.router.forgetDirectUsb(id)
        }
        val activeId = -2025
        h.router.dispatchToSlot(activeId.toString(), strongMagnitude = 10_000, weakMagnitude = 10_000, durationMs = 200)

        h.router.cancelAll()

        verify(exactly = 1) { h.native.sendUsbRumble(activeId, 0, 0, 0) }
        verify(exactly = 1) { h.native.sendUsbTriggerRumble(activeId, 0, 0, 0) }
    }

    // ---- activity, the bench entry and the slot-addressed entry ----

    @Test
    fun `dispatch records rumble activity even when the slot is rumble-off`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = false)

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 500, durationMs = 100)

        assertEquals(FeedbackKind.RUMBLE, h.feedbackActivity.snapshot()[VIRTUAL_SLOT_ID]?.lastKind)
    }

    @Test
    fun `testBuzz ignores the per-slot rumble toggle`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = false)

        h.router.testBuzz(VIRTUAL_SLOT_ID, strongMagnitude = 500, weakMagnitude = 500, durationMs = 100)

        verifyLegacyVibrate(h.vibrator, calls = 1)
        verify(exactly = 0) { h.rumbleEnabled.isEnabled(any()) }
    }

    @Test
    fun `testBuzz for an unparseable slot does nothing`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true)

        h.router.testBuzz("not-a-slot", strongMagnitude = 500, weakMagnitude = 500, durationMs = 100)

        verify { h.vibrator wasNot Called }
        verify(exactly = 0) { h.native.sendUsbRumble(any(), any(), any(), any()) }
    }

    @Test
    fun `testBuzz with zero amplitude does not vibrate`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true)

        h.router.testBuzz(VIRTUAL_SLOT_ID, strongMagnitude = 0, weakMagnitude = 0, durationMs = 100)

        verifyLegacyVibrate(h.vibrator, calls = 0)
    }

    @Test
    fun `testBuzz still clamps the duration`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true)

        h.router.testBuzz(VIRTUAL_SLOT_ID, strongMagnitude = 500, weakMagnitude = 500, durationMs = 5_000)

        verifyLegacyVibrate(h.vibrator, calls = 1, durationMs = RUMBLE_MAX_MS.toLong())
    }

    @Test
    fun `dispatchToSlot actuates a direct pad and consults the gate with its slot id`() {
        val h = DispatchHarness(slotId = "-1000", controllerIndex = 0, rumbleOn = true)

        h.router.dispatchToSlot("-1000", strongMagnitude = 500, weakMagnitude = 250, durationMs = 100)

        verify { h.rumbleEnabled.isEnabled("-1000") }
        verify { h.native.sendUsbRumble(-1000, 500, 250, 100) }
    }

    @Test
    fun `phone rumble on a device without a vibrator does nothing`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true)
        every { h.vibrator.hasVibrator() } returns false

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 500, durationMs = 100)

        verifyLegacyVibrate(h.vibrator, calls = 0)
    }

    // ---- a framework pad's own motor ----

    @Test
    fun `framework rumble reaches the pad's own vibrator`() {
        val h = DispatchHarness(slotId = "1234", controllerIndex = 0, rumbleOn = true)
        val motor = mockk<Vibrator>(relaxed = true) { every { hasVibrator() } returns true }

        withListedDevice(1234, padWithMotor(motor)) {
            h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 250, durationMs = 100)
        }

        verifyLegacyVibrate(motor, calls = 1, durationMs = 100L)
        verify { h.vibrator wasNot Called }
    }

    @Test
    fun `a framework stop cancels the pad's own vibrator`() {
        val h = DispatchHarness(slotId = "1234", controllerIndex = 0, rumbleOn = true)
        val motor = mockk<Vibrator>(relaxed = true)

        withListedDevice(1234, padWithMotor(motor)) {
            h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 0, weakMagnitude = 0, durationMs = 100)
        }

        verify { motor.cancel() }
    }

    @Test
    fun `framework rumble for a device Android no longer lists is dropped`() {
        val h = DispatchHarness(slotId = "1234", controllerIndex = 0, rumbleOn = true)

        withListedDevice(1234, null) {
            h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 500, weakMagnitude = 250, durationMs = 100)
            h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 0, weakMagnitude = 0, durationMs = 100)
        }

        verify { h.vibrator wasNot Called }
        verify(exactly = 0) { h.native.sendUsbRumble(any(), any(), any(), any()) }
    }

    private inline fun withListedDevice(
        deviceId: Int,
        device: InputDevice?,
        block: () -> Unit,
    ) {
        mockkStatic(InputDevice::class)
        try {
            every { InputDevice.getDevice(deviceId) } returns device
            block()
        } finally {
            unmockkStatic(InputDevice::class)
        }
    }

    // ---- which vibrator API each release takes ----

    @Test
    fun `on API 25 the phone takes the legacy vibrate`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true, sdkInt = Build.VERSION_CODES.N_MR1)

        withOneShotEffects {
            h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = FULL, weakMagnitude = HALF, durationMs = 100)
        }

        verifyLegacyVibrate(h.vibrator, calls = 1, durationMs = 100L)
        verify(exactly = 0) { h.vibrator.vibrate(any<VibrationEffect>()) }
    }

    @Test
    fun `from API 26 the phone vibrates a one-shot effect at the louder motor's amplitude`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true, sdkInt = Build.VERSION_CODES.O)

        withOneShotEffects {
            h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = FULL, weakMagnitude = HALF, durationMs = 100)
        }

        verify { h.vibrator.vibrate(strongEffect) }
        verifyLegacyVibrate(h.vibrator, calls = 0)
    }

    @Test
    fun `through API 30 the phone keeps its single vibrator`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true, sdkInt = Build.VERSION_CODES.R)

        withOneShotEffects {
            h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = FULL, weakMagnitude = HALF, durationMs = 100)
        }

        verify { h.vibrator.vibrate(strongEffect) }
        verify { h.vibratorManager wasNot Called }
    }

    @Test
    fun `from API 31 the phone drives its vibrator manager`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true, sdkInt = Build.VERSION_CODES.S)

        withOneShotEffects {
            h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = FULL, weakMagnitude = HALF, durationMs = 100)
        }

        verify { combination.addVibrator(PHONE_MOTOR, strongEffect) }
        verify { h.vibratorManager.vibrate(combined) }
        verify { h.vibrator wasNot Called }
    }

    @Test
    fun `from API 31 a phone stop cancels the vibrator manager`() {
        val h = DispatchHarness(slotId = VIRTUAL_SLOT_ID, controllerIndex = 0, rumbleOn = true, sdkInt = Build.VERSION_CODES.S)

        h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 0, weakMagnitude = 0, durationMs = 100)

        verify { h.vibratorManager.cancel() }
        verify { h.vibrator wasNot Called }
    }

    @Test
    fun `through API 30 a framework pad rumbles its own legacy vibrator with an effect`() {
        val h = DispatchHarness(slotId = "1234", controllerIndex = 0, rumbleOn = true, sdkInt = Build.VERSION_CODES.R)
        val motor = mockk<Vibrator>(relaxed = true) { every { hasVibrator() } returns true }
        val pad = padWithMotor(motor)

        withOneShotEffects {
            withListedDevice(1234, pad) {
                h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = FULL, weakMagnitude = HALF, durationMs = 100)
            }
        }

        verify { motor.vibrate(strongEffect) }
        verify(exactly = 0) { pad.vibratorManager }
    }

    @Test
    fun `from API 31 a framework pad splits the motors across its own vibrator manager`() {
        val h = DispatchHarness(slotId = "1234", controllerIndex = 0, rumbleOn = true, sdkInt = Build.VERSION_CODES.S)
        val padManager = mockk<VibratorManager>(relaxed = true) { every { vibratorIds } returns intArrayOf(PAD_STRONG, PAD_WEAK) }
        val pad = mockk<InputDevice> { every { vibratorManager } returns padManager }

        withOneShotEffects {
            withListedDevice(1234, pad) {
                h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = FULL, weakMagnitude = HALF, durationMs = 100)
            }
        }

        verify { combination.addVibrator(PAD_STRONG, strongEffect) }
        verify { combination.addVibrator(PAD_WEAK, weakEffect) }
        verify { padManager.vibrate(combined) }
    }

    @Test
    fun `from API 31 a framework stop cancels the pad's vibrator manager`() {
        val h = DispatchHarness(slotId = "1234", controllerIndex = 0, rumbleOn = true, sdkInt = Build.VERSION_CODES.S)
        val padManager = mockk<VibratorManager>(relaxed = true)
        val pad = mockk<InputDevice> { every { vibratorManager } returns padManager }

        withListedDevice(1234, pad) {
            h.router.dispatch(sessionHandle = 7, controllerIndex = 0, strongMagnitude = 0, weakMagnitude = 0, durationMs = 100)
        }

        verify { padManager.cancel() }
    }

    private val strongEffect = mockk<VibrationEffect>()
    private val weakEffect = mockk<VibrationEffect>()
    private val combined = mockk<CombinedVibration>()
    private val combination =
        mockk<CombinedVibration.ParallelCombination> {
            every { addVibrator(any(), any()) } returns this
            every { combine() } returns combined
        }

    // The platform's effect factories are stubs on the JVM; these hand back effects a test can
    // name, one per amplitude, at the 100 ms every case here asks for.
    private inline fun withOneShotEffects(block: () -> Unit) {
        mockkStatic(VibrationEffect::class, CombinedVibration::class)
        try {
            every { VibrationEffect.createOneShot(100L, rumbleMagnitudeTo255(FULL)) } returns strongEffect
            every { VibrationEffect.createOneShot(100L, rumbleMagnitudeTo255(HALF)) } returns weakEffect
            every { CombinedVibration.startParallel() } returns combination
            block()
        } finally {
            unmockkStatic(VibrationEffect::class, CombinedVibration::class)
        }
    }

    private fun padWithMotor(motor: Vibrator): InputDevice = mockk<InputDevice>().also { stubLegacyVibrator(it, motor) }

    @Test
    fun `rumble scaling, stop checks, and duration clamping allocate nothing per datagram`() {
        val cycle = freshAppInstanceOf(RumbleMathCycle::class.java)
        val run = cycle as Runnable
        repeat(WARMUP_CYCLES) { run.run() }

        val allocated = fewestAllocatedBytesDuring(MEASURED_RUNS, run::run)

        assertTrue("rumble packets ran", (cycle as LongSupplier).asLong > 0)
        assertEquals("expected zero bytes allocated across $RUMBLE_MATH_CYCLES packets", 0L, allocated)
    }

    @Test
    fun `real RumbleRouter dispatch, dispatchToRoute, and dispatchToSlot allocate nothing per packet`() {
        val cycle = freshAppInstanceOf(RumbleRouterDispatchCycle::class.java)
        val run = cycle as Runnable
        repeat(WARMUP_CYCLES) { run.run() }

        val allocated = fewestAllocatedBytesDuring(MEASURED_RUNS, run::run)

        assertTrue("rumble dispatches ran", (cycle as LongSupplier).asLong > 0L)
        assertEquals("expected zero bytes allocated across direct RumbleRouter dispatches", 0L, allocated)
    }

    private companion object {
        // The hold a host's trigger level gets.
        const val TRIGGER_HOLD_MS = 1500
        const val PHONE_MOTOR = 1
        const val PAD_STRONG = 10
        const val PAD_WEAK = 11
        const val FULL = 65_535
        const val HALF = 32_768
        const val WARMUP_CYCLES = 20
        const val MEASURED_RUNS = 3
    }
}

private const val RUMBLE_MATH_CYCLES = 2000

private class RumbleMathCycle :
    Runnable,
    LongSupplier {
    private var checksum = 0L

    override fun run() {
        repeat(RUMBLE_MATH_CYCLES) { i ->
            val strong = (i * 31) and 0xFFFF
            val weak = (i * 17) and 0xFFFF
            val duration = (i and 0x7FF)
            if (!isRumbleStop(strong, weak, duration)) {
                checksum += rumbleMagnitudeTo255(strong)
                checksum += rumbleMagnitudeTo255(weak)
                checksum += rumbleSafeDurationMs(duration)
            }
        }
    }

    override fun getAsLong(): Long = checksum
}

private const val RUMBLE_DISPATCH_CYCLES = 1000
private const val RUMBLE_DISPATCH_HANDLE = 7

private class CountingHapticExecutor : Executor {
    var scheduled = 0L

    override fun execute(command: Runnable) {
        scheduled++
    }
}

private class CountingDirectUsbRumbleSink : DirectUsbRumbleSink {
    var writes = 0L

    override fun sendUsbRumble(
        deviceId: Int,
        strong: Int,
        weak: Int,
        durationMs: Int,
    ) {
        writes += (deviceId.toLong() and 1L) + 1L
    }

    override fun sendUsbTriggerRumble(
        deviceId: Int,
        leftMagnitude: Int,
        rightMagnitude: Int,
        durationMs: Int,
    ) {
        writes += (deviceId.toLong() and 1L) + 1L
    }
}

internal class RumbleRouterDispatchCycle :
    Runnable,
    LongSupplier {
    private val sessions = emptyMap<String, SatelliteConnection>()
    private val phoneRoute = FeedbackRoute(RumbleTarget.Phone, VIRTUAL_SLOT_ID, LightSource("sat:1", 0))
    private val directUsbRoute = FeedbackRoute(RumbleTarget.DirectUsb(-1000), "-1000", LightSource("sat:1", 1))
    private val staticRoutes =
        FeedbackRoutes(
            sessions = sessions,
            connections = emptyArray(),
            states = emptyArray(),
            slots = emptyArray(),
            handles = IntArray(0),
            routeHandles = intArrayOf(RUMBLE_DISPATCH_HANDLE, RUMBLE_DISPATCH_HANDLE),
            routeControllers = intArrayOf(0, 1),
            routes = arrayOf(phoneRoute, directUsbRoute),
        )
    private val activity = FeedbackActivityStore()
    private val executor = CountingHapticExecutor()
    private val usbSink = CountingDirectUsbRumbleSink()
    private val context =
        mockk<Context>(relaxed = true) {
            every { getSystemService(any<String>()) } returns null
            every { getSystemService(any<Class<*>>()) } returns null
        }
    private val rumbleEnabled = RumbleEnabledStore(null)
    private val routeCache = FeedbackRouteCache(FeedbackSessionMapSource { sessions }, staticRoutes)
    private val router =
        RumbleRouter(
            context = context,
            usbSink = usbSink,
            rumbleEnabled = rumbleEnabled,
            feedbackActivity = activity,
            sdkInt = Build.VERSION_CODES.S,
            globalFeatures = GlobalFeatureSettingsStore(null),
            hapticExecutor = executor,
            routes = routeCache,
        )

    init {
        // Warm per-slot FeedbackActivityStore buckets once (attach time).
        router.dispatch(RUMBLE_DISPATCH_HANDLE, 0, 10_000, 5_000, 100)
        router.dispatch(RUMBLE_DISPATCH_HANDLE, 1, 10_000, 5_000, 100)
    }

    override fun run() {
        repeat(RUMBLE_DISPATCH_CYCLES) { i ->
            val strong = (i * 31) and 0xFFFF
            val weak = (i * 17) and 0xFFFF
            router.dispatch(RUMBLE_DISPATCH_HANDLE, 0, strong, weak, 120)
            router.dispatch(RUMBLE_DISPATCH_HANDLE, 1, strong, weak, 120)
            router.dispatchToRoute(phoneRoute, strong, weak, 120)
            router.dispatchToRoute(directUsbRoute, strong, weak, 120)
            router.dispatchToSlot(VIRTUAL_SLOT_ID, strong, weak, 120)
            router.driveDirectTriggers(-1000, strong, weak, 120)
            router.cancelSlot(VIRTUAL_SLOT_ID)
            router.cancelSlot("-1000")
            router.cancelSlot("42")
            router.cancelAll()
        }
    }

    override fun getAsLong(): Long = executor.scheduled + usbSink.writes
}
