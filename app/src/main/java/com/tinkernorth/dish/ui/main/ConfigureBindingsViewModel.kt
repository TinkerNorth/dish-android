// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.DishDispatchers
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.TrackpadPick
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SlotToggleStores
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.PollRateStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import javax.inject.Inject

class ConfigureBindingsHostSources
    @Inject
    constructor(
        val satellite: SatelliteConnectionManager,
        val moonlight: MoonlightConnectionManager,
        val hostFacts: SatelliteHostFacts,
    )

@HiltViewModel
class ConfigureBindingsViewModel
    internal constructor(
        @ApplicationContext private val context: Context,
        private val hub: ConnectionCoordinator,
        private val pads: PhysicalPadSources,
        private val toggles: SlotToggleStores,
        private val micPermission: MicPermissionGate,
        private val capabilityComposer: CapabilityComposer,
        private val hosts: ConfigureBindingsHostSources,
        private val pollRateStore: PollRateStore,
        defaultDispatcher: CoroutineDispatcher? = null,
    ) : ViewModel() {
        @Inject
        constructor(
            @ApplicationContext context: Context,
            hub: ConnectionCoordinator,
            pads: PhysicalPadSources,
            toggles: SlotToggleStores,
            micPermission: MicPermissionGate,
            capabilityComposer: CapabilityComposer,
            hosts: ConfigureBindingsHostSources,
            pollRateStore: PollRateStore,
            dispatchers: DishDispatchers,
        ) : this(context, hub, pads, toggles, micPermission, capabilityComposer, hosts, pollRateStore, dispatchers.default)

        private val hostFeaturesStore: SatelliteHostFeaturesStore get() = hosts.hostFacts.features
        private val effectiveComputeDispatcher: CoroutineDispatcher = resolveComputeDispatcher(viewModelScope, defaultDispatcher)

        private val _ui = MutableStateFlow(ConfigUiState())
        val ui: StateFlow<ConfigUiState> = _ui.asStateFlow()

        private val applier =
            ConfigureBindingsApplier(
                context = context,
                scope = viewModelScope,
                hub = hub,
                pads = pads,
                toggles = toggles,
                satellite = hosts.satellite,
            )
        val applyState: StateFlow<ApplyState> get() = applier.applyState

        private val moonlightController =
            ConfigureBindingsMoonlightController(
                scope = viewModelScope,
                moonlight = hosts.moonlight,
                ui = _ui,
            )

        private val _micPermissionRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val micPermissionRequests: SharedFlow<Unit> = _micPermissionRequests.asSharedFlow()

        private val slotLock = Any()
        private var collectorsStarted = false

        private val catalogLoader =
            HostTypeCatalogLoader(
                deps =
                    HostTypeCatalogDeps(
                        context = context,
                        hub = hub,
                        satellite = hosts.satellite,
                        moonlight = hosts.moonlight,
                        catalogRepo = hosts.hostFacts.catalog,
                        capabilitiesRepo = hosts.hostFacts.capabilities,
                        capabilityComposer = capabilityComposer,
                    ),
                scope = viewModelScope,
                ui = _ui,
                slotLock = slotLock,
                currentSlotId = ::loadedSlotIdSnapshot,
                onRefreshMoonlight = ::refreshMoonlight,
            )

        private val twinFollower =
            BindingTwinFollower(
                deps =
                    BindingTwinFollowerDeps(
                        context = context,
                        hub = hub,
                        pads = pads,
                        toggles = toggles,
                        micPermission = micPermission,
                        capabilityComposer = capabilityComposer,
                        ui = _ui,
                        slotLock = slotLock,
                    ),
                host = TwinFollowerHostImpl(),
            )

        private fun loadedSlotIdSnapshot(): String? = twinFollower.loadedSlotId

        /** O(visible) live Direct-USB poll rate leaf backed by [PollRateStore] for [slotId]. */
        fun directPollRateFor(slotId: String): Flow<Int?> {
            val deviceId = slotId.toIntOrNull() ?: return flowOf(null)
            return pollRateStore.rateFor(deviceId)
        }

        fun load(
            slotId: String,
            preselectedHostId: String? = null,
        ) {
            twinFollower.load(slotId, preselectedHostId)
            startCollectorsIfNeeded()
        }

        fun loadOrFollow(
            slotId: String,
            preselectedHostId: String? = null,
        ) {
            twinFollower.loadOrFollow(slotId, preselectedHostId)
            startCollectorsIfNeeded()
        }

        fun clear() = twinFollower.clear()

        override fun onCleared() {
            catalogLoader.cancel()
            applier.cancelApply()
        }

        fun discardDraft() = twinFollower.discardDraft()

        internal fun onApplyStateChanged(apply: ApplyState) = twinFollower.onApplyStateChanged(apply)

        private fun startCollectorsIfNeeded() {
            if (collectorsStarted) return
            collectorsStarted = true
            hub.connections
                .onEach(twinFollower::onConnectionsChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            hub.bindings
                .onEach(twinFollower::onBindingsChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            pads.registry.devices
                .onEach(twinFollower::onDevicesChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            pads.usb.controllers
                .onEach { twinFollower.refreshSnapshot() }
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            pads.controllerDbActive
                .filterNotNull()
                .onEach { twinFollower.refreshSnapshot() }
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            hostFeaturesStore.state
                .map(::hostCompatMapFor)
                .distinctUntilChanged()
                .onEach(twinFollower::onHostCompatChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            applier.applyState
                .onEach(twinFollower::onApplyStateChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            toggles.mic.state
                .onEach(twinFollower::onMicStoreChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            moonlightController.observeEvents()
        }

        fun setHost(hostId: String) {
            val current = _ui.value
            if (current.loaded && current.draft?.hostId == hostId && current.typeLoad != TypeLoad.Error) return
            val isBt = hub.summary(hostId)?.kind == ConnectionKind.BLUETOOTH
            _ui.update { state ->
                reduceSelectHostState(
                    state = state,
                    hostId = hostId,
                    rememberedType = lastUsedTypeFor(hostId),
                    isBluetooth = isBt,
                    slotId = twinFollower.loadedSlotId,
                    capabilityComposer = capabilityComposer,
                )
            }
            catalogLoader.refreshTypeOptions(hostId)
        }

        fun setType(type: Int) =
            _ui.update { state ->
                reduceSelectTypeState(
                    state = state,
                    type = type,
                    slotId = twinFollower.loadedSlotId,
                    capabilityComposer = capabilityComposer,
                )
            }

        fun lastUsedTypeFor(hostId: String): Int? = twinFollower.loadedSlotId?.let { hub.satTypes.value[hostId to it] }

        fun retryTypeLoad() {
            val hostId = _ui.value.draft?.hostId ?: return
            catalogLoader.refreshTypeOptions(hostId)
        }

        fun destinationPotential(
            slotId: String,
            hostKind: ConnectionKind,
            hostId: String?,
        ): CapabilitySet = computeDestinationPotential(capabilityComposer, slotId, hostKind, hostId)

        fun moonlightResolvedType(type: Int): Int =
            resolveMoonlightTypeForState(
                capabilityComposer = capabilityComposer,
                slotId = twinFollower.loadedSlotId,
                hostId = _ui.value.draft?.hostId,
                candidateDirect = _ui.value.candidateDirect,
                type = type,
            )

        fun refreshMoonlight() = moonlightController.refresh()

        fun moonlightEndpoint(hostId: String): String = moonlightController.endpoint(hostId)

        fun selectMoonlightApp(app: MoonlightAppUi) = moonlightController.selectApp(app)

        fun onMoonlightAction(action: MoonlightAction) = moonlightController.onAction(action)

        fun setDirect(on: Boolean) =
            _ui.update { state ->
                reduceSelectDirectState(
                    state = state,
                    on = on,
                    slotId = twinFollower.loadedSlotId,
                    capabilityComposer = capabilityComposer,
                )
            }

        fun setMotion(on: Boolean) = editHardwareField(DraftHardwareField.MOTION) { it.copy(motionOn = on) }

        fun setRumble(on: Boolean) = editHardwareField(DraftHardwareField.RUMBLE) { it.copy(rumbleOn = on) }

        fun setMic(on: Boolean) {
            editHardwareField(DraftHardwareField.MIC) { it.copy(micOn = on) }
            if (on && !micPermission.granted) _micPermissionRequests.tryEmit(Unit)
        }

        fun setSpeaker(on: Boolean) = editHardwareField(DraftHardwareField.SPEAKER) { it.copy(speakerOn = on) }

        fun setTrackpadPick(pick: TrackpadPick) = editHardwareField(DraftHardwareField.TRACKPAD) { it.copy(trackpadPick = pick) }

        private fun editHardwareField(
            field: DraftHardwareField,
            transform: (BindingDraft) -> BindingDraft,
        ) = _ui.update { reduceDraftHardwareEdit(it, field, twinFollower.loadedSlotId, capabilityComposer, transform) }

        fun refreshMicPermission() {
            micPermission.refresh()
            _ui.update { it.copy(micPermissionGranted = micPermission.granted) }
        }

        fun requestMicPermission() {
            refreshMicPermission()
            if (!micPermission.granted) _micPermissionRequests.tryEmit(Unit)
        }

        fun capabilityForCandidate(
            slotId: String,
            candidateType: Int,
            candidateHostKind: ConnectionKind,
            candidateHostId: String?,
        ): SlotCapabilities =
            capabilityComposer.capabilityForCandidate(
                slotId = slotId,
                candidateType = candidateType,
                candidateHostKind = candidateHostKind,
                candidateHostId = candidateHostId,
                candidateDirect = _ui.value.candidateDirect,
            )

        fun typeLabel(type: Int): String = fallbackTypeLabel(context, _ui.value.typeOptions, type)

        fun dismissApplyResult() = applier.dismissResult()

        fun unbind() {
            twinFollower.loadedSlotId?.let { hub.unbind(it) }
        }

        fun reconnectHost() = hub.reconnectForThePerson(_ui.value.draft?.hostId)

        fun dismissUnsteady() =
            _ui.update { state ->
                val hostId = state.draft?.hostId ?: return@update state
                state.copy(dismissedUnsteadyHostIds = state.dismissedUnsteadyHostIds + hostId)
            }

        fun apply() = applier.apply(_ui.value)

        fun cancelApply() = applier.cancelApply()

        private inner class TwinFollowerHostImpl : BindingTwinFollowerHost {
            override fun cancelCatalogLocked() = catalogLoader.cancelLocked()

            override fun setMoonlightSlotId(slotId: String?) {
                moonlightController.loadedSlotId = slotId
            }

            override fun dismissApplyResult() = applier.dismissResult()

            override fun cancelApply() = applier.cancelApply()

            override fun refreshTypeOptions(hostId: String) = catalogLoader.refreshTypeOptions(hostId)
        }
    }

private fun hostCompatMapFor(features: Map<String, HostFeatureSet>): Map<String, DishProtocolCompat> =
    features.mapValues { (_, f) -> f.compat }

internal fun visibleSlotIdsOf(devices: Map<Int, PhysicalGamepadRegistry.Device>): Set<String> {
    val hidden = routedTwinIdsHiddenBySynthetics(devices.values)
    return devices.values
        .filter { it.isUsbSynthetic || it.id !in hidden }
        .mapTo(hashSetOf()) { it.id.toString() }
}
