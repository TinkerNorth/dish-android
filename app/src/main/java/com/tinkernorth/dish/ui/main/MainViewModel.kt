// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.HostTelemetryStore
import com.tinkernorth.dish.composer.TouchpadSource
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.DishDispatchers
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.model.gamepadSkinForBtProfile
import com.tinkernorth.dish.core.model.gamepadSkinForControllerType
import com.tinkernorth.dish.core.model.gamepadSkinForMoonlightType
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.moonlight.AUTO
import com.tinkernorth.dish.core.net.moonlight.XBOX
import com.tinkernorth.dish.core.net.moonlight.fromStored
import com.tinkernorth.dish.core.net.moonlight.resolveMoonlightEmulatedType
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.inputrate.InputRateStore
import com.tinkernorth.dish.source.inputrate.InputRates
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.source.inputrate.stripInputRateTimestamps
import com.tinkernorth.dish.source.sensor.BatteryValidator.BatterySample
import com.tinkernorth.dish.source.store.BatteryStatusStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.PadSkinPreferenceStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.PollRateStore
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlin.coroutines.ContinuationInterceptor

class MainTelemetrySources
    internal constructor(
        val batteryStatusStore: BatteryStatusStore,
        val inputRateStore: InputRateStore,
        val pollRateStore: PollRateStore,
        val padSkinPreferenceStore: PadSkinPreferenceStore,
        val hostTelemetryStore: HostTelemetryStore?,
    ) {
        @Inject
        constructor(
            batteryStatusStore: BatteryStatusStore,
            inputRateStore: InputRateStore,
            pollRateStore: PollRateStore,
            hostTelemetryStore: HostTelemetryStore,
            padSkinPreferenceStore: PadSkinPreferenceStore,
        ) : this(batteryStatusStore, inputRateStore, pollRateStore, padSkinPreferenceStore, hostTelemetryStore)

        internal constructor(
            batteryStatusStore: BatteryStatusStore,
            inputRateStore: InputRateStore,
            pollRateStore: PollRateStore,
        ) : this(batteryStatusStore, inputRateStore, pollRateStore, PadSkinPreferenceStore(null), null)
    }

