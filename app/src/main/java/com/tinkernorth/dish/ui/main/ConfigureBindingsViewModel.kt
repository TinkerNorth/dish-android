// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.util.Log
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
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.InputFunctions
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.comparatorByLinkTier
import com.tinkernorth.dish.composer.effectiveTrackpadPick
import com.tinkernorth.dish.composer.trackpadPickChoices
import com.tinkernorth.dish.core.input.vidPidKey
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.CatalogTypeDto
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.moonlight.AUTO
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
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
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightProbe
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.source.store.MicEnabledStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SlotToggleStores
import com.tinkernorth.dish.source.store.SpeakerEnabledStore
import com.tinkernorth.dish.source.store.TrackpadPickStore
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.source.usb.UsbPhase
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

enum class BindingLink { USB, BLUETOOTH, ONSCREEN }

// Controller glyph for an input link; shared by the dashboard configure screen and
// the setup flow's review step so both render the same icon.
fun BindingLink.iconRes(): Int =
    when (this) {
        BindingLink.BLUETOOTH -> R.drawable.ic_bluetooth
        BindingLink.ONSCREEN -> R.drawable.ic_gamepad_virtual
        BindingLink.USB -> R.drawable.ic_gamepad
    }

data class BindingHost(
    val id: String,
    val label: String,
    val kind: ConnectionKind,
)

internal fun List<BindingHost>.orderedForPicker(): List<BindingHost> = sortedWith(comparatorByLinkTier(BindingHost::kind))

// The host side of each candidate resolution (transport ∩ type ∩ host), unioned across
// the candidate types. The input's controller layer deliberately stays out: the card
// describes the destination, not the pad currently in hand.
internal fun destinationPotential(candidates: List<SlotCapabilities>): CapabilitySet =
    candidates.fold(CapabilitySet.EMPTY) { acc, c ->
        CapabilitySet(acc.features + (c.transport intersect c.type intersect c.host).features)
    }

data class BindingSnapshot(
    val slotId: String,
    val name: String,
    val link: BindingLink,
    val directCapable: Boolean,
    val directVerified: Boolean,
    val bound: Boolean,
    val directPollHz: Int,
    // Used to re-resolve the slot after a USB path switch replaces the
    // framework device with a synthetic twin (or vice versa).
    val vendorId: Int = 0,
    val productId: Int = 0,
)

// One "Emulate as" choice. Rendered from the satellite's catalog; `id` is the
// wire enum value the descriptor carries.
data class TypeOption(
    val id: Int,
    val label: String,
)

data class BindingDraft(
    val hostId: String?,
    // null until the host's catalog resolves the type (or a remembered/manual pick sets it); never a
    // guessed default, so the configure screen shows a loader instead of a wrong type for a satellite.
    val type: Int?,
    val directOn: Boolean,
    val motionOn: Boolean,
    val rumbleOn: Boolean = true,
    val micOn: Boolean = false,
    val speakerOn: Boolean = true,
    // A Steam Controller's trackpad pick; null until the user picks, so the model's default applies.
    val trackpadPick: TrackpadPick? = null,
)

sealed interface BindingBlocker {
    data object InputLost : BindingBlocker

    data class HostLost(
        val hostLabel: String,
        val reconnecting: Boolean,
    ) : BindingBlocker

    data object HostUnsteady : BindingBlocker
}

// The "Emulate as" type is host-owned: a satellite host resolves it from the catalog, so the
// configure screen shows a loader until it arrives (Error → tap-to-retry) rather than a guessed
// default. A Bluetooth host is always Ready (its type is profile-driven).
sealed interface TypeLoad {
    data object Loading : TypeLoad

    data object Ready : TypeLoad

    data object Error : TypeLoad
}

