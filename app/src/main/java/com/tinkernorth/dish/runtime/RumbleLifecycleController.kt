// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.RumbleRouter
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure snapshot of which controller slots are currently bound to a live Satellite or Moonlight
 * session (`slotId -> connectionId`).
 */
internal fun activeRumbleSlotsFor(
    bindings: Map<String, String>,
    satelliteLiveIds: Set<String>,
    moonlightLiveIds: Set<String>,
): Map<String, String> =
    buildMap {
        for ((slotId, connId) in bindings) {
            if (connId in satelliteLiveIds || connId in moonlightLiveIds) {
                put(slotId, connId)
            }
        }
    }

/**
 * Pure diff: any slot previously bound to a live session that is now unbound, rebound to another
 * host, or whose session left the Live state must stop vibrating immediately.
 */
internal fun slotsToSilenceAfterTransition(
    previous: Map<String, String>,
    current: Map<String, String>,
): Set<String> =
    buildSet {
        for ((slotId, previousConnId) in previous) {
            if (current[slotId] != previousConnId) add(slotId)
        }
    }

/** Slots to silence when Satellite/foreground streaming stops without disrupting a live Moonlight stream. */
internal fun slotsToSilenceOnStreamingStop(
    activeSlots: Map<String, String>,
    moonlightLiveIds: Set<String>,
): Set<String> = activeSlots.filterValues { it !in moonlightLiveIds }.keys

/** Slots to silence when the Moonlight service stops without disrupting a live Satellite session. */
internal fun slotsToSilenceOnMoonlightStop(
    activeSlots: Map<String, String>,
    satelliteLiveIds: Set<String>,
): Set<String> = activeSlots.filterValues { it !in satelliteLiveIds }.keys

/**
 * Single lifecycle owner guaranteeing no controller or phone motor keeps vibrating after its
 * binding is removed, its Satellite or Moonlight session ends, streaming pauses/stops, or either
 * foreground service exits.
 */
@Singleton
class RumbleLifecycleController
    @Inject
    constructor(
        private val hub: ConnectionCoordinator,
        private val satellite: SatelliteConnectionManager,
        private val moonlight: MoonlightConnectionManager,
        private val registry: PhysicalGamepadRegistry,
        private val rumble: RumbleRouter,
        private val scope: CoroutineScope,
    ) : DefaultLifecycleObserver {
        private var watchJob: Job? = null
        private var deviceWatchJob: Job? = null

        @Volatile
        private var lastActiveSlots: Map<String, String> = emptyMap()

        @Volatile
        private var lastDirectUsbIds: Set<Int> = emptySet()

        @OptIn(ExperimentalCoroutinesApi::class)
        fun start() {
            if (watchJob != null) return
            val satLive = satellite.connections.flatMapLatest(::liveSatelliteIdsFlow).distinctUntilChanged()
            val mlLive = moonlight.connections.flatMapLatest(::liveMoonlightIdsFlow).distinctUntilChanged()
            watchJob =
                scope.launch {
                    combine(hub.bindings, satLive, mlLive, ::activeRumbleSlotsFor)
                        .distinctUntilChanged()
                        .collect(::applyTransition)
                }
            deviceWatchJob =
                scope.launch {
                    registry.devices
                        .map { devices -> devices.keys.filter { it < 0 }.toSet() }
                        .distinctUntilChanged()
                        .collect(::applyDirectUsbDevices)
                }
        }

        override fun onStop(owner: LifecycleOwner) = onStreamingStopped()

        fun onStreamingStopped() {
            val moonlightLive = currentLiveMoonlightIds()
            if (moonlightLive.isEmpty()) {
                rumble.cancelAll()
                return
            }
            for (slotId in slotsToSilenceOnStreamingStop(lastActiveSlots, moonlightLive)) {
                rumble.cancelSlot(slotId)
            }
        }

        fun onMoonlightServiceStopped() {
            val satelliteLive = currentLiveSatelliteIds()
            if (satelliteLive.isEmpty()) {
                rumble.cancelAll()
                return
            }
            for (slotId in slotsToSilenceOnMoonlightStop(lastActiveSlots, satelliteLive)) {
                rumble.cancelSlot(slotId)
            }
        }

        private fun applyTransition(next: Map<String, String>) {
            val previous = lastActiveSlots
            lastActiveSlots = next
            for (slotId in slotsToSilenceAfterTransition(previous, next)) {
                rumble.cancelSlot(slotId)
            }
        }

        private fun applyDirectUsbDevices(next: Set<Int>) {
            val previous = lastDirectUsbIds
            lastDirectUsbIds = next
            for (removedId in previous) {
                if (removedId !in next) {
                    rumble.cancelSlot(removedId.toString())
                    rumble.forgetDirectUsb(removedId)
                }
            }
        }

        private fun currentLiveSatelliteIds(): Set<String> =
            satellite.connections.value
                .filterValues { it.state.value == SatelliteSessionState.Live }
                .keys

        private fun currentLiveMoonlightIds(): Set<String> =
            moonlight.connections.value
                .filterValues { it.state.value == MoonlightSessionState.Live }
                .keys
    }

private fun liveSatelliteIdsFlow(connections: Map<String, SatelliteConnection>): Flow<Set<String>> {
    if (connections.isEmpty()) return flowOf(emptySet())
    val entries = connections.entries.toList()
    return combine(entries.map { it.value.state }) { states ->
        buildSet {
            for (i in entries.indices) {
                if (states[i] == SatelliteSessionState.Live) add(entries[i].key)
            }
        }
    }
}

private fun liveMoonlightIdsFlow(connections: Map<String, MoonlightConnection>): Flow<Set<String>> {
    if (connections.isEmpty()) return flowOf(emptySet())
    val entries = connections.entries.toList()
    return combine(entries.map { it.value.state }) { states ->
        buildSet {
            for (i in entries.indices) {
                if (states[i] == MoonlightSessionState.Live) add(entries[i].key)
            }
        }
    }
}
