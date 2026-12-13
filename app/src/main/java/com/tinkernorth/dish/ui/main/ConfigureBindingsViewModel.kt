// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_DUALSENSE
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_DUALSENSE_EDGE
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_SWITCHPRO
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.effectiveTrackpadPick
import com.tinkernorth.dish.composer.trackpadPickChoices
import com.tinkernorth.dish.core.input.vidPidKey
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.CatalogTypeDto
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.moonlight.AUTO
import com.tinkernorth.dish.core.net.moonlight.NINTENDO
import com.tinkernorth.dish.core.net.moonlight.ORDER
import com.tinkernorth.dish.core.net.moonlight.PLAYSTATION
import com.tinkernorth.dish.core.net.moonlight.XBOX
import com.tinkernorth.dish.core.net.moonlight.fromStored
import com.tinkernorth.dish.core.net.moonlight.resolveMoonlightEmulatedType
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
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
import com.tinkernorth.dish.ui.common.bundledControllerTypeLabelRes
import com.tinkernorth.dish.ui.common.moonlightTypeLabelRes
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

        fun load(slotId: String) {
            if (loadedSlotId == slotId) return
            loadedSlotId = slotId
            moonlightController.loadedSlotId = slotId

            val draft = buildSeedDraft(slotId)
            _ui.value = seedStateFor(slotId, draft)
            draft.hostId?.let { refreshTypeOptions(it) }

            observeConnections()
            observeControllerPresence()
            observeHostCompat()
            moonlightController.observeEvents()
        }

        private fun seedStateFor(
            slotId: String,
            draft: BindingDraft,
        ): ConfigUiState {
            val snapshot = buildSnapshot(slotId)
            val conns = hub.connections.value
            return ConfigUiState(
                loaded = true,
                snapshot = snapshot,
                hosts = buildHosts(),
                draft = draft,
                typeOptions = bundledTypeOptions(),
                connections = conns,
                knownHostLabels = conns.associate { it.id to it.label },
                controllerPresent = controllerPresent(snapshot),
                micPermissionGranted = micPermission.granted,
            ).withCapabilities()
        }

        // Refresh the host list as connections come and go, without disturbing the in-progress draft.
        private fun observeConnections() {
            hub.connections
                .onEach { latest ->
                    _ui.update { state ->
                        state
                            .copy(
                                hosts = buildHosts(),
                                connections = latest,
                                knownHostLabels = state.knownHostLabels + latest.associate { it.id to it.label },
                            ).withCapabilities()
                    }
                }.launchIn(viewModelScope)
        }

        private fun observeControllerPresence() {
            gamepadRegistry.devices
                .onEach {
                    _ui.update { state ->
                        state.copy(controllerPresent = controllerPresent(state.snapshot)).withCapabilities()
                    }
                }.launchIn(viewModelScope)
        }

        private fun observeHostCompat() {
            hostFeaturesStore.state
                .onEach { features ->
                    _ui.update { it.copy(hostCompat = features.mapValues { (_, f) -> f.compat }) }
                }.launchIn(viewModelScope)
        }

        fun setHost(hostId: String) {
            _ui.update { it.copy(draft = it.draft?.copy(hostId = hostId), moonlight = null).withCapabilities() }
            refreshTypeOptions(hostId)
        }

        fun setType(type: Int) = _ui.update { it.copy(draft = it.draft?.copy(type = type)).withCapabilities() }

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
        ): CapabilitySet {
            val candidateTypes =
                if (hostKind == ConnectionKind.MOONLIGHT) {
                    listOf(XBOX, PLAYSTATION, NINTENDO)
                } else {
                    listOf(
                        CONTROLLER_TYPE_XBOX,
                        CONTROLLER_TYPE_PLAYSTATION,
                        CONTROLLER_TYPE_DUALSENSE,
                        CONTROLLER_TYPE_SWITCHPRO,
                        CONTROLLER_TYPE_DUALSENSE_EDGE,
                    )
                }
            return destinationPotential(
                candidateTypes.map { capabilityComposer.capabilityForCandidate(slotId, it, hostKind, hostId) },
            )
        }

        /**
         * Auto is resolved on the client, before the wire: an input with motion asks the host
         * for a PlayStation pad, which is the only type its emulator gives a gyro to. The Auto
         * card renders the resolved type's rows for exactly this reason.
         */
        fun moonlightResolvedType(type: Int): Int {
            val picked = fromStored(type)
            if (picked != AUTO) return picked
            val slotId = loadedSlotId ?: return XBOX
            val caps =
                capabilityComposer.capabilityForCandidate(
                    slotId = slotId,
                    candidateType = XBOX,
                    candidateHostKind = ConnectionKind.MOONLIGHT,
                    candidateHostId = _ui.value.draft?.hostId,
                    candidateDirect = _ui.value.candidateDirect,
                )
            return resolveMoonlightEmulatedType(picked, caps.inputOk(Feature.MOTION))
        }

        /** Re-verify the chosen Moonlight host: on entering the screen, and before a session. */
        fun refreshMoonlight() = moonlightController.refresh()

        fun moonlightEndpoint(hostId: String): String = moonlightController.endpoint(hostId)

        /** Persist the app this session will start; the next binding on the host inherits it. */
        fun selectMoonlightApp(app: MoonlightAppUi) = moonlightController.selectApp(app)

        fun onMoonlightAction(action: MoonlightAction) = moonlightController.onAction(action)

        fun setDirect(on: Boolean) = _ui.update { it.copy(draft = it.draft?.copy(directOn = on)).withCapabilities() }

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
        private fun ConfigUiState.withCapabilities(): ConfigUiState {
            val slotId = loadedSlotId ?: return copy(capabilities = SlotCapabilities.NONE)
            val d = draft ?: return copy(capabilities = SlotCapabilities.NONE)
            // An unresolved type has no known capabilities yet: the caps rows stay hidden behind the loader.
            val kind = selectedHost?.kind ?: ConnectionKind.SATELLITE
            val caps =
                d.type?.let {
                    capabilityComposer.capabilityForCandidate(
                        slotId = slotId,
                        candidateType = if (kind == ConnectionKind.MOONLIGHT) moonlightResolvedType(it) else it,
                        candidateHostKind = kind,
                        candidateHostId = d.hostId,
                        candidateDirect = candidateDirect,
                    )
                } ?: SlotCapabilities.NONE
            val model = capabilityComposer.steamTrackpadsFor(slotId)
            val pickInForce =
                effectiveTrackpadPick(
                    stored = d.trackpadPick,
                    model = model,
                    typeHasPad = caps.typeOk(Feature.TOUCHPAD),
                    hostMouse = caps.destinationOk(Feature.MOUSE),
                )
            return copy(
                capabilities = caps,
                inputFuncs = capabilityComposer.inputFunctionsFor(slotId, candidateDirect),
                trackpadChoices = trackpadPickChoices(model),
                trackpadPickInForce = pickInForce,
            )
        }

        // The label for a controller type from the live catalog, falling back to the
        // bundled names; shared by the dashboard configure screen and the setup flow.
        fun typeLabel(type: Int): String =
            _ui.value.typeOptions
                .firstOrNull { it.id == type }
                ?.label
                ?: context.getString(bundledControllerTypeLabelRes(type))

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

        private fun controllerPresent(snapshot: BindingSnapshot?): Boolean {
            if (snapshot == null || snapshot.link == BindingLink.ONSCREEN) return true
            val id = snapshot.slotId.toIntOrNull() ?: return true
            val twins =
                gamepadRegistry.devices.value.values
                    .filter { device -> isTwinOf(device, id, snapshot) }
            return twins.any { !it.isDisconnecting }
        }

        // The slot's device by id, or the other half of a USB path switch: the same model under a
        // different id. A snapshot with no vendor id names no model, so only the id can match.
        private fun isTwinOf(
            device: PhysicalGamepadRegistry.Device,
            id: Int,
            snapshot: BindingSnapshot,
        ): Boolean {
            val isSameDevice = device.id == id
            val modelKnown = snapshot.vendorId != 0
            val isSameModel = device.vendorId == snapshot.vendorId && device.productId == snapshot.productId
            return isSameDevice || (modelKnown && isSameModel)
        }

        // Bundled fallback when no catalog has ever been fetched (offline
        // first-run): the two types this app ships art for.
        private fun bundledTypeOptions(): List<TypeOption> =
            listOf(
                TypeOption(CONTROLLER_TYPE_PLAYSTATION, context.getString(R.string.picker_type_playstation)),
                TypeOption(CONTROLLER_TYPE_XBOX, context.getString(R.string.picker_type_xbox)),
                TypeOption(CONTROLLER_TYPE_DUALSENSE, context.getString(R.string.picker_type_dualsense)),
                TypeOption(CONTROLLER_TYPE_SWITCHPRO, context.getString(R.string.picker_type_switchpro)),
                TypeOption(CONTROLLER_TYPE_DUALSENSE_EDGE, context.getString(R.string.picker_type_dualsense_edge)),
            )

        // The four types a Moonlight host can be asked to plug in. Hard-coded because no host
        // reports them: the type byte travels client to host in CONTROLLER_ARRIVAL and nothing
        // comes back the other way.
        private fun moonlightTypeOptions(): List<TypeOption> = ORDER.map { TypeOption(it, context.getString(moonlightTypeLabelRes(it))) }

        // A Moonlight host owns its own four types and has no catalog to fetch, so it must be
        // answered before the satellite lookup: satellite.get() is null for a Moonlight id, which
        // used to leave the type unresolved forever and Apply disabled with it.
        private fun refreshTypeOptions(hostId: String) {
            val isMoonlightHost = hub.summary(hostId)?.kind == ConnectionKind.MOONLIGHT
            if (isMoonlightHost) {
                refreshMoonlightTypeOptions(hostId)
                return
            }
            val conn = satellite.get(hostId)
            if (conn == null) {
                _ui.update { it.copy(typeOptions = bundledTypeOptions()) }
                return
            }
            seedSatelliteTypeOptionsFromCache(hostId)
            viewModelScope.launch { fetchSatelliteCatalog(conn, hostId) }
        }

        private fun refreshMoonlightTypeOptions(hostId: String) {
            val stored = loadedSlotId?.let { hub.satTypes.value[hostId to it] }
            val seeded = fromStored(stored ?: moonlight.rememberedEmulatedType(hostId))
            _ui.update { state ->
                state
                    .copy(
                        typeOptions = moonlightTypeOptions(),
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
                cleared
                    .copy(typeOptions = typeOptionsFrom(cached.controllerTypes))
                    .withCatalogDefault(cached.controllerTypes)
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
                state
                    .copy(typeOptions = typeOptionsFrom(catalog.controllerTypes), typeFetchFailed = false)
                    .withCatalogDefault(catalog.controllerTypes)
                    .withCapabilities()
            }
        }

        // Surface Error only when nothing is cached: a cache still resolves the type.
        private fun markCatalogFetchFailed(hostId: String) {
            val nothingCached = catalogRepo.cached(hostId) == null
            if (!nothingCached) return
            _ui.update { state -> state.copy(typeFetchFailed = true) }
        }

        private fun typeOptionsFrom(types: List<CatalogTypeDto>): List<TypeOption> {
            if (types.isEmpty()) return bundledTypeOptions()
            return types.map { t ->
                val bundled =
                    when (t.slug) {
                        SLUG_XBOX360 -> context.getString(R.string.picker_type_xbox)
                        SLUG_DS4 -> context.getString(R.string.picker_type_playstation)
                        SLUG_DUALSENSE -> context.getString(R.string.picker_type_dualsense)
                        SLUG_SWITCHPRO -> context.getString(R.string.picker_type_switchpro)
                        SLUG_DUALSENSE_EDGE -> context.getString(R.string.picker_type_dualsense_edge)
                        else -> null
                    }
                TypeOption(t.id, bundled ?: t.name.ifBlank { t.slug })
            }
        }

        // Once the host's catalog is known, an unresolved type (no remembered binding, no manual pick)
        // snaps to the first offered type. A resolved (non-null) type is never overwritten.
        private fun ConfigUiState.withCatalogDefault(types: List<CatalogTypeDto>): ConfigUiState {
            val d = draft ?: return this
            if (d.type != null) return this
            val firstId = types.firstOrNull()?.id ?: return this
            return copy(draft = d.copy(type = firstId))
        }

        private fun buildSnapshot(slotId: String): BindingSnapshot {
            val bound = hub.bindings.value[slotId] != null
            if (slotId == VIRTUAL_SLOT_ID) return virtualSnapshot(bound)
            return physicalSnapshot(slotId, bound)
        }

        // The on-screen pad has no device behind it: no transport to read and nothing to claim
        // directly, so every capability that depends on hardware answers no.
        private fun virtualSnapshot(bound: Boolean) =
            BindingSnapshot(
                slotId = VIRTUAL_SLOT_ID,
                name = context.getString(R.string.default_virtual_controller_name),
                link = BindingLink.ONSCREEN,
                directCapable = false,
                directVerified = false,
                bound = bound,
                directPollHz = 0,
            )

        // A slot whose device has gone still renders: the screen shows what was bound, not a
        // blank, so an unplugged pad can be unbound rather than stranding the slot.
        private fun physicalSnapshot(
            slotId: String,
            bound: Boolean,
        ): BindingSnapshot {
            val device = slotId.toIntOrNull()?.let { gamepadRegistry.devices.value[it] }
            val isUsb = device?.transport != Transport.Bluetooth
            val vid = device?.vendorId ?: 0
            val pid = device?.productId ?: 0
            return BindingSnapshot(
                slotId = slotId,
                name = device?.name ?: "",
                link = if (isUsb) BindingLink.USB else BindingLink.BLUETOOTH,
                directCapable = isUsb,
                directVerified = native.isKnownFastLaneModel(vid, pid),
                bound = bound,
                directPollHz = device?.pollRateHz ?: 0,
                vendorId = vid,
                productId = pid,
            )
        }

        private fun buildHosts(): List<BindingHost> =
            connectionsVisibleInPicker(hub.connections.value, loadedSlotId?.let { hub.bindings.value[it] })
                .map { BindingHost(it.id, it.label, it.kind) }
                .orderedForPicker()

        private fun buildSeedDraft(slotId: String): BindingDraft {
            val hostId = hub.bindings.value[slotId]
            val remembered = hostId?.let { hub.satTypes.value[it to slotId] }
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

        private companion object {
            const val SLUG_XBOX360 = "xbox360"
            const val SLUG_DS4 = "ds4"
            const val SLUG_DUALSENSE = "dualsense"
            const val SLUG_SWITCHPRO = "switchpro"
            const val SLUG_DUALSENSE_EDGE = "dualsenseedge"
        }
    }
