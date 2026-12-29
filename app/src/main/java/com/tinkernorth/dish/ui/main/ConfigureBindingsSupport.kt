// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.effectiveTrackpadPick
import com.tinkernorth.dish.composer.trackpadPickChoices
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE_EDGE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_SWITCHPRO
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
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
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.ui.common.bundledControllerTypeLabelRes
import com.tinkernorth.dish.ui.common.moonlightTypeLabelRes

internal fun buildBundledTypeOptions(context: Context): List<TypeOption> =
    listOf(
        TypeOption(CONTROLLER_TYPE_PLAYSTATION, context.getString(R.string.picker_type_playstation)),
        TypeOption(CONTROLLER_TYPE_XBOX, context.getString(R.string.picker_type_xbox)),
        TypeOption(CONTROLLER_TYPE_DUALSENSE, context.getString(R.string.picker_type_dualsense)),
        TypeOption(CONTROLLER_TYPE_SWITCHPRO, context.getString(R.string.picker_type_switchpro)),
        TypeOption(CONTROLLER_TYPE_DUALSENSE_EDGE, context.getString(R.string.picker_type_dualsense_edge)),
    )

internal fun buildMoonlightTypeOptions(context: Context): List<TypeOption> =
    ORDER.map { TypeOption(it, context.getString(moonlightTypeLabelRes(it))) }

internal fun buildCatalogTypeOptions(
    context: Context,
    types: List<CatalogTypeDto>,
): List<TypeOption> {
    if (types.isEmpty()) return buildBundledTypeOptions(context)
    return types.map { t ->
        val res =
            when (t.slug) {
                SLUG_XBOX360 -> R.string.picker_type_xbox
                SLUG_DS4 -> R.string.picker_type_playstation
                SLUG_DUALSENSE -> R.string.picker_type_dualsense
                SLUG_SWITCHPRO -> R.string.picker_type_switchpro
                SLUG_DUALSENSE_EDGE -> R.string.picker_type_dualsense_edge
                else -> null
            }
        TypeOption(t.id, res?.let(context::getString) ?: t.name.ifBlank { t.slug })
    }
}

internal fun fallbackTypeLabel(
    context: Context,
    options: List<TypeOption>,
    type: Int,
): String =
    options.firstOrNull { it.id == type }?.label
        ?: context.getString(bundledControllerTypeLabelRes(type))

internal fun buildSlotBindingSnapshot(
    context: Context,
    slotId: String,
    bound: Boolean,
    devices: Map<Int, PhysicalGamepadRegistry.Device>,
    isKnownFastLane: (Int, Int) -> Boolean,
): BindingSnapshot =
    buildSlotBindingSnapshot(
        context = context,
        slotId = slotId,
        bound = bound,
        devices = devices,
        isKnownFastLane = isKnownFastLane,
        usbControllers = emptyList(),
    )

internal fun buildSlotBindingSnapshot(
    context: Context,
    slotId: String,
    bound: Boolean,
    devices: Map<Int, PhysicalGamepadRegistry.Device>,
    isKnownFastLane: (Int, Int) -> Boolean,
    usbControllers: Collection<UsbController>,
): BindingSnapshot {
    if (slotId == VIRTUAL_SLOT_ID) {
        return BindingSnapshot(
            slotId = VIRTUAL_SLOT_ID,
            name = context.getString(R.string.default_virtual_controller_name),
            link = BindingLink.ONSCREEN,
            directCapable = false,
            directVerified = false,
            bound = bound,
            directPollHz = 0,
        )
    }
    val device = slotId.toIntOrNull()?.let { devices[it] }
    val hasWiredUsbTwin = device != null && inlineDirectUsbTwinFor(device, devices.values, usbControllers) != null
    val isUsb = device?.transport != Transport.Bluetooth || hasWiredUsbTwin
    val vid = device?.vendorId ?: 0
    val pid = device?.productId ?: 0
    return BindingSnapshot(
        slotId = slotId,
        name = device?.name ?: "",
        link = if (isUsb) BindingLink.USB else BindingLink.BLUETOOTH,
        directCapable = isUsb,
        directVerified = isKnownFastLane(vid, pid),
        bound = bound,
        directPollHz = 0,
        vendorId = vid,
        productId = pid,
        descriptor = device?.descriptor.orEmpty(),
        directNeedsReplug = device?.needsReplug == true || device?.restoreStuck == true,
        isUsbSynthetic = device?.isUsbSynthetic == true,
        isReceiverSlot = device?.isReceiverSlot == true,
    )
}

