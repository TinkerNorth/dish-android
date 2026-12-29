// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.lowpower.LowPowerSignal
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundDiscoveryCoordinatorTest {
    private class TestOwner : LifecycleOwner {
        val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private class MutableLocalNetworkProbe(
        var granted: Boolean = true,
        var requested: Boolean = false,
        private var deniedState: Boolean = false,
    ) : LocalNetworkProbe {
        override fun isGranted(): Boolean = granted

        override fun wasRequested(): Boolean = requested

        override fun markRequested() {
            requested = true
        }

        override fun isDenied(): Boolean = deniedState

        override fun setDenied(denied: Boolean) {
            deniedState = denied
        }
    }

    private fun newFixture(
        granted: Boolean = true,
        probe: MutableLocalNetworkProbe = MutableLocalNetworkProbe(granted = granted),
    ): Fixture {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val satellite = mockk<SatelliteConnectionManager>(relaxed = true)
        val moonlight = mockk<MoonlightConnectionManager>(relaxed = true)
        val playState = MutableStateFlow(PlayState.Idle)
        val play =
            mockk<PlayComposer>(relaxed = true).also { mock ->
                every { mock.state } returns playState
            }
        val lowPowerSignal = LowPowerSignal()
        val coordinator =
            ForegroundDiscoveryCoordinator(
                scope = scope.backgroundScope,
                satellite = satellite,
                moonlight = moonlight,
                play = play,
                lowPowerSignal = lowPowerSignal,
                localNetworkProbe = probe,
            )
        return Fixture(scope, TestOwner(), satellite, moonlight, playState, lowPowerSignal, probe, coordinator)
    }

    private data class Fixture(
        val scope: TestScope,
        val owner: TestOwner,
        val satellite: SatelliteConnectionManager,
        val moonlight: MoonlightConnectionManager,
        val playState: MutableStateFlow<PlayState>,
        val lowPowerSignal: LowPowerSignal,
        val probe: MutableLocalNetworkProbe,
        val coordinator: ForegroundDiscoveryCoordinator,
    )

    @Test
    fun `foreground start triggers immediate discovery and keeps steady loader signal across 12s cadence`() {
        val fx = newFixture(granted = true)
        fx.owner.registry.addObserver(fx.coordinator)

        fx.owner.registry.currentState = Lifecycle.State.STARTED
        fx.scope.runCurrent()

        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)
        assertFalse(fx.coordinator.localNetworkNeedsPermission.value)
        coVerify(exactly = 1) { fx.satellite.sweepDiscoveryOnce() }
        coVerify(exactly = 1) { fx.moonlight.sweepDiscoveryOnce() }

        fx.scope.advanceTimeBy(FOREGROUND_SWEEP_INTERVAL_MS / 2)
        fx.scope.runCurrent()
        assertTrue(
            "foregroundDiscoveryActive stays steady between sweeps so loaders do not flicker",
            fx.coordinator.foregroundDiscoveryActive.value,
        )

        fx.scope.advanceTimeBy(FOREGROUND_SWEEP_INTERVAL_MS)
        fx.scope.runCurrent()
        coVerify(exactly = 2) { fx.satellite.sweepDiscoveryOnce() }
        coVerify(exactly = 2) { fx.moonlight.sweepDiscoveryOnce() }
    }

    @Test
    fun `onStop immediately cancels active sweeps so MulticastLock is released on background or sleep`() {
        val fx = newFixture(granted = true)
        var satCancelled = false
        var mlCancelled = false
        val neverFinishes = CompletableDeferred<Unit>()
        coEvery { fx.satellite.sweepDiscoveryOnce() } coAnswers {
            try {
                neverFinishes.await()
            } catch (e: CancellationException) {
                satCancelled = true
                throw e
            }
        }
        coEvery { fx.moonlight.sweepDiscoveryOnce() } coAnswers {
            try {
                neverFinishes.await()
            } catch (e: CancellationException) {
                mlCancelled = true
                throw e
            }
        }
        fx.owner.registry.addObserver(fx.coordinator)
        fx.owner.registry.currentState = Lifecycle.State.STARTED
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)

        fx.owner.registry.currentState = Lifecycle.State.CREATED
        fx.scope.runCurrent()

        assertFalse(fx.coordinator.foregroundDiscoveryActive.value)
        assertTrue("Satellite sweep must cancel immediately on onStop", satCancelled)
        assertTrue("Moonlight sweep must cancel immediately on onStop", mlCancelled)
    }

    @Test
    fun `activity onStop stops sweeps immediately before ProcessLifecycle timeout even after Connections tab`() {
        val fx = newFixture(granted = true)
        fx.owner.registry.addObserver(fx.coordinator)
        fx.owner.registry.currentState = Lifecycle.State.STARTED
        fx.coordinator.setMainActivityShellState(started = true, onConnectionsTab = true)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)

        fx.coordinator.setMainActivityShellState(started = false, onConnectionsTab = false)
        fx.scope.runCurrent()
        assertFalse(fx.coordinator.foregroundDiscoveryActive.value)

        fx.coordinator.setMainActivityShellState(started = true, onConnectionsTab = false)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)
        coVerify(exactly = 2) { fx.satellite.sweepDiscoveryOnce() }
    }

    @Test
    fun `active controller streaming pauses discovery off Connections and resumes on Connections or Setup`() {
        val fx = newFixture(granted = true)
        fx.owner.registry.addObserver(fx.coordinator)
        fx.owner.registry.currentState = Lifecycle.State.STARTED
        fx.coordinator.setMainActivityShellState(started = true, onConnectionsTab = false)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)

        // Streaming starts on Home/Controllers -> discovery pauses to keep Wi-Fi quiet for 500 Hz input.
        fx.playState.value = PlayState(playing = setOf("0"))
        fx.scope.runCurrent()
        assertFalse(fx.coordinator.foregroundDiscoveryActive.value)

        // Switching explicitly to Connections resumes discovery even while streaming.
        fx.coordinator.setMainActivityShellState(started = true, onConnectionsTab = true)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)

        // Switching back to Home while still streaming pauses again.
        fx.coordinator.setMainActivityShellState(started = true, onConnectionsTab = false)
        fx.scope.runCurrent()
        assertFalse(fx.coordinator.foregroundDiscoveryActive.value)

        // Setup destination while streaming also runs discovery.
        fx.coordinator.setSetupConnectionState(started = true, destinationActive = true)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)

        // Returning to idle streaming resumes Home discovery.
        fx.coordinator.setSetupConnectionState(started = false, destinationActive = false)
        fx.playState.value = PlayState.Idle
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)
    }

    @Test
    fun `full-screen play overlay always suppresses continuous discovery`() {
        val fx = newFixture(granted = true)
        fx.owner.registry.addObserver(fx.coordinator)
        fx.owner.registry.currentState = Lifecycle.State.STARTED
        fx.coordinator.setMainActivityShellState(started = true, onConnectionsTab = true)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)

        fx.coordinator.setInPlayOverlay(true)
        fx.scope.runCurrent()
        assertFalse(fx.coordinator.foregroundDiscoveryActive.value)

        fx.coordinator.setInPlayOverlay(false)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)
    }

    @Test
    fun `API 37 local network gate prevents background sweeps until user grants permission`() {
        val fx = newFixture(granted = false)
        fx.owner.registry.addObserver(fx.coordinator)
        fx.owner.registry.currentState = Lifecycle.State.STARTED
        fx.scope.runCurrent()

        assertTrue(fx.coordinator.localNetworkNeedsPermission.value)
        assertFalse(fx.coordinator.foregroundDiscoveryActive.value)
        assertFalse(fx.coordinator.scanNow())
        coVerify(exactly = 0) { fx.satellite.sweepDiscoveryOnce() }
        coVerify(exactly = 0) { fx.moonlight.sweepDiscoveryOnce() }

        fx.probe.granted = true
        assertTrue(fx.coordinator.refreshPermission())
        fx.scope.runCurrent()

        assertFalse(fx.coordinator.localNetworkNeedsPermission.value)
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)
        coVerify(exactly = 1) { fx.satellite.sweepDiscoveryOnce() }
        coVerify(exactly = 1) { fx.moonlight.sweepDiscoveryOnce() }
    }

    @Test
    fun `scanNow triggers explicit probes on both transports when permission is granted`() {
        val fx = newFixture(granted = true)
        assertEquals(false, fx.coordinator.localNetworkNeedsPermission.value)

        assertTrue(fx.coordinator.scanNow())

        verify(exactly = 1) { fx.satellite.startDiscovery() }
        verify(exactly = 1) { fx.moonlight.startDiscovery() }
    }

    @Test
    fun `OLED dim via LowPowerSignal pauses continuous discovery even on Connections and resumes on wake`() {
        val fx = newFixture(granted = true)
        fx.owner.registry.addObserver(fx.coordinator)
        fx.owner.registry.currentState = Lifecycle.State.STARTED
        fx.coordinator.setMainActivityShellState(started = true, onConnectionsTab = true)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)

        fx.lowPowerSignal.setActive(true)
        fx.scope.runCurrent()
        assertFalse(fx.coordinator.foregroundDiscoveryActive.value)
        verify(atLeast = 1) { fx.satellite.stopDiscovery() }
        verify(atLeast = 1) { fx.moonlight.stopDiscovery() }

        fx.lowPowerSignal.setActive(false)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)
        coVerify(exactly = 2) { fx.satellite.sweepDiscoveryOnce() }
        coVerify(exactly = 2) { fx.moonlight.sweepDiscoveryOnce() }
    }

    @Test
    fun `SetupConnectionActivity keeps foregroundActive true while MainActivity stops and stops immediately on onStop`() {
        val fx = newFixture(granted = true)
        fx.owner.registry.addObserver(fx.coordinator)
        fx.owner.registry.currentState = Lifecycle.State.STARTED
        fx.coordinator.setMainActivityShellState(started = true, onConnectionsTab = false)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)

        // Transitioning from MainActivity to SetupConnectionActivity keeps discovery alive.
        fx.coordinator.setSetupConnectionState(started = true, destinationActive = false)
        fx.coordinator.setMainActivityShellState(started = false, onConnectionsTab = false)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)

        // Streaming while off the destination step pauses continuous sweeps.
        fx.playState.value = PlayState(playing = setOf("0"))
        fx.scope.runCurrent()
        assertFalse(fx.coordinator.foregroundDiscoveryActive.value)

        fx.playState.value = PlayState.Idle
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)

        // Backgrounding SetupConnectionActivity immediately stops discovery.
        fx.coordinator.setSetupConnectionState(started = false, destinationActive = false)
        fx.scope.runCurrent()
        assertFalse(fx.coordinator.foregroundDiscoveryActive.value)
    }

    @Test
    fun `API 37 permanent local network denial transitions localNetworkDenied and clears on Settings grant`() {
        val sharedProbe = MutableLocalNetworkProbe(granted = false)
        val fx = newFixture(probe = sharedProbe)
        fx.owner.registry.addObserver(fx.coordinator)
        fx.owner.registry.currentState = Lifecycle.State.STARTED
        fx.scope.runCurrent()

        assertTrue(fx.coordinator.localNetworkNeedsPermission.value)
        assertFalse(fx.coordinator.localNetworkDenied.value)

        // First soft denial still shows rationale -> not yet permanently denied.
        fx.coordinator.onPermissionResult(granted = false, shouldShowRationale = true)
        fx.scope.runCurrent()
        assertFalse(fx.coordinator.localNetworkDenied.value)

        // Permanent denial (!shouldShowRationale) transitions to Open Settings recovery.
        fx.coordinator.onPermissionResult(granted = false, shouldShowRationale = false)
        fx.scope.runCurrent()
        assertTrue(fx.coordinator.localNetworkDenied.value)
        assertFalse(fx.coordinator.foregroundDiscoveryActive.value)

        // Persisted denial survives across a fresh coordinator instance.
        val relaunched = newFixture(probe = sharedProbe)
        assertTrue(relaunched.coordinator.localNetworkDenied.value)

        // Granting in System Settings clears denial and starts continuous sweeps on resume.
        sharedProbe.granted = true
        assertTrue(fx.coordinator.refreshPermission(shouldShowRationale = false))
        fx.scope.runCurrent()
        assertFalse(fx.coordinator.localNetworkNeedsPermission.value)
        assertFalse(fx.coordinator.localNetworkDenied.value)
        assertTrue(fx.coordinator.foregroundDiscoveryActive.value)
    }
}
