// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport

/**
 * Stable hardware identity for a controller slot so selection and in-progress binding drafts
 * survive USB `Standard <-> Direct` twin swaps that replace transient slot IDs.
 */
data class LogicalControllerIdentity(
    val slotId: String,
    val vendorId: Int = 0,
    val productId: Int = 0,
    val descriptor: String = "",
    val name: String = "",
    val transport: Transport? = null,
    val isUsbSynthetic: Boolean = false,
    val isReceiverSlot: Boolean = false,
    val priorSlotIds: Set<String> = emptySet(),
)

/**
 * Per-host latency and slot occupancy metadata rendered in binding Destination radio cards.
 */
data class HostDestinationMeta(
    val rttMs: Long? = null,
    val usedSlots: Int = 0,
    val maxSlots: Int = 0,
)

/**
 * Resolves the active slot ID matching [identity] across USB twin swaps or framework
 * re-enumeration, preferring exact ID match, then matching transport, `(vid, pid)`,
 * and hardware descriptor (or opposing `Standard <-> Direct` path when descriptor is blank).
 */
fun resolveCurrentSlotId(
    identity: LogicalControllerIdentity,
    devices: Map<Int, PhysicalGamepadRegistry.Device>,
    activeSlotIds: Set<String> = emptySet(),
): String {
    if (identity.slotId == VIRTUAL_SLOT_ID) return VIRTUAL_SLOT_ID
    val numericId = identity.slotId.toIntOrNull()
    val slotIsActive = activeSlotIds.isEmpty() || identity.slotId in activeSlotIds
    if (numericId != null && devices.containsKey(numericId) && slotIsActive) return identity.slotId
    if (numericId == null && identity.slotId in activeSlotIds) return identity.slotId
    val candidateDevices =
        if (activeSlotIds.isNotEmpty()) {
            devices.filterKeys { it.toString() in activeSlotIds }
        } else {
            devices
        }
    val matchingTwin = findCompatibleTwinDevice(identity, candidateDevices)
    return matchingTwin?.id?.toString() ?: identity.slotId
}

internal fun findCompatibleTwinDevice(
    identity: LogicalControllerIdentity,
    devices: Map<Int, PhysicalGamepadRegistry.Device>,
): PhysicalGamepadRegistry.Device? {
    if (identity.isReceiverSlot || (identity.vendorId == 0 && identity.productId == 0)) return null
    val compatible = devices.values.filter { isTwinDeviceCompatible(identity, it) }
    return compatible.firstOrNull { identity.descriptor.isNotBlank() && it.descriptor == identity.descriptor }
        ?: compatible.firstOrNull { identity.name.isNotBlank() && it.name == identity.name }
        ?: compatible.firstOrNull()
}

internal fun isTwinOfIdentity(
    identity: LogicalControllerIdentity,
    candidateSlotId: String,
    devices: Map<Int, PhysicalGamepadRegistry.Device>,
): Boolean {
    if (identity.slotId == candidateSlotId) return true
    val candidate = candidateSlotId.toIntOrNull()?.let { devices[it] }
    if (candidate != null) {
        return !identity.isReceiverSlot &&
            identity.slotId != VIRTUAL_SLOT_ID &&
            isTwinDeviceCompatible(identity, candidate)
    }
    return candidateSlotId in identity.priorSlotIds
}

private fun isTwinDeviceCompatible(
    identity: LogicalControllerIdentity,
    candidate: PhysicalGamepadRegistry.Device,
): Boolean {
    val eligibleIds = !identity.isReceiverSlot && !candidate.isReceiverSlot
    val sameModel =
        (identity.vendorId != 0 || identity.productId != 0) &&
            candidate.vendorId == identity.vendorId &&
            candidate.productId == identity.productId
    val sameTransport = identity.transport == null || candidate.transport == identity.transport
    if (!eligibleIds || !sameModel || !sameTransport) return false
    val bothHaveDescriptor = identity.descriptor.isNotBlank() && candidate.descriptor.isNotBlank()
    return if (bothHaveDescriptor) {
        candidate.descriptor == identity.descriptor
    } else {
        candidate.isUsbSynthetic != identity.isUsbSynthetic
    }
}

internal fun identityForDevice(
    slotId: String,
    device: PhysicalGamepadRegistry.Device?,
): LogicalControllerIdentity = identityForDevice(slotId, device, hasInlineUsbTwin = false)

internal fun identityForDevice(
    slotId: String,
    device: PhysicalGamepadRegistry.Device?,
    hasInlineUsbTwin: Boolean,
): LogicalControllerIdentity =
    LogicalControllerIdentity(
        slotId = slotId,
        vendorId = device?.vendorId ?: 0,
        productId = device?.productId ?: 0,
        descriptor = device?.descriptor.orEmpty(),
        name = device?.name.orEmpty(),
        transport = if (hasInlineUsbTwin) Transport.Usb else device?.transport,
        isUsbSynthetic = device?.isUsbSynthetic == true,
        isReceiverSlot = device?.isReceiverSlot == true,
    )

internal fun LogicalControllerIdentity.refreshedWith(
    resolvedSlotId: String,
    device: PhysicalGamepadRegistry.Device?,
): LogicalControllerIdentity = refreshedWith(resolvedSlotId, device, hasInlineUsbTwin = false)

internal fun LogicalControllerIdentity.refreshedWith(
    resolvedSlotId: String,
    device: PhysicalGamepadRegistry.Device?,
    hasInlineUsbTwin: Boolean,
): LogicalControllerIdentity =
    copy(
        slotId = resolvedSlotId,
        vendorId = device?.vendorId?.takeIf { it != 0 } ?: vendorId,
        productId = device?.productId?.takeIf { it != 0 } ?: productId,
        descriptor = device?.descriptor?.takeIf { it.isNotBlank() } ?: descriptor,
        name = device?.name?.takeIf { it.isNotBlank() } ?: name,
        transport = if (hasInlineUsbTwin) Transport.Usb else device?.transport ?: transport,
        isUsbSynthetic = device?.isUsbSynthetic ?: isUsbSynthetic,
        isReceiverSlot = device?.isReceiverSlot ?: isReceiverSlot,
        priorSlotIds = if (resolvedSlotId != slotId) priorSlotIds + slotId else priorSlotIds,
    )

internal fun isDirectCapableUsb(
    slotId: String,
    device: PhysicalGamepadRegistry.Device?,
): Boolean = slotId != VIRTUAL_SLOT_ID && device != null && device.transport != Transport.Bluetooth

/**
 * Smart default PC pre-selection when an unbound controller opens binding (D-82):
 * auto-selects the sole ready/online destination so binding takes 1-2 taps while leaving
 * multi-PC setups unambiguous until the user picks a PC explicitly.
 */
internal fun smartPreselectedHostId(
    boundHostId: String?,
    visibleConnections: List<ConnectionSummary>,
): String? {
    if (boundHostId != null) return boundHostId
    if (visibleConnections.size == 1) return visibleConnections.single().id
    val readyOrOnline = visibleConnections.filter { it.live == LinkState.Connected || it.live == LinkState.Ready }
    return readyOrOnline.singleOrNull()?.id
}
