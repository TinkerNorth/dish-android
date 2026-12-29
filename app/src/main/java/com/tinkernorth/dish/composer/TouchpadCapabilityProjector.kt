// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.TOUCHPAD_MODE_OFF
import com.tinkernorth.dish.core.model.TrackpadPick
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SlotToggleStores

/**
 * Projects synchronous bind-time touchpad wire modes, Steam Controller trackpad picks, and touch
 * source resolution directly from the live source stores for [CapabilityComposer].
 */
internal class TouchpadCapabilityProjector(
    private val registry: PhysicalGamepadRegistry,
    private val hub: ConnectionCoordinator,
    private val native: PhysicalInputNative,
    private val toggles: SlotToggleStores,
    private val mouseSurface: MouseSurfaceStore,
    private val hostFacts: SatelliteHostFacts,
    private val simulator: CandidateCapabilitySimulator,
) {
    fun steamTrackpadsFor(slotId: String): SteamTrackpads {
        val device = slotId.toIntOrNull()?.let { registry.devices.value[it] } ?: return SteamTrackpads.NONE
        if (!device.isUsbSynthetic) return SteamTrackpads.NONE
        return steamTrackpadsOf(native.modelSteamTrackpads(device.vendorId, device.productId))
    }

    fun trackpadPickChoicesFor(slotId: String): List<TrackpadPick> = trackpadPickChoices(steamTrackpadsFor(slotId))

    fun trackpadPickFor(slotId: String): TrackpadPick {
        val model = steamTrackpadsFor(slotId)
        val connId = hub.bindings.value[slotId]
        val controller = simulator.liveControllerLayer(slotId)
        val kind =
            hub.connections.value
                .firstOrNull { it.id == connId }
                ?.kind ?: ConnectionKind.SATELLITE
        val type = connId?.let { boundTypeNow(it, slotId, kind, sourceHasMotion = Feature.MOTION in controller) }
        val host = connId?.let { (hostFacts.features.featuresFor(it) ?: HostFeatureSet.SATELLITE_DEFAULT).toCapabilitySet() }
        val resolved =
            effectiveTrackpadPick(
                stored = toggles.trackpadPick.pickFor(slotId),
                model = model,
                typeHasPad = type != null && Feature.TOUCHPAD in type,
                hostMouse = host != null && Feature.MOUSE in host,
            )
        return if (!toggles.global.touchpadAllowed && resolved == TrackpadPick.PAD) {
            TrackpadPick.OFF
        } else {
            resolved
        }
    }

    fun touchpadWireMode(slotId: String): String {
        val connId = hub.bindings.value[slotId] ?: return TOUCHPAD_MODE_OFF
        if (steamTrackpadsFor(slotId) != SteamTrackpads.NONE) return wireModeForTrackpadPick(trackpadPickFor(slotId))
        val mouseOpen = mouseSurface.isOpen(slotId)
        if (!toggles.global.touchpadAllowed && !mouseOpen) return TOUCHPAD_MODE_OFF
        val controller = simulator.liveControllerLayer(slotId)
        val kind =
            hub.connections.value
                .firstOrNull { it.id == connId }
                ?.kind ?: ConnectionKind.SATELLITE
        return wireMode(
            mouseSurfaceOpen = mouseOpen,
            controller = controller,
            type = boundTypeNow(connId, slotId, kind, sourceHasMotion = Feature.MOTION in controller),
            host = (hostFacts.features.featuresFor(connId) ?: HostFeatureSet.SATELLITE_DEFAULT).toCapabilitySet(),
        )
    }

    fun touchpadSource(slotId: String): TouchpadSource {
        if (slotId == VIRTUAL_SLOT_ID) return TouchpadSource.PHONE
        val device = slotId.toIntOrNull()?.let { registry.devices.value[it] } ?: return TouchpadSource.NONE
        return simulator.deviceTouchpadSource(device)
    }

    private fun boundTypeNow(
        connId: String,
        slotId: String,
        kind: ConnectionKind,
        sourceHasMotion: Boolean,
    ): CapabilitySet {
        val storedType = hub.satTypes.value[connId to slotId]
        if (kind != ConnectionKind.MOONLIGHT) {
            return simulator.typeCapabilitiesFor(storedType ?: CONTROLLER_TYPE_XBOX, connId, kind, sourceHasMotion)
        }
        val announced = hub.moonlightSessions.value[connId]?.padFor(slotId)
        return boundMoonlightTypeCapabilities(storedType, sourceHasMotion, announced)
    }
}
