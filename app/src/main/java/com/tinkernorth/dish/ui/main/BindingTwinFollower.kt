// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.input.vidPidKey
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.store.SlotToggleStores
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class BindingTwinFollowerDeps(
    val context: Context,
    val hub: ConnectionCoordinator,
    val pads: PhysicalPadSources,
    val toggles: SlotToggleStores,
    val micPermission: MicPermissionGate,
    val capabilityComposer: CapabilityComposer,
    val ui: MutableStateFlow<ConfigUiState>,
    val slotLock: Any,
)

internal interface BindingTwinFollowerHost {
    fun cancelCatalogLocked()

    fun setMoonlightSlotId(slotId: String?)

    fun dismissApplyResult()

    fun cancelApply()

    fun refreshTypeOptions(hostId: String)
}

/**
 * Tracks logical controller identity across USB Direct/Standard twin swaps and reconciles
 * upstream connection, binding, device, compatibility, mic, and apply-state updates into
 * [ConfigUiState] under [slotLock].
 */
internal class BindingTwinFollower(
    private val deps: BindingTwinFollowerDeps,
    private val host: BindingTwinFollowerHost,
) {
    private val context: Context get() = deps.context
    private val hub: ConnectionCoordinator get() = deps.hub
    private val gamepadRegistry: PhysicalGamepadRegistry get() = deps.pads.registry
    private val usbGamepadManager: UsbGamepadManager get() = deps.pads.usb
    private val native: PhysicalInputNative get() = deps.pads.native
    private val toggles: SlotToggleStores get() = deps.toggles
    private val capabilityComposer: CapabilityComposer get() = deps.capabilityComposer
    private val ui: MutableStateFlow<ConfigUiState> get() = deps.ui
    private val slotLock: Any get() = deps.slotLock

    @Volatile
    var loadedSlotId: String? = null
        private set

    @Volatile
    private var currentIdentity: LogicalControllerIdentity? = null

    fun load(
        slotId: String,
        preselectedHostId: String? = null,
    ) {
        val draft =
            synchronized(slotLock) {
                if (loadedSlotId == slotId && ui.value.loaded && preselectedHostId == null) return
                host.cancelCatalogLocked()
                loadedSlotId = slotId
                val devs = gamepadRegistry.devices.value
                currentIdentity =
                    resolveRefreshedIdentity(null, slotId, devs, usbGamepadManager.controllers.value.values)
                        ?: identityForDevice(slotId, null)
                host.setMoonlightSlotId(slotId)
                host.dismissApplyResult()

                val seed = buildSeedDraft(slotId, preselectedHostId)
                ui.value = seedStateFor(slotId, seed)
                seed
            }
        draft.hostId?.let(host::refreshTypeOptions)
    }

    fun loadOrFollow(
        slotId: String,
        preselectedHostId: String? = null,
    ) {
        val shouldLoad =
            synchronized(slotLock) {
                val devices = gamepadRegistry.devices.value
                if (loadedSlotId == slotId && ui.value.loaded && preselectedHostId == null) {
                    currentIdentity =
                        resolveRefreshedIdentity(currentIdentity, slotId, devices, usbGamepadManager.controllers.value.values)
                    return
                }
                val identity = currentIdentity
                val canFollowTwin = preselectedHostId == null && identity != null && ui.value.loaded
                if (canFollowTwin && isTwinOfIdentity(identity, slotId, devices)) {
                    followTwinSlot(slotId)
                    false
                } else {
                    true
                }
            }
        if (shouldLoad) load(slotId, preselectedHostId)
    }

    fun clear() {
        synchronized(slotLock) {
            host.cancelCatalogLocked()
            loadedSlotId = null
            currentIdentity = null
            host.setMoonlightSlotId(null)
            host.cancelApply()
            ui.value = ConfigUiState()
        }
    }

    fun discardDraft() {
        val seed =
            synchronized(slotLock) {
                val slotId = loadedSlotId ?: return
                host.cancelCatalogLocked()
                val seed = buildSeedDraft(slotId)
                val boundHostId = hub.bindings.value[slotId]
                val boundType = boundHostId?.let { hub.satTypes.value[it to slotId] }
                val snap = buildSnapshot(slotId)
                ui.update { state ->
                    if (!state.loaded || loadedSlotId != slotId) return@update state
                    resolveStateCapabilities(
                        state.copy(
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
                        ),
                        slotId,
                        capabilityComposer,
                    )
                }
                seed
            }
        seed.hostId?.let(host::refreshTypeOptions)
    }

    fun onConnectionsChanged(latest: List<ConnectionSummary>) {
        synchronized(slotLock) {
            val activeId = loadedSlotId ?: return
            val nextHosts = buildHosts()
            val nextById = latest.associateBy { it.id }
            val latestLabels = latest.associate { it.id to it.label }
            ui.update { state ->
                if (!state.loaded || loadedSlotId != activeId) return@update state
                resolveStateCapabilities(
                    state.copy(
                        hosts = nextHosts,
                        connections = latest,
                        connectionsById = nextById,
                        knownHostLabels = state.knownHostLabels + latestLabels,
                    ),
                    activeId,
                    capabilityComposer,
                )
            }
        }
    }

    fun onBindingsChanged(bindings: Map<String, String>) {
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
            ui.update { state ->
                if (!state.loaded || loadedSlotId != activeId) return@update state
                resolveStateCapabilities(
                    state.copy(
                        snapshot = nextSnapshot,
                        hosts = nextHosts,
                        committedHostId = boundHostId,
                        committedType = boundType,
                    ),
                    activeId,
                    capabilityComposer,
                )
            }
        }
    }

    fun onDevicesChanged(devices: Map<Int, PhysicalGamepadRegistry.Device>) {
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
                ui.update { state ->
                    if (!state.loaded || loadedSlotId != activeId) return@update state
                    reduceDevicesChangedState(state, refreshed, present, activeId, capabilityComposer)
                }
            }
        }
    }

    fun refreshSnapshot() {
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
            ui.update { state ->
                if (!state.loaded || loadedSlotId != activeId || state.snapshot == refreshed) return@update state
                resolveStateCapabilities(state.copy(snapshot = refreshed), activeId, capabilityComposer)
            }
        }
    }

    fun onHostCompatChanged(compat: Map<String, DishProtocolCompat>) {
        synchronized(slotLock) {
            val activeId = loadedSlotId ?: return
            ui.update { state ->
                if (!state.loaded || loadedSlotId != activeId || state.hostCompat == compat) return@update state
                state.copy(hostCompat = compat)
            }
        }
    }

    fun onMicStoreChanged(raw: Map<String, Boolean>) {
        synchronized(slotLock) {
            val activeId = loadedSlotId ?: return
            val enabled = raw[activeId] ?: toggles.mic.isEnabled(activeId)
            ui.update { state ->
                if (!state.loaded || loadedSlotId != activeId || state.liveMicEnabled == enabled) return@update state
                state.copy(liveMicEnabled = enabled)
            }
        }
    }

    fun onApplyStateChanged(apply: ApplyState) {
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
            ui.update { state ->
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
            host.setMoonlightSlotId(newSlotId)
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
            ui.update { state ->
                if (!state.loaded || loadedSlotId != newSlotId) return@update state
                reduceFollowTwinState(state, input, capabilityComposer)
            }
        }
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
        return resolveStateCapabilities(
            ConfigUiState(
                loaded = true,
                snapshot = snapshot,
                hosts = buildHosts(),
                draft = draft,
                typeOptions = buildBundledTypeOptions(context),
                connections = conns,
                connectionsById = connsById,
                knownHostLabels = conns.associate { it.id to it.label },
                controllerPresent = computeSlotPresence(snapshot, gamepadRegistry.devices.value),
                micPermissionGranted = deps.micPermission.granted,
                committedHostId = boundHostId,
                committedType = boundType,
                committedDirectOn = liveDirectOn(snapshot),
                hasUserEditedBinding = false,
                hasUserEditedDirect = false,
                editedHardwareFields = emptySet(),
                liveMicEnabled = toggles.mic.isEnabled(slotId),
            ),
            slotId,
            capabilityComposer,
        )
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
