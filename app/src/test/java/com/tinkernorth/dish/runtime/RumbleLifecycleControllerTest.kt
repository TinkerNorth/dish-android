// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.planMoonlightBindingRestore
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.RumbleRouter
import com.tinkernorth.dish.repository.MoonlightBindingRepository
import com.tinkernorth.dish.repository.RememberedBinding
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * X-21 guarantees:
 * 1. Saved Moonlight controller bindings are keyed strictly by pad identity (`InputDevice.descriptor`),
 *    never by connection order, so reconnecting only the second pad never overwrites the first.
 * 2. Running motors stop immediately on unbind, rebind, Satellite session end, Moonlight session end,
 *    streaming stop/pause, and service teardown.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RumbleLifecycleControllerTest {
    @Test
    fun `pure transition helpers identify exact slots to silence on unbind, rebind, session end, and stop`() {
        val active =
            activeRumbleSlotsFor(
                bindings = mapOf("1" to "sat:a", "2" to "ml:b", "3" to "sat:offline"),
                satelliteLiveIds = setOf("sat:a"),
                moonlightLiveIds = setOf("ml:b"),
            )
        assertEquals(mapOf("1" to "sat:a", "2" to "ml:b"), active)

        // Unbind slot 1 -> only slot 1 silenced.
        assertEquals(setOf("1"), slotsToSilenceAfterTransition(active, mapOf("2" to "ml:b")))
        // Rebind slot 1 to ml:b -> slot 1 silenced during handoff.
        assertEquals(setOf("1"), slotsToSilenceAfterTransition(active, mapOf("1" to "ml:b", "2" to "ml:b")))
        // Streaming stop preserves live Moonlight slot 2 and silences Satellite slot 1.
        assertEquals(setOf("1"), slotsToSilenceOnStreamingStop(active, setOf("ml:b")))
        // Moonlight service stop preserves live Satellite slot 1 and silences Moonlight slot 2.
        assertEquals(setOf("2"), slotsToSilenceOnMoonlightStop(active, setOf("sat:a")))
    }

    @Test
    fun `unbind and Satellite session disconnect cancel only the affected slot motors immediately`() =
        runTest(UnconfinedTestDispatcher()) {
            val f = Fixture(this)
            val satState = MutableStateFlow<SatelliteSessionState>(SatelliteSessionState.Live)
            val satConn =
                mockk<SatelliteConnection>(relaxed = true) {
                    every { state } returns satState
                }
            f.satConns.value = mapOf("sat:a" to satConn)
            f.bindings.value = mapOf("10" to "sat:a", "-1000" to "sat:a")

            // Unbind slot 10 -> only slot 10 stops; slot -1000 keeps running.
            f.bindings.value = mapOf("-1000" to "sat:a")
            verify(exactly = 1) { f.rumble.cancelSlot("10") }
            verify(exactly = 0) { f.rumble.cancelSlot("-1000") }

            // Satellite session drops -> slot -1000 stops immediately.
            satState.value = SatelliteSessionState.Idle
            verify(exactly = 1) { f.rumble.cancelSlot("-1000") }
        }

    @Test
    fun `Moonlight session end cancels bound pad motors and service exit cancels all motors`() =
        runTest(UnconfinedTestDispatcher()) {
            val f = Fixture(this)
            val mlState = MutableStateFlow<MoonlightSessionState>(MoonlightSessionState.Live)
            val mlConn =
                mockk<MoonlightConnection>(relaxed = true) {
                    every { state } returns mlState
                }
            f.mlConns.value = mapOf("moonlight:uid:1" to mlConn)
            f.bindings.value = mapOf("-2000" to "moonlight:uid:1")

            // Streaming stop while Moonlight is live must NOT kill Moonlight rumble.
            f.controller.onStop(mockk<LifecycleOwner>(relaxed = true))
            verify(exactly = 0) { f.rumble.cancelAll() }
            verify(exactly = 0) { f.rumble.cancelSlot("-2000") }

            // Moonlight session drops -> bound pad motor stops immediately.
            mlState.value = MoonlightSessionState.Idle
            verify(exactly = 1) { f.rumble.cancelSlot("-2000") }

            // Service teardown when no sessions remain cancels all motors.
            f.controller.onMoonlightServiceStopped()
            verify(exactly = 1) { f.rumble.cancelAll() }
        }

    @Test
    fun `detaching a Direct USB synthetic pad silences and evicts its tracked slot`() =
        runTest(UnconfinedTestDispatcher()) {
            val f = Fixture(this)
            val padA = PhysicalGamepadRegistry.Device(id = -1000, name = "DualSense", descriptor = "usb-a")
            val padB = PhysicalGamepadRegistry.Device(id = -1001, name = "Xbox", descriptor = "usb-b")
            f.devices.value = mapOf(-1000 to padA, -1001 to padB)

            // Unplug padA while padB stays attached.
            f.devices.value = mapOf(-1001 to padB)
            verify(exactly = 1) { f.rumble.cancelSlot("-1000") }
            verify(exactly = 1) { f.rumble.forgetDirectUsb(-1000) }
            verify(exactly = 0) { f.rumble.forgetDirectUsb(-1001) }
        }

    @Test
    fun `saved Moonlight bindings follow pad descriptor identity regardless of connection order`() {
        val (ctx, backing) = mapBackedPrefs()
        val json = Json { ignoreUnknownKeys = true }
        val repo = MoonlightBindingRepository(ctx, json)
        val padA = RememberedBinding(descriptor = "desc-pad-alpha", hostId = "moonlight:uid:hostA", controllerType = CONTROLLER_TYPE_XBOX)
        val padB =
            RememberedBinding(descriptor = "desc-pad-beta", hostId = "moonlight:uid:hostB", controllerType = CONTROLLER_TYPE_DUALSENSE)
        repo.put(padA)
        repo.put(padB)

        // Next session: ONLY pad B connects (receiving first deviceId = 1), and gets updated.
        val reopened = MoonlightBindingRepository(mapBackedPrefs(backing).first, json)
        val onlyPadB = listOf(PhysicalGamepadRegistry.Device(id = 1, name = "DualSense", descriptor = "desc-pad-beta"))
        val restoredB =
            planMoonlightBindingRestore(
                devices = onlyPadB,
                bindings = emptyMap(),
                remembered = reopened.all(),
                knownHostIds = setOf("moonlight:uid:hostA", "moonlight:uid:hostB"),
            )
        assertEquals(1, restoredB.size)
        assertEquals("moonlight:uid:hostB", restoredB.single().hostId)
        assertEquals(CONTROLLER_TYPE_DUALSENSE, restoredB.single().controllerType)

        // Saving a fresh update for pad B must never clobber pad A's binding record.
        reopened.put(padB.copy(controllerType = CONTROLLER_TYPE_XBOX))
        assertEquals(padA, reopened.get("desc-pad-alpha"))

        // When both reconnect in reverse device-id order, each still restores to its own host.
        val reversed =
            listOf(
                PhysicalGamepadRegistry.Device(id = 1, name = "DualSense", descriptor = "desc-pad-beta"),
                PhysicalGamepadRegistry.Device(id = 2, name = "Xbox", descriptor = "desc-pad-alpha"),
            )
        val restoredBoth =
            planMoonlightBindingRestore(
                devices = reversed,
                bindings = emptyMap(),
                remembered = reopened.all(),
                knownHostIds = setOf("moonlight:uid:hostA", "moonlight:uid:hostB"),
            )
        assertEquals(
            mapOf("1" to "moonlight:uid:hostB", "2" to "moonlight:uid:hostA"),
            restoredBoth.associate { it.slotId to it.hostId },
        )
    }

    private class Fixture(
        scope: TestScope,
    ) {
        val bindings = MutableStateFlow<Map<String, String>>(emptyMap())
        val satConns = MutableStateFlow<Map<String, SatelliteConnection>>(emptyMap())
        val mlConns = MutableStateFlow<Map<String, MoonlightConnection>>(emptyMap())
        val devices = MutableStateFlow<Map<Int, PhysicalGamepadRegistry.Device>>(emptyMap())
        val hub =
            mockk<ConnectionCoordinator> {
                every { this@mockk.bindings } returns this@Fixture.bindings
            }
        val satellite =
            mockk<SatelliteConnectionManager> {
                every { connections } returns satConns
            }
        val moonlight =
            mockk<MoonlightConnectionManager> {
                every { connections } returns mlConns
            }
        val registry =
            mockk<PhysicalGamepadRegistry> {
                every { this@mockk.devices } returns this@Fixture.devices
            }
        val rumble = mockk<RumbleRouter>(relaxed = true)
        val controller =
            RumbleLifecycleController(hub, satellite, moonlight, registry, rumble, scope.backgroundScope).also { it.start() }
    }
}
