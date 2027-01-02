// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostBackendStatus
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ServerCapabilitiesDto
import com.tinkernorth.dish.core.model.hostFeaturesFromServerCapabilities
import com.tinkernorth.dish.source.connection.DiscoveryGateway
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.SatelliteHostRuntime
import com.tinkernorth.dish.source.store.SatelliteHostRuntimeStore
import kotlinx.serialization.json.Json
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * GET /api/server/capabilities — the satellite's live dynamic state. Read before binding
 * (and before the catalog round-trip) so the setup flow reflects the real receiver
 * instead of the optimistic [HostFeatureSet.SATELLITE_DEFAULT]:
 *
 * - the host-capability block (presence) seeds the host layer when the catalog has not
 *   yet populated it ([SatelliteHostFeaturesStore.setIfAbsent]); a fetched catalog, being
 *   richer, always wins;
 * - the runtime read (motion backend up/down) populates [SatelliteHostRuntimeStore], so a
 *   feature can show as present-but-currently-down pre-bind;
 * - the controller-audio verdict, one direction each, merges in on its own
 *   ([SatelliteHostFeaturesStore.noteControllerAudio]), because no other document
 *   carries it and a catalog read may already own the entry.
 *
 * Unlike the catalog this is live state, so it is not ETag'd; the last document read is kept
 * only so a support report can say what the host last said about itself.
 */
@Singleton
class SatelliteCapabilitiesRepository
    @Inject
    constructor(
        private val gateway: DiscoveryGateway,
        private val json: Json,
        private val hostFeaturesStore: SatelliteHostFeaturesStore,
        private val runtimeStore: SatelliteHostRuntimeStore,
    ) {
        private val lastFetched = ConcurrentHashMap<String, ServerCapabilitiesDto>()

        fun lastFetched(satelliteId: String): ServerCapabilitiesDto? = lastFetched[satelliteId]

        fun migrateConnection(
            oldId: String,
            newId: String,
        ) {
            if (oldId == newId) return
            val prior = lastFetched.remove(oldId) ?: return
            lastFetched.putIfAbsent(newId, prior)
        }

        fun clearConnection(satelliteId: String) {
            lastFetched.remove(satelliteId)
        }

        suspend fun refresh(
            server: DiscoveredServer,
            satelliteId: String,
        ): ServerCapabilitiesDto? {
            val probe = hostFeaturesStore.beginProbe(satelliteId)
            try {
                val caps = fetch(server) ?: return null

                fun publish(includeBackend: Boolean) = publishCapabilities(satelliteId, caps, includeBackend)

                if (!hostFeaturesStore.publishIfCurrent(probe, ::publish)) return null
                return caps
            } finally {
                hostFeaturesStore.endProbe(probe)
            }
        }

        private suspend fun fetch(server: DiscoveredServer): ServerCapabilitiesDto? {
            val reply =
                runCatching {
                    gateway.serverCapabilities(server.ip, server.httpPort)
                }.getOrNull() ?: return null
            if (reply.status != HttpURLConnection.HTTP_OK || reply.body.isBlank()) return null
            return runCatching { json.decodeFromString(ServerCapabilitiesDto.serializer(), reply.body) }.getOrNull()
        }

        private fun publishCapabilities(
            satelliteId: String,
            caps: ServerCapabilitiesDto,
            includeBackend: Boolean,
        ) {
            lastFetched[satelliteId] = caps

            val probed = hostFeaturesFromServerCapabilities(caps)
            // An older satellite omits the host block (catalog.supported stays false): leave
            // the optimistic default in place rather than reporting everything unsupported.
            if (caps.host.catalog.supported) {
                val initial = if (includeBackend) probed else probed.copy(backendStatus = HostBackendStatus.HEALTHY)
                hostFeaturesStore.setIfAbsent(satelliteId, initial)
            }
            // Audio merges on its own: only this document carries the host's verdict, so it lands
            // whether or not a catalog read or a host block got here first.
            hostFeaturesStore.noteControllerAudio(
                satelliteId,
                mic = probed.controllerMic,
                speaker = probed.controllerSpeaker,
                hapticAudio = probed.controllerHapticAudio,
            )
            hostFeaturesStore.noteScreen(
                satelliteId,
                screen = probed.screen,
                sound = probed.sound,
                screenPipeline = probed.screenPipeline,
            )
            hostFeaturesStore.noteHostRuntime(
                satelliteId,
                mouseControlDenyReason = probed.mouseControlDenyReason,
                backendUnavailable = if (includeBackend) probed.probedBackendUnavailable else null,
            )
            runtimeStore.setRuntime(satelliteId, SatelliteHostRuntime(motionBackendOk = caps.motion?.available != false))
        }
    }
