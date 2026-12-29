// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.HostTelemetryStore
import com.tinkernorth.dish.composer.TouchpadSource
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.inputrate.InputRateStore
import com.tinkernorth.dish.source.inputrate.InputRates
import com.tinkernorth.dish.source.inputrate.SlotInputRates
import com.tinkernorth.dish.source.inputrate.stripInputRateTimestamps
import com.tinkernorth.dish.source.sensor.BatteryValidator.BatterySample
import com.tinkernorth.dish.source.store.BatteryStatusStore
import com.tinkernorth.dish.source.store.PadSkinPreferenceStore
import com.tinkernorth.dish.source.usb.PollRateStore
import com.tinkernorth.dish.source.usb.UsbController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import kotlin.coroutines.ContinuationInterceptor

class MainTelemetrySources
    internal constructor(
        val batteryStatusStore: BatteryStatusStore,
        val inputRateStore: InputRateStore,
        val pollRateStore: PollRateStore,
        val padSkinPreferenceStore: PadSkinPreferenceStore,
        val hostTelemetryStore: HostTelemetryStore?,
    ) {
        @Inject
        constructor(
            batteryStatusStore: BatteryStatusStore,
            inputRateStore: InputRateStore,
            pollRateStore: PollRateStore,
            hostTelemetryStore: HostTelemetryStore,
            padSkinPreferenceStore: PadSkinPreferenceStore,
        ) : this(batteryStatusStore, inputRateStore, pollRateStore, padSkinPreferenceStore, hostTelemetryStore)

        internal constructor(
            batteryStatusStore: BatteryStatusStore,
            inputRateStore: InputRateStore,
            pollRateStore: PollRateStore,
        ) : this(batteryStatusStore, inputRateStore, pollRateStore, PadSkinPreferenceStore(null), null)
    }

