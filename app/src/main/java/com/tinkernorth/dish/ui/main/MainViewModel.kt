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
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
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
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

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

        private val projector =
            MainUiProjector(
                defaultVirtualName = context.getString(R.string.default_virtual_controller_name),
                gamepadRegistry = pads.registry,
                native = pads.native,
                capabilityComposer = capabilityComposer,
            )

        // Absence means "user has not toggled"; use isMotionEnabled() for default rather than reading directly.
        val motionEnabled: StateFlow<Map<String, Boolean>> = motionEnabledStore.state
        val connections: StateFlow<List<ConnectionSummary>> get() = hub.connections

        internal fun currentHostFeatures(): Map<String, HostFeatureSet> = hostFacts.features.state.value

        private val effectiveComputeDispatcher: CoroutineDispatcher = resolveComputeDispatcher(viewModelScope, defaultDispatcher)
        private val structuralRowsById = AtomicReference<Map<String, ControllerRow>>(emptyMap())

        private val _uiState = MutableStateFlow(MainUiState())
        val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

        private val _events = MutableSharedFlow<MainEvent>(extraBufferCapacity = EVENT_BUFFER)
        val events: SharedFlow<MainEvent> = _events.asSharedFlow()

        private val pointerSlotsFlow: Flow<Map<String, PointerSlotUi>> =
            combine(capabilityComposer.state, capabilityComposer.wireProjection) { caps, _ ->
                projector.pointerSlotsForCaps(caps)
            }.distinctUntilChanged()

        private val hostCompatFlow: Flow<Map<String, DishProtocolCompat>> =
            hostFacts.features.state
                .map(projector::hostCompatForFeatures)
                .distinctUntilChanged()

        private val slotAssignmentsFlow: Flow<Map<String, SlotAssignment>> =
            projector.observeSlotAssignments(satellite.connections, hub.moonlightSessions).distinctUntilChanged()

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
                telemetry.batteryStatusStore.samples,
                telemetry.inputRateStore.uiRates,
                projector::withTelemetry,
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

        fun rateTelemetryFor(slotId: String): Flow<ControllerRateTelemetry> =
            telemetry.inputRateStore.uiRates
                .map { rates -> rateTelemetryOf(slotId, rates) }
                .distinctUntilChanged()

        fun batteryTelemetryFor(slotId: String): Flow<ControllerBatteryTelemetry> =
            telemetry.batteryStatusStore.samples
                .map { samples -> batteryTelemetryOf(slotId, samples) }
                .distinctUntilChanged()

        fun directPollRateFor(slotId: String): Flow<Int?> {
            val deviceId = slotId.toIntOrNull() ?: return flowOf(null)
            return telemetry.pollRateStore.rateFor(deviceId)
        }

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
                projector::structuralMainUiOf,
            ).distinctUntilChanged()
                .onEach(::cacheStructuralRows)
                .flowOn(computeDispatcher)

        private fun buildStructuralSlotsFlow(): Flow<StructuralSlots> {
            val slotsCore =
                combine(
                    hub.connections,
                    hub.bindings,
                    pads.registry.devices,
                    capabilityComposer.state,
                    projector::slotsCoreFor,
                ).distinctUntilChanged()
            return combine(
                slotsCore,
                pads.pathPrefs.state,
                pads.usb.controllers,
            ) { core, _, usbControllers -> projector.structuralSlotsFor(core, usbControllers) }
                .distinctUntilChanged()
        }

        internal fun buildSlotsRenderFlow(computeDispatcher: CoroutineDispatcher = effectiveComputeDispatcher): Flow<SlotsRender> =
            combine(
                buildStructuralSlotsFlow(),
                telemetry.batteryStatusStore.samples,
                telemetry.inputRateStore.uiRates,
                projector::slotsRenderFor,
            ).distinctUntilChanged()
                .flowOn(computeDispatcher)

        private fun cacheStructuralRows(state: MainUiState) {
            structuralRowsById.set(controllerRowsById(state))
        }

        private suspend fun onConnectionEvent(event: ConnectionEvent) {
            when (event) {
                is ConnectionEvent.PairingRequired ->
                    _events.emit(MainEvent.ShowPairingDialog(satelliteConnectionIdFor(event.server)))
                is ConnectionEvent.Error -> _events.emit(MainEvent.ShowConnectionError(event.error))
            }
        }

        fun bindSlot(
            slotId: String,
            connectionId: String,
        ) {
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

        fun isMotionEnabled(slotId: String): Boolean = motionEnabledStore.isEnabled(slotId)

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

        fun setInputPath(
            slotId: String,
            choice: PathChoice,
        ) {
            val deviceId = slotId.toIntOrNull() ?: return
            val device = pads.registry.devices.value[deviceId] ?: return
            pads.usb.setPathChoice(device.vendorId, device.productId, choice)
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
