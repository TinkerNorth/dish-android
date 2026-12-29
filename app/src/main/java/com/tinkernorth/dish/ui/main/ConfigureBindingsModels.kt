// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.InputFunctions
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.comparatorByLinkTier
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.TrackpadPick
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.usb.PathChoice

enum class BindingLink { USB, BLUETOOTH, ONSCREEN }

// Controller glyph for an input link; shared by the dashboard configure screen and
// the setup flow's review step so both render the same icon.
fun BindingLink.iconRes(): Int =
    when (this) {
        BindingLink.BLUETOOTH -> R.drawable.ic_bluetooth
        BindingLink.ONSCREEN -> R.drawable.ic_gamepad_virtual
        BindingLink.USB -> R.drawable.ic_gamepad
    }

@Immutable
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

@Immutable
data class BindingSnapshot(
    val slotId: String,
    val name: String,
    val link: BindingLink,
    val directCapable: Boolean,
    val directVerified: Boolean,
    val bound: Boolean,
    // Kept defaulted for Wave 2 migration; live measured Direct poll rate lives in PollRateStore.
    val directPollHz: Int = 0,
    // Used to re-resolve the slot after a USB path switch replaces the
    // framework device with a synthetic twin (or vice versa).
    val vendorId: Int = 0,
    val productId: Int = 0,
    val descriptor: String = "",
    val directNeedsReplug: Boolean = false,
    val isUsbSynthetic: Boolean = false,
    val isReceiverSlot: Boolean = false,
)

// One "Emulate as" choice. Rendered from the satellite's catalog; `id` is the
// wire enum value the descriptor carries.
@Immutable
data class TypeOption(
    val id: Int,
    val label: String,
)

@Immutable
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

@Immutable
sealed interface BindingBlocker {
    data object InputLost : BindingBlocker

    @Immutable
    data class HostLost(
        val hostLabel: String,
        val reconnecting: Boolean,
    ) : BindingBlocker

    data object HostUnsteady : BindingBlocker
}

// The "Emulate as" type is host-owned: a satellite host resolves it from the catalog, so the
// configure screen shows a loader until it arrives (Error → tap-to-retry) rather than a guessed
// default. A Bluetooth host is always Ready (its type is profile-driven).
@Immutable
sealed interface TypeLoad {
    data object Loading : TypeLoad

    data object Ready : TypeLoad

    data object Error : TypeLoad
}

enum class DraftHardwareField {
    MOTION,
    RUMBLE,
    MIC,
    SPEAKER,
    TRACKPAD,
}

@Immutable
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
    val connectionsById: Map<String, ConnectionSummary> = emptyMap(),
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
    val committedHostId: String? = null,
    val committedType: Int? = null,
    val committedDirectOn: Boolean = false,
    val hasUserEditedBinding: Boolean = false,
    val hasUserEditedDirect: Boolean = false,
    val editedHardwareFields: Set<DraftHardwareField> = emptySet(),
    val liveMicEnabled: Boolean? = null,
) {
    val selectedHost: BindingHost? get() = hosts.firstOrNull { it.id == draft?.hostId }
    val noHosts: Boolean get() = hosts.isEmpty()
    val hostChosen: Boolean get() = selectedHost != null
    val isDirty: Boolean
        get() {
            val d = draft ?: return false
            if (snapshot?.bound != true) return hasUserEditedBinding
            val hostChanged = d.hostId != committedHostId
            val directChanged = d.directOn != committedDirectOn
            val typeChanged = if (committedType != null) d.type != committedType else hasUserEditedBinding
            return hostChanged || directChanged || typeChanged
        }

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
            return controllerPresent && hostChosenAndTyped && !moonlightBlocked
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
            val summary = connectionsById[hostId] ?: connections.firstOrNull { it.id == hostId }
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

    private val effectiveMicEnabled: Boolean
        get() =
            when {
                DraftHardwareField.MIC in editedHardwareFields -> draft?.micOn == true
                liveMicEnabled != null -> liveMicEnabled
                else -> draft?.micOn == true
            }

    // A mic switched on with no grant behind it is a switch that would silently do
    // nothing, so the row says so instead and offers the ask.
    val micNeedsPermission: Boolean get() = micAvailable && effectiveMicEnabled && !micPermissionGranted

    // Shown only once the microphone is really armed: at that point where the mute controls live
    // is the one thing worth saying, and before it the note would be noise.
    val micMuteHintVisible: Boolean get() = micAvailable && effectiveMicEnabled && micPermissionGranted

    val isBluetoothHost: Boolean get() = selectedHost?.kind == ConnectionKind.BLUETOOTH

    val isMoonlightHost: Boolean get() = selectedHost?.kind == ConnectionKind.MOONLIGHT

    // The USB path the draft would apply (null off USB), so previews track the toggle, not the current path.
    val candidateDirect: Boolean? get() = if (snapshot?.link == BindingLink.USB) draft?.directOn == true else null

    val inputUnknown: Boolean get() = !inputFuncs.known
}

@Immutable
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

internal data class ApplyTarget(
    val snapshot: BindingSnapshot,
    val draft: BindingDraft,
    val type: Int,
    val host: BindingHost,
)

@Immutable
sealed interface ApplyState {
    data object Idle : ApplyState

    @Immutable
    data class Running(
        val steps: List<ApplyStep>,
        val doneCount: Int,
    ) : ApplyState

    @Immutable
    data class Finished(
        val errorMessage: String?,
        val warningMessage: String?,
        val hostName: String,
        val controllerName: String,
        val slotId: String = "",
    ) : ApplyState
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
internal fun ConfigUiState.recordMoonlightEvent(event: MoonlightConnectionEvent): ConfigUiState =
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

internal fun reduceDraftHardwareEdit(
    state: ConfigUiState,
    field: DraftHardwareField,
    slotId: String?,
    capabilityComposer: CapabilityComposer,
    transform: (BindingDraft) -> BindingDraft,
): ConfigUiState =
    resolveStateCapabilities(
        state =
            state.copy(
                draft = state.draft?.let(transform),
                editedHardwareFields = state.editedHardwareFields + field,
            ),
        slotId = slotId,
        capabilityComposer = capabilityComposer,
    )

internal fun bluetoothTypeOptionsState(
    context: Context,
    state: ConfigUiState,
    slotId: String?,
    capabilityComposer: CapabilityComposer,
): ConfigUiState =
    resolveStateCapabilities(
        state =
            state.copy(
                typeOptions = listOf(TypeOption(CONTROLLER_TYPE_XBOX, context.getString(R.string.picker_type_xbox))),
                typeFetchFailed = false,
                draft = state.draft?.copy(type = CONTROLLER_TYPE_XBOX),
            ),
        slotId = slotId,
        capabilityComposer = capabilityComposer,
    )

internal fun moonlightTypeOptionsState(
    context: Context,
    state: ConfigUiState,
    seededType: Int,
    slotId: String?,
    capabilityComposer: CapabilityComposer,
): ConfigUiState =
    resolveStateCapabilities(
        state =
            state.copy(
                typeOptions = buildMoonlightTypeOptions(context),
                typeFetchFailed = false,
                draft = state.draft?.copy(type = state.draft.type ?: seededType),
            ),
        slotId = slotId,
        capabilityComposer = capabilityComposer,
    )
