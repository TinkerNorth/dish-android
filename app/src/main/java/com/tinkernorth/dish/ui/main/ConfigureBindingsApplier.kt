// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.util.Log
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.input.vidPidKey
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.store.SlotToggleStores
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.source.usb.UsbPhase
import com.tinkernorth.dish.source.usb.UsbUnitKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// Commits a drafted binding: optional USB-direct switch, per-slot toggle persistence,
// coordinator bind, and confirmation wait on satellite/Bluetooth links.
internal class ConfigureBindingsApplier(
    private val context: Context,
    private val scope: CoroutineScope,
    private val hub: ConnectionCoordinator,
    private val pads: PhysicalPadSources,
    private val toggles: SlotToggleStores,
    private val satellite: SatelliteConnectionManager,
) {
    private val gamepadRegistry: PhysicalGamepadRegistry get() = pads.registry
    private val usbGamepadManager: UsbGamepadManager get() = pads.usb

    private var activeApplyJob: Job? = null
    private var activeRollback: ApplyRollback? = null

    private val _applyState = MutableStateFlow<ApplyState>(ApplyState.Idle)
    val applyState: StateFlow<ApplyState> = _applyState.asStateFlow()

    fun dismissResult() {
        _applyState.value = ApplyState.Idle
    }

    fun apply(state: ConfigUiState) {
        val target = resolveApplyTarget(state) ?: return
        if (_applyState.value is ApplyState.Running) return
        val steps = buildSteps(state, target)
        val rollback = captureRollback(state, target)
        activeRollback = rollback
        _applyState.value = ApplyState.Running(steps, 0)
        activeApplyJob =
            scope.launch {
                try {
                    runApply(state, target, steps, rollback)
                } finally {
                    if (activeRollback === rollback) {
                        activeRollback = null
                        activeApplyJob = null
                    }
                }
            }
    }

    fun cancelApply() {
        val job = activeApplyJob
        val rollback = activeRollback
        activeApplyJob = null
        activeRollback = null
        job?.cancel()
        if (rollback != null) rollbackApply(rollback)
        _applyState.value = ApplyState.Idle
    }

    private fun captureRollback(
        state: ConfigUiState,
        target: ApplyTarget,
    ): ApplyRollback {
        val initialSlotId = target.snapshot.slotId
        val device = initialSlotId.toIntOrNull()?.let { gamepadRegistry.devices.value[it] }
        val priorDesired =
            device?.let { usbGamepadManager.controllers.value[vidPidKey(it.vendorId, it.productId)]?.desired }
        val switchedToDirect =
            shouldApplyDirectPath(state, target) &&
                target.draft.directOn &&
                priorDesired != PathChoice.Direct &&
                device != null
        val priorHostId = hub.bindings.value[initialSlotId] ?: state.committedHostId
        val priorType = priorHostId?.let { hub.satTypes.value[it to initialSlotId] ?: state.committedType }
        return ApplyRollback(
            vendorId = device?.vendorId,
            productId = device?.productId,
            switchedToDirect = switchedToDirect,
            priorHostId = priorHostId,
            priorType = priorType,
        )
    }

    private fun rollbackApply(rollback: ApplyRollback) {
        val boundSlot = rollback.boundSlotId
        if (boundSlot != null) {
            if (rollback.priorHostId != null) {
                hub.bind(boundSlot, rollback.priorHostId, rollback.priorType ?: CONTROLLER_TYPE_XBOX)
            } else {
                hub.unbind(boundSlot)
            }
        }
        if (rollback.switchedToDirect && rollback.vendorId != null && rollback.productId != null) {
            usbGamepadManager.setPathChoice(rollback.vendorId, rollback.productId, PathChoice.Standard)
        }
    }

    private class ApplyRollback(
        val vendorId: Int?,
        val productId: Int?,
        val switchedToDirect: Boolean,
        val priorHostId: String?,
        val priorType: Int?,
        var boundSlotId: String? = null,
    )

    private fun resolveApplyTarget(state: ConfigUiState): ApplyTarget? {
        val snapshot = state.snapshot
        val draft = state.draft
        val host = state.hosts.firstOrNull { it.id == draft?.hostId }
        val type = draft?.type ?: if (host?.kind == ConnectionKind.BLUETOOTH) CONTROLLER_TYPE_XBOX else null
        val hasCoreInputs = snapshot != null && draft != null
        val hasTargetSelection = type != null && host != null
        if (!hasCoreInputs || !hasTargetSelection) {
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
        slotId: String = target.snapshot.slotId,
        errorMessage: String? = null,
        warningMessage: String? = null,
    ) = ApplyState.Finished(
        errorMessage = errorMessage,
        warningMessage = warningMessage,
        hostName = target.host.label,
        controllerName = target.snapshot.name,
        slotId = slotId,
    )

    // Local delivery gates, persisted per slot ONLY when explicitly edited in the binding draft
    // so EditBindingScreen Apply never overwrites immediate-apply hardware settings changed in
    // ControllerDetailScreen (D-88).
    private fun persistLocalGates(
        state: ConfigUiState,
        draft: BindingDraft,
        slotId: String,
    ) {
        val edited = state.editedHardwareFields
        if (DraftHardwareField.MOTION in edited && state.motionAvailable) toggles.motion.setEnabled(slotId, draft.motionOn)
        if (DraftHardwareField.RUMBLE in edited) toggles.rumble.setEnabled(slotId, draft.rumbleOn)
        if (DraftHardwareField.MIC in edited && state.micAvailable) toggles.mic.setEnabled(slotId, draft.micOn)
        if (DraftHardwareField.SPEAKER in edited && state.speakerAvailable) toggles.speaker.setEnabled(slotId, draft.speakerOn)
        val pick = draft.trackpadPick
        if (DraftHardwareField.TRACKPAD in edited && state.trackpadChoices.isNotEmpty() && pick != null) {
            toggles.trackpadPick.setPick(slotId, pick)
        }
    }

    private fun isSlotCurrentlyPresent(snapshot: BindingSnapshot): Boolean {
        if (snapshot.link == BindingLink.ONSCREEN) return true
        val slotId = resolveCurrentSlotId(snapshot)
        val id = slotId.toIntOrNull() ?: return true
        val device = gamepadRegistry.devices.value[id]
        return device != null && !device.isDisconnecting
    }

    private suspend fun runApply(
        state: ConfigUiState,
        target: ApplyTarget,
        steps: List<ApplyStep>,
        rollback: ApplyRollback,
    ) {
        if (!isSlotCurrentlyPresent(target.snapshot)) {
            finishSlotGoneError(target, target.snapshot.slotId, rollback)
            return
        }
        var done = 0
        _applyState.value = ApplyState.Running(steps, done)

        val usbOutcome = applyDirectPathIfOffered(state, target)
        if (usbOutcome != null) {
            if (usbOutcome == UsbPathOutcome.STANDARD_RESTORE_FAILED || usbOutcome == UsbPathOutcome.SLOT_DISCONNECTED) {
                finishUsbStepError(target, rollback, usbOutcome)
                return
            }
            done++
            _applyState.value = ApplyState.Running(steps, done)
        }

        val slotId = resolveCurrentSlotId(target.snapshot)
        if (!hub.bind(slotId, target.host.id, target.type)) {
            finishSlotGoneError(target, slotId, rollback)
            return
        }
        rollback.boundSlotId = slotId
        persistLocalGates(state, target.draft, slotId)

        val applied = awaitApplied(target.host, slotId)
        done++
        _applyState.value = ApplyState.Running(steps, done)
        clearActiveTracking(rollback)
        _applyState.value = buildApplyTerminalState(target, slotId, applied, usbOutcome == UsbPathOutcome.DIRECT_FELL_BACK)
    }

    private fun finishSlotGoneError(
        target: ApplyTarget,
        slotId: String,
        rollback: ApplyRollback,
    ) {
        clearActiveTracking(rollback)
        _applyState.value =
            finished(
                target = target,
                slotId = slotId,
                errorMessage = context.getString(R.string.binding_apply_error_slot_gone, target.snapshot.name),
            )
    }

    private fun buildApplyTerminalState(
        target: ApplyTarget,
        slotId: String,
        applied: Boolean,
        fellBack: Boolean,
    ): ApplyState.Finished =
        if (!applied) {
            finished(
                target = target,
                slotId = slotId,
                errorMessage = context.getString(R.string.binding_apply_error_no_connect, target.host.label),
            )
        } else {
            val warning =
                if (fellBack) {
                    context.getString(R.string.binding_apply_warn_detail, target.snapshot.name, target.host.label)
                } else {
                    null
                }
            finished(target = target, slotId = slotId, warningMessage = warning)
        }

    private fun finishUsbStepError(
        target: ApplyTarget,
        rollback: ApplyRollback,
        outcome: UsbPathOutcome,
    ) {
        clearActiveTracking(rollback)
        val messageRes =
            if (outcome == UsbPathOutcome.SLOT_DISCONNECTED) {
                R.string.binding_apply_error_slot_gone
            } else {
                R.string.direct_restore_failed
            }
        _applyState.value =
            finished(
                target = target,
                slotId = target.snapshot.slotId,
                errorMessage = context.getString(messageRes, target.snapshot.name),
            )
    }

    private fun clearActiveTracking(rollback: ApplyRollback) {
        if (activeRollback === rollback) {
            activeRollback = null
            activeApplyJob = null
        }
    }

    private fun shouldApplyDirectPath(
        state: ConfigUiState,
        target: ApplyTarget,
    ): Boolean {
        val offersDirect = target.snapshot.link == BindingLink.USB && target.snapshot.directCapable
        return offersDirect && (state.hasUserEditedDirect || target.draft.directOn != state.committedDirectOn)
    }

    // Null when this slot has no Direct path change to apply; otherwise the settled USB path outcome.
    private suspend fun applyDirectPathIfOffered(
        state: ConfigUiState,
        target: ApplyTarget,
    ): UsbPathOutcome? {
        if (!shouldApplyDirectPath(state, target)) return null
        return applyUsbPath(target.snapshot.slotId, target.draft.directOn)
    }

    private fun buildSteps(
        state: ConfigUiState,
        target: ApplyTarget,
    ): List<ApplyStep> {
        val out = mutableListOf<ApplyStep>()
        if (shouldApplyDirectPath(state, target)) {
            out += ApplyStep(STEP_DIRECT, context.getString(R.string.binding_label_connection))
        }
        out += ApplyStep(STEP_APPLY, context.getString(R.string.binding_label_destination))
        return out
    }

    private suspend fun applyUsbPath(
        slotId: String,
        wantDirect: Boolean,
    ): UsbPathOutcome {
        val deviceId = slotId.toIntOrNull()
        val device = deviceId?.let { gamepadRegistry.devices.value[it] }
        if (deviceId == null || device == null) {
            return if (wantDirect) UsbPathOutcome.DIRECT_FELL_BACK else UsbPathOutcome.APPLIED
        }
        val key = vidPidKey(device.vendorId, device.productId)
        val unitKey = findTargetUnitKey(usbGamepadManager.controllersByUnit.value, key, deviceId)
        usbGamepadManager.setPathChoice(
            device.vendorId,
            device.productId,
            if (wantDirect) PathChoice.Direct else PathChoice.Standard,
        )
        if (!wantDirect) return awaitStandardSettled(key, unitKey, deviceId, device.isUsbSynthetic)
        // Direct shows a system permission prompt; wait out the FSM (Routed while still wanting Direct = prompt open).
        val settled =
            withTimeoutOrNull(DIRECT_TIMEOUT_MS) {
                targetControllerFlow(key, unitKey).first { c ->
                    when (c?.phase) {
                        UsbPhase.Direct, UsbPhase.NeedsReplug, UsbPhase.RestoreStuck -> true
                        UsbPhase.Routed -> c.desired != PathChoice.Direct
                        UsbPhase.Claiming, UsbPhase.AwaitingFramework, null -> false
                    }
                }
            }
        return if (settled?.phase == UsbPhase.Direct) UsbPathOutcome.APPLIED else UsbPathOutcome.DIRECT_FELL_BACK
    }

    private suspend fun awaitStandardSettled(
        modelKey: Int,
        unitKey: UsbUnitKey?,
        deviceId: Int,
        wasSynthetic: Boolean,
    ): UsbPathOutcome {
        val current =
            if (unitKey != null) {
                usbGamepadManager.controllersByUnit.value[unitKey]
            } else {
                usbGamepadManager.controllers.value[modelKey]
            }
        val transitionInFlight =
            current?.phase == UsbPhase.AwaitingFramework ||
                (wasSynthetic && (current?.phase == UsbPhase.Direct || current?.phase == UsbPhase.Claiming))
        if (!transitionInFlight) return UsbPathOutcome.APPLIED
        val settled =
            withTimeoutOrNull(STANDARD_TIMEOUT_MS) {
                combine(targetControllerFlow(modelKey, unitKey), gamepadRegistry.devices) { c, devs -> c to devs }
                    .first { (c, devs) ->
                        when (c?.phase) {
                            UsbPhase.RestoreStuck, UsbPhase.NeedsReplug, null -> true
                            UsbPhase.Routed -> !wasSynthetic || deviceId !in devs
                            UsbPhase.AwaitingFramework, UsbPhase.Direct, UsbPhase.Claiming -> false
                        }
                    }
            } ?: return UsbPathOutcome.STANDARD_RESTORE_FAILED
        return when (settled.first?.phase) {
            UsbPhase.Routed -> UsbPathOutcome.APPLIED
            null -> UsbPathOutcome.SLOT_DISCONNECTED
            UsbPhase.RestoreStuck, UsbPhase.NeedsReplug, UsbPhase.AwaitingFramework, UsbPhase.Direct, UsbPhase.Claiming ->
                UsbPathOutcome.STANDARD_RESTORE_FAILED
        }
    }

    private fun targetControllerFlow(
        modelKey: Int,
        unitKey: UsbUnitKey?,
    ): Flow<UsbController?> =
        if (unitKey != null) {
            usbGamepadManager.controllersByUnit.map { it[unitKey] }
        } else {
            usbGamepadManager.controllers.map { it[modelKey] }
        }

    private fun findTargetUnitKey(
        byUnit: Map<UsbUnitKey, UsbController>,
        modelKey: Int,
        deviceId: Int,
    ): UsbUnitKey? =
        byUnit.entries
            .firstOrNull { (uKey, c) -> uKey.model == modelKey && (c.syntheticId == deviceId || deviceId in c.slotPads) }
            ?.key
            ?: byUnit.entries
                .firstOrNull { (uKey, c) -> uKey.model == modelKey && c.frameworkId == deviceId }
                ?.key

    // A USB path switch can retire the slot id the screen was opened with:
    // Direct replaces the framework id with a synthetic twin; Standard
    // re-enumerates the framework id. Prefer whichever exists right now.
    private fun resolveCurrentSlotId(snapshot: BindingSnapshot): String {
        val expectedTransport =
            when (snapshot.link) {
                BindingLink.USB -> Transport.Usb
                BindingLink.BLUETOOTH -> Transport.Bluetooth
                BindingLink.ONSCREEN -> null
            }
        val devices = gamepadRegistry.devices.value
        return resolveCurrentSlotId(
            identity =
                LogicalControllerIdentity(
                    slotId = snapshot.slotId,
                    vendorId = snapshot.vendorId,
                    productId = snapshot.productId,
                    descriptor = snapshot.descriptor,
                    name = snapshot.name,
                    transport = expectedTransport,
                    isUsbSynthetic = snapshot.isUsbSynthetic,
                    isReceiverSlot = snapshot.isReceiverSlot,
                ),
            devices = devices,
            activeSlotIds = visibleSlotIdsOf(devices),
        )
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
        val conn = satellite.get(host.id)
        return conn != null &&
            withTimeoutOrNull(APPLY_TIMEOUT_MS) {
                conn.slots.first { it[slotId]?.registered == true }
                true
            } == true
    }

    private companion object {
        const val TAG = "ConfigureBindingsVM"
        const val DIRECT_TIMEOUT_MS = 20_000L
        const val STANDARD_TIMEOUT_MS = 6_000L
        const val CONNECT_TIMEOUT_MS = 8_000L
        const val APPLY_TIMEOUT_MS = 8_000L
        const val STEP_DIRECT = "direct"
        const val STEP_APPLY = "apply"
    }
}

private enum class UsbPathOutcome {
    APPLIED,
    DIRECT_FELL_BACK,
    STANDARD_RESTORE_FAILED,
    SLOT_DISCONNECTED,
}
