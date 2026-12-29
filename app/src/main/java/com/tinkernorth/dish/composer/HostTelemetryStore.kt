// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.DishDispatchers
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteLinkDiagnostics
import com.tinkernorth.dish.source.connection.SatelliteLiveOccupancy
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToLong

/**
 * Per-host live telemetry decoupled from structural connection lists so host-card RTT,
 * peer slot occupancy, and retry deadlines update only subscribed host leaves.
 */
data class HostLiveTelemetry(
    val rttMs: Long? = null,
    val ownSlots: Int = 0,
    val otherSlots: Int = 0,
    val maxSlots: Int = 0,
    val retryAtMs: Long? = null,
    val ackBackendAvailable: Boolean? = null,
    val ackActiveControllers: Int = 0,
)

private data class HostTopologySnapshot(
    val satConns: Map<String, SatelliteConnection>,
    val moonConns: Map<String, MoonlightConnection>,
    val diagnostics: Map<String, SatelliteLinkDiagnostics>,
)

/**
 * Reactive, on-demand live telemetry store for Satellite and Moonlight hosts.
 *
 * Uses [SharingStarted.WhileSubscribed] with a 5 s stop timeout so polling stops completely
 * whenever no host-displaying screen is subscribed. Even while subscribed, periodic RTT polling
 * runs only while at least one Satellite or Moonlight session is live.
 */
