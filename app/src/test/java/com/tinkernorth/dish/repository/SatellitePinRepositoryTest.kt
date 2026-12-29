// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import com.tinkernorth.dish.core.net.TofuVerdict
import com.tinkernorth.dish.core.net.Unpinned
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SatellitePinRepositoryTest {
    @Test
    fun `pin then read round-trips a fingerprint by address`() {
        val (ctx, _) = mapBackedPrefs()
        val repo = SatellitePinRepository(ctx)
        repo.pin("10.0.0.1", "deadbeef")
        assertEquals("deadbeef", repo.pinnedFingerprint("10.0.0.1"))
    }

    @Test
    fun `pinnedFingerprint for an unknown address is null`() {
        val (ctx, _) = mapBackedPrefs()
        val repo = SatellitePinRepository(ctx)
        assertNull(repo.pinnedFingerprint("10.0.0.99"))
    }

    @Test
    fun `pins survive into a fresh repo over the same prefs`() {
        val (ctx, store) = mapBackedPrefs()
        SatellitePinRepository(ctx).pin("10.0.0.1", "AABB")

        val repo2 = SatellitePinRepository(mapBackedPrefs(store).first)
        assertEquals("AABB", repo2.pinnedFingerprint("10.0.0.1"))
    }

    @Test
    fun `forget drops one pin and leaves the others`() {
        val (ctx, _) = mapBackedPrefs()
        val repo = SatellitePinRepository(ctx)
        repo.pin("10.0.0.1", "AA")
        repo.pin("10.0.0.2", "BB")

        repo.forget("10.0.0.1")

        assertNull(repo.pinnedFingerprint("10.0.0.1"))
        assertEquals("BB", repo.pinnedFingerprint("10.0.0.2"))
    }

    @Test
    fun `forget counts its drops and keeps what the latest one took, for this process only`() {
        val (ctx, store) = mapBackedPrefs()
        val repo = SatellitePinRepository(ctx)
        repo.pin("10.0.0.1", "AA")

        repo.forget("10.0.0.1")
        assertEquals(1, repo.drops("10.0.0.1"))
        assertEquals(TofuVerdict.MATCH, repo.settle("10.0.0.1", "AA", Unpinned.LAST_PIN, dropsAtStart = 1))

        repo.forget("10.0.0.1")
        assertEquals(2, repo.drops("10.0.0.1"))
        assertEquals(0, repo.drops("10.0.0.2"))
        // The second drop found no pin, so nothing is left to trust.
        assertEquals(TofuVerdict.FORGOTTEN, repo.settle("10.0.0.1", "AA", Unpinned.LAST_PIN, dropsAtStart = 2))
        assertEquals(0, SatellitePinRepository(mapBackedPrefs(store).first).drops("10.0.0.1"))
    }

    @Test
    fun `settle writes the pin a first use earns, and nothing else`() {
        val (ctx, _) = mapBackedPrefs()
        val repo = SatellitePinRepository(ctx)

        assertEquals(TofuVerdict.TRUST_FIRST_USE, repo.settle("10.0.0.1", "AA", Unpinned.FIRST_USE, dropsAtStart = 0))
        assertEquals("AA", repo.pinnedFingerprint("10.0.0.1"))
        assertEquals(TofuVerdict.MISMATCH, repo.settle("10.0.0.1", "BB", Unpinned.FIRST_USE, dropsAtStart = 0))
        assertEquals("AA", repo.pinnedFingerprint("10.0.0.1"))

        repo.forget("10.0.0.1")
        assertEquals(TofuVerdict.FORGOTTEN, repo.settle("10.0.0.1", "AA", Unpinned.FIRST_USE, dropsAtStart = 0))
        assertEquals(TofuVerdict.MATCH, repo.settle("10.0.0.1", "AA", Unpinned.LAST_PIN, dropsAtStart = 0))
        assertNull(repo.pinnedFingerprint("10.0.0.1"))
    }

    @Test
    fun `distinct satellites keep isolated pins`() {
        val (ctx, _) = mapBackedPrefs()
        val repo = SatellitePinRepository(ctx)
        repo.pin("10.0.0.1", "1111")
        repo.pin("10.0.0.2", "2222")

        assertEquals("1111", repo.pinnedFingerprint("10.0.0.1"))
        assertEquals("2222", repo.pinnedFingerprint("10.0.0.2"))
    }

    @Test
    fun `the pins an older version filed under a satellite's id are gone once the store opens, and only those`() {
        // Until 2.10.0 a capabilities read filed a second pin under the satellite's id, which no
        // Forget dropped. Nothing files one there now.
        val (ctx, store) =
            mapBackedPrefs(
                mutableMapOf(
                    "satellite_cert_pin:satellite:mid:abc" to "AA",
                    "satellite_cert_pin:satellite:10.0.0.9:9876" to "BB",
                    "satellite_cert_pin:10.0.0.1" to "CC",
                    "satellite_cert_pin:moonlight:host-1" to "DD",
                    "satellite_shared_key:satellite:mid:abc" to "sealed:00",
                ),
            )

        assertEquals("CC", SatellitePinRepository(ctx).pinnedFingerprint("10.0.0.1"))

        assertEquals(
            setOf(
                "satellite_cert_pin:10.0.0.1",
                "satellite_cert_pin:moonlight:host-1",
                "satellite_shared_key:satellite:mid:abc",
            ),
            store.keys,
        )
    }

    @Test
    fun `pin does not leak into a sibling shared-key repo over the same prefs`() {
        // Both repos co-tenant the connection_store prefs file under different key prefixes.
        val (ctx, store) = mapBackedPrefs()
        SatellitePinRepository(ctx).pin("10.0.0.1", "CAFE")

        val keys = SatelliteSharedKeyRepository(mapBackedPrefs(store).first, ReversingSealer())
        assertNull("cert pin must not surface as a shared key", keys.get("10.0.0.1"))
        assertNotNull(SatellitePinRepository(mapBackedPrefs(store).first).pinnedFingerprint("10.0.0.1"))
    }
}
