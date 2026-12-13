// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.input.vidPidKey
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.bluetooth.BluetoothLinkType
import com.tinkernorth.dish.source.store.stickHistoryKeyFor
import com.tinkernorth.dish.ui.main.BatteryUi
import com.tinkernorth.dish.ui.main.batteryUiFromWire
import com.tinkernorth.dish.ui.main.routedTwinIdsHiddenBySynthetics

private val FUNCTION_FEATURES =
    listOf(
        Feature.MOTION,
        Feature.TOUCHPAD,
        Feature.MOUSE,
        Feature.RUMBLE,
        Feature.TRIGGER_RUMBLE,
        Feature.LIGHTBAR,
        Feature.TRIGGER_EFFECTS,
        Feature.PLAYER_LEDS,
        Feature.MIC,
        Feature.SPEAKER,
        Feature.HAPTIC_AUDIO,
    )

internal fun boundHostDiag(
    slotId: String,
    world: DiagnosticsWorld,
    touchpadMode: (String) -> String,
): BoundHostDiag? {
    val connId = world.bindings[slotId] ?: return null
    val summary = world.summariesById[connId] ?: return null
    val base =
        BoundHostDiag(
            connectionId = connId,
            label = summary.label,
            kind = summary.kind,
            live = summary.live,
            typeId = summary.satelliteControllerTypes[slotId],
            btProfile = summary.btProfile,
        )
    val snapshot = world.satellites[connId]
    val binding = snapshot?.slots?.get(slotId)
    if (summary.kind != ConnectionKind.SATELLITE || binding == null) return base
    return base.copy(
        slotIndex = binding.controllerIndex,
        touchpadMode = touchpadMode(slotId),
        registered = binding.registered,
        streaming = snapshot.telemetry?.let { streamingOn(it.activeBitmap, binding.controllerIndex) },
    )
}

internal fun streamingOn(
    activeBitmap: Int,
    controllerIndex: Int,
): Boolean = activeBitmap >= 0 && (activeBitmap and (1 shl controllerIndex)) != 0

internal fun controllerDiags(
    world: DiagnosticsWorld,
    touchpadMode: (String) -> String,
): List<ControllerDiag> {
    val hidden = routedTwinIdsHiddenBySynthetics(world.devices.values)
    val physical =
        world.devices.values
            .filter { it.isUsbSynthetic || it.id !in hidden }
            .sortedBy { it.name }
            .map { device -> physicalDiag(device, world, touchpadMode) }
    return listOf(virtualDiag(world, touchpadMode)) + physical
}

private fun virtualDiag(
    world: DiagnosticsWorld,
    touchpadMode: (String) -> String,
): ControllerDiag =
    ControllerDiag(
        slotId = VIRTUAL_SLOT_ID,
        name = world.virtualName,
        isVirtual = true,
        transport = null,
        isUsbSynthetic = false,
        hasGyro = false,
        pollRateHz = 0,
        gyroHz = world.rates[VIRTUAL_SLOT_ID]?.gyroHz ?: 0,
        state = ControllerDiagState.CONNECTED,
        battery = batteryUi(world, VIRTUAL_SLOT_ID),
        host = boundHostDiag(VIRTUAL_SLOT_ID, world, touchpadMode),
        functions = functionsOf(world.caps[VIRTUAL_SLOT_ID]),
    )

private fun physicalDiag(
    device: PhysicalGamepadRegistry.Device,
    world: DiagnosticsWorld,
    touchpadMode: (String) -> String,
): ControllerDiag {
    val slotId = device.id.toString()
    val rates = world.rates[slotId]
    val measuredHz = rates?.controllerHz ?: 0
    return ControllerDiag(
        slotId = slotId,
        name = device.name,
        isVirtual = false,
        transport = device.transport,
        isUsbSynthetic = device.isUsbSynthetic,
        hasGyro = device.hasGyro,
        pollRateHz = if (measuredHz > 0) measuredHz else device.pollRateHz,
        gyroHz = rates?.gyroHz ?: 0,
        state = stateOf(device),
        battery = batteryUi(world, slotId),
        host = boundHostDiag(slotId, world, touchpadMode),
        functions = functionsOf(world.caps[slotId]),
        facts = padFacts(device, world),
    )
}

internal fun padFacts(
    device: PhysicalGamepadRegistry.Device,
    world: DiagnosticsWorld,
): PadFacts {
    val pads = world.pads
    val endpointKey = vidPidKey(device.vendorId, device.productId)
    return PadFacts(
        vendorId = device.vendorId,
        productId = device.productId,
        endpoint = world.radios.usb[endpointKey],
        direct = pads.deviceInfo[device.id],
        urbErrors = pads.urbErrors[device.id] ?: 0L,
        quirkBits = if (device.isUsbSynthetic) 0 else device.quirk,
        linkType = pads.btLinkTypes[device.id] ?: BluetoothLinkType.UNKNOWN,
        reportCount = pads.reportCounts[device.id] ?: 0L,
        lastInputAtMs = world.rates[device.id.toString()]?.lastInputAtMs ?: 0L,
        directTiming = pads.deviceLatency[device.id],
        frameworkTiming = pads.frameworkTiming[device.id],
        stickHistory = pads.stickHistory[stickHistoryKeyFor(device.vendorId, device.productId, device.name)],
        audio = if (device.transport == Transport.Usb) pads.audio[endpointKey] else null,
        record = recordFactsFor(device, world.db),
        expectMismatches = expectMismatchesFor(device, world.db.active, pads.hardware[endpointKey]),
        lastWrite = pads.lastWrite[device.id],
        hardware = pads.hardware[endpointKey],
    )
}

private fun stateOf(device: PhysicalGamepadRegistry.Device): ControllerDiagState =
    when {
        device.needsReplug -> ControllerDiagState.NEEDS_REPLUG
        device.restoreStuck || device.transitioning -> ControllerDiagState.TRANSITIONING
        device.isDisconnecting -> ControllerDiagState.DISCONNECTING
        else -> ControllerDiagState.CONNECTED
    }

private fun batteryUi(
    world: DiagnosticsWorld,
    slotId: String,
): BatteryUi? = world.batteries[slotId]?.let { batteryUiFromWire(it.level, it.status) }

internal fun functionsOf(caps: SlotCapabilities?): List<Feature> {
    caps ?: return emptyList()
    return FUNCTION_FEATURES.filter { caps.inputOk(it) }
}
