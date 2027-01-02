// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import com.tinkernorth.dish.composer.ServiceEvent
import com.tinkernorth.dish.composer.ServicePhase
import com.tinkernorth.dish.composer.postsIn
import com.tinkernorth.dish.composer.servicePhaseAfter
import com.tinkernorth.dish.hotpath.input.RumbleRouter
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingStopTest {
    private fun stepOf(step: StopStep): Int = STOP_STEPS.indexOf(step)

    @Test
    fun `Stop ends play before it closes anything`() {
        assertTrue(stepOf(StopStep.END_THE_RUN) < stepOf(StopStep.CLOSE_SESSIONS))
        assertTrue(stepOf(StopStep.END_THE_RUN) < stepOf(StopStep.RELEASE_DIRECT))
    }

    // The service watches the run, the links and the Direct claims on the main thread, where a change
    // reaches it at once: one made before it is quiet would have it post again.
    @Test
    fun `the service is quiet before Stop changes anything it watches, so it posts nothing more`() {
        for (change in listOf(StopStep.END_THE_RUN, StopStep.CLOSE_SESSIONS, StopStep.RELEASE_DIRECT)) {
            assertTrue("the service should be quiet before $change", stepOf(StopStep.QUIET_THE_SERVICE) < stepOf(change))
        }
    }

    @Test
    fun `the service is let go last, once its sessions and claims are handed back`() {
        assertEquals(StopStep.LET_THE_SERVICE_GO, STOP_STEPS.last())
    }

    @Test
    fun `every step is taken, once`() {
        assertEquals(StopStep.entries.toList(), STOP_STEPS.sortedBy(StopStep::ordinal))
    }

    @Test
    fun `a service posts only while it is in the foreground`() {
        assertFalse(postsIn(ServicePhase.STARTING))
        assertTrue(postsIn(ServicePhase.FOREGROUND))
        assertFalse(postsIn(ServicePhase.STOPPING))
    }

    @Test
    fun `promotion puts a starting service in the foreground`() {
        assertEquals(ServicePhase.FOREGROUND, servicePhaseAfter(ServicePhase.STARTING, ServiceEvent.PROMOTED))
    }

    @Test
    fun `a stop is final, whatever the service was doing and whatever comes after`() {
        for (phase in ServicePhase.entries) {
            assertEquals(ServicePhase.STOPPING, servicePhaseAfter(phase, ServiceEvent.STOP))
        }
        for (event in ServiceEvent.entries) {
            assertEquals(ServicePhase.STOPPING, servicePhaseAfter(ServicePhase.STOPPING, event))
        }
    }

    @Test
    fun `stopEverything also disconnects Moonlight sessions so MoonlightSessionService never leaks`() {
        val streaming = mockk<StreamingLifecycle>(relaxed = true)
        val service = mockk<StreamingServiceHandle>(relaxed = true)
        val satellite =
            mockk<SatelliteConnectionManager>(relaxed = true) {
                every { connections } returns kotlinx.coroutines.flow.MutableStateFlow(emptyMap())
            }
        val moonlight = mockk<MoonlightConnectionManager>(relaxed = true)
        val btRegistry = mockk<BluetoothGamepadRegistry>(relaxed = true)
        val usbManager = mockk<UsbGamepadManager>(relaxed = true)
        val screenController = mockk<ScreenController>(relaxed = true)
        val soundAlone = mockk<SoundAloneCoordinator>(relaxed = true)
        val rumble = mockk<RumbleRouter>(relaxed = true)

        val stop =
            StreamingStop(
                streaming = streaming,
                service = service,
                satellite = satellite,
                moonlight = moonlight,
                btRegistry = btRegistry,
                usbGamepadManager = usbManager,
                screenController = screenController,
                soundAlone = soundAlone,
                rumble = rumble,
            )
        stop.stopEverything()

        verifyOrder {
            soundAlone.clearOnStopAll()
            screenController.stopAllImmediately()
            moonlight.disconnectAll()
            btRegistry.disconnectAll()
            rumble.cancelAll()
            usbManager.releaseAllDirect()
        }
        verify(exactly = 1) { moonlight.disconnectAll() }
        verify(exactly = 1) { screenController.stopAllImmediately() }
        verify(exactly = 1) { soundAlone.clearOnStopAll() }
        verify(exactly = 1) { btRegistry.disconnectAll() }
    }
}
