// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.input.vidPidKey
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.moonlight.fromStored
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.SatelliteCapabilitiesRepository
import com.tinkernorth.dish.repository.SatelliteCatalogRepository
import com.tinkernorth.dish.repository.TrackpadPick
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SlotToggleStores
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.PollRateStore
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ConfigureBindingsHostSources
    @Inject
    constructor(
        val satellite: SatelliteConnectionManager,
        val moonlight: MoonlightConnectionManager,
        val hostFacts: SatelliteHostFacts,
    )

@HiltViewModel
class ConfigureBindingsViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val hub: ConnectionCoordinator,
        private val pads: PhysicalPadSources,
        private val toggles: SlotToggleStores,
        private val micPermission: MicPermissionGate,
        private val capabilityComposer: CapabilityComposer,
        private val hosts: ConfigureBindingsHostSources,
        private val pollRateStore: PollRateStore,
    ) : ViewModel() {
        private val satellite: SatelliteConnectionManager get() = hosts.satellite
        private val moonlight: MoonlightConnectionManager get() = hosts.moonlight
        private val hostFacts: SatelliteHostFacts get() = hosts.hostFacts
        private val gamepadRegistry: PhysicalGamepadRegistry get() = pads.registry
        private val usbGamepadManager: UsbGamepadManager get() = pads.usb
        private val native: PhysicalInputNative get() = pads.native
        private val catalogRepo: SatelliteCatalogRepository get() = hostFacts.catalog
        private val capabilitiesRepo: SatelliteCapabilitiesRepository get() = hostFacts.capabilities
        private val hostFeaturesStore: SatelliteHostFeaturesStore get() = hostFacts.features
        private val effectiveComputeDispatcher: CoroutineDispatcher = resolveComputeDispatcher(viewModelScope)

        private val _ui = MutableStateFlow(ConfigUiState())
        val ui: StateFlow<ConfigUiState> = _ui.asStateFlow()

        private val applier =
            ConfigureBindingsApplier(
                context = context,
                scope = viewModelScope,
                hub = hub,
                pads = pads,
                toggles = toggles,
                satellite = satellite,
            )
        val applyState: StateFlow<ApplyState> get() = applier.applyState

        private val moonlightController =
            ConfigureBindingsMoonlightController(
                scope = viewModelScope,
                moonlight = moonlight,
                ui = _ui,
            )

        // One-shot ask for RECORD_AUDIO, emitted when the mic toggle goes on without the
        // grant. The screen owns the system prompt (only an Activity can launch one), so
        // this is the seam it listens on. Deliberately not replayed: a prompt must follow
        // a tap, never a rotation, and the row keeps offering the ask meanwhile.
        private val _micPermissionRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val micPermissionRequests: SharedFlow<Unit> = _micPermissionRequests.asSharedFlow()

        private val slotLock = Any()

        @Volatile private var loadedSlotId: String? = null
        private var collectorsStarted = false
        private var catalogFetchJob: Job? = null

        @Volatile private var currentIdentity: LogicalControllerIdentity? = null

        /** O(visible) live Direct-USB poll rate leaf backed by [PollRateStore] for [slotId]. */
        fun directPollRateFor(slotId: String): Flow<Int?> {
            val deviceId = slotId.toIntOrNull() ?: return flowOf(null)
            return pollRateStore.rateFor(deviceId)
        }

        fun load(
            slotId: String,
            preselectedHostId: String? = null,
        ) {
            val draft =
                synchronized(slotLock) {
                    if (loadedSlotId == slotId && _ui.value.loaded && preselectedHostId == null) return
                    catalogFetchJob?.cancel()
                    catalogFetchJob = null
                    loadedSlotId = slotId
                    val devs = gamepadRegistry.devices.value
                    currentIdentity =
                        resolveRefreshedIdentity(null, slotId, devs, usbGamepadManager.controllers.value.values)
                            ?: identityForDevice(slotId, null)
                    moonlightController.loadedSlotId = slotId
                    applier.dismissResult()

                    val seed = buildSeedDraft(slotId, preselectedHostId)
                    _ui.value = seedStateFor(slotId, seed)
                    seed
                }
            draft.hostId?.let { refreshTypeOptions(it) }
            startCollectorsIfNeeded()
        }

        /** Loads [slotId] fresh or preserves the open draft when [slotId] is a USB twin of the active pad. */
        fun loadOrFollow(
            slotId: String,
            preselectedHostId: String? = null,
        ) {
            val shouldLoad =
                synchronized(slotLock) {
                    val devices = gamepadRegistry.devices.value
                    if (loadedSlotId == slotId && _ui.value.loaded && preselectedHostId == null) {
                        currentIdentity =
                            resolveRefreshedIdentity(currentIdentity, slotId, devices, usbGamepadManager.controllers.value.values)
                        return
                    }
                    val identity = currentIdentity
                    val canFollowTwin = preselectedHostId == null && identity != null && _ui.value.loaded
                    if (canFollowTwin && isTwinOfIdentity(identity, slotId, devices)) {
                        followTwinSlot(slotId)
                        false
                    } else {
                        true
                    }
                }
            if (shouldLoad) load(slotId, preselectedHostId)
        }

        /** Clears active editor state when leaving controller detail selection. */
        fun clear() {
            synchronized(slotLock) {
                catalogFetchJob?.cancel()
                catalogFetchJob = null
                loadedSlotId = null
                currentIdentity = null
                moonlightController.loadedSlotId = null
                applier.cancelApply()
                _ui.value = ConfigUiState()
            }
        }

        override fun onCleared() {
            synchronized(slotLock) {
                catalogFetchJob?.cancel()
                catalogFetchJob = null
            }
            applier.cancelApply()
        }

        /** Reverts unsaved binding draft edits back to committed/initial baseline (D-82, N-14). */
        fun discardDraft() {
            val seed =
                synchronized(slotLock) {
                    val slotId = loadedSlotId ?: return
                    catalogFetchJob?.cancel()
                    catalogFetchJob = null
                    val seed = buildSeedDraft(slotId)
                    val boundHostId = hub.bindings.value[slotId]
                    val boundType = boundHostId?.let { hub.satTypes.value[it to slotId] }
                    val snap = buildSnapshot(slotId)
                    _ui.update { state ->
                        if (!state.loaded || loadedSlotId != slotId) return@update state
                        state
                            .copy(
                                snapshot = snap,
                                draft = seed,
                                committedHostId = boundHostId,
                                committedType = boundType,
                                committedDirectOn = liveDirectOn(snap),
                                hasUserEditedBinding = false,
                                hasUserEditedDirect = false,
                                editedHardwareFields = emptySet(),
                                liveMicEnabled = toggles.mic.isEnabled(slotId),
                                moonlight = null,
                            ).withCapabilities()
                    }
                    seed
                }
            seed.hostId?.let { refreshTypeOptions(it) }
        }

        private fun startCollectorsIfNeeded() {
            if (collectorsStarted) return
            collectorsStarted = true
            hub.connections
                .onEach(::onConnectionsChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            hub.bindings
                .onEach(::onBindingsChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            gamepadRegistry.devices
                .onEach(::onDevicesChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            usbGamepadManager.controllers
                .onEach { refreshSnapshot() }
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            pads.controllerDbActive
                .filterNotNull()
                .onEach { refreshSnapshot() }
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            hostFeaturesStore.state
                .map(::hostCompatMapFor)
                .distinctUntilChanged()
                .onEach(::onHostCompatChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            applier.applyState
                .onEach(::onApplyStateChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            toggles.mic.state
                .onEach(::onMicStoreChanged)
                .flowOn(effectiveComputeDispatcher)
                .launchIn(viewModelScope)
            moonlightController.observeEvents()
        }

        private fun seedStateFor(
            slotId: String,
            draft: BindingDraft,
        ): ConfigUiState {
            val snapshot = buildSnapshot(slotId)
            val conns = hub.connections.value
            val connsById = conns.associateBy { it.id }
            val boundHostId = hub.bindings.value[slotId]
            val boundType = resolvedTypeForHost(hub, boundHostId, slotId)
            return ConfigUiState(
                loaded = true,
                snapshot = snapshot,
                hosts = buildHosts(),
                draft = draft,
                typeOptions = buildBundledTypeOptions(context),
                connections = conns,
                connectionsById = connsById,
                knownHostLabels = conns.associate { it.id to it.label },
                controllerPresent = controllerPresent(snapshot),
                micPermissionGranted = micPermission.granted,
                committedHostId = boundHostId,
                committedType = boundType,
                committedDirectOn = liveDirectOn(snapshot),
                hasUserEditedBinding = false,
                hasUserEditedDirect = false,
                editedHardwareFields = emptySet(),
                liveMicEnabled = toggles.mic.isEnabled(slotId),
            ).withCapabilities()
        }

        // Refresh the host list as connections come and go, without disturbing the in-progress draft.
        private fun onConnectionsChanged(latest: List<ConnectionSummary>) {
            synchronized(slotLock) {
                val activeId = loadedSlotId ?: return
                val nextHosts = buildHosts()
                val nextById = latest.associateBy { it.id }
                val latestLabels = latest.associate { it.id to it.label }
                _ui.update { state ->
                    if (!state.loaded || loadedSlotId != activeId) return@update state
                    state
                        .copy(
                            hosts = nextHosts,
                            connections = latest,
                            connectionsById = nextById,
                            knownHostLabels = state.knownHostLabels + latestLabels,
                        ).withCapabilities()
                }
            }
        }

        private fun onBindingsChanged(bindings: Map<String, String>) {
            synchronized(slotLock) {
                val activeId = loadedSlotId ?: return
                val resolvedId =
                    if (bindings[activeId] == null) {
                        currentIdentity?.let { resolveCurrentSlotId(it, gamepadRegistry.devices.value, bindings.keys) } ?: activeId
                    } else {
                        activeId
                    }
                if (resolvedId != activeId && bindings.containsKey(resolvedId)) {
                    followTwinSlot(resolvedId)
                    return
                }
                val boundHostId = bindings[activeId]
                val boundType = resolvedTypeForHost(hub, boundHostId, activeId)
                val nextSnapshot = buildSnapshot(activeId)
                val nextHosts = buildHosts()
                _ui.update { state ->
                    if (!state.loaded || loadedSlotId != activeId) return@update state
                    state
                        .copy(
                            snapshot = nextSnapshot,
                            hosts = nextHosts,
                            committedHostId = boundHostId,
                            committedType = boundType,
                        ).withCapabilities()
                }
            }
        }

        private fun onDevicesChanged(devices: Map<Int, PhysicalGamepadRegistry.Device>) {
            synchronized(slotLock) {
                val activeId = loadedSlotId ?: return
                val visibleSlotIds = visibleSlotIdsOf(devices)
                val resolvedId = currentIdentity?.let { resolveCurrentSlotId(it, devices, visibleSlotIds) } ?: activeId
                if (resolvedId != activeId && resolvedId.toIntOrNull()?.let(devices::containsKey) == true) {
                    followTwinSlot(resolvedId)
                } else {
                    val ctrls = usbGamepadManager.controllers.value.values
                    currentIdentity = resolveRefreshedIdentity(currentIdentity, activeId, devices, ctrls)
                    val refreshed = buildSnapshot(activeId)
                    val present = computeSlotPresence(refreshed, devices)
                    _ui.update { state ->
                        if (!state.loaded || loadedSlotId != activeId) return@update state
                        reduceDevicesChangedState(state, refreshed, present, activeId, capabilityComposer)
                    }
                }
            }
        }

        private fun refreshSnapshot() {
            synchronized(slotLock) {
                val activeId = loadedSlotId ?: return
                currentIdentity =
                    resolveRefreshedIdentity(
                        currentIdentity,
                        activeId,
                        gamepadRegistry.devices.value,
                        usbGamepadManager.controllers.value.values,
                    )
                val refreshed = buildSnapshot(activeId)
                _ui.update { state ->
                    if (!state.loaded || loadedSlotId != activeId || state.snapshot == refreshed) return@update state
                    state.copy(snapshot = refreshed).withCapabilities()
                }
            }
        }

        private fun onHostCompatChanged(compat: Map<String, DishProtocolCompat>) {
            synchronized(slotLock) {
                val activeId = loadedSlotId ?: return
                _ui.update { state ->
                    if (!state.loaded || loadedSlotId != activeId || state.hostCompat == compat) return@update state
                    state.copy(hostCompat = compat)
                }
            }
        }

        private fun onMicStoreChanged(raw: Map<String, Boolean>) {
            synchronized(slotLock) {
                val activeId = loadedSlotId ?: return
                val enabled = raw[activeId] ?: toggles.mic.isEnabled(activeId)
                _ui.update { state ->
                    if (!state.loaded || loadedSlotId != activeId || state.liveMicEnabled == enabled) return@update state
                    state.copy(liveMicEnabled = enabled)
                }
            }
        }

        internal fun onApplyStateChanged(apply: ApplyState) {
            val finished = apply as? ApplyState.Finished ?: return
            synchronized(slotLock) {
                val activeId = loadedSlotId ?: return
                val targetSlotId = if (finished.errorMessage != null) activeId else finished.slotId.ifBlank { activeId }
                if (finished.errorMessage == null && targetSlotId != activeId) {
                    val identity = currentIdentity
                    if (identity == null || !isTwinOfIdentity(identity, targetSlotId, gamepadRegistry.devices.value)) return
                    followTwinSlot(targetSlotId)
                }
                val snap = buildSnapshot(targetSlotId)
                _ui.update { state ->
                    if (!state.loaded || loadedSlotId != targetSlotId) return@update state
                    if (finished.errorMessage != null) {
                        reduceApplyErrorState(state, snap, targetSlotId, capabilityComposer)
                    } else {
                        reduceApplyFinishedState(state, snap, targetSlotId, finished.warningMessage != null, capabilityComposer)
                    }
                }
            }
        }

        private fun followTwinSlot(newSlotId: String) {
            synchronized(slotLock) {
                if (loadedSlotId == null) return
                loadedSlotId = newSlotId
                moonlightController.loadedSlotId = newSlotId
                val devices = gamepadRegistry.devices.value
                val dev = newSlotId.toIntOrNull()?.let(devices::get)
                currentIdentity =
                    resolveRefreshedIdentity(currentIdentity, newSlotId, devices, usbGamepadManager.controllers.value.values)
                        ?: currentIdentity?.refreshedWith(newSlotId, dev)
                        ?: identityForDevice(newSlotId, dev)
                val nextSnapshot = buildSnapshot(newSlotId)
                val boundHostId = hub.bindings.value[newSlotId]
                val desiredPath = desiredUsbPathFor(usbGamepadManager.controllers.value, dev)
                val input =
                    FollowTwinInput(
                        newSlotId = newSlotId,
                        nextSnapshot = nextSnapshot,
                        nextHosts = buildHosts(),
                        controllerPresent = computeSlotPresence(nextSnapshot, devices),
                        boundHostId = boundHostId,
                        boundType = resolvedTypeForHost(hub, boundHostId, newSlotId),
                        nextDirectOn = directSeedForSlot(boundHostId != null, dev, desiredPath),
                        liveMicEnabled = toggles.mic.isEnabled(newSlotId),
                    )
                _ui.update { state ->
                    if (!state.loaded || loadedSlotId != newSlotId) return@update state
                    reduceFollowTwinState(state, input, capabilityComposer)
                }
            }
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
                    slotId = loadedSlotId,
                    capabilityComposer = capabilityComposer,
                )
            }
            refreshTypeOptions(hostId)
        }

        fun setType(type: Int) =
            _ui.update { state ->
                reduceSelectTypeState(
                    state = state,
                    type = type,
                    slotId = loadedSlotId,
                    capabilityComposer = capabilityComposer,
                )
            }

        /** D-5: returns the last used emulated controller type for this slot on [hostId], if known. */
        fun lastUsedTypeFor(hostId: String): Int? = loadedSlotId?.let { hub.satTypes.value[hostId to it] }

        // Re-runs the catalog fetch for the current host after a load error (the type-row retry affordance).
        fun retryTypeLoad() {
            val hostId = _ui.value.draft?.hostId ?: return
            refreshTypeOptions(hostId)
        }

        /**
         * What the destination card advertises: every flow this host could carry at its
         * best emulated type, independent of the current input device and type pick. The
         * picker compares HOSTS; the type picker and the review narrow to actual choices.
         */
        fun destinationPotential(
            slotId: String,
            hostKind: ConnectionKind,
            hostId: String?,
        ): CapabilitySet = computeDestinationPotential(capabilityComposer, slotId, hostKind, hostId)

        /**
         * Auto is resolved on the client, before the wire: an input with motion asks the host
         * for a PlayStation pad, which is the only type its emulator gives a gyro to. The Auto
         * card renders the resolved type's rows for exactly this reason.
         */
        fun moonlightResolvedType(type: Int): Int =
            resolveMoonlightTypeForState(
                capabilityComposer = capabilityComposer,
                slotId = loadedSlotId,
                hostId = _ui.value.draft?.hostId,
                candidateDirect = _ui.value.candidateDirect,
                type = type,
            )

        /** Re-verify the chosen Moonlight host: on entering the screen, and before a session. */
        fun refreshMoonlight() = moonlightController.refresh()

        fun moonlightEndpoint(hostId: String): String = moonlightController.endpoint(hostId)

        /** Persist the app this session will start; the next binding on the host inherits it. */
        fun selectMoonlightApp(app: MoonlightAppUi) = moonlightController.selectApp(app)

        fun onMoonlightAction(action: MoonlightAction) = moonlightController.onAction(action)

        fun setDirect(on: Boolean) =
            _ui.update { state ->
                reduceSelectDirectState(
                    state = state,
                    on = on,
                    slotId = loadedSlotId,
                    capabilityComposer = capabilityComposer,
                )
            }

        fun setMotion(on: Boolean) = editHardwareField(DraftHardwareField.MOTION) { it.copy(motionOn = on) }

        fun setRumble(on: Boolean) = editHardwareField(DraftHardwareField.RUMBLE) { it.copy(rumbleOn = on) }

        /**
         * Turning the microphone on is also the moment to ask for it: the grant is what
         * makes the toggle mean anything, and asking here is what lets the foreground
         * service claim its microphone type later. Turning it off never asks.
         */
        fun setMic(on: Boolean) {
            editHardwareField(DraftHardwareField.MIC) { it.copy(micOn = on) }
            if (on && !micPermission.granted) _micPermissionRequests.tryEmit(Unit)
        }

        fun setSpeaker(on: Boolean) = editHardwareField(DraftHardwareField.SPEAKER) { it.copy(speakerOn = on) }

        fun setTrackpadPick(pick: TrackpadPick) = editHardwareField(DraftHardwareField.TRACKPAD) { it.copy(trackpadPick = pick) }

        private fun editHardwareField(
            field: DraftHardwareField,
            transform: (BindingDraft) -> BindingDraft,
        ) = _ui.update { reduceDraftHardwareEdit(it, field, loadedSlotId, capabilityComposer, transform) }

        /** Re-read RECORD_AUDIO: on resume, and when a request the screen launched resolves. */
        fun refreshMicPermission() {
            micPermission.refresh()
            _ui.update { it.copy(micPermissionGranted = micPermission.granted) }
        }

        /** The row's "needs permission" affordance: ask again, from the same seam. */
        fun requestMicPermission() {
            refreshMicPermission()
            if (!micPermission.granted) _micPermissionRequests.tryEmit(Unit)
        }

        // Inherent path capability for the current draft, used by the screen's gates and the
        // setup type cards. Keyed by the loaded slot so a USB path switch is reflected on reload.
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

        // Re-resolves the path capabilities from the current draft/host so the gates stay in sync.
        // userEnabled is forced full inside the composer, so these are the inherent "available" layers.
        private fun ConfigUiState.withCapabilities(): ConfigUiState = resolveStateCapabilities(this, loadedSlotId, capabilityComposer)

        // The label for a controller type from the live catalog, falling back to the
        // bundled names; shared by the dashboard configure screen and the setup flow.
        fun typeLabel(type: Int): String = fallbackTypeLabel(context, _ui.value.typeOptions, type)

        fun dismissApplyResult() = applier.dismissResult()

        fun unbind() {
            loadedSlotId?.let { hub.unbind(it) }
        }

        // The host the screen says is lost, asked for by the person.
        fun reconnectHost() = hub.reconnectForThePerson(_ui.value.draft?.hostId)

        fun dismissUnsteady() =
            _ui.update { state ->
                val hostId = state.draft?.hostId ?: return@update state
                state.copy(dismissedUnsteadyHostIds = state.dismissedUnsteadyHostIds + hostId)
            }

        /**
         * Nothing the user edits commits until here. The whole binding is ONE
         * declarative call to the satellite: the descriptor (type, caps,
         * touchpad routing) travels with the bind, so the overlay shows one
         * spinner per real async action: the USB-direct switch (which can wait
         * on a system permission prompt) and the single REST round-trip.
         */
        fun apply() = applier.apply(_ui.value)

        fun cancelApply() = applier.cancelApply()

        private fun controllerPresent(snapshot: BindingSnapshot?): Boolean = computeSlotPresence(snapshot, gamepadRegistry.devices.value)

        // A Moonlight host owns its own four types and has no catalog to fetch, so it must be
        // answered before the satellite lookup: satellite.get() is null for a Moonlight id, which
        // used to leave the type unresolved forever and Apply disabled with it.
        private fun refreshTypeOptions(hostId: String) {
            synchronized(slotLock) {
                catalogFetchJob?.cancel()
                catalogFetchJob = null
            }
            when (hub.summary(hostId)?.kind) {
                ConnectionKind.MOONLIGHT -> refreshMoonlightTypeOptions(hostId)
                ConnectionKind.BLUETOOTH -> refreshBluetoothTypeOptions()
                else -> {
                    val expectedSlotId = loadedSlotId ?: return
                    val conn = satellite.get(hostId)
                    if (conn == null) {
                        synchronized(slotLock) {
                            _ui.update { state ->
                                if (!state.loaded || loadedSlotId != expectedSlotId || state.draft?.hostId != hostId) return@update state
                                state.copy(typeOptions = buildBundledTypeOptions(context))
                            }
                        }
                    } else {
                        seedSatelliteTypeOptionsFromCache(expectedSlotId, hostId)
                        synchronized(slotLock) {
                            if (loadedSlotId == expectedSlotId) {
                                catalogFetchJob = viewModelScope.launch { fetchSatelliteCatalog(conn, expectedSlotId, hostId) }
                            }
                        }
                    }
                }
            }
        }

        private fun refreshBluetoothTypeOptions() {
            _ui.update { state -> bluetoothTypeOptionsState(context, state, loadedSlotId, capabilityComposer) }
        }

        private fun refreshMoonlightTypeOptions(hostId: String) {
            val stored = loadedSlotId?.let { hub.satTypes.value[hostId to it] }
            val seeded = fromStored(stored ?: moonlight.rememberedEmulatedType(hostId))
            _ui.update { state -> moonlightTypeOptionsState(context, state, seeded, loadedSlotId, capabilityComposer) }
            refreshMoonlight()
        }

        // Fresh resolve for this satellite host: clear any prior error, seed from cache if present.
        private fun seedSatelliteTypeOptionsFromCache(
            expectedSlotId: String,
            hostId: String,
        ) {
            synchronized(slotLock) {
                _ui.update { state ->
                    if (!state.loaded || loadedSlotId != expectedSlotId || state.draft?.hostId != hostId) return@update state
                    val cleared = state.copy(typeFetchFailed = false)
                    val cached = catalogRepo.cached(hostId) ?: return@update cleared
                    applyCatalogDefaultType(
                        state = cleared.copy(typeOptions = buildCatalogTypeOptions(context, cached.controllerTypes)),
                        types = cached.controllerTypes,
                    )
                }
            }
        }

        private suspend fun fetchSatelliteCatalog(
            conn: SatelliteConnection,
            expectedSlotId: String,
            hostId: String,
        ) {
            // Probe live host state first: it seeds the host layer + pre-bind runtime (motion
            // backend up/down) before the catalog round-trip, so the candidate report reflects the
            // real receiver even if the catalog is slow or unreachable.
            capabilitiesRepo.refresh(conn.server.value, hostId)
            synchronized(slotLock) {
                _ui.update { state ->
                    if (!state.loaded || loadedSlotId != expectedSlotId || state.draft?.hostId != hostId) return@update state
                    state.withCapabilities()
                }
            }

            val catalog = catalogRepo.catalogFor(conn.server.value, hostId)
            if (catalog == null) {
                markCatalogFetchFailed(expectedSlotId, hostId)
                return
            }
            // Recompute the gates too: the fetched catalog's per-type features now back the type
            // layer, not just the picker labels.
            synchronized(slotLock) {
                _ui.update { state ->
                    if (!state.loaded || loadedSlotId != expectedSlotId || state.draft?.hostId != hostId) return@update state
                    applyCatalogDefaultType(
                        state =
                            state.copy(
                                typeOptions = buildCatalogTypeOptions(context, catalog.controllerTypes),
                                typeFetchFailed = false,
                            ),
                        types = catalog.controllerTypes,
                    ).withCapabilities()
                }
            }
        }

        // Surface Error only when nothing is cached: a cache still resolves the type.
        private fun markCatalogFetchFailed(
            expectedSlotId: String,
            hostId: String,
        ) {
            val nothingCached = catalogRepo.cached(hostId) == null
            if (!nothingCached) return
            synchronized(slotLock) {
                _ui.update { state ->
                    if (!state.loaded || loadedSlotId != expectedSlotId || state.draft?.hostId != hostId) return@update state
                    state.copy(typeFetchFailed = true)
                }
            }
        }

        private fun buildSnapshot(slotId: String): BindingSnapshot =
            buildSlotBindingSnapshot(
                context = context,
                slotId = slotId,
                bound = hub.bindings.value[slotId] != null,
                devices = gamepadRegistry.devices.value,
                isKnownFastLane = native::isKnownFastLaneModel,
                usbControllers = usbGamepadManager.controllers.value.values,
            )

        private fun buildHosts(): List<BindingHost> =
            connectionsVisibleInPicker(hub.connections.value, loadedSlotId?.let { hub.bindings.value[it] })
                .map { BindingHost(it.id, it.label, it.kind) }
                .orderedForPicker()

        private fun buildSeedDraft(
            slotId: String,
            preselectedHostId: String? = null,
        ): BindingDraft =
            buildSlotSeedDraft(
                slotId = slotId,
                preselectedHostId = preselectedHostId,
                hub = hub,
                devices = gamepadRegistry.devices.value,
                usbControllers = usbGamepadManager.controllers.value,
                toggles = toggles,
            )
    }

private fun resolvedTypeForHost(
    hub: ConnectionCoordinator,
    hostId: String?,
    slotId: String,
): Int? {
    hostId ?: return null
    val isBt = hub.summary(hostId)?.kind == ConnectionKind.BLUETOOTH
    return if (isBt) CONTROLLER_TYPE_XBOX else hub.satTypes.value[hostId to slotId]
}

private fun desiredUsbPathFor(
    usbControllers: Map<Int, UsbController>,
    device: PhysicalGamepadRegistry.Device?,
): PathChoice? = device?.let { usbControllers[vidPidKey(it.vendorId, it.productId)]?.desired }

private fun buildSlotSeedDraft(
    slotId: String,
    preselectedHostId: String?,
    hub: ConnectionCoordinator,
    devices: Map<Int, PhysicalGamepadRegistry.Device>,
    usbControllers: Map<Int, UsbController>,
    toggles: SlotToggleStores,
): BindingDraft {
    val boundHostId = hub.bindings.value[slotId]
    val visible = connectionsVisibleInPicker(hub.connections.value, boundHostId)
    val preselected = preselectedHostId?.takeIf { id -> visible.any { it.id == id } }
    val hostId = preselected ?: smartPreselectedHostId(boundHostId, visible)
    val remembered = resolvedTypeForHost(hub, hostId, slotId)
    val device = slotId.toIntOrNull()?.let { devices[it] }
    return BindingDraft(
        hostId = hostId,
        type = remembered,
        directOn = directSeedForSlot(boundHostId != null, device, desiredUsbPathFor(usbControllers, device)),
        motionOn = toggles.motion.isEnabled(slotId),
        rumbleOn = toggles.rumble.isEnabled(slotId),
        micOn = toggles.mic.isEnabled(slotId),
        speakerOn = toggles.speaker.isEnabled(slotId),
        trackpadPick = toggles.trackpadPick.pickFor(slotId),
    )
}

private fun directSeedForSlot(
    isBound: Boolean,
    device: PhysicalGamepadRegistry.Device?,
    desired: PathChoice?,
): Boolean =
    if (isBound) {
        device?.isUsbSynthetic == true && !device.needsReplug && !device.restoreStuck
    } else {
        seedDirectOn(device, desired)
    }

private fun hostCompatMapFor(features: Map<String, HostFeatureSet>): Map<String, DishProtocolCompat> =
    features.mapValues { (_, f) -> f.compat }

internal fun visibleSlotIdsOf(devices: Map<Int, PhysicalGamepadRegistry.Device>): Set<String> {
    val hidden = routedTwinIdsHiddenBySynthetics(devices.values)
    return devices.values
        .filter { it.isUsbSynthetic || it.id !in hidden }
        .mapTo(hashSetOf()) { it.id.toString() }
}