internal class MainUiProjector(
    private val defaultVirtualName: String,
    private val gamepadRegistry: PhysicalGamepadRegistry,
    private val native: PhysicalInputNative,
    private val capabilityComposer: CapabilityComposer,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSlotAssignments(
        satelliteConnections: StateFlow<Map<String, SatelliteConnection>>,
        moonlightSessions: StateFlow<Map<String, MoonlightConnection>>,
    ): Flow<Map<String, SlotAssignment>> {
        val satFlow = satelliteConnections.flatMapLatest(::satelliteSlotsFlow)
        val moonFlow = moonlightSessions.flatMapLatest(::moonlightSlotsFlow)
        return combine(satFlow, moonFlow) { sat, moon -> sat + moon }
    }

    fun slotsCoreFor(
        conns: List<ConnectionSummary>,
        bindings: Map<String, String>,
        devices: Map<Int, PhysicalGamepadRegistry.Device>,
        motionCaps: Map<String, SlotCapabilities>,
    ): MainViewModel.SlotsCore {
        val connsById = conns.associateBy { it.id }
        val virtual =
            ControllerSlot(
                id = VIRTUAL_SLOT_ID,
                inputType = SlotInputType.VIRTUAL,
                name = defaultVirtualName,
            )
        val hiddenRoutedIds = routedTwinIdsHiddenBySynthetics(devices.values)
        val physical =
            devices.values
                .filter { dev -> dev.isUsbSynthetic || dev.id !in hiddenRoutedIds }
                .map(::physicalSlotFor)
        val slots = (listOf(virtual) + physical).map { slot -> slot.boundTo(connsById, bindings) }
        return MainViewModel.SlotsCore(slots, conns, motionCaps, devices)
    }

    fun structuralSlotsFor(
        core: MainViewModel.SlotsCore,
        usbControllers: Map<Int, UsbController>,
    ): MainViewModel.StructuralSlots {
        val pathCards =
            core.slots
                .mapNotNull { slot ->
                    pathCardFor(slot, core.devices, usbControllers)?.let { slot.id to it }
                }.toMap()
        return MainViewModel.StructuralSlots(
            slots = core.slots,
            connections = core.connections,
            motionCapabilities = core.motionCapabilities,
            pathCards = pathCards,
        )
    }

    fun structuralMainUiOf(
        structural: MainViewModel.StructuralSlots,
        pointerBySlot: Map<String, PointerSlotUi>,
        hostCompat: Map<String, DishProtocolCompat>,
        slotAssignments: Map<String, SlotAssignment>,
    ): MainUiState =
        MainUiState(
            slots = structural.slots,
            connections = structural.connections,
            motionCapabilities = structural.motionCapabilities,
            pointerBySlot = pointerBySlot,
            pathCards = structural.pathCards,
            hostCompat = hostCompat,
            slotAssignments = slotAssignments,
        )

    fun withTelemetry(
        structural: MainUiState,
        batteries: Map<String, BatterySample>,
        rates: InputRates,
    ): MainUiState =
        structural.copy(
            slots = applyBatteries(structural.slots, batteries),
            inputRates = slotRatesFor(structural.slots, rates),
            screenPeakHz = rates.screenPeakHz,
        )

    fun slotsRenderFor(
        structural: MainViewModel.StructuralSlots,
        batteries: Map<String, BatterySample>,
        rates: InputRates,
    ): MainViewModel.SlotsRender =
        MainViewModel.SlotsRender(
            slots = applyBatteries(structural.slots, batteries),
            connections = structural.connections,
            motionCapabilities = structural.motionCapabilities,
            pathCards = structural.pathCards,
            inputRates = slotRatesFor(structural.slots, rates),
            screenPeakHz = rates.screenPeakHz,
        )

    fun hostCompatForFeatures(features: Map<String, HostFeatureSet>): Map<String, DishProtocolCompat> =
        features.mapValues { (_, f) -> f.compat }

    fun pointerSlotsForCaps(caps: Map<String, SlotCapabilities>): Map<String, PointerSlotUi> =
        caps.mapValues { (slotId, cap) -> pointerSlotFor(slotId, cap) }

    private fun pointerSlotFor(
        slotId: String,
        cap: SlotCapabilities,
    ): PointerSlotUi {
        val phoneSourced = capabilityComposer.touchpadSource(slotId) == TouchpadSource.PHONE
        val isPhysical = slotId != VIRTUAL_SLOT_ID
        return PointerSlotUi(
            mode = capabilityComposer.touchpadWireMode(slotId),
            touchpadOpenable = phoneSourced && isPhysical && cap.isAvailable(Feature.TOUCHPAD),
            mouseOpenable = phoneSourced && cap.isAvailable(Feature.MOUSE),
        )
    }

    private fun satelliteSlotsFlow(conns: Map<String, SatelliteConnection>): Flow<Map<String, SlotAssignment>> =
        if (conns.isEmpty()) {
            flowOf(emptyMap())
        } else {
            combine(conns.values.map(::satelliteAssignmentsFlow), ::mergeSlotAssignments)
        }

    private fun moonlightSlotsFlow(conns: Map<String, MoonlightConnection>): Flow<Map<String, SlotAssignment>> =
        if (conns.isEmpty()) {
            flowOf(emptyMap())
        } else {
            combine(conns.values.map(::moonlightAssignmentsFlow), ::mergeSlotAssignments)
        }

    private fun mergeSlotAssignments(maps: Array<Map<String, SlotAssignment>>): Map<String, SlotAssignment> =
        buildMap { maps.forEach(::putAll) }

    private fun satelliteAssignmentsFlow(conn: SatelliteConnection): Flow<Map<String, SlotAssignment>> =
        combine(conn.slots, conn.sessionFacts, ::combineSatelliteAssignments)

    private fun combineSatelliteAssignments(
        slots: Map<String, SatelliteConnection.SlotBinding>,
        facts: SatelliteConnection.SessionFacts?,
    ): Map<String, SlotAssignment> {
        val max = facts?.maxControllers?.takeIf { it > 0 } ?: DEFAULT_SATELLITE_MAX_SLOTS
        return slots.mapValues { (_, binding) ->
            SlotAssignment(
                slotNumber = binding.controllerIndex + 1,
                maxSlots = max,
                registered = binding.registered,
                applyError = binding.lastApplyResult,
            )
        }
    }

    private fun moonlightAssignmentsFlow(conn: MoonlightConnection): Flow<Map<String, SlotAssignment>> =
        conn.pads.map { pads ->
            pads.mapValues { (_, pad) ->
                SlotAssignment(
                    slotNumber = pad.number + 1,
                    maxSlots = MoonlightConnection.MAX_PADS,
                    registered = true,
                    applyError = null,
                )
            }
        }

    private fun physicalSlotFor(dev: PhysicalGamepadRegistry.Device): ControllerSlot =
        ControllerSlot(
            id = dev.id.toString(),
            inputType = SlotInputType.PHYSICAL,
            name = dev.name,
            physicalDeviceId = dev.id,
            isDisconnecting = dev.isDisconnecting,
            disconnectTimeLeft = dev.disconnectingTimeLeftSec ?: 0,
        )

    private fun ControllerSlot.boundTo(
        connsById: Map<String, ConnectionSummary>,
        bindings: Map<String, String>,
    ): ControllerSlot {
        val cid = bindings[id]
        return copy(boundConnectionId = cid, boundStatus = cid?.let(connsById::get))
    }

    private fun pathCardFor(
        slot: ControllerSlot,
        devices: Map<Int, PhysicalGamepadRegistry.Device>,
        usbControllers: Map<Int, UsbController>,
    ): PathCard? {
        if (slot.inputType != SlotInputType.PHYSICAL) return null
        val device = devices[slot.physicalDeviceId] ?: return null
        val vid = device.vendorId
        val pid = device.productId
        val standard =
            if (device.isUsbSynthetic) {
                gamepadRegistry
                    .frameworkCapsFor(vid, pid)
                    ?.let { PathCapabilities(rumble = it.hasRumble, motion = it.hasGyro) }
                    ?: PathCapabilities(rumble = false, motion = false)
            } else {
                PathCapabilities(rumble = device.hasRumble, motion = device.hasGyro)
            }
        return mapPathCard(
            transport = device.transport,
            claim =
                ClaimState(
                    isClaimedDirect = device.isUsbSynthetic,
                    restoring = device.transitioning,
                    directPollHz = if (device.isUsbSynthetic && !device.transitioning && !device.restoreStuck) device.pollRateHz else 0,
                    needsReplug = device.needsReplug,
                    restoreStuck = device.restoreStuck,
                    directFailure = device.directFailure,
                ),
            facts =
                PathFacts(
                    recognized = native.isKnownFastLaneModel(vid, pid),
                    standard = standard,
                    direct =
                        PathCapabilities(
                            rumble = native.modelHasRumble(vid, pid),
                            motion = native.modelHasImu(vid, pid),
                            micMuteLed = native.modelHasMicMuteLed(vid, pid),
                        ),
                    padHasTouchpad = native.modelHasTouchpad(vid, pid),
                ),
            wiredUsbPresent = wiredUsbPresentFor(device, usbControllers.values),
        )
    }
}

