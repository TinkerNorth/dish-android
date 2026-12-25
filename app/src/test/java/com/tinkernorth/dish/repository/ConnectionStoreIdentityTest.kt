// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import com.tinkernorth.dish.core.model.DiscoveredServer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectionStoreIdentityTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun newStore(): ConnectionStore {
        val (ctx, _) = mapBackedPrefs()
        val satellites = RememberedSatelliteRepository(ctx, json)
        val bt = RememberedBtRepository(ctx, json)
        val keys = SatelliteSharedKeyRepository(ctx, ReversingSealer())
        return ConnectionStore(
            satellites,
            bt,
            keys,
            SatellitePinRepository(ctx),
            RememberedScreenGrantRepository(ctx, json),
            RememberedScreenAppsRepository(ctx, json),
        )
    }

    private fun server(
        machineId: String,
        ip: String,
        name: String = "Pc",
    ) = DiscoveredServer(name = name, ip = ip, udpPort = 9876, machineId = machineId)

    @Test
    fun `the same machine at a new IP stays one row under its stable id`() {
        val store = newStore()
        store.rememberSatellite(server(machineId = "m1", ip = "10.0.0.5"))
        store.rememberSatellite(server(machineId = "m1", ip = "10.0.0.99"))

        assertEquals(1, store.remembered().size)
        assertEquals("satellite:mid:m1", store.remembered().single().id)
        assertEquals("10.0.0.99", store.remembered().single().ip)
    }

    private val granted = RememberedScreenGrant("satellite:mid:m1", granted = true)

    @Test
    fun `what a PC answered about its screen goes with its key and with its row`() {
        val store = newStore()
        store.screenGrants.put(granted)
        store.screenGrants.put(granted.copy(id = "satellite:mid:m2"))
        store.forgetSatelliteSharedKey("satellite:mid:m1")
        assertEquals(setOf("satellite:mid:m2"), store.screenGrants.entries.value.keys)
        store.forgetSatellite("satellite:mid:m2", reachedAt = null)
        assertEquals(emptyMap<String, RememberedScreenGrant>(), store.screenGrants.entries.value)
    }

    @Test
    fun `what a PC answered about its screen follows it to a new id`() {
        val store = newStore()
        store.rememberSatellite(server(machineId = "", ip = "10.0.0.5"))
        val legacy = store.remembered().single().id
        store.screenGrants.put(RememberedScreenGrant(legacy, granted = false, denyReason = "disabledByHost"))
        store.rememberSatellite(server(machineId = "m1", ip = "10.0.0.5"))
        val stable = "satellite:mid:m1"
        assertEquals(
            mapOf(stable to RememberedScreenGrant(stable, granted = false, denyReason = "disabledByHost")),
            store.screenGrants.entries.value,
        )
    }

    @Test
    fun `what a PC answered about its screen follows an address typed by hand`() {
        val store = newStore()
        store.rememberSatellite(server(machineId = "", ip = "10.0.0.5"))
        val before = store.remembered().single().id
        store.screenGrants.put(RememberedScreenGrant(before, granted = true))
        store.updateSatelliteAddress(before, "10.0.0.6", udpPort = 9876, httpPort = 9443, pairPort = 9443)
        val after = store.remembered().single().id
        assertEquals(mapOf(after to RememberedScreenGrant(after, granted = true)), store.screenGrants.entries.value)
    }

    @Test
    fun `two different machines stay two rows`() {
        val store = newStore()
        store.rememberSatellite(server(machineId = "m1", ip = "10.0.0.5", name = "A"))
        store.rememberSatellite(server(machineId = "m2", ip = "10.0.0.5", name = "B"))

        assertEquals(2, store.remembered().size)
    }

    @Test
    fun `the pairing key is keyed on the same stable id and dies with forget`() {
        val store = newStore()
        store.rememberSatellite(server(machineId = "m1", ip = "10.0.0.5"))
        store.setSatelliteSharedKey("satellite:mid:m1", "aa".repeat(32))
        assertEquals("aa".repeat(32), store.satelliteSharedKey("satellite:mid:m1"))

        store.forgetSatellite("satellite:mid:m1", reachedAt = null)

        assertNull(store.satelliteSharedKey("satellite:mid:m1"))
        assertEquals(0, store.remembered().size)
    }

    @Test
    fun `identity upgrade migrates the legacy row's pairing key so no re-pair is forced`() {
        val store = newStore()
        // Box first remembered before it advertised a machineId (legacy ip:port id).
        store.rememberSatellite(server(machineId = "", ip = "10.0.0.5"))
        val legacyId = "satellite:10.0.0.5:9876"
        store.setSatelliteSharedKey(legacyId, "aa".repeat(32))

        store.rememberSatellite(server(machineId = "m1", ip = "10.0.0.5"))

        assertEquals(listOf("satellite:mid:m1"), store.remembered().map { it.id })
        assertEquals("aa".repeat(32), store.satelliteSharedKey("satellite:mid:m1"))
        assertNull(store.satelliteSharedKey(legacyId))
    }

    @Test
    fun `identity upgrade keeps the stable row's own key and purges the legacy one`() {
        val store = newStore()
        store.rememberSatellite(server(machineId = "", ip = "10.0.0.5"))
        val legacyId = "satellite:10.0.0.5:9876"
        store.setSatelliteSharedKey(legacyId, "bb".repeat(32))
        // The box was meanwhile (re-)paired under its stable id: that key wins.
        store.setSatelliteSharedKey("satellite:mid:m1", "aa".repeat(32))

        store.rememberSatellite(server(machineId = "m1", ip = "10.0.0.5"))

        assertEquals(listOf("satellite:mid:m1"), store.remembered().map { it.id })
        assertEquals("aa".repeat(32), store.satelliteSharedKey("satellite:mid:m1"))
        assertNull(store.satelliteSharedKey(legacyId))
    }

    @Test
    fun `a beacon without machineId refreshes the known stable row instead of minting a ghost`() {
        val store = newStore()
        store.rememberSatellite(server(machineId = "m1", ip = "10.0.0.5", name = "Old"))

        store.rememberSatellite(server(machineId = "", ip = "10.0.0.5", name = "New"))

        assertEquals(listOf("satellite:mid:m1"), store.remembered().map { it.id })
        assertEquals("New", store.remembered().single().name)
    }
}
