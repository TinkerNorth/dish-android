// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.os.Build
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.model.ScannedBluetoothDevice
import com.tinkernorth.dish.source.bluetooth.BluetoothDeviceScanner
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.system.BluetoothAdapterState
import com.tinkernorth.dish.source.system.BluetoothAdapterStateObserver
import com.tinkernorth.dish.source.system.BluetoothPermissionState
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BluetoothHostPairingViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private lateinit var btRegistry: BluetoothGamepadRegistry
    private lateinit var btScanner: BluetoothDeviceScanner
    private lateinit var btAdapterState: BluetoothAdapterStateObserver
    private lateinit var btPermissionState: BluetoothPermissionStateObserver

    private val adapterFlow = MutableStateFlow(BluetoothAdapterState.ON)
    private val permFlow = MutableStateFlow(BluetoothPermissionState.SATISFIED)
    private val scanFlow = MutableStateFlow(BluetoothDeviceScanner.State())
    private val bondEventsFlow = MutableSharedFlow<BluetoothDeviceScanner.BondEvent>(extraBufferCapacity = 4)
    private val regStatesFlow = MutableStateFlow<Map<String, BluetoothGamepadRegistry.SlotState>>(emptyMap())
    private val regErrorsFlow = MutableSharedFlow<String>(extraBufferCapacity = 4)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        btRegistry =
            mockk(relaxed = true) {
                every { states } returns regStatesFlow
                every { errors } returns regErrorsFlow
            }
        btScanner =
            mockk(relaxed = true) {
                every { state } returns scanFlow
                every { bondEvents } returns bondEventsFlow
            }
        btAdapterState =
            mockk(relaxed = true) {
                every { state } returns adapterFlow
            }
        btPermissionState =
            mockk(relaxed = true) {
                every { state } returns permFlow
            }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun buildVm(
        sdkInt: Int = Build.VERSION_CODES.S,
        nowMs: () -> Long = { 42_000L },
    ) = BluetoothHostPairingViewModel(
        btRegistry = btRegistry,
        btScanner = btScanner,
        btAdapterState = btAdapterState,
        btPermissionState = btPermissionState,
        sdkInt = sdkInt,
        nowMs = nowMs,
    )

    private fun TestScope.collectEvents(vm: BluetoothHostPairingViewModel): List<BluetoothHostPairingEvent> {
        val seen = mutableListOf<BluetoothHostPairingEvent>()
        backgroundScope.launch { vm.events.collect { seen += it } }
        runCurrent()
        return seen
    }

    @Test
    fun `openSheet on pre-P SDK does nothing and never starts registry or scanner`() =
        runTest(dispatcher) {
            val vm = buildVm(sdkInt = Build.VERSION_CODES.O_MR1)
            runCurrent()

            vm.openSheet()
            runCurrent()

            assertFalse(vm.ui.value.open)
            verify(exactly = 0) { btRegistry.start(any(), any(), any()) }
            verify(exactly = 0) { btScanner.start(any()) }
        }

    @Test
    fun `Step 1 defaults to Xbox and does not call btRegistry start until Step 2 action`() =
        runTest(dispatcher) {
            val vm = buildVm()
            runCurrent()

            vm.openSheet()
            runCurrent()

            assertTrue(vm.ui.value.open)
            assertEquals(BluetoothHostStep.PROFILE_PICKER, vm.ui.value.step)
            assertEquals(GamepadProfile.XBOX, vm.ui.value.selectedProfile)
            verify(exactly = 0) { btRegistry.start(any(), any(), any()) }

            vm.selectProfile(GamepadProfile.PLAYSTATION)
            vm.continueToHostPairing()
            runCurrent()

            assertEquals(BluetoothHostStep.HOST_PAIRING, vm.ui.value.step)
            assertEquals(GamepadProfile.PLAYSTATION, vm.ui.value.selectedProfile)
            verify(exactly = 1) { btScanner.start(true) }
            verify(exactly = 0) { btRegistry.start(any(), any(), any()) }
        }

    @Test
    fun `Step 2 with adapter OFF gates cleanly and emits RequestEnableBluetooth`() =
        runTest(dispatcher) {
            adapterFlow.value = BluetoothAdapterState.OFF
            val vm = buildVm()
            val events = collectEvents(vm)

            vm.openSheet()
            vm.continueToHostPairing()
            runCurrent()

            assertEquals(BluetoothHostGate.ADAPTER_OFF, vm.ui.value.gate)
            verify(exactly = 0) { btRegistry.start(any(), any(), any()) }
            verify(exactly = 0) { btScanner.start(any()) }

            vm.onTurnOnBluetoothClicked()
            runCurrent()

            assertTrue(events.contains(BluetoothHostPairingEvent.RequestEnableBluetooth))
        }

    @Test
    fun `Step 2 on API 31+ requests permissions and falls back to OpenAppSettings when permanently denied`() =
        runTest(dispatcher) {
            permFlow.value = BluetoothPermissionState(required = true, connectGranted = false, scanGranted = false)
            val vm = buildVm(sdkInt = Build.VERSION_CODES.S)
            val events = collectEvents(vm)

            vm.openSheet()
            vm.continueToHostPairing()
            runCurrent()

            assertEquals(BluetoothHostGate.NEEDS_PERMISSION, vm.ui.value.gate)
            assertFalse(vm.ui.value.permissionPermanentlyDenied)
            vm.onGrantPermissionClicked()
            runCurrent()
            assertEquals(listOf<BluetoothHostPairingEvent>(BluetoothHostPairingEvent.RequestPermissions), events)

            vm.onPermissionResult(shouldShowRationale = false)
            runCurrent()
            assertTrue(vm.ui.value.permissionPermanentlyDenied)

            vm.onGrantPermissionClicked()
            runCurrent()
            assertEquals(BluetoothHostPairingEvent.OpenAppSettings, events.last())
        }

    @Test
    fun `Step 2 on API 28-30 opens SystemSettings discovery and seeds bonded hosts without blocking`() =
        runTest(dispatcher) {
            val vm = buildVm(sdkInt = Build.VERSION_CODES.Q)
            runCurrent()

            vm.openSheet()
            vm.continueToHostPairing()
            runCurrent()

            assertEquals(BluetoothHostGate.READY, vm.ui.value.gate)
            assertEquals(HostDiscovery.SystemSettings, vm.ui.value.hostDiscovery)
            verify(exactly = 1) { btScanner.start(false) }
        }

    @Test
    fun `picking an already bonded device connects directly without forcing discoverable prompt`() =
        runTest(dispatcher) {
            val vm = buildVm()
            val events = collectEvents(vm)

            vm.openSheet()
            vm.selectProfile(GamepadProfile.PLAYSTATION)
            vm.continueToHostPairing()
            runCurrent()

            val bonded = ScannedBluetoothDevice(mac = "AA:BB:CC:DD:EE:FF", name = "Living Room PC", bonded = true)
            vm.onDeviceClicked(bonded)
            runCurrent()

            assertTrue(events.none { it is BluetoothHostPairingEvent.RequestDiscoverable })
            verify(exactly = 1) {
                btRegistry.start("bt:AA:BB:CC:DD:EE:FF", GamepadProfile.PLAYSTATION, "AA:BB:CC:DD:EE:FF")
            }
            verify(exactly = 1) { btScanner.stop() }
        }

    @Test
    fun `make discoverable starts registry only after grant and stops unconditionally on 120s timeout`() =
        runTest(dispatcher) {
            val vm = buildVm(nowMs = { 99_000L })
            val events = collectEvents(vm)

            vm.openSheet()
            vm.continueToHostPairing()
            vm.onMakeDiscoverableClicked()
            runCurrent()

            assertTrue(events.contains(BluetoothHostPairingEvent.RequestDiscoverable(120)))
            verify(exactly = 0) { btRegistry.start(any(), any(), any()) }

            vm.onDiscoverableResult(granted = false, durationSec = 0)
            runCurrent()
            verify(exactly = 0) { btRegistry.start(any(), any(), any()) }

            vm.onDiscoverableResult(granted = true, durationSec = 120)
            runCurrent()
            verify(exactly = 1) { btRegistry.start("bt-pending-99000", GamepadProfile.XBOX, null) }
            assertEquals(120_000L, vm.ui.value.discoverableUntilElapsedMs)
            assertEquals(120, vm.ui.value.discoverableRemainingSec)

            val statesDuringWindow = mutableListOf<BluetoothHostSheetUi>()
            val collectJob = backgroundScope.launch { vm.ui.collect(statesDuringWindow::add) }
            runCurrent()
            val afterStartCount = statesDuringWindow.size

            // Advancing through 119 s emits ZERO 1 Hz updates to BluetoothHostSheetUi.
            advanceTimeBy(119_000L)
            runCurrent()
            assertEquals(afterStartCount, statesDuringWindow.size)

            advanceTimeBy(1_000L)
            runCurrent()

            verify(exactly = 1) { btRegistry.stop("bt-pending-99000") }
            assertNull(vm.ui.value.discoverableUntilElapsedMs)
            assertEquals(0, vm.ui.value.discoverableRemainingSec)
            assertTrue(vm.ui.value.discoverabilityExpired)
            assertEquals(afterStartCount + 1, statesDuringWindow.size)
            collectJob.cancel()
        }

    @Test
    fun `dismiss or back from discoverable attempt unconditionally stops btRegistry and cancels timer`() =
        runTest(dispatcher) {
            val vm = buildVm(nowMs = { 50_000L })
            runCurrent()

            vm.openSheet()
            vm.continueToHostPairing()
            vm.onDiscoverableResult(granted = true, durationSec = 120)
            runCurrent()

            vm.dismissSheet()
            runCurrent()

            assertFalse(vm.ui.value.open)
            verify(exactly = 1) { btRegistry.stop("bt-pending-50000") }
            verify(atLeast = 1) { btScanner.stop() }

            // Advancing past the original 120s window must not fire a second stop or expiry state.
            advanceTimeBy(125_000L)
            runCurrent()
            verify(exactly = 1) { btRegistry.stop("bt-pending-50000") }
        }

    @Test
    fun `back from Step 2 returns to Step 1 and tears down active pending session`() =
        runTest(dispatcher) {
            val vm = buildVm(nowMs = { 77_000L })
            runCurrent()

            vm.openSheet()
            vm.continueToHostPairing()
            vm.onDiscoverableResult(granted = true, durationSec = 120)
            runCurrent()

            vm.backToProfileStep()
            runCurrent()

            assertTrue(vm.ui.value.open)
            assertEquals(BluetoothHostStep.PROFILE_PICKER, vm.ui.value.step)
            verify(exactly = 1) { btRegistry.stop("bt-pending-77000") }
            verify(atLeast = 1) { btScanner.stop() }
        }

    @Test
    fun `registry error stops pending attempt and surfaces error inside sheet`() =
        runTest(dispatcher) {
            val vm = buildVm(nowMs = { 88_000L })
            runCurrent()

            vm.openSheet()
            vm.continueToHostPairing()
            vm.onDiscoverableResult(granted = true, durationSec = 120)
            runCurrent()

            regErrorsFlow.emit("Bluetooth HID registration rejected")
            runCurrent()

            verify(exactly = 1) { btRegistry.stop("bt-pending-88000") }
            assertEquals("Bluetooth HID registration rejected", vm.ui.value.errorMessage)
            assertEquals(0, vm.ui.value.discoverableRemainingSec)
            assertNull(vm.ui.value.connectingHostName)
        }

    @Test
    fun `connection succeeding closes sheet without calling btRegistry stop`() =
        runTest(dispatcher) {
            val vm = buildVm(nowMs = { 12_000L })
            runCurrent()

            vm.openSheet()
            vm.continueToHostPairing()
            vm.onDiscoverableResult(granted = true, durationSec = 120)
            runCurrent()

            regStatesFlow.value =
                mapOf(
                    "bt:11:22:33:44:55:66" to
                        BluetoothGamepadRegistry.SlotState(
                            registered = true,
                            connected = true,
                            connectedName = "PC",
                            profileName = "Xbox",
                        ),
                )
            runCurrent()

            assertFalse(vm.ui.value.open)
            verify(atLeast = 1) { btScanner.stop() }
            verify(exactly = 0) { btRegistry.stop(any()) }
        }

    @Test
    fun `bonded connect timeout tears down registry, clears connecting state, and surfaces retryable error`() =
        runTest(dispatcher) {
            val vm = buildVm()
            vm.openSheet()
            vm.continueToHostPairing()
            runCurrent()

            val bonded = ScannedBluetoothDevice(mac = "AA:BB:CC:DD:EE:FF", name = "Living Room PC", bonded = true)
            vm.onDeviceClicked(bonded)
            runCurrent()
            assertEquals("Living Room PC", vm.ui.value.connectingHostName)

            advanceTimeBy(15_000L)
            runCurrent()

            verify(exactly = 1) { btRegistry.stop("bt:AA:BB:CC:DD:EE:FF") }
            assertNull(vm.ui.value.connectingHostName)
            assertEquals(
                BluetoothPairingError(BluetoothPairingErrorKind.CONNECT_TIMED_OUT, "Living Room PC"),
                vm.ui.value.pairingError,
            )
            assertTrue(vm.ui.value.canRetryError)

            vm.retryLastAttempt()
            runCurrent()
            verify(exactly = 2) {
                btRegistry.start("bt:AA:BB:CC:DD:EE:FF", GamepadProfile.XBOX, "AA:BB:CC:DD:EE:FF")
            }
        }

    @Test
    fun `bonded connect immediate disconnect to Idle resets connecting state and enables retry`() =
        runTest(dispatcher) {
            val vm = buildVm()
            vm.openSheet()
            vm.continueToHostPairing()
            runCurrent()

            val bonded = ScannedBluetoothDevice(mac = "AA:BB:CC:DD:EE:FF", name = "Desk PC", bonded = true)
            vm.onDeviceClicked(bonded)
            runCurrent()
            assertEquals("Desk PC", vm.ui.value.connectingHostName)

            regStatesFlow.value =
                mapOf(
                    "bt:AA:BB:CC:DD:EE:FF" to
                        BluetoothGamepadRegistry.SlotState(
                            registered = true,
                            connected = false,
                            autoReconnecting = true,
                        ),
                )
            runCurrent()
            assertEquals("Desk PC", vm.ui.value.connectingHostName)

            regStatesFlow.value =
                mapOf(
                    "bt:AA:BB:CC:DD:EE:FF" to
                        BluetoothGamepadRegistry.SlotState(
                            registered = false,
                            connected = false,
                            autoReconnecting = false,
                            acquiring = false,
                        ),
                )
            runCurrent()

            assertNull(vm.ui.value.connectingHostName)
            assertEquals(
                BluetoothPairingError(BluetoothPairingErrorKind.CONNECT_DROPPED, "Desk PC"),
                vm.ui.value.pairingError,
            )
            assertTrue(vm.ui.value.canRetryError)
            verify(exactly = 1) { btRegistry.stop("bt:AA:BB:CC:DD:EE:FF") }
        }

    @Test
    fun `unbonded device selection never dials unbonded MAC directly and bonds before connecting`() =
        runTest(dispatcher) {
            every { btScanner.createBond("11:22:33:44:55:66") } returns true
            val vm = buildVm(nowMs = { 55_000L })
            val events = collectEvents(vm)
            vm.openSheet()
            vm.continueToHostPairing()
            runCurrent()

            val unbonded = ScannedBluetoothDevice(mac = "11:22:33:44:55:66", name = "Steam Deck", bonded = false)
            vm.onDeviceClicked(unbonded)
            runCurrent()

            verify(exactly = 1) { btScanner.createBond("11:22:33:44:55:66") }
            verify(exactly = 1) { btRegistry.start("bt-pending-55000", GamepadProfile.XBOX, null) }
            verify(exactly = 0) { btRegistry.start(any(), any(), eq("11:22:33:44:55:66")) }
            assertEquals("Steam Deck", vm.ui.value.connectingHostName)
            assertTrue(events.none { it is BluetoothHostPairingEvent.RequestDiscoverable })

            bondEventsFlow.emit(BluetoothDeviceScanner.BondEvent.Bonded("11:22:33:44:55:66"))
            runCurrent()

            verify(exactly = 1) { btRegistry.stop("bt-pending-55000") }
            verify(exactly = 1) {
                btRegistry.start("bt:11:22:33:44:55:66", GamepadProfile.XBOX, "11:22:33:44:55:66")
            }
        }

    @Test
    fun `unbonded device selection falls back to discoverable advertising when createBond cannot start`() =
        runTest(dispatcher) {
            every { btScanner.createBond("11:22:33:44:55:66") } returns false
            val vm = buildVm()
            val events = collectEvents(vm)
            vm.openSheet()
            vm.continueToHostPairing()
            runCurrent()

            val unbonded = ScannedBluetoothDevice(mac = "11:22:33:44:55:66", name = "TV", bonded = false)
            vm.onDeviceClicked(unbonded)
            runCurrent()

            verify(exactly = 0) { btRegistry.start(any(), any(), eq("11:22:33:44:55:66")) }
            assertNull(vm.ui.value.connectingHostName)
            assertTrue(events.contains(BluetoothHostPairingEvent.RequestDiscoverable(120)))
        }

    @Test
    fun `unbonded bond failure resets connecting state and surfaces retryable error`() =
        runTest(dispatcher) {
            every { btScanner.createBond("11:22:33:44:55:66") } returns true
            val vm = buildVm(nowMs = { 66_000L })
            vm.openSheet()
            vm.continueToHostPairing()
            runCurrent()

            val unbonded = ScannedBluetoothDevice(mac = "11:22:33:44:55:66", name = "Console", bonded = false)
            vm.onDeviceClicked(unbonded)
            runCurrent()

            bondEventsFlow.emit(BluetoothDeviceScanner.BondEvent.Failed("11:22:33:44:55:66"))
            runCurrent()

            verify(exactly = 1) { btRegistry.stop("bt-pending-66000") }
            assertNull(vm.ui.value.connectingHostName)
            assertEquals(
                BluetoothPairingError(BluetoothPairingErrorKind.PAIRING_FAILED, "Console"),
                vm.ui.value.pairingError,
            )
            assertTrue(vm.ui.value.canRetryError)
        }

    @Test
    fun `cancel mid-connect stops registry, cancels timeout, and clears connecting state without error`() =
        runTest(dispatcher) {
            val vm = buildVm()
            vm.openSheet()
            vm.continueToHostPairing()
            runCurrent()

            val bonded = ScannedBluetoothDevice(mac = "AA:BB:CC:DD:EE:FF", name = "Desk PC", bonded = true)
            vm.onDeviceClicked(bonded)
            runCurrent()
            assertEquals("Desk PC", vm.ui.value.connectingHostName)

            vm.cancelActivePairing()
            runCurrent()

            verify(exactly = 1) { btRegistry.stop("bt:AA:BB:CC:DD:EE:FF") }
            assertTrue(vm.ui.value.open)
            assertNull(vm.ui.value.connectingHostName)
            assertNull(vm.ui.value.pairingError)
            assertNull(vm.ui.value.errorMessage)

            // Advancing past the connect timeout after cancel must not stop again or raise an error.
            advanceTimeBy(20_000L)
            runCurrent()
            verify(exactly = 1) { btRegistry.stop("bt:AA:BB:CC:DD:EE:FF") }
            assertNull(vm.ui.value.pairingError)
        }
}
