// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import com.tinkernorth.dish.core.model.DiscoveredServer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

// Guards the observable seam that lets ConnectionsComposer derive the connections list purely from
// flows. Before this, the composer read store.remembered()/rememberedBt() out of band, so a
// remember/forget with no coincident upstream tick left a stale or ghost row.
class ConnectionStoreFlowTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun newStore(): ConnectionStore {
        val (ctx, _) = mapBackedPrefs()
        return ConnectionStore(
            RememberedSatelliteRepository(ctx, json),
            RememberedBtRepository(ctx, json),
            SatelliteSharedKeyRepository(ctx, ReversingSealer()),
            SatellitePinRepository(ctx),
            RememberedScreenGrantRepository(ctx, json),
            RememberedScreenAppsRepository(ctx, json),
        )
    }

    private fun discovered(
        ip: String,
        name: String,
        machineId: String,
    ) = DiscoveredServer(name = name, ip = ip, udpPort = 9876, machineId = machineId)

    @Test
    fun `rememberedSatellitesFlow tracks remember and forget`() {
        val store = newStore()
        assertEquals(emptyList<RememberedSatellite>(), store.rememberedSatellitesFlow.value)

        store.rememberSatellite(discovered("10.0.0.1", "Box", "abc"))
        assertEquals(listOf("satellite:mid:abc"), store.rememberedSatellitesFlow.value.map { it.id })

        store.forgetSatellite("satellite:mid:abc", reachedAt = null)
        assertEquals(emptyList<RememberedSatellite>(), store.rememberedSatellitesFlow.value)
    }

    @Test
    fun `rememberedBtFlow tracks remember and forget`() {
        val store = newStore()
        assertEquals(emptyList<RememberedBt>(), store.rememberedBtFlow.value)

        store.rememberBt(RememberedBt(id = "bt:AA", name = "Pad", mac = "AA", profileName = "XBOX"))
        assertEquals(listOf("bt:AA"), store.rememberedBtFlow.value.map { it.id })

        store.forgetBt("bt:AA")
        assertEquals(emptyList<RememberedBt>(), store.rememberedBtFlow.value)
    }

    @Test
    fun `the satellite flow reflects a reconciliation that collapses a ghost`() {
        val store = newStore()
        store.rememberSatellite(discovered("10.0.0.1", "Box", "")) // legacy per-ip row
        assertEquals(1, store.rememberedSatellitesFlow.value.size)

        store.rememberSatellite(discovered("10.0.0.1", "Box", "abc")) // same box, now with a machineId
        assertEquals(listOf("satellite:mid:abc"), store.rememberedSatellitesFlow.value.map { it.id })
    }

    @Test
    fun `explicit refusal persists across restart and clears on re-pair or forget while backup restore leaves refused empty`() {
        val (ctx, backing) = mapBackedPrefs()

        fun openStore() =
            ConnectionStore(
                RememberedSatelliteRepository(ctx, json),
                RememberedBtRepository(ctx, json),
                SatelliteSharedKeyRepository(ctx, ReversingSealer()),
                SatellitePinRepository(ctx),
                RememberedScreenGrantRepository(ctx, json),
                RememberedScreenAppsRepository(ctx, json),
            )

        val first = openStore()
        first.rememberSatellite(discovered("10.0.0.1", "Box", "abc"))
        first.setSatelliteSharedKey("satellite:mid:abc", "aa".repeat(32))
        assertEquals(setOf("satellite:mid:abc"), first.satelliteSharedKeyIdsFlow.value)
        assertEquals(emptySet<String>(), first.refusedSatelliteIdsFlow.value)

        // PC explicitly refuses this device: drop key and mark refused; survives restart.
        first.forgetSatelliteSharedKey("satellite:mid:abc")
        first.markSatelliteRefused("satellite:mid:abc")
        val afterRestart = openStore()
        assertEquals(emptySet<String>(), afterRestart.satelliteSharedKeyIdsFlow.value)
        assertEquals(setOf("satellite:mid:abc"), afterRestart.refusedSatelliteIdsFlow.value)

        // Re-pairing clears the refusal.
        afterRestart.setSatelliteSharedKey("satellite:mid:abc", "bb".repeat(32))
        assertEquals(emptySet<String>(), afterRestart.refusedSatelliteIdsFlow.value)
        assertEquals(setOf("satellite:mid:abc"), afterRestart.satelliteSharedKeyIdsFlow.value)

        // Backup-restore simulation: remembered PC survives, connection_store keys/refusals excluded.
        backing.keys.removeIf { it.startsWith("satellite_shared_key:") || it.startsWith("satellite_refused:") }
        val restored = openStore()
        assertEquals(listOf("satellite:mid:abc"), restored.rememberedSatellitesFlow.value.map { it.id })
        assertEquals(emptySet<String>(), restored.satelliteSharedKeyIdsFlow.value)
        assertEquals(emptySet<String>(), restored.refusedSatelliteIdsFlow.value)
    }
}
