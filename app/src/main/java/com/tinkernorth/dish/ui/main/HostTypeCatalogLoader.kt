// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.net.moonlight.fromStored
import com.tinkernorth.dish.repository.SatelliteCapabilitiesRepository
import com.tinkernorth.dish.repository.SatelliteCatalogRepository
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal class HostTypeCatalogDeps(
    val context: Context,
    val hub: ConnectionCoordinator,
    val satellite: SatelliteConnectionManager,
    val moonlight: MoonlightConnectionManager,
    val catalogRepo: SatelliteCatalogRepository,
    val capabilitiesRepo: SatelliteCapabilitiesRepository,
    val capabilityComposer: CapabilityComposer,
)

/**
 * Loads emulated controller-type options for Satellite, Moonlight, and Bluetooth hosts while
 * serializing cancellation and stale-slot guards against [slotLock].
 */
internal class HostTypeCatalogLoader(
    private val deps: HostTypeCatalogDeps,
    private val scope: CoroutineScope,
    private val ui: MutableStateFlow<ConfigUiState>,
    private val slotLock: Any,
    private val currentSlotId: () -> String?,
    private val onRefreshMoonlight: () -> Unit,
) {
    private var catalogFetchJob: Job? = null

    fun cancelLocked() {
        catalogFetchJob?.cancel()
        catalogFetchJob = null
    }

    fun cancel() {
        synchronized(slotLock) { cancelLocked() }
    }

    // A Moonlight host owns its own four types and has no catalog to fetch, so it must be
    // answered before the satellite lookup: satellite.get() is null for a Moonlight id, which
    // used to leave the type unresolved forever and Apply disabled with it.
    fun refreshTypeOptions(hostId: String) {
        cancel()
        when (deps.hub.summary(hostId)?.kind) {
            ConnectionKind.MOONLIGHT -> refreshMoonlightTypeOptions(hostId)
            ConnectionKind.BLUETOOTH -> refreshBluetoothTypeOptions()
            else -> refreshSatelliteTypeOptions(hostId)
        }
    }

    private fun refreshSatelliteTypeOptions(hostId: String) {
        val expectedSlotId = currentSlotId() ?: return
        val conn = deps.satellite.get(hostId)
        if (conn == null) {
            synchronized(slotLock) {
                ui.update { state ->
                    if (!state.loaded || currentSlotId() != expectedSlotId || state.draft?.hostId != hostId) {
                        return@update state
                    }
                    state.copy(typeOptions = buildBundledTypeOptions(deps.context))
                }
            }
            return
        }
        seedSatelliteTypeOptionsFromCache(expectedSlotId, hostId)
        synchronized(slotLock) {
            if (currentSlotId() == expectedSlotId) {
                catalogFetchJob = scope.launch { fetchSatelliteCatalog(conn, expectedSlotId, hostId) }
            }
        }
    }

    private fun refreshBluetoothTypeOptions() {
        ui.update { state -> bluetoothTypeOptionsState(deps.context, state, currentSlotId(), deps.capabilityComposer) }
    }

    private fun refreshMoonlightTypeOptions(hostId: String) {
        val stored = currentSlotId()?.let { deps.hub.satTypes.value[hostId to it] }
        val seeded = fromStored(stored ?: deps.moonlight.rememberedEmulatedType(hostId))
        ui.update { state -> moonlightTypeOptionsState(deps.context, state, seeded, currentSlotId(), deps.capabilityComposer) }
        onRefreshMoonlight()
    }

    // Fresh resolve for this satellite host: clear any prior error, seed from cache if present.
    private fun seedSatelliteTypeOptionsFromCache(
        expectedSlotId: String,
        hostId: String,
    ) {
        synchronized(slotLock) {
            ui.update { state ->
                if (!state.loaded || currentSlotId() != expectedSlotId || state.draft?.hostId != hostId) {
                    return@update state
                }
                val cleared = state.copy(typeFetchFailed = false)
                val cached = deps.catalogRepo.cached(hostId) ?: return@update cleared
                applyCatalogDefaultType(
                    state = cleared.copy(typeOptions = buildCatalogTypeOptions(deps.context, cached.controllerTypes)),
                    types = cached.controllerTypes,
                )
            }
        }
    }

    private suspend fun fetchSatelliteCatalog(
        conn: SatelliteConnection,
        expectedSlotId: String,
        hostId: String,
    ) {
        // Probe live host state first: it seeds the host layer + pre-bind runtime (motion
        // backend up/down) before the catalog round-trip, so the candidate report reflects the
        // real receiver even if the catalog is slow or unreachable.
        deps.capabilitiesRepo.refresh(conn.server.value, hostId)
        synchronized(slotLock) {
            ui.update { state ->
                if (!state.loaded || currentSlotId() != expectedSlotId || state.draft?.hostId != hostId) {
                    return@update state
                }
                resolveStateCapabilities(state, currentSlotId(), deps.capabilityComposer)
            }
        }

        val catalog = deps.catalogRepo.catalogFor(conn.server.value, hostId)
        if (catalog == null) {
            markCatalogFetchFailed(expectedSlotId, hostId)
            return
        }
        // Recompute the gates too: the fetched catalog's per-type features now back the type
        // layer, not just the picker labels.
        synchronized(slotLock) {
            ui.update { state ->
                if (!state.loaded || currentSlotId() != expectedSlotId || state.draft?.hostId != hostId) {
                    return@update state
                }
                resolveStateCapabilities(
                    applyCatalogDefaultType(
                        state =
                            state.copy(
                                typeOptions = buildCatalogTypeOptions(deps.context, catalog.controllerTypes),
                                typeFetchFailed = false,
                            ),
                        types = catalog.controllerTypes,
                    ),
                    currentSlotId(),
                    deps.capabilityComposer,
                )
            }
        }
    }

    // Surface Error only when nothing is cached: a cache still resolves the type.
    private fun markCatalogFetchFailed(
        expectedSlotId: String,
        hostId: String,
    ) {
        val nothingCached = deps.catalogRepo.cached(hostId) == null
        if (!nothingCached) return
        synchronized(slotLock) {
            ui.update { state ->
                if (!state.loaded || currentSlotId() != expectedSlotId || state.draft?.hostId != hostId) {
                    return@update state
                }
                state.copy(typeFetchFailed = true)
            }
        }
    }
}
