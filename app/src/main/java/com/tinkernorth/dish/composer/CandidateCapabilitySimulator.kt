// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.model.capabilitySetOf
import com.tinkernorth.dish.core.net.moonlight.fromStored
import com.tinkernorth.dish.core.net.moonlight.resolveMoonlightEmulatedType
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.audio.PadAudioRoute
import com.tinkernorth.dish.source.audio.PlayoutLane
import com.tinkernorth.dish.source.audio.endpointChannelsOf
import com.tinkernorth.dish.source.store.PadAudioRefusal
import com.tinkernorth.dish.source.store.PadAudioStores
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.refusedAudioFeatures

/**
 * Pure controller-layer and candidate-capability simulator shared by [CapabilityComposer] and
 * [TouchpadCapabilityProjector]. Evaluates what a pad + host + type combination can carry without
 * reading or mutating any bound slot state.
 */
internal class CandidateCapabilitySimulator(
    private val phoneHasGyro: Boolean,
    private val registry: PhysicalGamepadRegistry,
    private val native: PhysicalInputNative,
    private val padAudio: PadAudioStores,
    private val hostFacts: SatelliteHostFacts,
) {
    fun capabilityForCandidate(
        slotId: String,
        candidateType: Int,
        candidateHostKind: ConnectionKind,
        candidateHostId: String?,
        candidateDirect: Boolean? = null,
    ): SlotCapabilities {
        val controller = candidateControllerLayer(slotId, candidateDirect)
        return resolve(
            controller = controller,
            transport = transportProfileFor(candidateHostKind),
            type =
                typeCapabilitiesFor(
                    candidateType,
                    candidateHostId,
                    candidateHostKind,
                    sourceHasMotion = Feature.MOTION in controller,
                ),
            host = candidateHostLayer(candidateHostKind, candidateHostId),
            userEnabled = ALL_FEATURES,
            runtimeDown =
                withRefusedLanes(
                    candidateRuntimeDownLayer(candidateHostKind, candidateHostId),
                    padAudio.refusals.state.value,
                    slotId,
                    candidateAudioRoute(slotId),
                ),
        )
    }

    fun inputFunctionsFor(
        slotId: String,
        direct: Boolean?,
    ): InputFunctions {
        if (slotId == VIRTUAL_SLOT_ID) {
            return InputFunctions(known = true, rumble = false, gyro = phoneHasGyro, touchpad = true)
        }
        val device =
            slotId.toIntOrNull()?.let { registry.devices.value[it] }
                ?: return InputFunctions(known = true, rumble = false, gyro = false, touchpad = false)
        val vid = device.vendorId
        val pid = device.productId
        val onDirect = direct ?: device.isUsbSynthetic
        if (onDirect) {
            val known = native.isKnownFastLaneModel(vid, pid)
            return InputFunctions(
                known = known,
                rumble = known && native.modelHasRumble(vid, pid),
                gyro = known && native.modelHasImu(vid, pid),
                touchpad = known && native.modelHasTouchpad(vid, pid),
            )
        }
        val framework = frameworkFactsFor(device)
        return InputFunctions(
            known = framework != null,
            rumble = framework?.hasRumble == true,
            gyro = framework?.hasGyro == true,
            touchpad = framework?.hasTouchpad == true && native.modelHasTouchpad(vid, pid),
        )
    }

    fun liveControllerLayer(slotId: String): CapabilitySet {
        if (slotId == VIRTUAL_SLOT_ID) return virtualControllerLayer()
        val device = slotId.toIntOrNull()?.let { registry.devices.value[it] } ?: return CapabilitySet.EMPTY
        return deviceControllerLayer(device)
    }

    fun virtualControllerLayer(): CapabilitySet {
        val out =
            mutableSetOf(
                Feature.GAMEPAD,
                Feature.ANALOG_TRIGGERS,
                Feature.TOUCHPAD,
                Feature.MOUSE,
                Feature.RUMBLE,
                Feature.TRIGGER_RUMBLE,
                Feature.BATTERY,
                Feature.LIGHTBAR,
                Feature.TRIGGER_EFFECTS,
                Feature.PLAYER_LEDS,
                Feature.MIC,
                Feature.SPEAKER,
            )
        if (phoneHasGyro) out += Feature.MOTION
        return CapabilitySet(out)
    }

    fun deviceControllerLayer(
        device: PhysicalGamepadRegistry.Device,
        direct: Boolean = device.isUsbSynthetic,
    ): CapabilitySet {
        val vid = device.vendorId
        val pid = device.productId
        val out = mutableSetOf(Feature.GAMEPAD, Feature.ANALOG_TRIGGERS, Feature.BATTERY)
        if (deviceTouchpadSource(device, direct) != TouchpadSource.NONE) {
            out += Feature.TOUCHPAD
            out += Feature.MOUSE
        }
        out += if (direct) directModelFeatures(vid, pid) else frameworkFeatures(device)
        val audio = audioRouteFor(device)
        if (audio.microphone) out += Feature.MIC
        if (audio.speaker) out += Feature.SPEAKER
        if (audio.haptics) out += Feature.HAPTIC_AUDIO
        return CapabilitySet(out)
    }

    fun deviceTouchpadSource(
        device: PhysicalGamepadRegistry.Device,
        direct: Boolean = device.isUsbSynthetic,
    ): TouchpadSource =
        sourceFor(
            isVirtual = false,
            padHasTouchpad = native.modelHasTouchpad(device.vendorId, device.productId),
            padCaptured = direct || (!device.isUsbSynthetic && device.touchpadDeviceId != null),
        )

    fun audioRouteFor(device: PhysicalGamepadRegistry.Device): PadAudioRoute =
        if (device.transport == Transport.Usb) padAudio.routes.routeFor(device.vendorId, device.productId) else PadAudioRoute.NONE

    fun typeCapabilitiesFor(
        typeId: Int,
        connId: String?,
        kind: ConnectionKind,
        sourceHasMotion: Boolean,
    ): CapabilitySet {
        if (kind == ConnectionKind.MOONLIGHT) {
            return moonlightTypeCapabilities(resolveMoonlightEmulatedType(fromStored(typeId), sourceHasMotion))
        }
        val catalogType =
            connId
                ?.let { hostFacts.catalog.cached(it) }
                ?.controllerTypes
                ?.firstOrNull { it.id == typeId }
        return catalogType?.let { catalogTypeCapabilities(it) }
            ?: typeCapabilitiesById(typeId)
    }

    fun withRefusedLanes(
        base: CapabilitySet,
        refusals: Map<Pair<String, PlayoutLane>, PadAudioRefusal>,
        slotId: String,
        route: PadAudioRoute,
    ): CapabilitySet {
        val width = endpointChannelsOf(route.playbackChannels)
        val refused = refusedAudioFeatures(refusals, slotId, route.playbackDeviceId, width)
        return CapabilitySet(base.features + refused.features)
    }

    private fun candidateControllerLayer(
        slotId: String,
        direct: Boolean?,
    ): CapabilitySet {
        if (direct == null || slotId == VIRTUAL_SLOT_ID) return liveControllerLayer(slotId)
        val device = slotId.toIntOrNull()?.let { registry.devices.value[it] } ?: return CapabilitySet.EMPTY
        return deviceControllerLayer(device, direct)
    }

    private fun candidateAudioRoute(slotId: String): PadAudioRoute {
        val device = slotId.toIntOrNull()?.let { registry.devices.value[it] } ?: return PadAudioRoute.NONE
        return audioRouteFor(device)
    }

    private fun directModelFeatures(
        vid: Int,
        pid: Int,
    ): Set<Feature> {
        val out = mutableSetOf<Feature>()
        if (native.modelHasImu(vid, pid)) out += Feature.MOTION
        if (native.modelHasRumble(vid, pid)) out += Feature.RUMBLE
        if (native.modelHasLightbar(vid, pid)) out += Feature.LIGHTBAR
        if (native.modelHasTriggerEffects(vid, pid)) out += Feature.TRIGGER_EFFECTS
        if (native.modelHasPlayerLeds(vid, pid)) out += Feature.PLAYER_LEDS
        if (native.modelHasTriggerRumble(vid, pid)) out += Feature.TRIGGER_RUMBLE
        if (native.modelHasExtendedButtons(vid, pid)) out += Feature.EXTENDED_BUTTONS
        return out
    }

    private fun frameworkFeatures(device: PhysicalGamepadRegistry.Device): Set<Feature> {
        val framework = frameworkFactsFor(device)
        val out = mutableSetOf<Feature>()
        if (framework?.hasGyro == true) out += Feature.MOTION
        if (framework?.hasRumble == true) out += Feature.RUMBLE
        val barIsReachable = device.transport == Transport.Bluetooth && framework?.hasLightbar == true
        if (barIsReachable) out += Feature.LIGHTBAR
        return out
    }

    private fun frameworkFactsFor(device: PhysicalGamepadRegistry.Device): PhysicalGamepadRegistry.FrameworkCaps? =
        if (device.isUsbSynthetic) {
            registry.frameworkCapsFor(device.vendorId, device.productId)
        } else {
            PhysicalGamepadRegistry.FrameworkCaps(
                hasGyro = device.hasGyro,
                hasRumble = device.hasRumble,
                hasLightbar = device.hasLightbar,
                hasTouchpad = device.touchpadDeviceId != null,
            )
        }

    private fun candidateHostLayer(
        kind: ConnectionKind,
        hostId: String?,
    ): CapabilitySet {
        if (kind == ConnectionKind.MOONLIGHT) return HOST_LAYER
        if (kind != ConnectionKind.SATELLITE) return ALL_FEATURES
        val features = hostId?.let { hostFacts.features.featuresFor(it) } ?: HostFeatureSet.SATELLITE_DEFAULT
        return features.toCapabilitySet()
    }

    private fun candidateRuntimeDownLayer(
        kind: ConnectionKind,
        hostId: String?,
    ): CapabilitySet {
        if (kind != ConnectionKind.SATELLITE) return CapabilitySet.EMPTY
        val runtime = hostId?.let { hostFacts.runtime.runtimeFor(it) } ?: return CapabilitySet.EMPTY
        return if (!runtime.motionBackendOk) capabilitySetOf(Feature.MOTION) else CapabilitySet.EMPTY
    }

    companion object {
        val ALL_FEATURES = CapabilitySet(Feature.entries.toSet())
    }
}