data class ConfigUiState(
    val loaded: Boolean = false,
    val snapshot: BindingSnapshot? = null,
    val hosts: List<BindingHost> = emptyList(),
    val draft: BindingDraft? = null,
    val typeOptions: List<TypeOption> = emptyList(),
    // The trackpad picks a Steam Controller slot offers (empty for every other input) and the one
    // in force for the draft, which the path can hold below the stored pick.
    val trackpadChoices: List<TrackpadPick> = emptyList(),
    val trackpadPickInForce: TrackpadPick = TrackpadPick.OFF,
    val connections: List<ConnectionSummary> = emptyList(),
    val knownHostLabels: Map<String, String> = emptyMap(),
    val controllerPresent: Boolean = true,
    val dismissedUnsteadyHostIds: Set<String> = emptySet(),
    val capabilities: SlotCapabilities = SlotCapabilities.NONE,
    val inputFuncs: InputFunctions = InputFunctions(known = true, rumble = false, gyro = false, touchpad = false),
    // Set only when a satellite catalog fetch failed with nothing cached, so Loading (fetch in
    // flight) and Error (fetch failed) are distinguishable — neither is derivable from the draft alone.
    val typeFetchFailed: Boolean = false,
    // What the chosen Moonlight host last told us. Null for every other kind of destination.
    val moonlight: MoonlightSessionInput? = null,
    // Whether `moonlight`, when set, is a probe's answer rather than a placeholder the screen wrote itself
    // (Checking while it asks again, Unreachable when no host is behind the id).
    val moonlightAnswered: Boolean = false,
    // Per-connection protocol verdict (satellite hosts only), for the update chips.
    val hostCompat: Map<String, DishProtocolCompat> = emptyMap(),
    // RECORD_AUDIO, re-read on every resume: the OS says nothing when a grant is revoked.
    val micPermissionGranted: Boolean = false,
    // The Moonlight card's own memory: what the pairing dialog is showing and what the host last
    // refused. Both outlive a re-probe, which is why they sit beside `moonlight` rather than in it.
    val moonlightPairing: MoonlightPairingUi? = null,
    val moonlightFailure: MoonlightFailure? = null,
) {
    val selectedHost: BindingHost? get() = hosts.firstOrNull { it.id == draft?.hostId }
    val noHosts: Boolean get() = hosts.isEmpty()
    val hostChosen: Boolean get() = selectedHost != null

    // A Bluetooth host is profile-driven (always Ready); a resolved type (remembered/manual/catalog)
    // is Ready; a failed fetch with nothing cached is Error; otherwise the catalog is still loading.
    // A Moonlight host has no catalog to fetch: its four types are known here, so it is Ready as soon
    // as the draft carries one, which is immediately (Auto is the seeded default).
    val typeLoad: TypeLoad
        get() =
            when {
                isBluetoothHost -> TypeLoad.Ready
                draft?.type != null -> TypeLoad.Ready
                typeFetchFailed -> TypeLoad.Error
                else -> TypeLoad.Loading
            }

    // A binding is a durable intent and pairing is trust verified lazily, so no Moonlight host
    // state blocks Apply: the session is attempted when the controller is used, not when the
    // binding is saved. The one exception is a host already carrying its four controllers, which
    // is a hard protocol limit and says so.
    val canApply: Boolean
        get() {
            val typeResolved = isBluetoothHost || draft?.type != null
            val hostChosenAndTyped = hostChosen && typeResolved
            return hostChosenAndTyped && !moonlightBlocked
        }

    // Rendered by the Moonlight session section; every state it can be in is in MoonlightSessionUi.
    // What the card remembers rides only on a probe's answer: over a placeholder, a remembered
    // failed pairing would hide Unreachable and offer a Try again that only re-renders it.
    val moonlightSession: MoonlightSessionUi?
        get() {
            if (!isMoonlightHost) return null
            val shown = moonlight ?: return moonlightSessionUi(MoonlightSessionInput())
            val input = if (moonlightAnswered) withCardMemory(shown) else shown
            return moonlightSessionUi(input)
        }

    // A full host, re-derived by every probe, outranks the remembered refusal.
    private fun withCardMemory(answer: MoonlightSessionInput): MoonlightSessionInput =
        answer.copy(
            pairing = answer.pairing ?: moonlightPairing,
            failure = answer.failure ?: moonlightFailure,
        )

    private val moonlightBlocked: Boolean get() = moonlightSession?.blocksApply == true

    // A Moonlight host is never "lost": there is no live link to lose, only remembered trust
    // that the session section reports honestly. Blocking the screen on it would also block
    // the very actions that recover it.
    val blocker: BindingBlocker?
        get() {
            if (!loaded) return null
            if (!controllerPresent) return BindingBlocker.InputLost
            if (isMoonlightHost) return null
            val hostId = draft?.hostId ?: return null
            val summary = connections.firstOrNull { it.id == hostId }
            return when {
                summary == null || !summary.live.isLiveLink() ->
                    BindingBlocker.HostLost(
                        hostLabel = summary?.label ?: knownHostLabels[hostId].orEmpty(),
                        reconnecting = summary?.live == LinkState.Connecting,
                    )
                summary.live == LinkState.Unstable && hostId !in dismissedUnsteadyHostIds -> BindingBlocker.HostUnsteady
                else -> null
            }
        }

    // The capability layers decide what carries: motion needs an input gyro, a motion-bearing
    // type (PlayStation), and a satellite destination. Touch and mouse have no toggle at all:
    // whatever the path can carry is simply on, so the screen only reads their availability.
    val motionAvailable: Boolean
        get() = capabilities.isAvailable(Feature.MOTION)

    // The two audio rows appear only where the whole path carries the endpoint: an
    // audio-capable emulated type, on a host with controller audio switched on, behind an
    // input that can capture or play.
    val micAvailable: Boolean get() = capabilities.isAvailable(Feature.MIC)

    val speakerAvailable: Boolean get() = capabilities.isAvailable(Feature.SPEAKER)

    // A mic switched on with no grant behind it is a switch that would silently do
    // nothing, so the row says so instead and offers the ask.
    val micNeedsPermission: Boolean get() = micAvailable && draft?.micOn == true && !micPermissionGranted

    // Shown only once the microphone is really armed: at that point where the mute controls live
    // is the one thing worth saying, and before it the note would be noise.
    val micMuteHintVisible: Boolean get() = micAvailable && draft?.micOn == true && micPermissionGranted

    val isBluetoothHost: Boolean get() = selectedHost?.kind == ConnectionKind.BLUETOOTH

    val isMoonlightHost: Boolean get() = selectedHost?.kind == ConnectionKind.MOONLIGHT

    // The USB path the draft would apply (null off USB), so previews track the toggle, not the current path.
    val candidateDirect: Boolean? get() = if (snapshot?.link == BindingLink.USB) draft?.directOn == true else null

    val inputUnknown: Boolean get() = !inputFuncs.known
}

