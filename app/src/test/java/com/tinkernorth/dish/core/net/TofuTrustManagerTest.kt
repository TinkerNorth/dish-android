// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.net

import android.util.Log
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.Unpinned
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.repository.sha256FingerprintHex
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSession

// Exercises the real TOFU trust decision end to end (leaf cert -> fingerprint ->
// pin/match/mismatch) against a real pin repo, with only the certificate mocked.
// The live-socket handshake path remains integration-only.
class TofuTrustManagerTest {
    private val sat = "satellite:mid:test"

    @Before
    fun stubAndroidLog() {
        // TofuTrustManager logs via android.util.Log, which is unmocked under plain JUnit.
        mockkStatic(Log::class)
        every { Log.i(any<String>(), any<String>()) } returns 0
        every { Log.e(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>()) } returns 0
    }

    @After
    fun unstub() {
        unmockkStatic(Log::class)
    }

    private fun chainWith(der: ByteArray): Array<X509Certificate> {
        val cert = mockk<X509Certificate>()
        every { cert.encoded } returns der
        return arrayOf(cert)
    }

    private fun pinRepo(): SatellitePinRepository = SatellitePinRepository(mapBackedPrefs().first)

    private fun fingerprintOf(der: ByteArray): String = sha256FingerprintHex(der)

    @Test
    fun `first contact pins the presented cert and accepts`() {
        val pins = pinRepo()

        TofuTrustManager(sat, pins, Unpinned.FIRST_USE).checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")

        assertEquals(
            "039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81",
            pins.pinnedFingerprint(sat),
        )
    }

    @Test
    fun `same cert on a later contact matches and accepts without re-pinning`() {
        val pins = pinRepo()
        val manager = TofuTrustManager(sat, pins, Unpinned.FIRST_USE)
        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")
        val firstPin = pins.pinnedFingerprint(sat)

        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")

        assertEquals("pin must be unchanged on a match", firstPin, pins.pinnedFingerprint(sat))
    }

    @Test
    fun `a different cert after pinning fails the handshake and the pin is left intact`() {
        val pins = pinRepo()
        val manager = TofuTrustManager(sat, pins, Unpinned.FIRST_USE)
        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")
        val firstPin = pins.pinnedFingerprint(sat)

        assertThrows("an attacker cert must fail the trust manager", CertificateException::class.java) {
            manager.checkServerTrusted(chainWith(byteArrayOf(9, 9, 9)), "ECDHE_ECDSA")
        }
        assertEquals("a mismatch must not overwrite the trusted pin", firstPin, pins.pinnedFingerprint(sat))
    }

    @Test
    fun `an empty chain is rejected`() {
        assertThrows(CertificateException::class.java) {
            TofuTrustManager(sat, pinRepo(), Unpinned.FIRST_USE).checkServerTrusted(emptyArray(), "ECDHE_ECDSA")
        }
        assertThrows(CertificateException::class.java) {
            TofuTrustManager(sat, pinRepo(), Unpinned.FIRST_USE).checkServerTrusted(null, "ECDHE_ECDSA")
        }
    }

    @Test
    fun `a client certificate is never vouched for`() {
        assertThrows(CertificateException::class.java) {
            TofuTrustManager(sat, pinRepo(), Unpinned.FIRST_USE).checkClientTrusted(chainWith(byteArrayOf(1, 2, 3)), "RSA")
        }
    }

    @Test
    fun `a mismatch reports through the onMismatch callback`() {
        val pins = pinRepo()
        val mismatches = MismatchCounter()
        val manager = TofuTrustManager(sat, pins, Unpinned.FIRST_USE, onMismatch = mismatches::record)
        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")

        assertThrows(CertificateException::class.java) {
            manager.checkServerTrusted(chainWith(byteArrayOf(9, 9, 9)), "ECDHE_ECDSA")
        }

        assertEquals(1, mismatches.count)
    }

    @Test
    fun `first use and match never invoke onMismatch`() {
        val pins = pinRepo()
        val mismatches = MismatchCounter()
        val manager = TofuTrustManager(sat, pins, Unpinned.FIRST_USE, onMismatch = mismatches::record)

        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")
        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")

        assertEquals(0, mismatches.count)
    }

    @Test
    fun `a missing certificate does not count as a pin mismatch`() {
        val mismatches = MismatchCounter()
        val manager = TofuTrustManager(sat, pinRepo(), Unpinned.FIRST_USE, onMismatch = mismatches::record)

        assertThrows(CertificateException::class.java) {
            manager.checkServerTrusted(emptyArray(), "ECDHE_ECDSA")
        }

        assertEquals(0, mismatches.count)
    }

    @Test
    fun `a handshake that began before its host was forgotten pins nothing`() {
        // A request already on its way when the person forgot the satellite: its handshake comes
        // after the Forget dropped the pin, and the pin must stay dropped.
        val pins = pinRepo()
        val manager = TofuTrustManager(sat, pins, Unpinned.FIRST_USE)
        pins.forget(sat)

        assertThrows(CertificateException::class.java) {
            manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")
        }

        assertNull(pins.pinnedFingerprint(sat))
        assertFalse(manager.accepted(sessionWith(byteArrayOf(1, 2, 3))))
    }

