// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBtRepository
import com.tinkernorth.dish.repository.RememberedSatelliteRepository
import com.tinkernorth.dish.repository.RememberedScreenAppsRepository
import com.tinkernorth.dish.repository.RememberedScreenGrantRepository
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.SatelliteSharedKeyRepository
import com.tinkernorth.dish.repository.SecretSealer
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.store.RememberedMacStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SatelliteDiscoveryControllerTest {
    private class PassThroughSealer : SecretSealer {
        override fun seal(plain: ByteArray): ByteArray = plain

        override fun open(sealed: ByteArray): ByteArray = sealed
    }

    private fun makeStore(): Pair<ConnectionStore, RememberedMacStore> {
        val (ctx, _) = mapBackedPrefs()
        val json = Json { ignoreUnknownKeys = true }
        val store =
            ConnectionStore(
                satellites = RememberedSatelliteRepository(ctx, json),
                bt = RememberedBtRepository(ctx, json),
                satelliteKeys = SatelliteSharedKeyRepository(ctx, PassThroughSealer()),
                satellitePins = SatellitePinRepository(ctx),
                screenGrants = RememberedScreenGrantRepository(ctx, json),
                screenApps = RememberedScreenAppsRepository(ctx, json),
            )
        return store to RememberedMacStore(ctx)
    }

    @Test
    fun `sweep sorts canonically, learns MAC, avoids churn on identical repeat, and wakes pending retry`() =
        runTest {
            val (store, macs) = makeStore()
            val beta = DiscoveredServer(name = "Beta", ip = "192.168.1.20", udpPort = 9876, macAddress = "AA:BB:CC:DD:EE:02")
            val alpha = DiscoveredServer(name = "Alpha", ip = "192.168.1.10", udpPort = 9876, macAddress = "AA:BB:CC:DD:EE:01")
            val alphaId = satelliteConnectionIdFor(alpha)
            store.rememberSatellite(alpha)
            store.setSatelliteSharedKey(alphaId, "01".repeat(32))

            val gate = SatelliteTransitionGate()
            val pendingRetry = launch { delay(60_000L) }
            gate.trackPendingRetry(alphaId, pendingRetry)

            val controller =
                SatelliteDiscoveryController(
                    scope = this,
                    discoverServers = { _, _ -> listOf(beta, alpha) },
                    store = store,
                    gate = gate,
                    rememberedMacs = macs,
                    nowMs = { 12_345L },
                )

            val woke = mutableListOf<DiscoveredServer>()
            controller.sweepDiscoveryOnce(connectionsSnapshot = { emptyMap() }, onWakeTarget = woke::add)

            assertEquals(listOf("Alpha", "Beta"), controller.discoveredServers.value.map { it.name })
            assertEquals("AA:BB:CC:DD:EE:01", macs.macFor(alphaId))
            assertEquals(1, woke.size)
            assertEquals(alphaId, satelliteConnectionIdFor(woke.single()))
            assertFalse(satelliteHostsDiffer(controller.discoveredServers.value, listOf(beta, alpha)))
            assertTrue(satelliteHostsDiffer(controller.discoveredServers.value, listOf(alpha)))

            controller.startDiscovery(connectionsSnapshot = { emptyMap() }, onWakeTarget = woke::add)
            advanceUntilIdle()
            assertEquals(12_345L, controller.lastScanAtMs.value)
            assertFalse(controller.isScanning.value)
        }
}
