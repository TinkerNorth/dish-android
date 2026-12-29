// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.architecture.abstracts.AbstractComposer
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.GlobalFeatureSettings
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.TrackpadPick
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.model.capabilitySetOf
import com.tinkernorth.dish.core.net.moonlight.AUTO
import com.tinkernorth.dish.core.net.moonlight.fromStored
import com.tinkernorth.dish.core.net.moonlight.resolveMoonlightEmulatedType
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.source.audio.PadAudioRoute
import com.tinkernorth.dish.source.audio.PlayoutLane
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightPad
import com.tinkernorth.dish.source.sensor.PhoneMotionAvailability
import com.tinkernorth.dish.source.store.LightBarEnabledStore
import com.tinkernorth.dish.source.store.MicEnabledStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.PadAudioRefusal
import com.tinkernorth.dish.source.store.PadAudioStores
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import com.tinkernorth.dish.source.store.SatelliteHostFacts
import com.tinkernorth.dish.source.store.SatelliteMotionBackendStatus
import com.tinkernorth.dish.source.store.SlotToggleStores
import com.tinkernorth.dish.source.store.SpeakerEnabledStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class InputFunctions(
    val known: Boolean,
    val rumble: Boolean,
    val gyro: Boolean,
    val touchpad: Boolean,
)

private data class SlotToggles(
    val motion: Map<String, Boolean>,
    val rumble: Map<String, Boolean>,
    val mic: Map<String, Boolean>,
    val speaker: Map<String, Boolean>,
    val lightBar: Map<String, Boolean>,
    val global: GlobalFeatureSettings,
)

private data class HostInputs(
    val features: Map<String, HostFeatureSet>,
    val motionBackend: Map<Pair<String, String>, SatelliteMotionBackendStatus>,
    val audioRefusals: Map<Pair<String, PlayoutLane>, PadAudioRefusal>,
)

