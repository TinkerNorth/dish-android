// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.WireProjection
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.model.capabilitySetOf
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.NINTENDO
import com.tinkernorth.dish.core.net.moonlight.PLAYSTATION
import com.tinkernorth.dish.core.net.moonlight.XBOX
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.bluetooth.SteamBleManager
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.inputrate.InputRateStore
import com.tinkernorth.dish.source.lowpower.LowPowerSignal
import com.tinkernorth.dish.source.sensor.BatteryValidator
import com.tinkernorth.dish.source.sensor.BatteryValidator.BatterySample
import com.tinkernorth.dish.source.store.BatteryStatusStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.UsbPathPreferenceStore
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.PollRateStore
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.source.usb.UsbPhase
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {
    private val dispatcher: TestDispatcher = StandardTestDispatcher()
    private lateinit var hub: ConnectionCoordinator
    private lateinit var satellite: SatelliteConnectionManager
    private lateinit var gamepadRegistry: PhysicalGamepadRegistry
    private lateinit var batteryStore: BatteryStatusStore
    private lateinit var motionEnabledStore: MotionEnabledStore
    private lateinit var capabilityComposer: CapabilityComposer
    private lateinit var native: PhysicalInputNative
    private lateinit var pathPrefs: UsbPathPreferenceStore
    private lateinit var usbGamepadManager: UsbGamepadManager
    private lateinit var steamBle: SteamBleManager
    private val steamBlePermissionNeeded = MutableStateFlow(false)
    private lateinit var inputRateStore: InputRateStore
    private lateinit var pollRateStore: PollRateStore
    private val hostFeaturesStore = SatelliteHostFeaturesStore()
    private lateinit var vm: MainViewModel

    private val connectionsFlow = MutableStateFlow<List<ConnectionSummary>>(emptyList())
    private val bindingsFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    private val devicesFlow = MutableStateFlow<Map<Int, PhysicalGamepadRegistry.Device>>(emptyMap())
    private val usbControllersFlow = MutableStateFlow<Map<Int, UsbController>>(emptyMap())
    private val wireFlow = MutableStateFlow<Map<String, WireProjection>>(emptyMap())
    private val capabilityStateFlow = MutableStateFlow<Map<String, SlotCapabilities>>(emptyMap())
    private val satelliteEvents = MutableSharedFlow<ConnectionEvent>(extraBufferCapacity = 8)
    private val moonlightSessions = MutableStateFlow<Map<String, MoonlightConnection>>(emptyMap())

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        hub = mockk(relaxed = true)
        satellite = mockk(relaxed = true)
        gamepadRegistry = mockk(relaxed = true)
        batteryStore = BatteryStatusStore()
        motionEnabledStore =
            MotionEnabledStore(
                mockk(relaxed = true) { every { all() } returns emptyList() },
            )
        capabilityStateFlow.value = emptyMap()
        capabilityComposer =
            mockk(relaxed = true) {
                every { state } returns capabilityStateFlow
                every { wireProjection } returns wireFlow
            }
        native = mockk(relaxed = true)
        pathPrefs = mockk(relaxed = true)
        usbGamepadManager = mockk(relaxed = true)
        every { usbGamepadManager.controllers } returns usbControllersFlow
        steamBle = mockk(relaxed = true)
        every { steamBle.permissionNeeded } returns steamBlePermissionNeeded
        every { hub.connections } returns connectionsFlow
        every { hub.bindings } returns bindingsFlow
        every { hub.moonlightSessions } returns moonlightSessions
        every { gamepadRegistry.devices } returns devicesFlow
        every { gamepadRegistry.frameworkCapsFor(any(), any()) } returns null
        every { satellite.events } returns satelliteEvents
        every { satellite.connections } returns MutableStateFlow(emptyMap())
        every { pathPrefs.state } returns MutableStateFlow(emptyMap())
        inputRateStore =
            InputRateStore(
                gamepadRegistry,
                native,
                LowPowerSignal(),
                CoroutineScope(SupervisorJob()),
            )
        pollRateStore = PollRateStore()
        val context = mockk<Context>(relaxed = true)
        vm =
            MainViewModel(
                context,
                satellite,
                hub,
                PhysicalPadSources(gamepadRegistry, native, usbGamepadManager, pathPrefs, steamBle),
                motionEnabledStore,
                capabilityComposer,
                MainTelemetrySources(batteryStore, inputRateStore, pollRateStore),
                SatelliteHostFacts(
                    features = hostFeaturesStore,
                    runtime = mockk(),
                    motionBackend = mockk(),
                    catalog = mockk(),
                    capabilities = mockk(),
                ),
            )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a Steam Controller the Bluetooth permission keeps from being a controller asks for it`() =
        runTest(dispatcher) {
            val seen = mutableListOf<MainEvent>()
            backgroundScope.launch { vm.events.toList(seen) }
            dispatcher.scheduler.runCurrent()
            steamBlePermissionNeeded.value = true
            dispatcher.scheduler.runCurrent()
            assertEquals(listOf<MainEvent>(MainEvent.ShowSteamBlePermissionNeeded), seen)
        }

    @Test
    fun `nothing is asked while no Steam Controller needs the Bluetooth permission`() =
        runTest(dispatcher) {
            val seen = mutableListOf<MainEvent>()
            backgroundScope.launch { vm.events.toList(seen) }
            dispatcher.scheduler.runCurrent()
            assertTrue(seen.isEmpty())
        }

    @Test
    fun `initial state has virtual slot only and no connections`() =
        runTest(dispatcher) {
            dispatcher.scheduler.runCurrent()
            val st = vm.uiState.value
            assertEquals(1, st.slots.size)
            assertEquals(VIRTUAL_SLOT_ID, st.slots.first().id)
            assertEquals(SlotInputType.VIRTUAL, st.slots.first().inputType)
            assertTrue(st.connections.isEmpty())
        }

    @Test
    fun `registry device appears as a physical slot keyed by device id`() =
        runTest(dispatcher) {
            devicesFlow.value =
                mapOf(42 to PhysicalGamepadRegistry.Device(42, "Xbox Wireless Controller"))
            dispatcher.scheduler.runCurrent()

            val slots = vm.uiState.value.slots
            assertEquals(2, slots.size)
            val added = slots.first { it.inputType == SlotInputType.PHYSICAL }
            assertEquals("42", added.id)
            assertEquals(42, added.physicalDeviceId)
            assertEquals("Xbox Wireless Controller", added.name)
        }

    @Test
    fun `re-emitting the same device id does not duplicate the slot`() =
        runTest(dispatcher) {
            val pad = PhysicalGamepadRegistry.Device(7, "A")
            devicesFlow.value = mapOf(7 to pad)
            devicesFlow.value = mapOf(7 to pad)
            dispatcher.scheduler.runCurrent()

            assertEquals(2, vm.uiState.value.slots.size)
        }

    @Test
    fun `dropping a device id removes the matching slot`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(3 to PhysicalGamepadRegistry.Device(3, "Pad"))
            dispatcher.scheduler.runCurrent()
            devicesFlow.value = emptyMap()
            dispatcher.scheduler.runCurrent()

            val slots = vm.uiState.value.slots
            assertEquals(1, slots.size)
            assertEquals(VIRTUAL_SLOT_ID, slots.first().id)
        }

    @Test
    fun `measured input rates and the screen peak reach ui state keyed by slot id`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(7 to PhysicalGamepadRegistry.Device(7, "Pad"))
            every { native.getDeviceInputEventCount(7) } returns 0L
            inputRateStore.sampleAll(nowMs = 1000L)
            every { native.getDeviceInputEventCount(7) } returns 60L
            repeat(60) { inputRateStore.recordScreenSample() }
            inputRateStore.sampleAll(nowMs = 1500L)
            dispatcher.scheduler.runCurrent()

            val st = vm.uiState.value
            assertEquals(120, st.inputRates["7"]?.controllerHz)
            assertEquals(120, st.inputRates["7"]?.controllerPeakHz)
            assertEquals(120, st.screenPeakHz)
        }

    @Test
    fun `rates for a slot that is no longer present are not surfaced`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(7 to PhysicalGamepadRegistry.Device(7, "Pad"))
            every { native.getDeviceInputEventCount(7) } returns 0L
            inputRateStore.sampleAll(nowMs = 1000L)
            every { native.getDeviceInputEventCount(7) } returns 60L
            inputRateStore.sampleAll(nowMs = 1500L)
            devicesFlow.value = emptyMap()
            inputRateStore.sampleAll(nowMs = 2000L)
            dispatcher.scheduler.runCurrent()

            assertEquals(0, vm.uiState.value.inputRates.size)
        }

    @Test
    fun `bindSlot delegates to hub with the slot's remembered type`() {
        every { hub.satTypes } returns
            kotlinx.coroutines.flow.MutableStateFlow(
                mapOf(("s:1" to "slot-X") to com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION),
            )
        vm.bindSlot(slotId = "slot-X", connectionId = "s:1")
        verify { hub.bind("slot-X", "s:1", com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION) }
    }

    @Test
    fun `bindSlot falls back to Xbox only when no choice was ever made`() {
        every { hub.satTypes } returns kotlinx.coroutines.flow.MutableStateFlow(emptyMap())
        vm.bindSlot(slotId = "slot-X", connectionId = "s:1")
        verify { hub.bind("slot-X", "s:1", com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX) }
    }

    @Test
    fun `unbindSlot delegates to hub`() {
        vm.unbindSlot(slotId = "slot-X")
        verify { hub.unbind("slot-X") }
    }

    private fun capsAvailable(vararg features: Feature): SlotCapabilities =
        SlotCapabilities(
            controller = capabilitySetOf(*features),
            transport = capabilitySetOf(*features),
            type = capabilitySetOf(*features),
            host = capabilitySetOf(*features),
            userEnabled = CapabilitySet.EMPTY,
            runtimeDown = CapabilitySet.EMPTY,
        )

    @Test
    fun `host compat projects each satellite's protocol verdict for the update chips`() =
        runTest(dispatcher) {
            hostFeaturesStore.noteProtocolVersion("satellite:old", 1)
            hostFeaturesStore.noteProtocolVersion("satellite:current", DISH_PROTOCOL_CURRENT)
            dispatcher.scheduler.runCurrent()

            val compat = vm.uiState.value.hostCompat
            assertEquals(DishProtocolCompat.SATELLITE_UPDATE_AVAILABLE, compat["satellite:old"])
            assertEquals(DishProtocolCompat.CURRENT, compat["satellite:current"])
        }

    @Test
    fun `pointer ui offers the virtual slot only the mouse surface`() =
        runTest(dispatcher) {
            every { capabilityComposer.touchpadWireMode(VIRTUAL_SLOT_ID) } returns "ds4"
            every { capabilityComposer.touchpadSource(VIRTUAL_SLOT_ID) } returns
                com.tinkernorth.dish.composer.TouchpadSource.PHONE
            capabilityStateFlow.value =
                mapOf(VIRTUAL_SLOT_ID to capsAvailable(Feature.TOUCHPAD, Feature.MOUSE))
            dispatcher.scheduler.runCurrent()

            val ui =
                vm.uiState.value.pointerBySlot
                    .getValue(VIRTUAL_SLOT_ID)
            assertEquals("ds4", ui.mode)
            assertEquals(false, ui.touchpadOpenable)
            assertTrue(ui.mouseOpenable)
        }

    @Test
    fun `pointer ui offers a phone-sourced physical slot both surfaces the path carries`() =
        runTest(dispatcher) {
            every { capabilityComposer.touchpadWireMode("9") } returns "ds4"
            every { capabilityComposer.touchpadSource("9") } returns
                com.tinkernorth.dish.composer.TouchpadSource.PHONE
            capabilityStateFlow.value = mapOf("9" to capsAvailable(Feature.TOUCHPAD, Feature.MOUSE))
            dispatcher.scheduler.runCurrent()

            val ui =
                vm.uiState.value.pointerBySlot
                    .getValue("9")
            assertTrue(ui.touchpadOpenable)
            assertTrue(ui.mouseOpenable)
            assertTrue(ui.anyOpenable)
        }

    @Test
    fun `pointer ui blocks both surfaces for a pad that streams its own trackpad`() =
        runTest(dispatcher) {
            every { capabilityComposer.touchpadWireMode("9") } returns "ds4"
            every { capabilityComposer.touchpadSource("9") } returns
                com.tinkernorth.dish.composer.TouchpadSource.PAD
            capabilityStateFlow.value = mapOf("9" to capsAvailable(Feature.TOUCHPAD, Feature.MOUSE))
            dispatcher.scheduler.runCurrent()

            val ui =
                vm.uiState.value.pointerBySlot
                    .getValue("9")
            assertEquals(false, ui.touchpadOpenable)
            assertEquals(false, ui.mouseOpenable)
            assertEquals(false, ui.anyOpenable)
        }

    @Test
    fun `a mouse overlay changes the live touchpad mode even when capabilities stay fixed`() =
        runTest(dispatcher) {
            every { capabilityComposer.touchpadWireMode("9") } returns "ds4"
            every { capabilityComposer.touchpadSource("9") } returns
                com.tinkernorth.dish.composer.TouchpadSource.PHONE
            capabilityStateFlow.value = mapOf("9" to capsAvailable(Feature.TOUCHPAD, Feature.MOUSE))
            wireFlow.value = mapOf("9" to WireProjection(0, "ds4"))
            dispatcher.scheduler.runCurrent()
            val before = vm.uiState.value.pointerBySlot
            assertEquals("ds4", before.getValue("9").mode)

            every { capabilityComposer.touchpadWireMode("9") } returns "mouse"
            wireFlow.value = mapOf("9" to WireProjection(0, "mouse"))
            dispatcher.scheduler.runCurrent()
            val after = vm.uiState.value.pointerBySlot
            assertEquals("mouse", after.getValue("9").mode)
        }

    @Test
    fun `pointer ui never offers a mouse the host withholds`() =
        runTest(dispatcher) {
            every { capabilityComposer.touchpadWireMode("9") } returns "off"
            every { capabilityComposer.touchpadSource("9") } returns
                com.tinkernorth.dish.composer.TouchpadSource.PHONE
            capabilityStateFlow.value = mapOf("9" to capsAvailable(Feature.GAMEPAD))
            dispatcher.scheduler.runCurrent()

            val ui =
                vm.uiState.value.pointerBySlot
                    .getValue("9")
            assertEquals(false, ui.touchpadOpenable)
            assertEquals(false, ui.mouseOpenable)
        }

    @Test
    fun `setSatelliteControllerType delegates to hub`() {
        vm.setSatelliteControllerType(connectionId = "s:1", slotId = "slot-X", type = 1)
        verify { hub.setSatelliteControllerType("s:1", "slot-X", 1) }
    }

    @Test
    fun `setMotionEnabled writes through to the motion store`() {
        vm.setMotionEnabled(slotId = "9", enabled = false)
        assertEquals(false, motionEnabledStore.state.value["9"])
        assertEquals(false, motionEnabledStore.isEnabled("9"))
    }

    @Test
    fun `isMotionEnabled defaults to true for a slot that has not been toggled`() {
        assertTrue(vm.isMotionEnabled("never-touched"))
    }

    @Test
    fun `motionEnabled flow forwards the underlying store state`() {
        vm.setMotionEnabled(slotId = "virtual", enabled = false)
        assertEquals(false, vm.motionEnabled.value["virtual"])
    }

    @Test
    fun `hub bindings are reflected as boundConnectionId on slots`() =
        runTest(dispatcher) {
            val summary =
                ConnectionSummary(
                    id = "s:1",
                    kind = ConnectionKind.SATELLITE,
                    label = "PC",
                    detail = "1.1.1.1",
                    live = LinkState.Connected,
                    boundSlotIds = listOf(VIRTUAL_SLOT_ID),
                )
            connectionsFlow.value = listOf(summary)
            bindingsFlow.value = mapOf(VIRTUAL_SLOT_ID to "s:1")
            dispatcher.scheduler.runCurrent()

            val virtual =
                vm.uiState.value.slots
                    .first { it.id == VIRTUAL_SLOT_ID }
            assertEquals("s:1", virtual.boundConnectionId)
            assertEquals(summary, virtual.boundStatus)
        }

    @Test
    fun `battery store sample is surfaced onto the matching slot`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(9 to PhysicalGamepadRegistry.Device(9, "Pad"))
            batteryStore.put(
                "9",
                BatterySample(72, com.tinkernorth.dish.source.sensor.BatteryValidator.STATUS_DISCHARGING),
            )
            dispatcher.scheduler.runCurrent()

            val pad =
                vm.uiState.value.slots
                    .first { it.id == "9" }
            assertEquals(72, pad.battery?.level)
            assertEquals(false, pad.battery?.charging)
        }

    @Test
    fun `slot with no reported battery has a null battery field`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(9 to PhysicalGamepadRegistry.Device(9, "Pad"))
            dispatcher.scheduler.runCurrent()

            assertNull(
                vm.uiState.value.slots
                    .first { it.id == "9" }
                    .battery,
            )
        }

    @Test
    fun `unbound slot has null bound fields`() =
        runTest(dispatcher) {
            connectionsFlow.value = emptyList()
            bindingsFlow.value = emptyMap()
            dispatcher.scheduler.runCurrent()

            val virtual =
                vm.uiState.value.slots
                    .first { it.id == VIRTUAL_SLOT_ID }
            assertNull(virtual.boundConnectionId)
            assertNull(virtual.boundStatus)
        }

    @Test
    fun `gamepadSkinFor maps each satellite type to its own skin`() =
        runTest(dispatcher) {
            bindToKind(
                ConnectionKind.SATELLITE,
                mapOf(VIRTUAL_SLOT_ID to com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE),
            )
            assertEquals(GamepadSkin.DualSense, vm.gamepadSkinFor(VIRTUAL_SLOT_ID))

            bindToKind(
                ConnectionKind.SATELLITE,
                mapOf(VIRTUAL_SLOT_ID to com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX),
            )
            assertEquals(GamepadSkin.Xbox360, vm.gamepadSkinFor(VIRTUAL_SLOT_ID))
        }

    @Test
    fun `gamepadSkinFor maps a moonlight Xbox pick to the Xbox skin despite the id collision`() =
        runTest(dispatcher) {
            bindToKind(ConnectionKind.MOONLIGHT, mapOf(VIRTUAL_SLOT_ID to XBOX))
            assertEquals(GamepadSkin.Xbox, vm.gamepadSkinFor(VIRTUAL_SLOT_ID))

            bindToKind(ConnectionKind.MOONLIGHT, mapOf(VIRTUAL_SLOT_ID to NINTENDO))
            assertEquals(GamepadSkin.Switch, vm.gamepadSkinFor(VIRTUAL_SLOT_ID))
        }

    @Test
    fun `gamepadSkinFor resolves moonlight Auto by whether the source has motion`() =
        runTest(dispatcher) {
            every {
                capabilityComposer.capabilityForCandidate(
                    VIRTUAL_SLOT_ID,
                    XBOX,
                    ConnectionKind.MOONLIGHT,
                    "c:1",
                )
            } returns SlotCapabilities.NONE.copy(controller = capabilitySetOf(Feature.MOTION))
            bindToKind(ConnectionKind.MOONLIGHT, emptyMap())
            assertEquals(GamepadSkin.PlayStation, vm.gamepadSkinFor(VIRTUAL_SLOT_ID))

            every {
                capabilityComposer.capabilityForCandidate(
                    VIRTUAL_SLOT_ID,
                    XBOX,
                    ConnectionKind.MOONLIGHT,
                    "c:1",
                )
            } returns SlotCapabilities.NONE
            assertEquals(GamepadSkin.Xbox, vm.gamepadSkinFor(VIRTUAL_SLOT_ID))
        }

    // The Moonlight session on host c:1, holding [slotId]'s pad as [heldType].
    private fun holdPadAs(
        slotId: String,
        heldType: Int,
    ) {
        val host = MoonlightHost(name = "PC", address = "10.0.0.5", uniqueId = "abc")
        val session = MoonlightConnection("c:1", host, TestScope(dispatcher), dispatcher)
        session.acquirePad(slotId, heldType, capabilities = HELD_PAD_CAPS, supportedButtons = HELD_PAD_BUTTONS)
        moonlightSessions.value = mapOf("c:1" to session)
    }

    @Test
    fun `gamepadSkinFor shows a held moonlight pad as the type its host was told, not a newer pick`() =
        runTest(dispatcher) {
            bindToKind(ConnectionKind.MOONLIGHT, mapOf(VIRTUAL_SLOT_ID to NINTENDO))
            holdPadAs(VIRTUAL_SLOT_ID, PLAYSTATION)
            assertEquals(GamepadSkin.PlayStation, vm.gamepadSkinFor(VIRTUAL_SLOT_ID))
        }

    @Test
    fun `gamepadSkinFor keeps a held moonlight Auto pad as announced after its source gains motion`() =
        runTest(dispatcher) {
            every {
                capabilityComposer.capabilityForCandidate(VIRTUAL_SLOT_ID, XBOX, ConnectionKind.MOONLIGHT, "c:1")
            } returns SlotCapabilities.NONE.copy(controller = capabilitySetOf(Feature.MOTION))
            bindToKind(ConnectionKind.MOONLIGHT, emptyMap())
            holdPadAs(VIRTUAL_SLOT_ID, XBOX)
            assertEquals(GamepadSkin.Xbox, vm.gamepadSkinFor(VIRTUAL_SLOT_ID))
        }

    @Test
    fun `gamepadSkinFor resolves a moonlight slot the session holds no pad for from its pick`() =
        runTest(dispatcher) {
            bindToKind(ConnectionKind.MOONLIGHT, mapOf(VIRTUAL_SLOT_ID to NINTENDO))
            holdPadAs("9", PLAYSTATION)
            assertEquals(GamepadSkin.Switch, vm.gamepadSkinFor(VIRTUAL_SLOT_ID))
        }

    @Test
    fun `gamepadSkinFor reads a bluetooth host's skin from the profile name`() =
        runTest(dispatcher) {
            connectionsFlow.value =
                listOf(
                    ConnectionSummary(
                        id = "c:1",
                        kind = ConnectionKind.BLUETOOTH,
                        label = "PC",
                        detail = "",
                        live = LinkState.Connected,
                        boundSlotIds = listOf(VIRTUAL_SLOT_ID),
                        btProfile = "PlayStation",
                    ),
                )
            bindingsFlow.value = mapOf(VIRTUAL_SLOT_ID to "c:1")
            dispatcher.scheduler.runCurrent()

            assertEquals(GamepadSkin.PlayStation, vm.gamepadSkinFor(VIRTUAL_SLOT_ID))
        }

    @Test
    fun `gamepadSkinFor falls back to the satellite default skin for an unbound slot`() =
        runTest(dispatcher) {
            dispatcher.scheduler.runCurrent()
            assertEquals(GamepadSkin.Xbox360, vm.gamepadSkinFor(VIRTUAL_SLOT_ID))
        }

    private fun bindToKind(
        kind: ConnectionKind,
        types: Map<String, Int>,
    ) {
        connectionsFlow.value =
            listOf(
                ConnectionSummary(
                    id = "c:1",
                    kind = kind,
                    label = "Host",
                    detail = "",
                    live = LinkState.Connected,
                    boundSlotIds = listOf(VIRTUAL_SLOT_ID),
                    satelliteControllerTypes = types,
                ),
            )
        bindingsFlow.value = mapOf(VIRTUAL_SLOT_ID to "c:1")
        dispatcher.scheduler.runCurrent()
    }

    private fun synthetic(
        id: Int,
        vid: Int,
        pid: Int,
        pollRateHz: Int = 0,
    ) = PhysicalGamepadRegistry.Device(
        id = id,
        name = "Pad",
        isUsbSynthetic = true,
        pollRateHz = pollRateHz,
        vendorId = vid,
        productId = pid,
    )

    private fun routed(
        id: Int,
        vid: Int,
        pid: Int,
        disconnecting: Boolean = false,
        transport: Transport = Transport.Usb,
    ) = PhysicalGamepadRegistry.Device(
        id = id,
        name = "Pad",
        disconnectingTimeLeftSec = if (disconnecting) 3 else null,
        isUsbSynthetic = false,
        vendorId = vid,
        productId = pid,
        transport = transport,
    )

    @Test
    fun `synthetic device appears as a Direct-mode physical slot`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(-1000 to synthetic(-1000, 1, 2, pollRateHz = 1000))
            dispatcher.scheduler.runCurrent()

            val slot =
                vm.uiState.value.slots
                    .first { it.inputType == SlotInputType.PHYSICAL }
            assertEquals("-1000", slot.id)
            assertEquals(
                InputPathMode.Direct,
                vm.uiState.value.pathCards["-1000"]
                    ?.currentMode,
            )
        }

    @Test
    fun `a routed twin of a claimed synthetic is hidden from the slot list`() =
        runTest(dispatcher) {
            devicesFlow.value =
                mapOf(
                    -1000 to synthetic(-1000, 1, 2),
                    50 to routed(50, 1, 2),
                )
            dispatcher.scheduler.runCurrent()

            val physical =
                vm.uiState.value.slots
                    .filter { it.inputType == SlotInputType.PHYSICAL }
            assertEquals(1, physical.size)
            assertEquals("-1000", physical.first().id)
        }

    @Test
    fun `a second identical routed controller stays visible alongside one synthetic`() =
        runTest(dispatcher) {
            devicesFlow.value =
                mapOf(
                    -1000 to synthetic(-1000, 1, 2),
                    50 to routed(50, 1, 2),
                    51 to routed(51, 1, 2),
                )
            dispatcher.scheduler.runCurrent()

            val ids =
                vm.uiState.value.slots
                    .filter { it.inputType == SlotInputType.PHYSICAL }
                    .map { it.id }
            assertEquals(2, ids.size)
            assertTrue(ids.contains("-1000"))
        }

    @Test
    fun `the disconnecting twin is hidden first, keeping the live duplicate listed`() =
        runTest(dispatcher) {
            devicesFlow.value =
                mapOf(
                    -1000 to synthetic(-1000, 1, 2),
                    50 to routed(50, 1, 2, disconnecting = false),
                    51 to routed(51, 1, 2, disconnecting = true),
                )
            dispatcher.scheduler.runCurrent()

            val ids =
                vm.uiState.value.slots
                    .filter { it.inputType == SlotInputType.PHYSICAL }
                    .map { it.id }
            assertTrue("live duplicate kept", ids.contains("50"))
            assertTrue("disconnecting twin hidden", !ids.contains("51"))
        }

    @Test
    fun `recognised routed controller reads as Standard until it actually claims`() =
        runTest(dispatcher) {
            every { native.isKnownFastLaneModel(0x045E, 0x028E) } returns true
            devicesFlow.value = mapOf(60 to routed(60, 0x045E, 0x028E))
            dispatcher.scheduler.runCurrent()

            val card = vm.uiState.value.pathCards["60"]
            // Recognised (Direct offered, no risk), but the switch shows the live Standard mode until a
            // synthetic is actually claimed; it must never pre-select Direct.
            assertEquals(InputPathMode.Standard, card?.currentMode)
            assertEquals(PathChoice.Standard, card?.selected)
            assertEquals(PathRisk.None, card?.risk)
        }

    @Test
    fun `a bluetooth controller's card reports bluetooth and offers no direct path`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(70 to routed(70, 1, 2, transport = Transport.Bluetooth))
            dispatcher.scheduler.runCurrent()

            val card = vm.uiState.value.pathCards["70"]
            assertEquals(Transport.Bluetooth, card?.transport)
            assertEquals(false, card?.directAvailable)
        }

    @Test
    fun `a routed touch-capable usb pad surfaces a direct suggestion on its card`() =
        runTest(dispatcher) {
            every { native.modelHasTouchpad(0x054C, 0x09CC) } returns true
            devicesFlow.value = mapOf(80 to routed(80, 0x054C, 0x09CC))
            dispatcher.scheduler.runCurrent()

            val card = vm.uiState.value.pathCards["80"]
            assertTrue(card?.suggestDirectForTouch == true)
        }

    @Test
    fun `a routed pad with no trackpad gets no direct suggestion`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(81 to routed(81, 0x045E, 0x028E))
            dispatcher.scheduler.runCurrent()

            val card = vm.uiState.value.pathCards["81"]
            assertEquals(false, card?.suggestDirectForTouch)
        }

    @Test
    fun `a touch-capable pad already on direct gets no suggestion`() =
        runTest(dispatcher) {
            every { native.modelHasTouchpad(0x054C, 0x09CC) } returns true
            devicesFlow.value = mapOf(-2000 to synthetic(-2000, 0x054C, 0x09CC))
            dispatcher.scheduler.runCurrent()

            val card = vm.uiState.value.pathCards["-2000"]
            assertEquals(false, card?.suggestDirectForTouch)
        }

    @Test
    fun `a bluetooth touch-capable pad gets no direct suggestion`() =
        runTest(dispatcher) {
            every { native.modelHasTouchpad(0x054C, 0x09CC) } returns true
            devicesFlow.value = mapOf(82 to routed(82, 0x054C, 0x09CC, transport = Transport.Bluetooth))
            dispatcher.scheduler.runCurrent()

            val card = vm.uiState.value.pathCards["82"]
            assertEquals(false, card?.suggestDirectForTouch)
        }

    @Test
    fun `a bluetooth pad with a plugged usb twin surfaces the wired switch on its card`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(90 to routed(90, 0x1949, 0x0419, transport = Transport.Bluetooth))
            usbControllersFlow.value =
                mapOf(
                    ((0x1949 shl 16) or 0x041A) to
                        UsbController(
                            vendorId = 0x1949,
                            productId = 0x041A,
                            name = "Amazon Luna Controller",
                            phase = UsbPhase.Routed,
                        ),
                )
            dispatcher.scheduler.runCurrent()

            assertTrue(
                vm.uiState.value.pathCards["90"]
                    ?.wiredSwitchAvailable == true,
            )
        }

    @Test
    fun `a bluetooth pad with no tracked usb twin gets no wired switch`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(91 to routed(91, 0x1949, 0x0419, transport = Transport.Bluetooth))
            dispatcher.scheduler.runCurrent()

            assertEquals(
                false,
                vm.uiState.value.pathCards["91"]
                    ?.wiredSwitchAvailable,
            )
        }

    @Test
    fun `the virtual slot has no path card`() =
        runTest(dispatcher) {
            dispatcher.scheduler.runCurrent()
            assertNull(vm.uiState.value.pathCards[VIRTUAL_SLOT_ID])
        }

    @Test
    fun `every physical slot has a path card and the virtual slot does not`() =
        runTest(dispatcher) {
            devicesFlow.value =
                mapOf(
                    -1000 to synthetic(-1000, 1, 2),
                    60 to routed(60, 0x045E, 0x028E),
                )
            dispatcher.scheduler.runCurrent()

            val physicalIds =
                vm.uiState.value.slots
                    .filter { it.inputType == SlotInputType.PHYSICAL }
                    .map { it.id }
                    .toSet()
            assertEquals(physicalIds, vm.uiState.value.pathCards.keys)
        }

    @Test
    fun `a device held mid-switch surfaces a restoring path card`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(-1000 to synthetic(-1000, 1, 2).copy(transitioning = true))
            dispatcher.scheduler.runCurrent()

            assertEquals(
                true,
                vm.uiState.value.pathCards["-1000"]
                    ?.restoring,
            )
        }

    private fun collectEvents(): Pair<MutableList<MainEvent>, kotlinx.coroutines.Job> {
        val events = mutableListOf<MainEvent>()
        val job = kotlinx.coroutines.CoroutineScope(dispatcher).launch { vm.events.collect { events += it } }
        dispatcher.scheduler.runCurrent()
        return events to job
    }

    @Test
    fun `a pairing required event becomes a pairing dialog keyed by the stable id`() =
        runTest(dispatcher) {
            val (events, job) = collectEvents()
            val server = DiscoveredServer(name = "PC", ip = "10.0.0.2", machineId = "m-1")

            satelliteEvents.emit(ConnectionEvent.PairingRequired(server))
            dispatcher.scheduler.runCurrent()

            assertEquals(listOf(MainEvent.ShowPairingDialog(satelliteConnectionIdFor(server))), events)
            job.cancel()
        }

    @Test
    fun `a connection error becomes a connection-error event`() =
        runTest(dispatcher) {
            val (events, job) = collectEvents()

            satelliteEvents.emit(ConnectionEvent.Error(ConnectionError.ServerUnreachable))
            dispatcher.scheduler.runCurrent()

            assertEquals(listOf(MainEvent.ShowConnectionError(ConnectionError.ServerUnreachable)), events)
            job.cancel()
        }

    @Test
    fun `setInputPath for a known pad sets the model's path choice`() {
        devicesFlow.value = mapOf(60 to routed(60, 0x045E, 0x028E))

        vm.setInputPath("60", PathChoice.Direct)

        verify { usbGamepadManager.setPathChoice(0x045E, 0x028E, PathChoice.Direct) }
    }

    @Test
    fun `setInputPath for the virtual slot does nothing`() {
        vm.setInputPath(VIRTUAL_SLOT_ID, PathChoice.Direct)

        verify(exactly = 0) { usbGamepadManager.setPathChoice(any(), any(), any()) }
    }

    @Test
    fun `setInputPath for a device the registry does not know does nothing`() {
        vm.setInputPath("77", PathChoice.Standard)

        verify(exactly = 0) { usbGamepadManager.setPathChoice(any(), any(), any()) }
    }

    @Test
    fun `a claimed pad shows the standard caps it had when routed`() =
        runTest(dispatcher) {
            every { gamepadRegistry.frameworkCapsFor(1, 2) } returns
                PhysicalGamepadRegistry.FrameworkCaps(hasGyro = true, hasRumble = true)
            devicesFlow.value = mapOf(-1000 to synthetic(-1000, 1, 2))
            dispatcher.scheduler.runCurrent()

            assertEquals(
                PathCapabilities(rumble = true, motion = true),
                vm.uiState.value.pathCards["-1000"]
                    ?.standard,
            )
        }

    @Test
    fun `a claimed pad never seen routed shows no standard caps`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(-1000 to synthetic(-1000, 1, 2))
            dispatcher.scheduler.runCurrent()

            assertEquals(
                PathCapabilities(rumble = false, motion = false),
                vm.uiState.value.pathCards["-1000"]
                    ?.standard,
            )
        }

    @Test
    fun `a routed pad reads its standard caps off the live device`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(60 to routed(60, 1, 2).copy(hasRumble = true, hasGyro = false))
            dispatcher.scheduler.runCurrent()

            assertEquals(
                PathCapabilities(rumble = true, motion = false),
                vm.uiState.value.pathCards["60"]
                    ?.standard,
            )
        }

    @Test
    fun `a held synthetic reports no direct poll rate`() =
        runTest(dispatcher) {
            val live = synthetic(-1000, 1, 2, pollRateHz = 1000)

            devicesFlow.value = mapOf(-1000 to live.copy(transitioning = true))
            dispatcher.scheduler.runCurrent()
            assertEquals(
                0,
                vm.uiState.value.pathCards["-1000"]
                    ?.directPollHz,
            )

            devicesFlow.value = mapOf(-1000 to live.copy(restoreStuck = true))
            dispatcher.scheduler.runCurrent()
            assertEquals(
                0,
                vm.uiState.value.pathCards["-1000"]
                    ?.directPollHz,
            )

            devicesFlow.value = mapOf(-1000 to live)
            dispatcher.scheduler.runCurrent()
            assertEquals(
                1000,
                vm.uiState.value.pathCards["-1000"]
                    ?.directPollHz,
            )
        }

    @Test
    fun `retryBind retries the slot directly when the bound satellite is live`() {
        val conn =
            mockk<SatelliteConnection>(relaxed = true) {
                every { state } returns MutableStateFlow(SatelliteSessionState.Live)
            }
        bindingsFlow.value = mapOf(VIRTUAL_SLOT_ID to "sat-1")
        every { satellite.get("sat-1") } returns conn

        vm.retryBind(VIRTUAL_SLOT_ID)

        verify { conn.retrySlot(VIRTUAL_SLOT_ID) }
        verify(exactly = 0) { hub.reconnectForThePerson(any()) }
    }

    @Test
    fun `retryBind asks the coordinator to reconnect when the bound satellite is not live`() {
        val conn =
            mockk<SatelliteConnection>(relaxed = true) {
                every { state } returns MutableStateFlow(SatelliteSessionState.Idle)
            }
        bindingsFlow.value = mapOf(VIRTUAL_SLOT_ID to "sat-1")
        every { satellite.get("sat-1") } returns conn

        vm.retryBind(VIRTUAL_SLOT_ID)

        verify { hub.reconnectForThePerson("sat-1") }
        verify(exactly = 0) { conn.retrySlot(any()) }
    }

    @Test
    fun `retryBind does nothing for an unbound slot`() {
        bindingsFlow.value = emptyMap()

        vm.retryBind(VIRTUAL_SLOT_ID)

        verify(exactly = 0) { hub.reconnectForThePerson(any()) }
    }

    @Test
    fun `steady 500 ms lastInputAtMs ticks at constant Hz produce zero MainUiState emissions`() =
        runTest(dispatcher) {
            val emissions = mutableListOf<MainUiState>()
            val collectJob = backgroundScope.launch { vm.uiState.collect(emissions::add) }
            devicesFlow.value = mapOf(7 to PhysicalGamepadRegistry.Device(7, "Pad"))
            every { native.getDeviceInputEventCount(7) } returns 0L
            inputRateStore.sampleAll(nowMs = 1000L)
            every { native.getDeviceInputEventCount(7) } returns 60L
            inputRateStore.sampleAll(nowMs = 1500L)
            dispatcher.scheduler.runCurrent()

            val settledCount = emissions.size
            val slotRate = vm.uiState.value.inputRates["7"]
            val rawRate = inputRateStore.state.value.slots["7"]
            assertEquals(120, slotRate?.controllerHz)
            assertEquals(0L, slotRate?.lastInputAtMs)
            assertEquals(1500L, rawRate?.lastInputAtMs)

            every { native.getDeviceInputEventCount(7) } returns 120L
            inputRateStore.sampleAll(nowMs = 2000L)
            every { native.getDeviceInputEventCount(7) } returns 180L
            inputRateStore.sampleAll(nowMs = 2500L)
            every { native.getDeviceInputEventCount(7) } returns 240L
            inputRateStore.sampleAll(nowMs = 3000L)
            dispatcher.scheduler.runCurrent()

            val updatedRawRate = inputRateStore.state.value.slots["7"]
            assertEquals(3000L, updatedRawRate?.lastInputAtMs)
            assertEquals(settledCount, emissions.size)

            every { native.getDeviceInputEventCount(7) } returns 365L
            inputRateStore.sampleAll(nowMs = 3500L)
            dispatcher.scheduler.runCurrent()
            val finalSlotRate = vm.uiState.value.inputRates["7"]
            assertEquals(settledCount + 1, emissions.size)
            assertEquals(250, finalSlotRate?.controllerHz)
            collectJob.cancel()
        }

    @Test
    fun `default virtual controller name is resolved once at init across multiple emissions`() =
        runTest(dispatcher) {
            val countingContext =
                mockk<Context>(relaxed = true) {
                    every { getString(R.string.default_virtual_controller_name) } returns "On-screen"
                }
            val localVm =
                MainViewModel(
                    countingContext,
                    satellite,
                    hub,
                    PhysicalPadSources(gamepadRegistry, native, usbGamepadManager, pathPrefs, steamBle),
                    motionEnabledStore,
                    capabilityComposer,
                    MainTelemetrySources(batteryStore, inputRateStore, pollRateStore),
                    SatelliteHostFacts(
                        features = hostFeaturesStore,
                        runtime = mockk(),
                        motionBackend = mockk(),
                        catalog = mockk(),
                        capabilities = mockk(),
                    ),
                )
            devicesFlow.value = mapOf(1 to PhysicalGamepadRegistry.Device(1, "Pad 1"))
            dispatcher.scheduler.runCurrent()
            devicesFlow.value = mapOf(2 to PhysicalGamepadRegistry.Device(2, "Pad 2"))
            dispatcher.scheduler.runCurrent()

            assertEquals("On-screen", localVm.uiState.value.virtualSlot.name)
            verify(exactly = 1) { countingContext.getString(R.string.default_virtual_controller_name) }
        }

    @Test
    fun `connections flow exposes hub connections directly`() {
        val summary =
            ConnectionSummary(
                id = "s:1",
                kind = ConnectionKind.SATELLITE,
                label = "PC",
                detail = "10.0.0.2",
                live = LinkState.Connected,
                boundSlotIds = emptyList(),
            )
        connectionsFlow.value = listOf(summary)

        assertEquals(listOf(summary), vm.connections.value)
    }

    @Test
    fun `resolveComputeDispatcher returns Default for non-test scope and buildSlotsRenderFlow executes off main`() =
        runTest(dispatcher) {
            val executor = Executors.newSingleThreadExecutor()
            try {
                val nonTestScope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
                assertEquals(Dispatchers.Default, resolveComputeDispatcher(nonTestScope, Dispatchers.Default))
            } finally {
                executor.shutdown()
            }

            devicesFlow.value = mapOf(7 to PhysicalGamepadRegistry.Device(7, "Pad"))
            dispatcher.scheduler.runCurrent()

            var mappingThread = ""
            every { native.isKnownFastLaneModel(any(), any()) } answers {
                mappingThread = Thread.currentThread().name
                false
            }
            val render = vm.buildSlotsRenderFlow(Dispatchers.Default).first()

            assertEquals(2, render.slots.size)
            assertTrue("Expected DefaultDispatcher worker, got $mappingThread", mappingThread.startsWith("DefaultDispatcher-worker"))
        }

    @Test
    fun `structuralUiState ignores rate, battery, and poll-rate updates and never recomputes pathCard JNI calls`() =
        runTest(dispatcher) {
            devicesFlow.value = mapOf(-1000 to synthetic(-1000, 0x054C, 0x0CE6, pollRateHz = 250))
            val structuralStates = mutableListOf<MainUiState>()
            val job = backgroundScope.launch { vm.structuralUiState.collect(structuralStates::add) }
            dispatcher.scheduler.runCurrent()

            val settled = structuralStates.size
            assertEquals("Pad", vm.rowFor("-1000")?.slot?.name)
            val structuralSlot =
                vm.structuralUiState.value.slots
                    .first { it.id == "-1000" }
            assertNull(structuralSlot.battery)
            assertTrue(
                vm.structuralUiState.value.inputRates
                    .isEmpty(),
            )

            io.mockk.clearMocks(native, answers = false)
            every { native.getDeviceUrbCount(-1000) } returns 0L
            inputRateStore.sampleAll(nowMs = 1_000L)
            every { native.getDeviceUrbCount(-1000) } returns 125L
            inputRateStore.sampleAll(nowMs = 1_500L)
            batteryStore.put("-1000", BatterySample(level = 75, status = BatteryValidator.STATUS_DISCHARGING))
            pollRateStore.record(-1000, 500)
            dispatcher.scheduler.runCurrent()

            assertEquals(settled, structuralStates.size)
            verify(exactly = 0) { native.isKnownFastLaneModel(any(), any()) }
            verify(exactly = 0) { native.modelHasRumble(any(), any()) }
            verify(exactly = 0) { native.modelHasImu(any(), any()) }
            verify(exactly = 0) { native.modelHasTouchpad(any(), any()) }
            verify(exactly = 0) { native.modelHasMicMuteLed(any(), any()) }
            job.cancel()
        }

    @Test
    fun `rateTelemetryFor, batteryTelemetryFor, and directPollRateFor isolate updates per slot`() =
        runTest(dispatcher) {
            devicesFlow.value =
                mapOf(
                    -1000 to synthetic(-1000, 1, 2),
                    7 to PhysicalGamepadRegistry.Device(7, "BT Pad"),
                )
            val rate7 = mutableListOf<ControllerRateTelemetry>()
            val rateVirtual = mutableListOf<ControllerRateTelemetry>()
            val battery7 = mutableListOf<ControllerBatteryTelemetry>()
            val directPoll = mutableListOf<Int?>()
            val j1 = backgroundScope.launch { vm.rateTelemetryFor("7").collect(rate7::add) }
            val j2 = backgroundScope.launch { vm.rateTelemetryFor(VIRTUAL_SLOT_ID).collect(rateVirtual::add) }
            val j3 = backgroundScope.launch { vm.batteryTelemetryFor("7").collect(battery7::add) }
            val j4 = backgroundScope.launch { vm.directPollRateFor("-1000").collect(directPoll::add) }
            dispatcher.scheduler.runCurrent()

            val initialRate7Count = rate7.size
            val initialBattery7Count = battery7.size

            // Screen peak Hz wakes virtual slot only, never physical slot "7".
            inputRateStore.sampleAll(nowMs = 1_000L)
            repeat(60) { inputRateStore.recordScreenSample() }
            inputRateStore.sampleAll(nowMs = 1_500L)
            batteryStore.put("-1000", BatterySample(level = 50, status = BatteryValidator.STATUS_DISCHARGING))
            pollRateStore.record(-1000, 250)
            dispatcher.scheduler.runCurrent()

            assertEquals(initialRate7Count, rate7.size)
            assertEquals(120, rateVirtual.last().screenPeakHz)
            assertEquals(initialBattery7Count, battery7.size)
            assertEquals(250, directPoll.last())

            batteryStore.put("7", BatterySample(level = 80, status = BatteryValidator.STATUS_CHARGING))
            dispatcher.scheduler.runCurrent()
            assertEquals(BatteryUi(level = 80, charging = true), battery7.last().battery)

            j1.cancel()
            j2.cancel()
            j3.cancel()
            j4.cancel()
        }

    @Test
    fun `rowFor stays fresh with no structuralUiState collector and runs pathCard JNI once per change`() =
        runTest(dispatcher) {
            io.mockk.clearMocks(native, answers = false)
            devicesFlow.value = mapOf(42 to routed(42, 0x054C, 0x0CE6))
            dispatcher.scheduler.runCurrent()

            assertEquals("Pad", vm.rowFor("42")?.slot?.name)
            verify(exactly = 1) { native.isKnownFastLaneModel(0x054C, 0x0CE6) }
            verify(exactly = 1) { native.modelHasRumble(0x054C, 0x0CE6) }
            verify(exactly = 1) { native.modelHasImu(0x054C, 0x0CE6) }
            verify(exactly = 1) { native.modelHasTouchpad(0x054C, 0x0CE6) }
            verify(exactly = 1) { native.modelHasMicMuteLed(0x054C, 0x0CE6) }

            // Subscribe and unsubscribe, then advance well past 5s to confirm structural rows never go stale.
            val sub = backgroundScope.launch { vm.structuralUiState.collect {} }
            dispatcher.scheduler.runCurrent()
            sub.cancel()
            dispatcher.scheduler.advanceTimeBy(10_000L)
            dispatcher.scheduler.runCurrent()

            val summary =
                ConnectionSummary(
                    id = "s:1",
                    kind = ConnectionKind.SATELLITE,
                    label = "PC",
                    detail = "10.0.0.2",
                    live = LinkState.Connected,
                    boundSlotIds = listOf("42"),
                )
            connectionsFlow.value = listOf(summary)
            bindingsFlow.value = mapOf("42" to "s:1")
            devicesFlow.value = mapOf(42 to routed(42, 0x054C, 0x0CE6).copy(name = "DualSense Renamed"))
            dispatcher.scheduler.runCurrent()

            val updated = vm.rowFor("42")
            assertEquals("DualSense Renamed", updated?.slot?.name)
            assertEquals("s:1", updated?.slot?.boundConnectionId)

            devicesFlow.value = emptyMap()
            dispatcher.scheduler.runCurrent()
            assertNull(vm.rowFor("42"))
        }

    private companion object {
        const val HELD_PAD_CAPS = 0x03
        const val HELD_PAD_BUTTONS = 0xFFFF
    }
}