    @Test
    fun `a pairing that begins after its host was forgotten pins the certificate presented`() {
        val pins = pinRepo()
        pins.pin(sat, fingerprintOf(byteArrayOf(1, 2, 3)))
        pins.forget(sat)

        TofuTrustManager(sat, pins, Unpinned.FIRST_USE).checkServerTrusted(chainWith(byteArrayOf(4, 5, 6)), "ECDHE_ECDSA")

        assertEquals(fingerprintOf(byteArrayOf(4, 5, 6)), pins.pinnedFingerprint(sat))
    }

    // ── Everything a satellite gets but pairing: Unpinned.LAST_PIN ───────────────────────────

    @Test
    fun `after a forget, a request trusts the certificate its host had and pins nothing`() {
        val pins = pinRepo()
        pins.pin(sat, fingerprintOf(byteArrayOf(1, 2, 3)))
        pins.forget(sat)
        val manager = TofuTrustManager(sat, pins, Unpinned.LAST_PIN)

        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")

        assertTrue(manager.accepted(sessionWith(byteArrayOf(1, 2, 3))))
        assertNull(pins.pinnedFingerprint(sat))
    }

    @Test
    fun `a request on its way when its host was forgotten still reaches that host, and pins nothing`() {
        val pins = pinRepo()
        pins.pin(sat, fingerprintOf(byteArrayOf(1, 2, 3)))
        val manager = TofuTrustManager(sat, pins, Unpinned.LAST_PIN)
        pins.forget(sat)

        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")

        assertTrue(manager.accepted(sessionWith(byteArrayOf(1, 2, 3))))
        assertNull(pins.pinnedFingerprint(sat))
    }

    @Test
    fun `after a forget, a request refuses any other certificate and reports the mismatch`() {
        val pins = pinRepo()
        pins.pin(sat, fingerprintOf(byteArrayOf(1, 2, 3)))
        pins.forget(sat)
        val mismatches = MismatchCounter()
        val manager = TofuTrustManager(sat, pins, Unpinned.LAST_PIN, onMismatch = mismatches::record)

        assertThrows(CertificateException::class.java) {
            manager.checkServerTrusted(chainWith(byteArrayOf(9, 9, 9)), "ECDHE_ECDSA")
        }

        assertEquals(1, mismatches.count)
        assertFalse(manager.accepted(sessionWith(byteArrayOf(9, 9, 9))))
        assertNull(pins.pinnedFingerprint(sat))
    }

    @Test
    fun `after a forget of a host that held no pin, a request trusts nothing`() {
        val pins = pinRepo()
        pins.forget(sat)
        val mismatches = MismatchCounter()
        val manager = TofuTrustManager(sat, pins, Unpinned.LAST_PIN, onMismatch = mismatches::record)

        assertThrows(CertificateException::class.java) {
            manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")
        }

        assertEquals("nothing was trusted, so nothing mismatched", 0, mismatches.count)
        assertNull(pins.pinnedFingerprint(sat))
    }

    private class MismatchCounter {
        var count: Int = 0
            private set

        fun record() {
            count++
        }
    }

    @Test
    fun `a request to a host never forgotten and never pinned pins on first use`() {
        // A satellite paired before Dish pinned certificates holds a key and no pin.
        val pins = pinRepo()

        TofuTrustManager(sat, pins, Unpinned.LAST_PIN).checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")

        assertEquals(fingerprintOf(byteArrayOf(1, 2, 3)), pins.pinnedFingerprint(sat))
    }

    @Test
    fun `a request answers to its host's pin, not to what a forget dropped before it`() {
        // Forgotten, then paired again with a new certificate: the new pin rules.
        val pins = pinRepo()
        pins.pin(sat, fingerprintOf(byteArrayOf(1, 2, 3)))
        pins.forget(sat)
        pins.pin(sat, fingerprintOf(byteArrayOf(4, 5, 6)))

        TofuTrustManager(sat, pins, Unpinned.LAST_PIN).checkServerTrusted(chainWith(byteArrayOf(4, 5, 6)), "ECDHE_ECDSA")
        assertThrows(CertificateException::class.java) {
            TofuTrustManager(sat, pins, Unpinned.LAST_PIN).checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")
        }
    }

    @Test
    fun `pins are keyed per host id`() {
        val pins = pinRepo()
        TofuTrustManager("a", pins, Unpinned.FIRST_USE).checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")
        // Same cert presented for a different id is still a first-use pin, not a cross-id match.
        TofuTrustManager("b", pins, Unpinned.FIRST_USE).checkServerTrusted(chainWith(byteArrayOf(4, 5, 6)), "ECDHE_ECDSA")

        // Both were first-use accepts on different ids: no mismatch was logged.
        verify(exactly = 0) { Log.e(any<String>(), any<String>()) }
        assertEquals(64, pins.pinnedFingerprint("a")?.length)
        assertEquals(64, pins.pinnedFingerprint("b")?.length)
    }