data class ApplyStep(
    val key: String,
    val label: String,
)

// The overlay draws what is done and what is running at full strength and fades what is to come.
internal fun applyStepAlpha(
    index: Int,
    doneCount: Int,
): Float {
    val isStillToCome = index > doneCount
    return if (isStillToCome) PENDING_STEP_ALPHA else OPAQUE_STEP_ALPHA
}

private const val PENDING_STEP_ALPHA = 0.5f
private const val OPAQUE_STEP_ALPHA = 1f

private data class ApplyTarget(
    val snapshot: BindingSnapshot,
    val draft: BindingDraft,
    val type: Int,
    val host: BindingHost,
)

sealed interface ApplyState {
    data object Idle : ApplyState

    data class Running(
        val steps: List<ApplyStep>,
        val doneCount: Int,
    ) : ApplyState

    data class Finished(
        val errorMessage: String?,
        val warningMessage: String?,
        val hostName: String,
        val controllerName: String,
    ) : ApplyState
}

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
        private val motionEnabledStore: MotionEnabledStore get() = toggles.motion
        private val rumbleEnabledStore: RumbleEnabledStore get() = toggles.rumble
        private val micEnabledStore: MicEnabledStore get() = toggles.mic
        private val speakerEnabledStore: SpeakerEnabledStore get() = toggles.speaker
        private val trackpadPickStore: TrackpadPickStore get() = toggles.trackpadPick
        private val catalogRepo: SatelliteCatalogRepository get() = hostFacts.catalog
        private val capabilitiesRepo: SatelliteCapabilitiesRepository get() = hostFacts.capabilities
        private val hostFeaturesStore: SatelliteHostFeaturesStore get() = hostFacts.features
        private val _ui = MutableStateFlow(ConfigUiState())
        val ui: StateFlow<ConfigUiState> = _ui.asStateFlow()

        private val _applyState = MutableStateFlow<ApplyState>(ApplyState.Idle)
        val applyState: StateFlow<ApplyState> = _applyState.asStateFlow()

        // One-shot ask for RECORD_AUDIO, emitted when the mic toggle goes on without the
        // grant. The screen owns the system prompt (only an Activity can launch one), so
        // this is the seam it listens on. Deliberately not replayed: a prompt must follow
        // a tap, never a rotation, and the row keeps offering the ask meanwhile.
        private val _micPermissionRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val micPermissionRequests: SharedFlow<Unit> = _micPermissionRequests.asSharedFlow()

        private var loadedSlotId: String? = null

        private val moonlightSection = MoonlightSection()

        fun load(slotId: String) {
            if (loadedSlotId == slotId) return
            loadedSlotId = slotId

            val draft = buildSeedDraft(slotId)
            _ui.value = seedStateFor(slotId, draft)
            draft.hostId?.let { refreshTypeOptions(it) }

            observeConnections()
            observeControllerPresence()
            observeHostCompat()
            moonlightSection.observeEvents()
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

        // Refresh the host list as connections come and go, without disturbing the in-progress
        // draft.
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
        fun refreshMoonlight() {
            val hostId = _ui.value.draft?.hostId ?: return
            if (!_ui.value.isMoonlightHost) return
            val host = moonlight.rememberedHost(hostId)
            if (host == null) {
                // A destination that resolves to nothing leaves the section stuck on its
                // spinner forever, which is the shape of every silent failure on this
                // path. Unreachable is the honest word and it carries a Retry.
                Log.w(TAG, "no Moonlight host behind $hostId; rendering it unreachable")
                showMoonlightPlaceholder(MoonlightSessionInput(trust = MoonlightTrustState.UNREACHABLE))
                return
            }
            showMoonlightPlaceholder(MoonlightSessionInput())
            viewModelScope.launch {
                val probe = moonlight.probe(host)
                _ui.update { state -> state.copy(moonlight = moonlightInputFrom(probe, hostId), moonlightAnswered = true) }
            }
        }

        private fun showMoonlightPlaceholder(placeholder: MoonlightSessionInput) {
            _ui.update { it.copy(moonlight = placeholder, moonlightAnswered = false) }
        }

        private fun moonlightInputFrom(
            probe: MoonlightProbe,
            hostId: String,
        ): MoonlightSessionInput {
            val conn = moonlight.get(hostId)
            val slotId = loadedSlotId
            val pad = slotId?.let { conn?.padFor(it) }
            val appName = conn?.sessionAppName?.takeIf { it.isNotBlank() } ?: moonlight.rememberedAppName(hostId)
            val phase =
                when {
                    conn?.state?.value == MoonlightSessionState.Live && pad != null ->
                        MoonlightPhase.Live(pad.number + 1, appName)
                    conn?.state?.value == MoonlightSessionState.Live ->
                        MoonlightPhase.Joining(conn.padCount + 1, appName)
                    conn?.state?.value == MoonlightSessionState.Dropped -> MoonlightPhase.Dropped
                    conn?.state?.value == MoonlightSessionState.Ended -> MoonlightPhase.Ended
                    probe.ownSession -> MoonlightPhase.Joining((conn?.padCount ?: 0) + 1, appName)
                    else -> MoonlightPhase.Idle
                }
            val full = (conn?.padCount ?: 0) >= MOONLIGHT_MAX_PADS && pad == null
            return MoonlightSessionInput(
                trust = probe.trust,
                apps = appsUiFrom(probe),
                phase = phase,
                failure = if (full) MoonlightFailure.HostFull else null,
                selectedAppId = moonlight.rememberedAppId(hostId).takeIf { it.isNotEmpty() },
                selectedAppName = moonlight.rememberedAppName(hostId).takeIf { it.isNotEmpty() },
            )
        }

        private fun appsUiFrom(probe: MoonlightProbe): MoonlightApps =
            when {
                probe.trust != MoonlightTrustState.PAIRED -> MoonlightApps.Loading
                probe.appsFailed -> MoonlightApps.Failed
                !probe.appsFetched -> MoonlightApps.Loading
                probe.apps.isEmpty() -> MoonlightApps.Empty
                else -> MoonlightApps.Ready(probe.apps.map { MoonlightAppUi(it.id, it.title.ifEmpty { it.id }) })
            }

        fun moonlightEndpoint(hostId: String): String = moonlight.rememberedHost(hostId)?.endpoint.orEmpty()

        /** Persist the app this session will start; the next binding on the host inherits it. */
        fun selectMoonlightApp(app: MoonlightAppUi) {
            val hostId = _ui.value.draft?.hostId ?: return
            moonlight.rememberApp(hostId, app.id, app.title)
            _ui.update { state ->
                state.copy(moonlight = state.moonlight?.copy(selectedAppId = app.id, selectedAppName = app.title))
            }
        }

        fun onMoonlightAction(action: MoonlightAction) = moonlightSection.onAction(action)

        // The Moonlight card's actions and the one job that drives a pairing; what the card
        // remembers of the host lives in ConfigUiState with everything else the screen renders.
        private inner class MoonlightSection {
            private var pairingJob: kotlinx.coroutines.Job? = null

            fun observeEvents() {
                moonlight.events
                    .onEach(::onEvent)
                    .launchIn(viewModelScope)
            }

            fun onAction(action: MoonlightAction) {
                val hostId = _ui.value.draft?.hostId
                if (hostId == null) {
                    Log.w(TAG, "Moonlight action $action with no destination chosen")
                    return
                }
                val host = hostOrNull(action, hostId) ?: return
                Log.i(TAG, "Moonlight action $action on ${host.address}")
                apply(action, hostId, host)
            }

            // Null means the remembered host is gone, which has been logged and leaves the card
            // to re-render itself as unreachable.
            private fun hostOrNull(
                action: MoonlightAction,
                hostId: String,
            ): MoonlightHost? {
                val host = moonlight.rememberedHost(hostId)
                if (host == null) {
                    Log.w(TAG, "Moonlight action $action for unknown host $hostId")
                    refreshMoonlight()
                }
                return host
            }

            private fun apply(
                action: MoonlightAction,
                hostId: String,
                host: MoonlightHost,
            ) {
                when (action) {
                    MoonlightAction.PAIR, MoonlightAction.PAIR_AGAIN, MoonlightAction.TRY_AGAIN,
                    MoonlightAction.NEW_CODE,
                    -> startPairing(host)
                    MoonlightAction.CANCEL -> cancelPairing()
                    MoonlightAction.QUIT_APP -> quitApp(host)
                    MoonlightAction.RETRY, MoonlightAction.RECONNECT, MoonlightAction.START_SESSION ->
                        restartSession(hostId)
                    MoonlightAction.SEE_BINDINGS -> Unit
                }
            }

            // A live job is REPLACED, not a reason to do nothing. New code is only ever offered
            // while a pairing is in flight, so an "already pairing" guard here would make the one
            // button that state exists to offer unreachable by construction.
            private fun startPairing(host: MoonlightHost) {
                cancelJob()
                pairingJob =
                    viewModelScope.launch {
                        moonlight.pairHost(host)
                        refreshMoonlight()
                    }
            }

            private fun cancelPairing() {
                cancelJob()
                _ui.update { it.copy(moonlightPairing = null) }
                refreshMoonlight()
            }

            private fun cancelJob() {
                pairingJob?.cancel()
                pairingJob = null
            }

            // The quit's own reply proves nothing, so the card waits for the close request to go out
            // and asks the host then (onEvent): asked sooner, it can still report the app being closed.
            private fun quitApp(host: MoonlightHost) {
                moonlight.quitHostApp(host)
                _ui.update { it.copy(moonlightFailure = null) }
                showMoonlightPlaceholder(MoonlightSessionInput())
            }

            private fun restartSession(hostId: String) {
                _ui.update { it.copy(moonlightFailure = null) }
                moonlight.disconnect(hostId)
                moonlight.retrySessions()
                refreshMoonlight()
            }

            private fun onEvent(event: MoonlightConnectionEvent) {
                if (event is MoonlightConnectionEvent.PairingFailed) {
                    Log.w(TAG, "pairing with ${event.host.address} failed: ${event.reason}")
                }
                _ui.update { it.recordMoonlightEvent(event) }
                if (closeRequestedForTheShownHost(event)) refreshMoonlight()
            }

            private fun closeRequestedForTheShownHost(event: MoonlightConnectionEvent): Boolean =
                event is MoonlightConnectionEvent.AppCloseRequested && event.host.id == _ui.value.draft?.hostId
        }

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

        fun dismissApplyResult() {
            _applyState.value = ApplyState.Idle
        }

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

        private fun resolveApplyTarget(state: ConfigUiState): ApplyTarget? {
            val snapshot = state.snapshot
            val draft = state.draft
            val type = draft?.type
            val host = state.hosts.firstOrNull { it.id == draft?.hostId }
            if (snapshot == null || draft == null || type == null || host == null) {
                Log.w(
                    TAG,
                    "apply refused: snapshot=${snapshot != null} draft=${draft != null} " +
                        "type=$type host=${draft?.hostId}",
                )
                return null
            }
            return ApplyTarget(snapshot, draft, type, host)
        }

        private fun finished(
            target: ApplyTarget,
            errorMessage: String? = null,
            warningMessage: String? = null,
        ) = ApplyState.Finished(
            errorMessage = errorMessage,
            warningMessage = warningMessage,
            hostName = target.host.label,
            controllerName = target.snapshot.name,
        )

        // Local delivery gates, persisted per slot. Rumble applies regardless of the controller's
        // own motor because the phone vibrates as a fallback. Motion and audio are gated on the
        // path carrying them: writing a mic "on" for a slot with no microphone endpoint would
        // advertise one the moment the user moved that slot to a host that has one.
        private fun persistLocalGates(
            state: ConfigUiState,
            draft: BindingDraft,
            slotId: String,
        ) {
            if (state.motionAvailable) motionEnabledStore.setEnabled(slotId, draft.motionOn)
            rumbleEnabledStore.setEnabled(slotId, draft.rumbleOn)
            if (state.micAvailable) micEnabledStore.setEnabled(slotId, draft.micOn)
            if (state.speakerAvailable) speakerEnabledStore.setEnabled(slotId, draft.speakerOn)
            val pick = draft.trackpadPick
            if (state.trackpadChoices.isNotEmpty() && pick != null) trackpadPickStore.setPick(slotId, pick)
        }

        /**
         * Nothing the user edits commits until here. The whole binding is ONE
         * declarative call to the satellite: the descriptor (type, caps,
         * touchpad routing) travels with the bind, so the overlay shows one
         * spinner per real async action: the USB-direct switch (which can wait
         * on a system permission prompt) and the single REST round-trip.
         */
        fun apply() {
            val state = _ui.value
            val target = resolveApplyTarget(state) ?: return
            if (_applyState.value is ApplyState.Running) return
            viewModelScope.launch { runApply(state, target, buildSteps(state)) }
        }

        private suspend fun runApply(
            state: ConfigUiState,
            target: ApplyTarget,
            steps: List<ApplyStep>,
        ) {
            var done = 0
            _applyState.value = ApplyState.Running(steps, done)

            val directFellBack = applyDirectPathIfOffered(target)
            if (directFellBack != null) {
                done++
                _applyState.value = ApplyState.Running(steps, done)
            }

            val slotId = resolveCurrentSlotId(target.snapshot)
            persistLocalGates(state, target.draft, slotId)

            val bound = hub.bind(slotId, target.host.id, target.type)
            if (!bound) {
                _applyState.value =
                    finished(
                        target,
                        errorMessage =
                            context.getString(R.string.binding_apply_error_slot_gone, target.snapshot.name),
                    )
                return
            }

            val applied = awaitApplied(target.host, slotId)
            done++
            _applyState.value = ApplyState.Running(steps, done)
            if (!applied) {
                _applyState.value =
                    finished(
                        target,
                        errorMessage =
                            context.getString(R.string.binding_apply_error_no_connect, target.host.label),
                    )
                return
            }

            val fellBack = directFellBack == true
            _applyState.value =
                finished(
                    target,
                    warningMessage =
                        if (fellBack) {
                            context.getString(
                                R.string.binding_apply_warn_detail,
                                target.snapshot.name,
                                target.host.label,
                            )
                        } else {
                            null
                        },
                )
        }

        // Null when this slot has no Direct path to move; otherwise whether Direct was asked for
        // and did not take, which is the warning the user sees at the end.
        private suspend fun applyDirectPathIfOffered(target: ApplyTarget): Boolean? {
            val offersDirect = target.snapshot.link == BindingLink.USB && target.snapshot.directCapable
            if (!offersDirect) return null
            val achieved = applyUsbPath(target.snapshot.slotId, target.draft.directOn)
            return target.draft.directOn && !achieved
        }

        private fun buildSteps(state: ConfigUiState): List<ApplyStep> {
            val out = mutableListOf<ApplyStep>()
            val snapshot = state.snapshot
            if (snapshot?.link == BindingLink.USB && snapshot.directCapable) {
                out += ApplyStep(STEP_DIRECT, context.getString(R.string.binding_label_connection))
            }
            out += ApplyStep(STEP_APPLY, context.getString(R.string.binding_label_destination))
            return out
        }

        private suspend fun applyUsbPath(
            slotId: String,
            wantDirect: Boolean,
        ): Boolean {
            val deviceId = slotId.toIntOrNull() ?: return !wantDirect
            val device = gamepadRegistry.devices.value[deviceId] ?: return !wantDirect
            usbGamepadManager.setPathChoice(
                device.vendorId,
                device.productId,
                if (wantDirect) PathChoice.Direct else PathChoice.Standard,
            )
            if (!wantDirect) return true
            val key = vidPidKey(device.vendorId, device.productId)
            // Direct shows a system permission prompt; wait out the FSM (Routed while still wanting Direct = prompt open).
            val settled =
                withTimeoutOrNull(DIRECT_TIMEOUT_MS) {
                    usbGamepadManager.controllers.first { map ->
                        val c = map[key]
                        when (c?.phase) {
                            UsbPhase.Direct, UsbPhase.NeedsReplug, UsbPhase.RestoreStuck -> true
                            UsbPhase.Routed -> c.desired != PathChoice.Direct
                            UsbPhase.Claiming, UsbPhase.AwaitingFramework, null -> false
                        }
                    }
                }
            return settled?.get(key)?.phase == UsbPhase.Direct
        }

        // A USB path switch can retire the slot id the screen was opened with:
        // Direct replaces the framework id with a synthetic twin; Standard
        // re-enumerates the framework id. Prefer whichever exists right now.
        private fun resolveCurrentSlotId(snapshot: BindingSnapshot): String {
            val original = snapshot.slotId.toIntOrNull() ?: return snapshot.slotId
            if (gamepadRegistry.devices.value.containsKey(original)) return snapshot.slotId
            if (snapshot.vendorId == 0 && snapshot.productId == 0) return snapshot.slotId
            val twin =
                gamepadRegistry.devices.value.values.firstOrNull {
                    it.vendorId == snapshot.vendorId && it.productId == snapshot.productId
                }
            return twin?.id?.toString() ?: snapshot.slotId
        }

        /**
         * The bind's REST round-trip, observed: a satellite host is applied
         * once the slot's descriptor is confirmed (`registered`); a Bluetooth
         * host once the link is live. Times out into the error overlay rather
         * than spinning forever.
         */
        private suspend fun awaitApplied(
            host: BindingHost,
            slotId: String,
        ): Boolean {
            // A Moonlight binding is a durable intent, not a handshake: the session is started
            // by the binding itself and is allowed to take its time, so applying never waits
            // on a link that does not exist yet.
            if (host.kind == ConnectionKind.MOONLIGHT) return true
            val hostUp =
                withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
                    hub.connections.first { conns ->
                        val live = conns.firstOrNull { it.id == host.id }?.live
                        live == LinkState.Connected || live == LinkState.Unstable
                    }
                    true
                } ?: false
            if (!hostUp) return false
            if (host.kind != ConnectionKind.SATELLITE) return true
            val conn = satellite.get(host.id) ?: return false
            return withTimeoutOrNull(APPLY_TIMEOUT_MS) {
                conn.slots.first { it[slotId]?.registered == true }
                true
            } ?: false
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
                motionOn = motionEnabledStore.isEnabled(slotId),
                rumbleOn = rumbleEnabledStore.isEnabled(slotId),
                micOn = micEnabledStore.isEnabled(slotId),
                speakerOn = speakerEnabledStore.isEnabled(slotId),
                trackpadPick = trackpadPickStore.pickFor(slotId),
            )
        }

        private fun desiredUsbPathFor(device: PhysicalGamepadRegistry.Device?): PathChoice? =
            device?.let { usbGamepadManager.controllers.value[vidPidKey(it.vendorId, it.productId)]?.desired }

        private companion object {
            const val TAG = "ConfigureBindingsVM"
            const val DIRECT_TIMEOUT_MS = 20_000L
            const val CONNECT_TIMEOUT_MS = 8_000L
            const val APPLY_TIMEOUT_MS = 8_000L
            const val STEP_DIRECT = "direct"
            const val STEP_APPLY = "apply"
            const val SLUG_XBOX360 = "xbox360"
            const val SLUG_DS4 = "ds4"
            const val SLUG_DUALSENSE = "dualsense"
            const val SLUG_SWITCHPRO = "switchpro"
            const val SLUG_DUALSENSE_EDGE = "dualsenseedge"
        }
    }