internal fun isTwinDevice(
    device: PhysicalGamepadRegistry.Device,
    id: Int,
    snapshot: BindingSnapshot,
): Boolean {
    if (device.id == id) return true
    val expectedTransport =
        when (snapshot.link) {
            BindingLink.USB -> Transport.Usb
            BindingLink.BLUETOOTH -> Transport.Bluetooth
            BindingLink.ONSCREEN -> null
        }
    val modelKnown = snapshot.vendorId != 0 || snapshot.productId != 0
    val matchesModel =
        !snapshot.isReceiverSlot &&
            !device.isReceiverSlot &&
            modelKnown &&
            device.vendorId == snapshot.vendorId &&
            device.productId == snapshot.productId &&
            device.transport == expectedTransport
    if (!matchesModel) return false
    val bothHaveDescriptor = snapshot.descriptor.isNotBlank() && device.descriptor.isNotBlank()
    return if (bothHaveDescriptor) {
        device.descriptor == snapshot.descriptor
    } else {
        device.isUsbSynthetic != snapshot.isUsbSynthetic
    }
}

internal fun computeDestinationPotential(
    capabilityComposer: CapabilityComposer,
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

internal fun resolveMoonlightTypeForState(
    capabilityComposer: CapabilityComposer,
    slotId: String?,
    hostId: String?,
    candidateDirect: Boolean?,
    type: Int,
): Int {
    val picked = fromStored(type)
    if (picked != AUTO) return picked
    slotId ?: return XBOX
    val caps =
        capabilityComposer.capabilityForCandidate(
            slotId = slotId,
            candidateType = XBOX,
            candidateHostKind = ConnectionKind.MOONLIGHT,
            candidateHostId = hostId,
            candidateDirect = candidateDirect,
        )
    return resolveMoonlightEmulatedType(picked, caps.inputOk(Feature.MOTION))
}

internal fun resolveStateCapabilities(
    state: ConfigUiState,
    slotId: String?,
    capabilityComposer: CapabilityComposer,
): ConfigUiState {
    slotId ?: return state.copy(capabilities = SlotCapabilities.NONE)
    val d = state.draft ?: return state.copy(capabilities = SlotCapabilities.NONE)
    val kind = state.selectedHost?.kind ?: ConnectionKind.SATELLITE
    val effectiveType = d.type ?: if (kind == ConnectionKind.BLUETOOTH) CONTROLLER_TYPE_XBOX else null
    val caps =
        effectiveType?.let { selectedType ->
            val resolvedType =
                if (kind == ConnectionKind.MOONLIGHT) {
                    resolveMoonlightTypeForState(capabilityComposer, slotId, d.hostId, state.candidateDirect, selectedType)
                } else {
                    selectedType
                }
            capabilityComposer.capabilityForCandidate(
                slotId = slotId,
                candidateType = resolvedType,
                candidateHostKind = kind,
                candidateHostId = d.hostId,
                candidateDirect = state.candidateDirect,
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
    return state.copy(
        capabilities = caps,
        inputFuncs = capabilityComposer.inputFunctionsFor(slotId, state.candidateDirect),
        trackpadChoices = trackpadPickChoices(model),
        trackpadPickInForce = pickInForce,
    )
}

private const val SLUG_XBOX360 = "xbox360"
private const val SLUG_DS4 = "ds4"
private const val SLUG_DUALSENSE = "dualsense"
private const val SLUG_SWITCHPRO = "switchpro"
private const val SLUG_DUALSENSE_EDGE = "dualsenseedge"
