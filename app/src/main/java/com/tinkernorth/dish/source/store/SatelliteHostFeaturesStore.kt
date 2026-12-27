// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.HostBackendStatus
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.HostScreenPipeline
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SatelliteHostFeaturesStore
    @Inject
    constructor() : AbstractStateSource<Map<String, HostFeatureSet>>(emptyMap()) {
        internal class Probe(
            val connectionId: String,
        ) {
            var backendSuperseded = false
        }

        private val pending = mutableMapOf<String, Probe>()

        @Synchronized
        internal fun beginProbe(connectionId: String): Probe {
            val probe = Probe(connectionId)
            pending[connectionId] = probe
            return probe
        }

        @Synchronized
        internal fun endProbe(probe: Probe) {
            if (pending[probe.connectionId] === probe) pending.remove(probe.connectionId)
        }

        // Only local publication takes the monitor. A controller apply supersedes the driver
        // verdict alone because the capabilities document is our only source for audio.
        @Synchronized
        internal fun publishIfCurrent(
            probe: Probe,
            publish: (includeBackend: Boolean) -> Unit,
        ): Boolean {
            if (pending[probe.connectionId] !== probe) return false
            publish(!probe.backendSuperseded)
            return true
        }

        fun featuresFor(connectionId: String): HostFeatureSet? = state.value[connectionId]

        // The catalog is the richer read and wins, except for the audio verdict it has no fields
        // for: that stays with the capabilities probe, so a catalog write carries it forward.
        fun setFeatures(
            connectionId: String,
            features: HostFeatureSet,
        ) {
            setState { withCatalogFeatures(it, connectionId, features) }
        }

        // Pre-bind/pre-catalog publish: fills the host layer from a capabilities probe
        // only if a richer catalog read has not already populated it, so the catalog
        // (with touchpad modes) always wins when present.
        fun setIfAbsent(
            connectionId: String,
            features: HostFeatureSet,
        ) {
            setState { if (connectionId in it) it else it + (connectionId to features) }
        }

        // Session negotiation is the freshest protocol read (it beats a stale cached
        // catalog after a satellite update); merged in so the chips and the extended
        // mouse gate follow the live truth without waiting for a catalog refetch.
        fun noteProtocolVersion(
            connectionId: String,
            protocolVersion: Int,
        ) {
            if (protocolVersion <= 0) return
            setState { withProtocolVersion(it, connectionId, protocolVersion) }
        }

        // Merged like noteProtocolVersion, and all three lanes ride one write because one document
        // reports them: two writes would publish a host with the mic moved and the speaker not.
        fun noteControllerAudio(
            connectionId: String,
            mic: Boolean,
            speaker: Boolean,
            hapticAudio: Boolean,
        ) {
            setState { withControllerAudio(it, connectionId, mic, speaker, hapticAudio) }
        }

        // The capabilities document is live and the catalog is cached, so its word on the screen and
        // the sound stands over whichever read filled the entry first.
        fun noteScreen(
            connectionId: String,
            screen: Boolean,
            sound: Boolean,
            screenPipeline: HostScreenPipeline? = null,
        ) {
            setState { withScreen(it, connectionId, screen, sound, screenPipeline) }
        }

        fun noteHostRuntime(
            connectionId: String,
            mouseControlDenyReason: String?,
            backendUnavailable: Boolean? = null,
        ) {
            setState { withHostRuntime(it, connectionId, mouseControlDenyReason, backendUnavailable) }
        }

        @Synchronized
        fun noteApplyBackendAvailability(
            connectionId: String,
            backendUnavailable: Boolean,
        ) {
            pending[connectionId]?.backendSuperseded = true
            setState { withApplyBackendAvailability(it, connectionId, backendUnavailable) }
        }

        @Synchronized
        fun clearRuntimeBackendState(connectionId: String) {
            pending.remove(connectionId)
            setState { withoutRuntimeBackendState(it, connectionId) }
        }

        @Synchronized
        fun clearConnection(connectionId: String) {
            pending.remove(connectionId)
            setState { if (connectionId in it) it - connectionId else it }
        }

        @Synchronized
        fun migrateConnection(
            oldId: String,
            newId: String,
        ) {
            if (oldId == newId) return
            pending.remove(oldId)
            pending.remove(newId)
            setState { map ->
                val prior = map[oldId] ?: return@setState map
                val moved = if (newId in map) map else map + (newId to prior)
                moved - oldId
            }
        }
    }