internal fun seedDirectOn(
    device: PhysicalGamepadRegistry.Device?,
    desired: PathChoice?,
): Boolean =
    when {
        device == null -> false
        device.isUsbSynthetic -> true
        device.transport == Transport.Bluetooth -> false
        else -> desired == PathChoice.Direct
    }

// What the Moonlight card keeps of an event: the pairing dialog's state and the last refusal.
// A resumable app is not a refusal, and the manager's close requests, errors and endings change neither.
// Recorded whatever host the screen shows, since only a Moonlight host renders them.
private fun ConfigUiState.recordMoonlightEvent(event: MoonlightConnectionEvent): ConfigUiState =
    when (event) {
        is MoonlightConnectionEvent.PairingPinReady -> copy(moonlightPairing = MoonlightPairingUi.Pin(event.pin))
        is MoonlightConnectionEvent.PairingFailed -> copy(moonlightPairing = MoonlightPairingUi.Failed)
        is MoonlightConnectionEvent.Paired -> copy(moonlightPairing = null)
        is MoonlightConnectionEvent.AppAlreadyRunning ->
            if (event.resumable) this else copy(moonlightFailure = MoonlightFailure.BusyOther)
        is MoonlightConnectionEvent.RejoinRefused -> copy(moonlightFailure = MoonlightFailure.ResumeFailed)
        is MoonlightConnectionEvent.LaunchRefused -> copy(moonlightFailure = MoonlightFailure.Refused(event.message))
        is MoonlightConnectionEvent.SetupFailed -> copy(moonlightFailure = MoonlightFailure.SetupFailed)
        is MoonlightConnectionEvent.HostFull -> copy(moonlightFailure = MoonlightFailure.HostFull)
        is MoonlightConnectionEvent.HostReplaced, is MoonlightConnectionEvent.EndedByHost -> this
        is MoonlightConnectionEvent.Error, is MoonlightConnectionEvent.AppCloseRequested -> this
    }
