// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.util.Log
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.store.RememberedMacStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val MOONLIGHT_DISCOVERY_TAG = "MoonlightDiscovery"
private const val MOONLIGHT_DISCOVERY_TIMEOUT_MS = 4000

/**
 * Owns single-flight mDNS + Punktfunk discovery sweeps, MAC learning, and zero-churn host merging
 * for [MoonlightConnectionManager].
 */
internal class MoonlightDiscoveryController(
    private val scope: CoroutineScope,
    private val discoverMoonlight: suspend (Int) -> List<MoonlightHost>,
    private val discoverPunktfunk: (suspend (Int) -> List<MoonlightHost>)?,
    private val rememberedMacs: RememberedMacStore?,
) {
    private val _discovered = MutableStateFlow<List<MoonlightHost>>(emptyList())
    val discovered: StateFlow<List<MoonlightHost>> = _discovered.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val discoveryLock = Mutex()
    private var manualDiscoveryJob: Job? = null

    fun startDiscovery() {
        if (!_isScanning.compareAndSet(expect = false, update = true)) return
        manualDiscoveryJob =
            scope.launch {
                try {
                    sweepDiscoveryOnce()
                } finally {
                    _isScanning.value = false
                }
            }
    }

    fun stopDiscovery() {
        manualDiscoveryJob?.cancel()
        manualDiscoveryJob = null
    }

    suspend fun sweepDiscoveryOnce() {
        discoveryLock.withLock {
            val found =
                coroutineScope {
                    val mlJob =
                        async {
                            runCatching { discoverMoonlight(MOONLIGHT_DISCOVERY_TIMEOUT_MS) }
                                .onFailure(::logDiscoveryFailure)
                                .getOrDefault(emptyList())
                        }
                    val pfJob =
                        async {
                            runCatching { discoverPunktfunk?.invoke(MOONLIGHT_DISCOVERY_TIMEOUT_MS).orEmpty() }
                                .onFailure(::logDiscoveryFailure)
                                .getOrDefault(emptyList())
                        }
                    mlJob.await() + pfJob.await()
                }
            found.forEach { host -> rememberedMacs?.learnMac(host.id, host.macAddress) }
            val current = _discovered.value
            val merged = mergeDiscoveredMoonlightHosts(current, found)
            if (moonlightHostsDiffer(current, merged)) {
                Log.i(MOONLIGHT_DISCOVERY_TAG, "discovery found ${found.size} host(s), had ${current.size} -> ${merged.size}")
                _discovered.value = merged
            }
        }
    }

    fun mergeHost(host: MoonlightHost) {
        _discovered.value = _discovered.value.filterNot { it.id == host.id } + host
    }

    fun removeHost(hostId: String) {
        _discovered.value = _discovered.value.filterNot { it.id == hostId }
    }

    fun findById(hostId: String): MoonlightHost? = _discovered.value.firstOrNull { it.id == hostId }

    private fun logDiscoveryFailure(error: Throwable) {
        if (error is CancellationException) throw error
        Log.w(MOONLIGHT_DISCOVERY_TAG, "discovery failed: ${error.message}", error)
    }
}

private data class MoonlightHostProjection(
    val id: String,
    val name: String,
    val address: String,
    val httpPort: Int,
    val httpsPort: Int,
    val uniqueId: String,
)

private fun moonlightHostProjection(host: MoonlightHost): MoonlightHostProjection =
    MoonlightHostProjection(
        id = host.id,
        name = host.name,
        address = host.address,
        httpPort = host.httpPort,
        httpsPort = host.httpsPort,
        uniqueId = host.uniqueId,
    )

internal fun moonlightHostsDiffer(
    current: List<MoonlightHost>,
    merged: List<MoonlightHost>,
): Boolean = current.map(::moonlightHostProjection) != merged.map(::moonlightHostProjection)

internal fun mergeDiscoveredMoonlightHosts(
    current: List<MoonlightHost>,
    found: List<MoonlightHost>,
): List<MoonlightHost> {
    if (found.isEmpty()) return current
    val incomingById = found.associateBy { it.id }
    val existingIds = current.mapTo(mutableSetOf()) { it.id }
    val updated =
        current.map { old ->
            val incoming = incomingById[old.id]
            if (incoming == null) {
                old
            } else {
                incoming.copy(
                    httpsPort = if (incoming.httpsPort != MoonlightHost.DEFAULT_HTTPS_PORT) incoming.httpsPort else old.httpsPort,
                    uniqueId = incoming.uniqueId.ifEmpty { old.uniqueId },
                    manual = old.manual || incoming.manual,
                )
            }
        }
    val added =
        found
            .filterNot { it.id in existingIds }
            .sortedWith(compareBy(MoonlightHost::name, MoonlightHost::address, MoonlightHost::httpPort))
    return updated + added
}