@HiltViewModel
class MainViewModel
    internal constructor(
        @ApplicationContext private val context: Context,
        val satellite: SatelliteConnectionManager,
        val hub: ConnectionCoordinator,
        private val pads: PhysicalPadSources,
        private val motionEnabledStore: MotionEnabledStore,
        private val capabilityComposer: CapabilityComposer,
        private val telemetry: MainTelemetrySources,
        private val hostFacts: SatelliteHostFacts,
        defaultDispatcher: CoroutineDispatcher? = null,
    ) : ViewModel() {
        @Inject
        constructor(
            @ApplicationContext context: Context,
            satellite: SatelliteConnectionManager,
            hub: ConnectionCoordinator,
            pads: PhysicalPadSources,
            motionEnabledStore: MotionEnabledStore,
            capabilityComposer: CapabilityComposer,
            telemetry: MainTelemetrySources,
            hostFacts: SatelliteHostFacts,
            dispatchers: DishDispatchers,
        ) : this(
            context = context,
            satellite = satellite,
            hub = hub,
            pads = pads,
            motionEnabledStore = motionEnabledStore,
            capabilityComposer = capabilityComposer,
            telemetry = telemetry,
            hostFacts = hostFacts,
            defaultDispatcher = dispatchers.default,
        )

        private val gamepadRegistry: PhysicalGamepadRegistry get() = pads.registry
        private val native: PhysicalInputNative get() = pads.native
        private val usbGamepadManager: UsbGamepadManager get() = pads.usb
        private val batteryStatusStore: BatteryStatusStore get() = telemetry.batteryStatusStore
        private val inputRateStore: InputRateStore get() = telemetry.inputRateStore
        private val pollRateStore: PollRateStore get() = telemetry.pollRateStore

        // Absence means "user has not toggled"; use isMotionEnabled() for default rather than reading directly.
        val motionEnabled: StateFlow<Map<String, Boolean>> = motionEnabledStore.state
        val connections: StateFlow<List<ConnectionSummary>> get() = hub.connections

        internal fun currentHostFeatures(): Map<String, HostFeatureSet> = hostFacts.features.state.value

        private val defaultVirtualName: String = context.getString(R.string.default_virtual_controller_name)
        private val effectiveComputeDispatcher: CoroutineDispatcher = resolveComputeDispatcher(viewModelScope, defaultDispatcher)

        private val structuralRowsById = AtomicReference<Map<String, ControllerRow>>(emptyMap())

        private val _uiState = MutableStateFlow(MainUiState())
        val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

        private val _events = MutableSharedFlow<MainEvent>(extraBufferCapacity = EVENT_BUFFER)
        val events: SharedFlow<MainEvent> = _events.asSharedFlow()

        // Opening the mouse overlay or switching a pad's trackpad mode can change what
        // the binding sends without changing the slot's available surfaces.
        private val pointerSlotsFlow: Flow<Map<String, PointerSlotUi>> =
            combine(capabilityComposer.state, capabilityComposer.wireProjection) { caps, _ ->
                pointerSlotsForCaps(caps)
            }.distinctUntilChanged()

        private val hostCompatFlow: Flow<Map<String, DishProtocolCompat>> =
            hostFacts.features.state
                .map(::hostCompatForFeatures)
                .distinctUntilChanged()

        private val slotAssignmentsFlow: Flow<Map<String, SlotAssignment>> =
            observeSlotAssignments().distinctUntilChanged()

        /**
         * Rate-free and battery-free structural state for Home/Controllers lists.
         * Never re-emits on 500 ms input-rate ticks, Direct poll-rate updates, or battery updates;
         * pair visible cards with [rateTelemetryFor], [batteryTelemetryFor], and [directPollRateFor].
         *
         * Backed by a single eagerly-shared structural upstream so path-card JNI queries run once
         * per structural change and [rowFor] stays fresh even when no list tab is subscribed.
         */
        val structuralUiState: StateFlow<MainUiState> =
            buildStructuralUiFlow(effectiveComputeDispatcher)
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.Eagerly,
                    initialValue = MainUiState(),
                )

        init {
            combine(
                structuralUiState,
                batteryStatusStore.samples,
                inputRateStore.uiRates,
                ::withTelemetry,
            ).distinctUntilChanged()
                .flowOn(effectiveComputeDispatcher)
                .onEach { _uiState.value = it }
                .launchIn(viewModelScope)

            satellite.events
                .onEach(::onConnectionEvent)
                .launchIn(viewModelScope)

            pads.steamBle.permissionNeeded
                .filter { it }
                .onEach { _events.emit(MainEvent.ShowSteamBlePermissionNeeded) }
                .launchIn(viewModelScope)
        }

        /** O(1) lookup of the latest structural [ControllerRow] for [slotId]. */
        fun rowFor(slotId: String): ControllerRow? {
            val cached = structuralRowsById.get()
            return if (cached.isNotEmpty()) cached[slotId] else controllerRowFor(_uiState.value, slotId)
        }

        /** O(visible) rate leaf backed by [InputRateStore.uiRates], isolated to [slotId]. */
        fun rateTelemetryFor(slotId: String): Flow<ControllerRateTelemetry> =
            inputRateStore.uiRates
                .map { rates -> rateTelemetryOf(slotId, rates) }
                .distinctUntilChanged()

        /** O(visible) battery leaf backed by [BatteryStatusStore.samples], isolated to [slotId]. */
        fun batteryTelemetryFor(slotId: String): Flow<ControllerBatteryTelemetry> =
            batteryStatusStore.samples
                .map { samples -> batteryTelemetryOf(slotId, samples) }
                .distinctUntilChanged()

        /** O(visible) live Direct-USB poll rate leaf backed by [PollRateStore], isolated to [slotId]. */
        fun directPollRateFor(slotId: String): Flow<Int?> {
            val deviceId = slotId.toIntOrNull() ?: return flowOf(null)
            return pollRateStore.rateFor(deviceId)
        }

        /** O(visible) live host RTT leaf backed by [HostTelemetryStore], isolated to [connectionId]. */
        fun hostRttFor(connectionId: String): Flow<Long?> =
            telemetry.hostTelemetryStore
                ?.telemetryFor(connectionId)
                ?.map { it?.rttMs }
                ?.distinctUntilChanged()
                ?: flowOf(null)

        internal fun buildStructuralUiFlow(computeDispatcher: CoroutineDispatcher = effectiveComputeDispatcher): Flow<MainUiState> =
            combine(
                buildStructuralSlotsFlow(),
                pointerSlotsFlow,
                hostCompatFlow,
                slotAssignmentsFlow,
                ::structuralMainUiOf,
            ).distinctUntilChanged()
                .onEach(::cacheStructuralRows)
                .flowOn(computeDispatcher)

        // Path cards (4 JNI calls/pad) live strictly inside the structural slice so 500 ms input-rate
        // ticks and battery updates never re-invoke native model queries.
        private fun buildStructuralSlotsFlow(): Flow<StructuralSlots> {
            val slotsCore =
                combine(
                    hub.connections,
                    hub.bindings,
                    gamepadRegistry.devices,
                    capabilityComposer.state,
                    ::slotsCoreFor,
                ).distinctUntilChanged()
            return combine(
                slotsCore,
                pads.pathPrefs.state,
                usbGamepadManager.controllers,
            ) { core, _, usbControllers -> structuralSlotsFor(core, usbControllers) }
                .distinctUntilChanged()
        }

        internal fun buildSlotsRenderFlow(computeDispatcher: CoroutineDispatcher = effectiveComputeDispatcher): Flow<SlotsRender> =
            combine(
                buildStructuralSlotsFlow(),
                batteryStatusStore.samples,
                inputRateStore.uiRates,
                ::slotsRenderFor,
            ).distinctUntilChanged()
                .flowOn(computeDispatcher)

        @OptIn(ExperimentalCoroutinesApi::class)
        private fun observeSlotAssignments(): Flow<Map<String, SlotAssignment>> {
            val satFlow = satellite.connections.flatMapLatest(::satelliteSlotsFlow)
            val moonFlow = hub.moonlightSessions.flatMapLatest(::moonlightSlotsFlow)
            return combine(satFlow, moonFlow) { sat, moon -> sat + moon }
        }

        private fun satelliteSlotsFlow(conns: Map<String, SatelliteConnection>): Flow<Map<String, SlotAssignment>> =
            if (conns.isEmpty()) {
                flowOf(emptyMap())
            } else {
                combine(conns.values.map(::satelliteAssignmentsFlow), ::mergeSlotAssignments)
            }

        private fun moonlightSlotsFlow(conns: Map<String, MoonlightConnection>): Flow<Map<String, SlotAssignment>> =
            if (conns.isEmpty()) {
                flowOf(emptyMap())
            } else {
                combine(conns.values.map(::moonlightAssignmentsFlow), ::mergeSlotAssignments)
            }

        private fun mergeSlotAssignments(maps: Array<Map<String, SlotAssignment>>): Map<String, SlotAssignment> =
            buildMap { maps.forEach(::putAll) }

        private fun satelliteAssignmentsFlow(conn: SatelliteConnection): Flow<Map<String, SlotAssignment>> =
            combine(conn.slots, conn.sessionFacts, ::combineSatelliteAssignments)

        private fun combineSatelliteAssignments(
            slots: Map<String, SatelliteConnection.SlotBinding>,
            facts: SatelliteConnection.SessionFacts?,
        ): Map<String, SlotAssignment> {
            val max = facts?.maxControllers?.takeIf { it > 0 } ?: DEFAULT_SATELLITE_MAX_SLOTS
            return slots.mapValues { (_, binding) ->
                SlotAssignment(
                    slotNumber = binding.controllerIndex + 1,
                    maxSlots = max,
                    registered = binding.registered,
                    applyError = binding.lastApplyResult,
                )
            }
        }

        private fun moonlightAssignmentsFlow(conn: MoonlightConnection): Flow<Map<String, SlotAssignment>> =
            conn.pads.map { pads ->
                pads.mapValues { (_, pad) ->
                    SlotAssignment(
                        slotNumber = pad.number + 1,
                        maxSlots = MoonlightConnection.MAX_PADS,
                        registered = true,
                        applyError = null,
                    )
                }
            }

        // The slot list: the on-screen pad first, then every registry device that is not a
        // routed twin hidden behind its claimed synthetic, bound via an O(1) connection index.
        private fun slotsCoreFor(
            conns: List<ConnectionSummary>,
            bindings: Map<String, String>,
            devices: Map<Int, PhysicalGamepadRegistry.Device>,
            motionCaps: Map<String, SlotCapabilities>,
        ): SlotsCore {
            val connsById = conns.associateBy { it.id }
            val virtual =
                ControllerSlot(
                    id = VIRTUAL_SLOT_ID,
                    inputType = SlotInputType.VIRTUAL,
                    name = defaultVirtualName,
                )
            val hiddenRoutedIds = routedTwinIdsHiddenBySynthetics(devices.values)
            val physical =
                devices.values
                    .filter { dev -> dev.isUsbSynthetic || dev.id !in hiddenRoutedIds }
                    .map(::physicalSlotFor)
            val slots = (listOf(virtual) + physical).map { slot -> slot.boundTo(connsById, bindings) }
            return SlotsCore(slots, conns, motionCaps, devices)
        }

        private fun physicalSlotFor(dev: PhysicalGamepadRegistry.Device): ControllerSlot =
            ControllerSlot(
                id = dev.id.toString(),
                inputType = SlotInputType.PHYSICAL,
                name = dev.name,
                physicalDeviceId = dev.id,
                isDisconnecting = dev.isDisconnecting,
                disconnectTimeLeft = dev.disconnectingTimeLeftSec ?: 0,
            )

        private fun ControllerSlot.boundTo(
            connsById: Map<String, ConnectionSummary>,
            bindings: Map<String, String>,
        ): ControllerSlot {
            val cid = bindings[id]
            return copy(
                boundConnectionId = cid,
                boundStatus = cid?.let(connsById::get),
            )
        }

        private fun structuralSlotsFor(
            core: SlotsCore,
            usbControllers: Map<Int, UsbController>,
        ): StructuralSlots {
            val pathCards =
                core.slots
                    .mapNotNull { slot ->
                        pathCardFor(slot, core.devices, usbControllers)?.let { slot.id to it }
                    }.toMap()
            return StructuralSlots(
                slots = core.slots,
                connections = core.connections,
                motionCapabilities = core.motionCapabilities,
                pathCards = pathCards,
            )
        }

        private fun structuralMainUiOf(
            structural: StructuralSlots,
            pointerBySlot: Map<String, PointerSlotUi>,
            hostCompat: Map<String, DishProtocolCompat>,
            slotAssignments: Map<String, SlotAssignment>,
        ): MainUiState =
            MainUiState(
                slots = structural.slots,
                connections = structural.connections,
                motionCapabilities = structural.motionCapabilities,
                pointerBySlot = pointerBySlot,
                pathCards = structural.pathCards,
                hostCompat = hostCompat,
                slotAssignments = slotAssignments,
            )

        private fun cacheStructuralRows(state: MainUiState) {
            structuralRowsById.set(controllerRowsById(state))
        }

        private fun withTelemetry(
            structural: MainUiState,
            batteries: Map<String, BatterySample>,
            rates: InputRates,
        ): MainUiState =
            structural.copy(
                slots = applyBatteries(structural.slots, batteries),
                inputRates = slotRatesFor(structural.slots, rates),
                screenPeakHz = rates.screenPeakHz,
            )

        private fun slotsRenderFor(
            structural: StructuralSlots,
            batteries: Map<String, BatterySample>,
            rates: InputRates,
        ): SlotsRender =
            SlotsRender(
                slots = applyBatteries(structural.slots, batteries),
                connections = structural.connections,
                motionCapabilities = structural.motionCapabilities,
                pathCards = structural.pathCards,
                inputRates = slotRatesFor(structural.slots, rates),
                screenPeakHz = rates.screenPeakHz,
            )

        private fun hostCompatForFeatures(features: Map<String, HostFeatureSet>): Map<String, DishProtocolCompat> =
            features.mapValues { (_, f) -> f.compat }

        private suspend fun onConnectionEvent(event: ConnectionEvent) {
            when (event) {
                is ConnectionEvent.PairingRequired ->
                    _events.emit(MainEvent.ShowPairingDialog(satelliteConnectionIdFor(event.server)))
                is ConnectionEvent.Error -> _events.emit(MainEvent.ShowConnectionError(event.error))
            }
        }

        // The buttons and the wire read the SAME capability projection, so a card can
        // never offer a surface the satellite would dead-letter: touch needs the type
        // to carry a trackpad, mouse needs the host grant, and both need the phone to
        // be the slot's touch source.
        private fun pointerSlotsForCaps(caps: Map<String, SlotCapabilities>): Map<String, PointerSlotUi> =
            caps.mapValues { (slotId, cap) -> pointerSlotFor(slotId, cap) }

        private fun pointerSlotFor(
            slotId: String,
            cap: SlotCapabilities,
        ): PointerSlotUi {
            val phoneSourced = capabilityComposer.touchpadSource(slotId) == TouchpadSource.PHONE
            val isPhysical = slotId != VIRTUAL_SLOT_ID
            return PointerSlotUi(
                mode = capabilityComposer.touchpadWireMode(slotId),
                touchpadOpenable = phoneSourced && isPhysical && cap.isAvailable(Feature.TOUCHPAD),
                mouseOpenable = phoneSourced && cap.isAvailable(Feature.MOUSE),
            )
        }

        fun bindSlot(
            slotId: String,
            connectionId: String,
        ) {
            // Quick-bind keeps the slot's remembered type; Xbox only when the
            // user never made a choice for this pairing.
            val type = hub.satTypes.value[connectionId to slotId] ?: CONTROLLER_TYPE_XBOX
            hub.bind(slotId, connectionId, type)
        }

        fun unbindSlot(slotId: String) {
            hub.unbind(slotId)
        }

        fun retryBind(slotId: String) {
            val cid = hub.bindings.value[slotId] ?: return
            val conn = satellite.get(cid)
            if (conn != null && conn.state.value == SatelliteSessionState.Live) {
                conn.retrySlot(slotId)
            } else {
                hub.reconnectForThePerson(cid)
            }
        }

        // No-op for Bluetooth: BT type fixed by remembered host's HID profile.
        fun setSatelliteControllerType(
            connectionId: String,
            slotId: String,
            type: Int,
        ) {
            hub.setSatelliteControllerType(connectionId, slotId, type)
        }

        fun setMotionEnabled(
            slotId: String,
            enabled: Boolean,
        ) {
            motionEnabledStore.setEnabled(slotId, enabled)
        }

        // Use this in render code: absence and `false` differ in the store but mean the same to the user.
        fun isMotionEnabled(slotId: String): Boolean = motionEnabledStore.isEnabled(slotId)

        // The skin the on-screen pad opens with, matching the pad the host really builds:
        // a Bluetooth host carries it in the profile name, a Moonlight host in its own type
        // table (the type the session announced for a pad it holds, else the pick with Auto
        // resolved the way the session will resolve it), a satellite in the per-slot
        // catalog type.
        fun gamepadSkinFor(slotId: String): GamepadSkin {
            if (slotId == VIRTUAL_SLOT_ID) {
                telemetry.padSkinPreferenceStore.preferredSkin?.let { return it }
            }
            val summary =
                uiState.value.slots
                    .firstOrNull { it.id == slotId }
                    ?.boundStatus
            return when (summary?.kind) {
                ConnectionKind.BLUETOOTH -> gamepadSkinForBtProfile(summary.btProfile)
                ConnectionKind.MOONLIGHT -> gamepadSkinForMoonlightType(moonlightTypeFor(slotId, summary))
                else -> gamepadSkinForControllerType(summary?.satelliteControllerTypes?.get(slotId) ?: CONTROLLER_TYPE_XBOX)
            }
        }

        // The composer's rule (boundMoonlightType): a held pad is the type its host was told.
        private fun moonlightTypeFor(
            slotId: String,
            summary: ConnectionSummary,
        ): Int =
            hub.moonlightSessions.value[summary.id]
                ?.padFor(slotId)
                ?.emulatedType
                ?: resolvedMoonlightType(slotId, summary)

        private fun resolvedMoonlightType(
            slotId: String,
            summary: ConnectionSummary,
        ): Int {
            val picked = fromStored(summary.satelliteControllerTypes[slotId] ?: AUTO)
            if (picked != AUTO) return picked
            val source =
                capabilityComposer.capabilityForCandidate(
                    slotId = slotId,
                    candidateType = XBOX,
                    candidateHostKind = ConnectionKind.MOONLIGHT,
                    candidateHostId = summary.id,
                )
            return resolveMoonlightEmulatedType(picked, source.inputOk(Feature.MOTION))
        }

        private fun pathCardFor(
            slot: ControllerSlot,
            devices: Map<Int, PhysicalGamepadRegistry.Device>,
            usbControllers: Map<Int, UsbController>,
        ): PathCard? {
            if (slot.inputType != SlotInputType.PHYSICAL) return null
            val device = devices[slot.physicalDeviceId] ?: return null
            val vid = device.vendorId
            val pid = device.productId
            // While claimed the framework InputDevice is gone, so Standard caps come from the last time
            // it was seen routed; if it was never seen routed they're unknown (shown as absent).
            val standard =
                if (device.isUsbSynthetic) {
                    gamepadRegistry
                        .frameworkCapsFor(vid, pid)
                        ?.let { PathCapabilities(rumble = it.hasRumble, motion = it.hasGyro) }
                        ?: PathCapabilities(rumble = false, motion = false)
                } else {
                    PathCapabilities(rumble = device.hasRumble, motion = device.hasGyro)
                }
            return mapPathCard(
                transport = device.transport,
                claim =
                    ClaimState(
                        isClaimedDirect = device.isUsbSynthetic,
                        restoring = device.transitioning,
                        directPollHz = if (device.isUsbSynthetic && !device.transitioning && !device.restoreStuck) device.pollRateHz else 0,
                        needsReplug = device.needsReplug,
                        restoreStuck = device.restoreStuck,
                        directFailure = device.directFailure,
                    ),
                facts =
                    PathFacts(
                        recognized = native.isKnownFastLaneModel(vid, pid),
                        standard = standard,
                        direct =
                            PathCapabilities(
                                rumble = native.modelHasRumble(vid, pid),
                                motion = native.modelHasImu(vid, pid),
                                micMuteLed = native.modelHasMicMuteLed(vid, pid),
                            ),
                        padHasTouchpad = native.modelHasTouchpad(vid, pid),
                    ),
                wiredUsbPresent = wiredUsbPresentFor(device, usbControllers.values),
            )
        }

        fun setInputPath(
            slotId: String,
            choice: PathChoice,
        ) {
            val deviceId = slotId.toIntOrNull() ?: return
            val device = gamepadRegistry.devices.value[deviceId] ?: return
            usbGamepadManager.setPathChoice(device.vendorId, device.productId, choice)
        }

        internal data class SlotsCore(
            val slots: List<ControllerSlot>,
            val connections: List<ConnectionSummary>,
            val motionCapabilities: Map<String, SlotCapabilities>,
            val devices: Map<Int, PhysicalGamepadRegistry.Device>,
        )

        internal data class StructuralSlots(
            val slots: List<ControllerSlot>,
            val connections: List<ConnectionSummary>,
            val motionCapabilities: Map<String, SlotCapabilities>,
            val pathCards: Map<String, PathCard>,
        )

        internal data class SlotsRender(
            val slots: List<ControllerSlot>,
            val connections: List<ConnectionSummary>,
            val motionCapabilities: Map<String, SlotCapabilities>,
            val pathCards: Map<String, PathCard>,
            val inputRates: Map<String, SlotInputRates>,
            val screenPeakHz: Int,
        )

        private companion object {
            const val EVENT_BUFFER = 8
        }
    }