    // ── The session verifier: this handshake's verdict, not the store's ──────────────────────

    private fun sessionWith(der: ByteArray): SSLSession {
        val cert = mockk<X509Certificate>()
        every { cert.encoded } returns der
        val session = mockk<SSLSession>()
        every { session.peerCertificates } returns arrayOf<Certificate>(cert)
        return session
    }

    @Test
    fun `the verifier holds the session to the certificate the handshake accepted`() {
        val manager = TofuTrustManager(sat, pinRepo(), Unpinned.FIRST_USE)
        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")

        assertTrue(manager.accepted(sessionWith(byteArrayOf(1, 2, 3))))
        assertFalse(manager.accepted(sessionWith(byteArrayOf(9, 9, 9))))
    }

    @Test
    fun `a pin dropped after the handshake does not fail the session`() {
        // A Forget drops the pin while the unpair it sent is on the wire. The verifier used to read
        // the store again and refuse the session it had just pinned, so the unpair never reached
        // the satellite and the satellite kept a paired ghost row.
        val pins = pinRepo()
        val manager = TofuTrustManager(sat, pins, Unpinned.FIRST_USE)
        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")

        pins.forget(sat)

        assertTrue(manager.accepted(sessionWith(byteArrayOf(1, 2, 3))))
    }

    @Test
    fun `before a handshake, and after a refused one, the verifier accepts nothing`() {
        val pins = pinRepo()
        pins.pin(sat, "039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81")
        val manager = TofuTrustManager(sat, pins, Unpinned.FIRST_USE)
        assertFalse("nothing was accepted yet, pinned or not", manager.accepted(sessionWith(byteArrayOf(1, 2, 3))))

        assertThrows(CertificateException::class.java) {
            manager.checkServerTrusted(chainWith(byteArrayOf(9, 9, 9)), "ECDHE_ECDSA")
        }

        assertFalse(manager.accepted(sessionWith(byteArrayOf(9, 9, 9))))
        assertFalse(manager.accepted(sessionWith(byteArrayOf(1, 2, 3))))
    }

    @Test
    fun `a session without peer certificates, or none at all, is never the accepted one`() {
        val manager = TofuTrustManager(sat, pinRepo(), Unpinned.FIRST_USE)
        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")
        val bare = mockk<SSLSession>()
        every { bare.peerCertificates } returns emptyArray()

        assertFalse(manager.accepted(bare))
        assertFalse(manager.accepted(null))
    }

    @Test
    fun `ReadOnlyProbe with expectedPin verifies match without mutating pins or drops`() {
        val pins = pinRepo()
        val expected = fingerprintOf(byteArrayOf(1, 2, 3))
        pins.pin(sat, fingerprintOf(byteArrayOf(7, 7, 7)))
        pins.forget(sat)
        val dropsBefore = pins.drops(sat)
        val manager = TofuTrustManager(sat, pins, PinPolicy.ReadOnlyProbe(expectedPin = expected))

        manager.checkServerTrusted(chainWith(byteArrayOf(1, 2, 3)), "ECDHE_ECDSA")

        assertTrue(manager.accepted(sessionWith(byteArrayOf(1, 2, 3))))
        assertNull(pins.pinnedFingerprint(sat))
        assertEquals(dropsBefore, pins.drops(sat))
    }

    @Test
    fun `ReadOnlyProbe with expectedPin rejects mismatched cert and fires onMismatch without mutating pins`() {
        val pins = pinRepo()
        val mismatches = MismatchCounter()
        val manager =
            TofuTrustManager(
                sat,
                pins,
                PinPolicy.ReadOnlyProbe(expectedPin = fingerprintOf(byteArrayOf(1, 2, 3))),
                onMismatch = mismatches::record,
            )

        assertThrows(CertificateException::class.java) {
            manager.checkServerTrusted(chainWith(byteArrayOf(9, 9, 9)), "ECDHE_ECDSA")
        }

        assertEquals(1, mismatches.count)
        assertFalse(manager.accepted(sessionWith(byteArrayOf(9, 9, 9))))
        assertNull(pins.pinnedFingerprint(sat))
        assertEquals(0, pins.drops(sat))
    }

    @Test
    fun `ReadOnlyProbe without expectedPin accepts valid leaf without writing to pins or drops`() {
        val pins = pinRepo()
        val manager = TofuTrustManager(sat, pins, PinPolicy.ReadOnlyProbe(expectedPin = null))

        manager.checkServerTrusted(chainWith(byteArrayOf(4, 5, 6)), "ECDHE_ECDSA")

        assertTrue(manager.accepted(sessionWith(byteArrayOf(4, 5, 6))))
        assertNull(pins.pinnedFingerprint(sat))
        assertEquals(0, pins.drops(sat))
        assertThrows(CertificateException::class.java) {
            TofuTrustManager(sat, pins, PinPolicy.ReadOnlyProbe(expectedPin = null)).checkServerTrusted(emptyArray(), "ECDHE_ECDSA")
        }
    }
}
