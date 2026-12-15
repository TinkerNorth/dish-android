// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.R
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
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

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
        private val satellite: SatelliteConnectionManager,
        private val moonlight: MoonlightConnectionManager,
        private val hostFacts: SatelliteHostFacts,
    ) : ViewModel() {
        private val gamepadRegistry: PhysicalGamepadRegistry get() = pads.registry
        private val usbGamepadManager: UsbGamepadManager get() = pads.usb
        private val native: PhysicalInputNative get() = pads.native
        private val catalogRepo: SatelliteCatalogRepository get() = hostFacts.catalog
        private val capabilitiesRepo: SatelliteCapabilitiesRepository get() = hostFacts.capabilities
        private val hostFeaturesStore: SatelliteHostFeaturesStore get() = hostFacts.features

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

        private var loadedSlotId: String? = null
        private var collectorsStarted = false
        private var currentIdentity: LogicalControllerIdentity? = null

        fun load(slotId: String) {
            if (loadedSlotId == slotId) return
            loadedSlotId = slotId
            currentIdentity = identityForDevice(slotId, slotId.toIntOrNull()?.let { gamepadRegistry.devices.value[it] })
            moonlightController.loadedSlotId = slotId
            applier.dismissResult()

            val draft = buildSeedDraft(slotId)
            _ui.value = seedStateFor(slotId, draft)
            draft.hostId?.let { refreshTypeOptions(it) }

            startCollectorsIfNeeded()
        }

        /** Loads [slotId] fresh or preserves the open draft when [slotId] is a USB twin of the active pad. */
        fun loadOrFollow(slotId: String) {
            if (loadedSlotId == slotId) return
            val identity = currentIdentity
            if (identity != null && _ui.value.loaded && isTwinOfIdentity(identity, slotId, gamepadRegistry.devices.value)) {
                followTwinSlot(slotId)
            } else {
                load(slotId)
            }
        }

        /** Clears active editor state when leaving controller detail selection. */
        fun clear() {
            loadedSlotId = null
            currentIdentity = null
            moonlightController.loadedSlotId = null
            applier.cancelApply()
            _ui.value = ConfigUiState()
        }

        override fun onCleared() {
            applier.cancelApply()
        }

        /** Reverts unsaved binding draft edits back to committed/initial baseline (D-82, N-14). */
        fun discardDraft() {
            val slotId = loadedSlotId ?: return
            val seed = buildSeedDraft(slotId)
            val boundHostId = hub.bindings.value[slotId]
            val boundType = boundHostId?.let { hub.satTypes.value[it to slotId] }
            _ui.update { state ->
                state
                    .copy(
                        snapshot = buildSnapshot(slotId),
                        draft = seed,
                        committedHostId = boundHostId,
                        committedType = boundType,
                        committedDirectOn = seed.directOn,
                        hasUserEditedBinding = false,
                        moonlight = null,
                    ).withCapabilities()
            }
            seed.hostId?.let { refreshTypeOptions(it) }
        }

        private fun startCollectorsIfNeeded() {
            if (collectorsStarted) return
            collectorsStarted = true
            hub.connections.onEach(::onConnectionsChanged).launchIn(viewModelScope)
            hub.bindings.onEach(::onBindingsChanged).launchIn(viewModelScope)
            gamepadRegistry.devices.onEach(::onDevicesChanged).launchIn(viewModelScope)
            hostFeaturesStore.state.onEach(::onHostCompatChanged).launchIn(viewModelScope)
            applier.applyState.onEach(::onApplyStateChanged).launchIn(viewModelScope)
            moonlightController.observeEvents()
        }

        private fun seedStateFor(
            slotId: String,
            draft: BindingDraft,
        ): ConfigUiState {
            val snapshot = buildSnapshot(slotId)
            val conns = hub.connections.value
            val boundHostId = hub.bindings.value[slotId]
            val boundType = resolvedTypeForHost(boundHostId, slotId)
            return ConfigUiState(
                loaded = true,
                snapshot = snapshot,
                hosts = buildHosts(),
                draft = draft,
                typeOptions = buildBundledTypeOptions(context),
                connections = conns,
                knownHostLabels = conns.associate { it.id to it.label },
                controllerPresent = controllerPresent(snapshot),
                micPermissionGranted = micPermission.granted,
                committedHostId = boundHostId,
                committedType = boundType,
                committedDirectOn = draft.directOn,
                hasUserEditedBinding = false,
            ).withCapabilities()
        }

        // Refresh the host list as connections come and go, without disturbing the in-progress draft.
        private fun onConnectionsChanged(latest: List<ConnectionSummary>) {
            if (loadedSlotId == null) return
            val nextHosts = buildHosts()
            _ui.update { state ->
                state
                    .copy(
                        hosts = nextHosts,
                        connections = latest,
                        knownHostLabels = state.knownHostLabels + latest.associate { it.id to it.label },
                    ).withCapabilities()
            }
        }

        private fun onBindingsChanged(bindings: Map<String, String>) {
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
            val boundType = resolvedTypeForHost(boundHostId, activeId)
            _ui.update { state ->
                state
                    .copy(
                        snapshot = buildSnapshot(activeId),
                        hosts = buildHosts(),
                        committedHostId = boundHostId,
                        committedType = boundType,
                    ).withCapabilities()
            }
        }

        private fun onDevicesChanged(devices: Map<Int, PhysicalGamepadRegistry.Device>) {
            val activeId = loadedSlotId ?: return
            val resolvedId = currentIdentity?.let { resolveCurrentSlotId(it, devices) } ?: activeId
            if (resolvedId != activeId && resolvedId.toIntOrNull()?.let(devices::containsKey) == true) {
                followTwinSlot(resolvedId)
            } else {
                val refreshed = buildSnapshot(activeId)
                _ui.update { state ->
                    state
                        .copy(
                            snapshot = refreshed,
                            controllerPresent = computeSlotPresence(refreshed, devices),
                        ).withCapabilities()
                }
            }
        }

        private fun onHostCompatChanged(features: Map<String, HostFeatureSet>) {
            if (loadedSlotId == null) return
            _ui.update { state -> state.copy(hostCompat = features.mapValues { (_, f) -> f.compat }) }
        }

        private fun onApplyStateChanged(apply: ApplyState) {
            val finished = apply as? ApplyState.Finished ?: return
            if (finished.errorMessage != null) return
            val targetSlotId = finished.slotId.ifBlank { loadedSlotId ?: return }
            if (targetSlotId != loadedSlotId) followTwinSlot(targetSlotId)
            val snap = buildSnapshot(targetSlotId)
            _ui.update { state ->
                val d = state.draft
                state.copy(
                    snapshot = snap,
                    committedHostId = d?.hostId,
                    committedType = d?.type,
                    committedDirectOn = d?.directOn == true,
                    hasUserEditedBinding = false,
                )
            }
        }

        private fun followTwinSlot(newSlotId: String) {
            loadedSlotId = newSlotId
            moonlightController.loadedSlotId = newSlotId
            val dev = newSlotId.toIntOrNull()?.let { gamepadRegistry.devices.value[it] }
            currentIdentity = currentIdentity?.refreshedWith(newSlotId, dev) ?: identityForDevice(newSlotId, dev)
            val nextSnapshot = buildSnapshot(newSlotId)
            val present = computeSlotPresence(nextSnapshot, gamepadRegistry.devices.value)
            val boundHostId = hub.bindings.value[newSlotId]
            val boundType = resolvedTypeForHost(boundHostId, newSlotId)
            val nextDirectOn = seedDirectOn(dev, desiredUsbPathFor(dev))
            _ui.update { state ->
                reduceFollowTwinState(
                    state = state,
                    newSlotId = newSlotId,
                    nextSnapshot = nextSnapshot,
                    nextHosts = buildHosts(),
                    controllerPresent = present,
                    boundHostId = boundHostId,
                    boundType = boundType,
                    nextDirectOn = nextDirectOn,
                    capabilityComposer = capabilityComposer,
                )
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

        fun setMotion(on: Boolean) = _ui.update { it.copy(draft = it.draft?.copy(motionOn = on)).withCapabilities() }

        fun setRumble(on: Boolean) = _ui.update { it.copy(draft = it.draft?.copy(rumbleOn = on)).withCapabilities() }

        /**
         * Turning the microphone on is also the moment to ask for it: the grant is what
         * makes the toggle mean anything, and asking here is what lets the foreground
         * service claim its microphone type later. Turning it off never asks.
         */
        fun setMic(on: Boolean) {
            _ui.update { it.copy(draft = it.draft?.copy(micOn = on)).withCapabilities() }
            if (on && !micPermission.granted) _micPermissionRequests.tryEmit(Unit)
        }

        fun setSpeaker(on: Boolean) = _ui.update { it.copy(draft = it.draft?.copy(speakerOn = on)).withCapabilities() }

        fun setTrackpadPick(pick: TrackpadPick) = _ui.update { it.copy(draft = it.draft?.copy(trackpadPick = pick)).withCapabilities() }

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
            when (hub.summary(hostId)?.kind) {
                ConnectionKind.MOONLIGHT -> {
                    refreshMoonlightTypeOptions(hostId)
                    return
                }
                ConnectionKind.BLUETOOTH -> {
                    refreshBluetoothTypeOptions()
                    return
                }
                else -> Unit
            }
            val conn = satellite.get(hostId)
            if (conn == null) {
                _ui.update { it.copy(typeOptions = buildBundledTypeOptions(context)) }
                return
            }
            seedSatelliteTypeOptionsFromCache(hostId)
            viewModelScope.launch { fetchSatelliteCatalog(conn, hostId) }
        }

        private fun refreshBluetoothTypeOptions() {
            _ui.update { state ->
                state
                    .copy(
                        typeOptions = listOf(TypeOption(CONTROLLER_TYPE_XBOX, context.getString(R.string.picker_type_xbox))),
                        typeFetchFailed = false,
                        draft = state.draft?.copy(type = CONTROLLER_TYPE_XBOX),
                    ).withCapabilities()
            }
        }

        private fun refreshMoonlightTypeOptions(hostId: String) {
            val stored = loadedSlotId?.let { hub.satTypes.value[hostId to it] }
            val seeded = fromStored(stored ?: moonlight.rememberedEmulatedType(hostId))
            _ui.update { state ->
                state
                    .copy(
                        typeOptions = buildMoonlightTypeOptions(context),
                        typeFetchFailed = false,
                        draft = state.draft?.copy(type = state.draft.type ?: seeded),
                    ).withCapabilities()
            }
            refreshMoonlight()
        }

        // Fresh resolve for this satellite host: clear any prior error, seed from cache if present.
        private fun seedSatelliteTypeOptionsFromCache(hostId: String) {
            _ui.update { state ->
                val cleared = state.copy(typeFetchFailed = false)
                val cached = catalogRepo.cached(hostId) ?: return@update cleared
                applyCatalogDefaultType(
                    state = cleared.copy(typeOptions = buildCatalogTypeOptions(context, cached.controllerTypes)),
                    types = cached.controllerTypes,
                )
            }
        }

        private suspend fun fetchSatelliteCatalog(
            conn: SatelliteConnection,
            hostId: String,
        ) {
            // Probe live host state first: it seeds the host layer + pre-bind runtime (motion
            // backend up/down) before the catalog round-trip, so the candidate report reflects the
            // real receiver even if the catalog is slow or unreachable.
            capabilitiesRepo.refresh(conn.server.value, hostId)
            _ui.update { state -> state.withCapabilities() }

            val catalog = catalogRepo.catalogFor(conn.server.value, hostId)
            if (catalog == null) {
                markCatalogFetchFailed(hostId)
                return
            }
            // Recompute the gates too: the fetched catalog's per-type features now back the type
            // layer, not just the picker labels.
            _ui.update { state ->
                applyCatalogDefaultType(
                    state = state.copy(typeOptions = buildCatalogTypeOptions(context, catalog.controllerTypes), typeFetchFailed = false),
                    types = catalog.controllerTypes,
                ).withCapabilities()
            }
        }

        // Surface Error only when nothing is cached: a cache still resolves the type.
        private fun markCatalogFetchFailed(hostId: String) {
            val nothingCached = catalogRepo.cached(hostId) == null
            if (!nothingCached) return
            _ui.update { state -> state.copy(typeFetchFailed = true) }
        }

        private fun buildSnapshot(slotId: String): BindingSnapshot =
            buildSlotBindingSnapshot(
                context = context,
                slotId = slotId,
                bound = hub.bindings.value[slotId] != null,
                devices = gamepadRegistry.devices.value,
                isKnownFastLane = native::isKnownFastLaneModel,
            )

        private fun buildHosts(): List<BindingHost> =
            connectionsVisibleInPicker(hub.connections.value, loadedSlotId?.let { hub.bindings.value[it] })
                .map { BindingHost(it.id, it.label, it.kind) }
                .orderedForPicker()

        private fun resolvedTypeForHost(
            hostId: String?,
            slotId: String,
        ): Int? {
            hostId ?: return null
            val isBt = hub.summary(hostId)?.kind == ConnectionKind.BLUETOOTH
            return if (isBt) CONTROLLER_TYPE_XBOX else hub.satTypes.value[hostId to slotId]
        }

        private fun buildSeedDraft(slotId: String): BindingDraft {
            val boundHostId = hub.bindings.value[slotId]
            val visible = connectionsVisibleInPicker(hub.connections.value, boundHostId)
            val hostId = smartPreselectedHostId(boundHostId, visible)
            val remembered = resolvedTypeForHost(hostId, slotId)
            val device = slotId.toIntOrNull()?.let { gamepadRegistry.devices.value[it] }
            return BindingDraft(
                hostId = hostId,
                // No guessed default: unresolved (null) until the catalog (or a remembered pick) sets it.
                type = remembered,
                directOn = seedDirectOn(device, desiredUsbPathFor(device)),
                motionOn = toggles.motion.isEnabled(slotId),
                rumbleOn = toggles.rumble.isEnabled(slotId),
                micOn = toggles.mic.isEnabled(slotId),
                speakerOn = toggles.speaker.isEnabled(slotId),
                trackpadPick = toggles.trackpadPick.pickFor(slotId),
            )
        }

        private fun desiredUsbPathFor(device: PhysicalGamepadRegistry.Device?): PathChoice? =
            device?.let { usbGamepadManager.controllers.value[vidPidKey(it.vendorId, it.productId)]?.desired }
    }
