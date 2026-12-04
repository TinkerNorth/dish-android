// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.repository.sha256FingerprintHex
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// After a Forget, what Dish still sends for the forgotten satellite reaches that satellite and no
// other computer, and pins nothing: only a new pairing pins a computer at its address again. Real
// handshakes with satellites on loopback, which share one address as two computers taking turns at
// it do.
class SatelliteForgetTrustTest {
    private val pins = SatellitePinRepository(mapBackedPrefs().first)
    private val client = SatelliteHttpClient(pins)
    private val forgottenCertificate = LoopbackSatellite.certificate()
    private val forgotten = LoopbackSatellite(forgottenCertificate)
    private val nextCertificate = LoopbackSatellite.certificate()
    private val next = LoopbackSatellite(nextCertificate)

    @After
    fun close() {
        forgotten.close()
        next.close()
    }

    private fun fingerprintOf(held: HeldCertificate): String = sha256FingerprintHex(held.certificate.encoded)

    private fun pairedThenForgotten() {
        pins.pin(ADDRESS, fingerprintOf(forgottenCertificate))
        pins.forget(ADDRESS)
    }

    @Test
    fun `after a Forget, the unpair and the session's release reach the forgotten satellite and pin nothing`() {
        pairedThenForgotten()

        val unpair = client.unpair(ADDRESS, forgotten.port, DEVICE_ID, PROOF)
        val release = client.disconnect(ADDRESS, forgotten.port, CONNECTION_ID, DEVICE_ID, PROOF)

        assertEquals(HTTP_OK, unpair.status)
        assertEquals(HTTP_OK, release.status)
        assertEquals(
            listOf("DELETE /api/pair HTTP/1.1", "DELETE /api/connections/$CONNECTION_ID HTTP/1.1"),
            forgotten.requestLines,
        )
        assertNull(pins.pinnedFingerprint(ADDRESS))
    }

    @Test
    fun `after a Forget, nothing sent for the forgotten satellite reaches another computer at its address`() {
        pairedThenForgotten()

        val unpair = client.unpair(ADDRESS, next.port, DEVICE_ID, PROOF)
        val read = client.getServerCapabilities(ADDRESS, next.port)

        assertEquals(0, unpair.status)
        assertEquals(0, read.status)
        assertTrue("the other computer must never see a request: ${next.requestLines}", next.requestLines.isEmpty())
        assertNull(pins.pinnedFingerprint(ADDRESS))
    }

    @Test
    fun `after a Forget, reads of the forgotten satellite pin nothing`() {
        pairedThenForgotten()

        client.getCatalog(ADDRESS, forgotten.port, ACCEPT_LANGUAGE, etag = null)
        client.getServerCapabilities(ADDRESS, forgotten.port)

        assertEquals(
            listOf("GET /api/catalog HTTP/1.1", "GET /api/server/capabilities HTTP/1.1"),
            forgotten.requestLines,
        )
        assertNull(pins.pinnedFingerprint(ADDRESS))
    }

    @Test
    fun `after a Forget, pairing pins the computer now at the address`() {
        pairedThenForgotten()

        val pairing = client.pair(ADDRESS, next.port, DEVICE_ID, DEVICE_NAME, PIN)

        assertEquals(HTTP_OK, pairing.status)
        assertEquals(listOf("POST /api/pair HTTP/1.1"), next.requestLines)
        assertEquals(fingerprintOf(nextCertificate), pins.pinnedFingerprint(ADDRESS))
    }

    @Test
    fun `after a Forget, the status poll of a pairing the satellite approves pins the computer now at the address`() {
        pairedThenForgotten()

        val poll = client.pairStatus(ADDRESS, next.port, DEVICE_ID)

        assertEquals(HTTP_OK, poll.status)
        assertEquals(fingerprintOf(nextCertificate), pins.pinnedFingerprint(ADDRESS))
    }

    @Test
    fun `once a pairing has pinned the computer now at the address, every request reaches it`() {
        pairedThenForgotten()
        client.pair(ADDRESS, next.port, DEVICE_ID, DEVICE_NAME, PIN)

        val session = client.getSession(ADDRESS, next.port, CONNECTION_ID, DEVICE_ID, PROOF)

        assertEquals(HTTP_OK, session.status)
        assertEquals(fingerprintOf(nextCertificate), pins.pinnedFingerprint(ADDRESS))
    }

    private companion object {
        const val ADDRESS = LoopbackSatellite.ADDRESS
        const val DEVICE_ID = "device-1"
        const val DEVICE_NAME = "Phone"
        const val PROOF = "proof"
        const val PIN = "1234"
        const val CONNECTION_ID = "c1"
        const val ACCEPT_LANGUAGE = "en"
        const val HTTP_OK = 200
    }
}