internal fun applyBatteries(
    slots: List<ControllerSlot>,
    batteries: Map<String, BatterySample>,
): List<ControllerSlot> =
    if (batteries.isEmpty()) {
        slots
    } else {
        slots.map { slot ->
            val battery = batteries[slot.id]?.let { batteryUiFromWire(it.level, it.status) }
            if (battery == slot.battery) slot else slot.copy(battery = battery)
        }
    }

internal fun slotRatesFor(
    slots: List<ControllerSlot>,
    rates: InputRates,
): Map<String, SlotInputRates> =
    slots
        .mapNotNull { slot ->
            rates.slots[slot.id]?.let { slot.id to it }
        }.toMap()

internal fun rateTelemetryOf(
    slotId: String,
    rates: InputRates,
): ControllerRateTelemetry =
    ControllerRateTelemetry(
        inputRates = rates.slots[slotId],
        screenPeakHz = if (slotId == VIRTUAL_SLOT_ID) rates.screenPeakHz else 0,
    )

internal fun batteryTelemetryOf(
    slotId: String,
    samples: Map<String, BatterySample>,
): ControllerBatteryTelemetry =
    ControllerBatteryTelemetry(
        battery = samples[slotId]?.let { batteryUiFromWire(it.level, it.status) },
    )

internal fun stripRateTimestamps(rates: InputRates): InputRates = stripInputRateTimestamps(rates)

internal fun resolveComputeDispatcher(
    scope: CoroutineScope,
    fallback: CoroutineDispatcher? = null,
): CoroutineDispatcher {
    val interceptor = scope.coroutineContext[ContinuationInterceptor]
    val isTestMain = interceptor?.javaClass?.name?.startsWith("kotlinx.coroutines.test.") == true
    return when {
        isTestMain && interceptor is CoroutineDispatcher -> interceptor
        fallback != null -> fallback
        interceptor is CoroutineDispatcher -> interceptor
        else -> error("Expected an injected CoroutineDispatcher")
    }
}