private data class BindingInputs(
    val bindings: Map<String, String>,
    val summaries: List<ConnectionSummary>,
    val announcedPads: Map<Pair<String, String>, MoonlightPad>,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun announcedMoonlightPads(connections: Flow<Map<String, MoonlightConnection>>): Flow<Map<Pair<String, String>, MoonlightPad>> =
    connections.flatMapLatest(::announcedPadsForSessions)

private fun announcedPadsForSessions(sessions: Map<String, MoonlightConnection>): Flow<Map<Pair<String, String>, MoonlightPad>> {
    val perSession = sessions.map { (hostId, session) -> session.pads.map { pads -> heldPads(hostId, pads) } }
    return if (perSession.isEmpty()) flowOf(emptyMap()) else combine(perSession, ::mergedPads)
}

private fun heldPads(
    hostId: String,
    pads: Map<String, MoonlightPad>,
): Map<Pair<String, String>, MoonlightPad> = pads.entries.associate { (slotId, pad) -> (hostId to slotId) to pad }

private fun mergedPads(perSession: Array<Map<Pair<String, String>, MoonlightPad>>): Map<Pair<String, String>, MoonlightPad> =
    perSession.fold(emptyMap()) { all, one -> all + one }

internal fun boundMoonlightType(
    storedType: Int?,
    sourceHasMotion: Boolean,
    announcedType: Int?,
): Int = announcedType ?: resolveMoonlightEmulatedType(fromStored(storedType ?: AUTO), sourceHasMotion)

internal fun boundMoonlightTypeCapabilities(
    storedType: Int?,
    sourceHasMotion: Boolean,
    announced: MoonlightPad?,
): CapabilitySet {
    val type = moonlightTypeCapabilities(boundMoonlightType(storedType, sourceHasMotion, announced?.emulatedType))
    return announced?.let { type intersect hostBuiltFeatures(it.capabilities) } ?: type
}

data class WireProjection(
    val caps: Int,
    val touchpadMode: String,
)

@Singleton
class CapabilityComposer
    @Inject
    constructor(
        phoneAvailability: PhoneMotionAvailability,
        private val registry: PhysicalGamepadRegistry,
        private val hub: ConnectionCoordinator,
        native: PhysicalInputNative,
        private val toggles: SlotToggleStores,
        padAudio: PadAudioStores,
        private val mouseSurface: MouseSurfaceStore,
        private val hostFacts: SatelliteHostFacts,
        scope: CoroutineScope,
    ) : AbstractComposer<Map<String, SlotCapabilities>>(scope, emptyMap()) {
        private val simulator =
            CandidateCapabilitySimulator(
                phoneHasGyro = phoneAvailability.hasGyro,
                registry = registry,
                native = native,
                padAudio = padAudio,
                hostFacts = hostFacts,
            )

        private val touchpadProjector =
            TouchpadCapabilityProjector(
                registry = registry,
                hub = hub,
                native = native,
                toggles = toggles,
                mouseSurface = mouseSurface,
                hostFacts = hostFacts,
                simulator = simulator,
            )

        private val perSlotToggles: Flow<SlotToggles> =
            combine(
                combine(
                    toggles.motion.state,
                    toggles.rumble.state,
                    toggles.mic.state,
                    toggles.speaker.state,
                    toggles.lightBar.state,
                ) { motion, rumble, mic, speaker, lightBar ->
                    SlotToggles(motion, rumble, mic, speaker, lightBar, GlobalFeatureSettings())
                },
                toggles.global.state,
            ) { perSlot, global -> perSlot.copy(global = global) }
                .distinctUntilChanged()

        private val slotToggles: Flow<SlotToggles> =
            combine(perSlotToggles, padAudio.routes.state) { t, _ -> t }

        private val hostInputs: Flow<HostInputs> =
            combine(hostFacts.features.state, hostFacts.motionBackend.state, padAudio.refusals.state, ::HostInputs)
                .distinctUntilChanged()

        private val bindingInputs: Flow<BindingInputs> =
            combine(hub.bindings, hub.connections, announcedMoonlightPads(hub.moonlightSessions), ::BindingInputs)
                .distinctUntilChanged()

        private val capabilityDevices: Flow<Map<Int, PhysicalGamepadRegistry.Device>> =
            registry.devices.distinctUntilChanged(::capabilityDevicesEqual)

        override fun upstream(): Flow<Map<String, SlotCapabilities>> =
            combine(
                capabilityDevices,
                bindingInputs,
                slotToggles,
                hostInputs,
                ::slotCapabilitiesFor,
            ).distinctUntilChanged()

        val wireProjection: Flow<Map<String, WireProjection>> =
            combine(state, mouseSurface.state, toggles.trackpadPick.state, toggles.global.state) { caps, _, _, _ ->
                caps.mapValues { (slotId, slot) ->
                    WireProjection(wireCaps(slot), touchpadWireMode(slotId))
                }
            }.distinctUntilChanged()

        val trackpadPicks: Flow<Map<Int, TrackpadPick>> =
            combine(state, toggles.trackpadPick.state, toggles.global.state) { caps, _, _ ->
                buildMap {
                    for (slotId in caps.keys) {
                        val deviceId = slotId.toIntOrNull() ?: continue
                        if (steamTrackpadsFor(slotId) == SteamTrackpads.NONE) continue
                        put(deviceId, trackpadPickFor(slotId))
                    }
                }
            }.distinctUntilChanged()

        fun steamTrackpadsFor(slotId: String): SteamTrackpads = touchpadProjector.steamTrackpadsFor(slotId)

        fun trackpadPickChoicesFor(slotId: String): List<TrackpadPick> = touchpadProjector.trackpadPickChoicesFor(slotId)

        fun trackpadPickFor(slotId: String): TrackpadPick = touchpadProjector.trackpadPickFor(slotId)

        fun capabilityFor(slotId: String): SlotCapabilities = state.value[slotId] ?: SlotCapabilities.NONE

        fun wireCapsFor(slotId: String): Int = wireCaps(capabilityFor(slotId))

        fun touchpadWireMode(slotId: String): String = touchpadProjector.touchpadWireMode(slotId)

        fun touchpadSource(slotId: String): TouchpadSource = touchpadProjector.touchpadSource(slotId)

        fun capabilityForCandidate(
            slotId: String,
            candidateType: Int,
            candidateHostKind: ConnectionKind,
            candidateHostId: String?,
            candidateDirect: Boolean? = null,
        ): SlotCapabilities = simulator.capabilityForCandidate(slotId, candidateType, candidateHostKind, candidateHostId, candidateDirect)

        fun inputFunctionsFor(
            slotId: String,
            direct: Boolean?,
        ): InputFunctions = simulator.inputFunctionsFor(slotId, direct)

        private fun slotCapabilitiesFor(
            devices: Map<Int, PhysicalGamepadRegistry.Device>,
            bound: BindingInputs,
            userToggles: SlotToggles,
            hosts: HostInputs,
        ): Map<String, SlotCapabilities> {
            val summariesById = bound.summaries.associateBy { it.id }
            val out = HashMap<String, SlotCapabilities>(devices.size + 1)
            out[VIRTUAL_SLOT_ID] =
                slotFor(VIRTUAL_SLOT_ID, simulator.virtualControllerLayer(), PadAudioRoute.NONE, bound, summariesById, userToggles, hosts)
            for ((deviceId, device) in devices) {
                val slotId = deviceId.toString()
                out[slotId] =
                    slotFor(
                        slotId = slotId,
                        controller = simulator.deviceControllerLayer(device),
                        route = simulator.audioRouteFor(device),
                        bound = bound,
                        summariesById = summariesById,
                        userToggles = userToggles,
                        hosts = hosts,
                    )
            }
            return out
        }

        private fun slotFor(
            slotId: String,
            controller: CapabilitySet,
            route: PadAudioRoute,
            bound: BindingInputs,
            summariesById: Map<String, ConnectionSummary>,
            userToggles: SlotToggles,
            hosts: HostInputs,
        ): SlotCapabilities {
            val connId = bound.bindings[slotId]
            val summary = connId?.let { summariesById[it] }
            val motionOn = userToggles.global.effectiveMotion(userToggles.motion[slotId] ?: MotionEnabledStore.DEFAULT_ENABLED)
            val rumbleOn = userToggles.global.effectiveRumble(userToggles.rumble[slotId] ?: RumbleEnabledStore.DEFAULT_ENABLED)
            val micOn = userToggles.mic[slotId] ?: MicEnabledStore.DEFAULT_ENABLED
            val speakerOn = userToggles.speaker[slotId] ?: SpeakerEnabledStore.DEFAULT_ENABLED
            val lightBarOn =
                userToggles.global.effectiveLightBar(userToggles.lightBar[slotId] ?: LightBarEnabledStore.DEFAULT_ENABLED)
            return resolve(
                controller = controller,
                transport = summary?.let { transportProfileFor(it.kind) } ?: CandidateCapabilitySimulator.ALL_FEATURES,
                type = typeLayer(slotId, summary, controller, bound.announcedPads),
                host = hostLayer(connId, summary, hosts.features),
                userEnabled = userEnabledCapabilities(motionOn, rumbleOn, micOn, speakerOn, lightBarOn),
                runtimeDown =
                    simulator.withRefusedLanes(
                        runtimeDownLayer(connId, slotId, hosts.motionBackend),
                        hosts.audioRefusals,
                        slotId,
                        route,
                    ),
            )
        }

        private fun typeLayer(
            slotId: String,
            summary: ConnectionSummary?,
            controller: CapabilitySet,
            announcedPads: Map<Pair<String, String>, MoonlightPad>,
        ): CapabilitySet {
            if (summary == null) return CandidateCapabilitySimulator.ALL_FEATURES
            val storedType = summary.satelliteControllerTypes[slotId]
            val sourceHasMotion = Feature.MOTION in controller
            return when (summary.kind) {
                ConnectionKind.BLUETOOTH -> CandidateCapabilitySimulator.ALL_FEATURES
                ConnectionKind.MOONLIGHT ->
                    boundMoonlightTypeCapabilities(storedType, sourceHasMotion, announcedPads[summary.id to slotId])
                ConnectionKind.SATELLITE ->
                    storedType?.let { simulator.typeCapabilitiesFor(it, summary.id, summary.kind, sourceHasMotion) }
                        ?: CandidateCapabilitySimulator.ALL_FEATURES
            }
        }

        private fun hostLayer(
            connId: String?,
            summary: ConnectionSummary?,
            hostMap: Map<String, HostFeatureSet>,
        ): CapabilitySet {
            if (summary == null || connId == null) return CandidateCapabilitySimulator.ALL_FEATURES
            if (summary.kind == ConnectionKind.MOONLIGHT) return HOST_LAYER
            if (summary.kind != ConnectionKind.SATELLITE) return CandidateCapabilitySimulator.ALL_FEATURES
            return (hostMap[connId] ?: HostFeatureSet.SATELLITE_DEFAULT).toCapabilitySet()
        }

        private fun runtimeDownLayer(
            connId: String?,
            slotId: String,
            backendMap: Map<Pair<String, String>, SatelliteMotionBackendStatus>,
        ): CapabilitySet {
            connId ?: return CapabilitySet.EMPTY
            val status = backendMap[connId to slotId] ?: return CapabilitySet.EMPTY
            return if (!status.backendOk) capabilitySetOf(Feature.MOTION) else CapabilitySet.EMPTY
        }
    }

private fun capabilityDevicesEqual(
    old: Map<Int, PhysicalGamepadRegistry.Device>,
    new: Map<Int, PhysicalGamepadRegistry.Device>,
): Boolean =
    old === new ||
        (old.size == new.size && old.all { (id, a) -> new[id]?.let { b -> sameCapabilityDevice(a, b) } == true })

private fun sameCapabilityDevice(
    a: PhysicalGamepadRegistry.Device,
    b: PhysicalGamepadRegistry.Device,
): Boolean =
    a.vendorId == b.vendorId &&
        a.productId == b.productId &&
        a.isUsbSynthetic == b.isUsbSynthetic &&
        a.transport == b.transport &&
        a.hasGyro == b.hasGyro &&
        a.hasRumble == b.hasRumble &&
        a.hasLightbar == b.hasLightbar &&
        a.touchpadDeviceId == b.touchpadDeviceId