// A host the store already holds keeps the audio verdict, screen/sound capabilities, and
// negotiated protocol version its capabilities probe read: the catalog has no field for them.
internal fun withCatalogFeatures(
    features: Map<String, HostFeatureSet>,
    connectionId: String,
    catalog: HostFeatureSet,
): Map<String, HostFeatureSet> {
    val prior = features[connectionId]
    val merged =
        if (prior == null) {
            catalog
        } else {
            catalog.copy(
                controllerMic = prior.controllerMic,
                controllerSpeaker = prior.controllerSpeaker,
                controllerHapticAudio = prior.controllerHapticAudio,
                screen = catalog.screen || prior.screen,
                sound = catalog.sound || prior.sound,
                protocolVersion = if (catalog.protocolVersion > 0) catalog.protocolVersion else prior.protocolVersion,
                mouseControlDenyReason = catalog.mouseControlDenyReason ?: prior.mouseControlDenyReason,
                backendStatus = prior.backendStatus,
                screenPipeline = catalog.screenPipeline ?: prior.screenPipeline,
            )
        }
    return features + (connectionId to merged)
}

// A host the store has not heard of starts from the default. A read that changes nothing hands
// back the same map, so a re-probe that learned nothing builds no new one.
internal fun withProtocolVersion(
    features: Map<String, HostFeatureSet>,
    connectionId: String,
    protocolVersion: Int,
): Map<String, HostFeatureSet> {
    val base = features[connectionId] ?: HostFeatureSet.SATELLITE_DEFAULT
    val isUnchanged = base.protocolVersion == protocolVersion
    if (isUnchanged) return features
    return features + (connectionId to base.copy(protocolVersion = protocolVersion))
}

// The same rule for the audio verdict, read as one: moving any lane is a change.
internal fun withControllerAudio(
    features: Map<String, HostFeatureSet>,
    connectionId: String,
    mic: Boolean,
    speaker: Boolean,
    hapticAudio: Boolean,
): Map<String, HostFeatureSet> {
    val base = features[connectionId] ?: HostFeatureSet.SATELLITE_DEFAULT
    val isUnchanged =
        base.controllerMic == mic && base.controllerSpeaker == speaker && base.controllerHapticAudio == hapticAudio
    if (isUnchanged) return features
    val moved = base.copy(controllerMic = mic, controllerSpeaker = speaker, controllerHapticAudio = hapticAudio)
    return features + (connectionId to moved)
}

internal fun withScreen(
    features: Map<String, HostFeatureSet>,
    connectionId: String,
    screen: Boolean,
    sound: Boolean,
    screenPipeline: HostScreenPipeline? = null,
): Map<String, HostFeatureSet> {
    val base = features[connectionId] ?: HostFeatureSet.SATELLITE_DEFAULT
    val isUnchanged = base.screen == screen && base.sound == sound && base.screenPipeline == screenPipeline
    if (isUnchanged) return features
    return features + (connectionId to base.copy(screen = screen, sound = sound, screenPipeline = screenPipeline))
}

internal fun withHostRuntime(
    features: Map<String, HostFeatureSet>,
    connectionId: String,
    mouseControlDenyReason: String?,
    backendUnavailable: Boolean?,
): Map<String, HostFeatureSet> {
    val base = features[connectionId] ?: HostFeatureSet.SATELLITE_DEFAULT
    val nextMouseControl =
        if (mouseControlDenyReason != null) false else base.mouseControl
    val nextBackendStatus = base.backendStatus.copy(probedUnavailable = backendUnavailable ?: base.probedBackendUnavailable)
    val isUnchanged =
        base.mouseControl == nextMouseControl &&
            base.mouseControlDenyReason == mouseControlDenyReason &&
            base.backendStatus == nextBackendStatus
    if (isUnchanged) return features
    val moved =
        base.copy(
            mouseControl = nextMouseControl,
            mouseControlDenyReason = mouseControlDenyReason,
            backendStatus = nextBackendStatus,
        )
    return features + (connectionId to moved)
}

internal fun withApplyBackendAvailability(
    features: Map<String, HostFeatureSet>,
    connectionId: String,
    backendUnavailable: Boolean,
): Map<String, HostFeatureSet> {
    val base = features[connectionId] ?: HostFeatureSet.SATELLITE_DEFAULT
    val nextStatus =
        if (backendUnavailable) {
            base.backendStatus.copy(applyUnavailable = true)
        } else {
            HostBackendStatus.HEALTHY
        }
    if (base.backendStatus == nextStatus) return features
    return features + (connectionId to base.copy(backendStatus = nextStatus))
}

internal fun withoutRuntimeBackendState(
    features: Map<String, HostFeatureSet>,
    connectionId: String,
): Map<String, HostFeatureSet> {
    val base = features[connectionId] ?: return features
    if (base.backendStatus == HostBackendStatus.HEALTHY) return features
    return features + (connectionId to base.copy(backendStatus = HostBackendStatus.HEALTHY))
}