private fun applyBatteries(
    slots: List<ControllerSlot>,
    batteries: Map<String, BatterySample>,
): List<ControllerSlot> =
    if (batteries.isEmpty()) {
        slots
    } else {
        slots.map { slot ->
            val battery = batteries[slot.id]?.let { batteryUiFromWire(it.level, it.status) }
            if (battery == slot.battery) slot else slot.copy(battery = battery)
        }
    }

private fun slotRatesFor(
    slots: List<ControllerSlot>,
    rates: InputRates,
): Map<String, SlotInputRates> =
    slots
        .mapNotNull { slot ->
            rates.slots[slot.id]?.let { slot.id to it }
        }.toMap()

private fun rateTelemetryOf(
    slotId: String,
    rates: InputRates,
): ControllerRateTelemetry =
    ControllerRateTelemetry(
        inputRates = rates.slots[slotId],
        screenPeakHz = if (slotId == VIRTUAL_SLOT_ID) rates.screenPeakHz else 0,
    )

private fun batteryTelemetryOf(
    slotId: String,
    samples: Map<String, BatterySample>,
): ControllerBatteryTelemetry =
    ControllerBatteryTelemetry(
        battery = samples[slotId]?.let { batteryUiFromWire(it.level, it.status) },
    )

internal fun stripRateTimestamps(rates: InputRates): InputRates = stripInputRateTimestamps(rates)

internal fun resolveComputeDispatcher(
    scope: CoroutineScope,
    fallback: CoroutineDispatcher? = null,
): CoroutineDispatcher {
    val interceptor = scope.coroutineContext[ContinuationInterceptor]
    val isTestMain = interceptor?.javaClass?.name?.startsWith("kotlinx.coroutines.test.") == true
    return when {
        isTestMain && interceptor is CoroutineDispatcher -> interceptor
        fallback != null -> fallback
        interceptor is CoroutineDispatcher -> interceptor
        else -> error("Expected an injected CoroutineDispatcher")
    }
}