@Singleton
class HostTelemetryStore
    internal constructor(
        private val satellite: SatelliteConnectionManager,
        private val moonlight: MoonlightConnectionManager,
        private val controllerRepo: ControllerRepository,
        private val json: Json,
        scope: CoroutineScope,
        private val computeDispatcher: CoroutineDispatcher,
        private val pollIntervalMs: Long,
    ) {
        @Inject
        constructor(
            satellite: SatelliteConnectionManager,
            moonlight: MoonlightConnectionManager,
            controllerRepo: ControllerRepository,
            json: Json,
            scope: CoroutineScope,
            dispatchers: DishDispatchers,
        ) : this(
            satellite = satellite,
            moonlight = moonlight,
            controllerRepo = controllerRepo,
            json = json,
            scope = scope,
            computeDispatcher = dispatchers.default,
            pollIntervalMs = DEFAULT_POLL_INTERVAL_MS,
        )

        @OptIn(ExperimentalCoroutinesApi::class)
        internal fun buildTelemetryFlow(dispatcher: CoroutineDispatcher = computeDispatcher): Flow<Map<String, HostLiveTelemetry>> =
            combine(
                satellite.connections,
                moonlight.connections,
                satellite.linkDiagnostics,
                ::HostTopologySnapshot,
            ).flatMapLatest(::telemetryForTopology)
                .distinctUntilChanged()
                .flowOn(dispatcher)

        val telemetry: StateFlow<Map<String, HostLiveTelemetry>> =
            buildTelemetryFlow(computeDispatcher)
                .stateIn(
                    scope = scope,
                    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                    initialValue = emptyMap(),
                )

        fun telemetryFor(connectionId: String): Flow<HostLiveTelemetry?> =
            telemetry
                .map { it[connectionId] }
                .distinctUntilChanged()

        @OptIn(ExperimentalCoroutinesApi::class)
        private fun telemetryForTopology(topology: HostTopologySnapshot): Flow<Map<String, HostLiveTelemetry>> {
            val stateTrigger = sessionChangeTrigger(topology)
            val hasLiveSessionFlow =
                stateTrigger
                    .map { hasAnyLiveSession(topology) }
                    .distinctUntilChanged()
            val rttTickFlow = hasLiveSessionFlow.flatMapLatest(::rttTickerFor)
            return combine(stateTrigger, rttTickFlow) { _, _ -> sampleTelemetry(topology) }
        }

        private fun sessionChangeTrigger(topology: HostTopologySnapshot): Flow<Unit> {
            val innerFlows = ArrayList<Flow<Any?>>(topology.satConns.size * SAT_FLOWS_PER_CONN + topology.moonConns.size * 2)
            for (conn in topology.satConns.values) {
                innerFlows.add(conn.state)
                innerFlows.add(conn.occupancy)
                innerFlows.add(conn.sessionFacts)
                innerFlows.add(conn.slots)
            }
            for (conn in topology.moonConns.values) {
                innerFlows.add(conn.state)
                innerFlows.add(conn.pads)
            }
            return if (innerFlows.isEmpty()) flowOf(Unit) else combine(innerFlows) { }
        }

        private fun hasAnyLiveSession(topology: HostTopologySnapshot): Boolean =
            topology.satConns.values.any { it.state.value == SatelliteSessionState.Live } ||
                topology.moonConns.values.any { it.state.value == MoonlightSessionState.Live }

        private fun rttTickerFor(hasLiveSessions: Boolean): Flow<Long> {
            if (!hasLiveSessions) return flowOf(0L)
            return flow {
                var tick = 0L
                while (true) {
                    emit(tick++)
                    delay(pollIntervalMs)
                }
            }
        }

        private fun sampleTelemetry(topology: HostTopologySnapshot): Map<String, HostLiveTelemetry> {
            val totalHosts = topology.satConns.size + topology.moonConns.size + topology.diagnostics.size
            if (totalHosts == 0) return emptyMap()
            val out = HashMap<String, HostLiveTelemetry>(totalHosts)
            val satIds = topology.satConns.keys + topology.diagnostics.keys
            for (id in satIds) {
                out[id] = sampleSatelliteTelemetry(topology.satConns[id], topology.diagnostics[id])
            }
            for ((id, conn) in topology.moonConns) {
                out[id] = sampleMoonlightTelemetry(conn)
            }
            return out
        }

        private fun sampleSatelliteTelemetry(
            conn: SatelliteConnection?,
            diag: SatelliteLinkDiagnostics?,
        ): HostLiveTelemetry {
            val isLive = conn?.state?.value == SatelliteSessionState.Live
            val occ = if (isLive) conn.occupancy.value else null
            val slots = conn?.slots?.value.orEmpty()
            val ownSlots = slots.values.count { it.registered }
            val maxSlots =
                conn
                    ?.sessionFacts
                    ?.value
                    ?.maxControllers
                    ?.takeIf { it > 0 } ?: DEFAULT_SATELLITE_SLOTS
            val rttMs =
                if (isLive) {
                    val handle = conn.handle
                    if (handle >= 0) parseSatelliteRttMs(json, controllerRepo.sessionStatsJson(handle)) else null
                } else {
                    null
                }
            return HostLiveTelemetry(
                rttMs = rttMs,
                ownSlots = ownSlots,
                otherSlots = satelliteOtherSlots(occ, ownSlots),
                maxSlots = maxSlots,
                retryAtMs = diag?.retryAtMs,
                ackBackendAvailable = occ?.vigemAvailable,
                ackActiveControllers = occ?.totalActiveControllers ?: 0,
            )
        }

        private fun sampleMoonlightTelemetry(conn: MoonlightConnection): HostLiveTelemetry {
            val isLive = conn.state.value == MoonlightSessionState.Live
            return HostLiveTelemetry(
                rttMs = if (isLive) conn.controlRoundTripMs() else null,
                ownSlots = conn.pads.value.size,
                otherSlots = 0,
                maxSlots = MoonlightConnection.MAX_PADS,
                retryAtMs = null,
            )
        }

        private companion object {
            const val DEFAULT_POLL_INTERVAL_MS = 1_000L
            const val STOP_TIMEOUT_MS = 5_000L
            const val DEFAULT_SATELLITE_SLOTS = 16
            const val SAT_FLOWS_PER_CONN = 4
        }
    }

internal fun satelliteOtherSlots(
    occupancy: SatelliteLiveOccupancy?,
    ownSlotCount: Int,
): Int {
    occupancy ?: return 0
    val ownActive = if (occupancy.activeBitmap > 0) occupancy.activeBitmap.countOneBits() else ownSlotCount
    return maxOf(0, occupancy.totalActiveControllers - ownActive)
}

internal fun parseSatelliteRttMs(
    json: Json,
    raw: String,
): Long? {
    if (raw.isEmpty()) return null
    val rttUs =
        runCatching {
            json
                .parseToJsonElement(raw)
                .jsonObject[KEY_RTT_US]
                ?.jsonObject
                ?.get(KEY_P50)
                ?.jsonPrimitive
                ?.double
        }.getOrNull() ?: return null
    return (rttUs / MICROS_PER_MS).roundToLong().coerceAtLeast(0L)
}

private const val KEY_RTT_US = "rtt_us"
private const val KEY_P50 = "p50"
private const val MICROS_PER_MS = 1000.0
