// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.NoOpCoreLogSink
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.URI
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSession

// The hostname verifier a connection installs is the handshake's own: it holds the session to the
// certificate TofuTrustManager accepted inside that handshake (TofuTrustManagerTest pins what that
// means) and never reads the pin store or pins itself. Every case goes through the verifier
// openConnection installs, so a connection wired to anything weaker fails here. Opening a
// connection does not touch the network; nothing here connects.
class SatelliteHttpClientVerifierTest {
    private val pinnedDer = byteArrayOf(1, 2, 3)
    private val satelliteUrl = URI("https://192.0.2.1:47990/api/connections").toURL()
    private val lanHost = "192.0.2.1"

    private fun sessionWith(der: ByteArray): SSLSession {
        val cert = mockk<X509Certificate>()
        every { cert.encoded } returns der
        val session = mockk<SSLSession>()
        every { session.peerCertificates } returns arrayOf<Certificate>(cert)
        return session
    }

    private fun pinRepo(): SatellitePinRepository = SatellitePinRepository(mapBackedPrefs().first)

    private fun ignoreMismatch() = Unit

    private fun opened(pins: SatellitePinRepository): HttpsURLConnection =
        SatelliteHttpClient(pins).openConnection(satelliteUrl, "GET", lanHost, Unpinned.LAST_PIN, ::ignoreMismatch)

    private fun installedVerifier(pins: SatellitePinRepository): HostnameVerifier = opened(pins).hostnameVerifier

    @Test
    fun `before its handshake, the installed verifier accepts nothing, the pinned cert included`() {
        // A verifier that read the pin store would take the pinned certificate here. This one holds
        // the session to what its own handshake accepted, and no handshake has run.
        val pins = pinRepo()
        pins.pin(lanHost, sha256FingerprintHex(pinnedDer))

        assertFalse(installedVerifier(pins).verify(lanHost, sessionWith(pinnedDer)))
    }

    @Test
    fun `the verifier never pins, pinning is the trust manager's job`() {
        val pins = pinRepo()

        assertFalse(installedVerifier(pins).verify(lanHost, sessionWith(pinnedDer)))
        assertNull(pins.pinnedFingerprint(lanHost))
    }

    @Test
    fun `a session without peer certificates is rejected`() {
        val session = mockk<SSLSession>()
        every { session.peerCertificates } returns emptyArray()

        assertFalse(installedVerifier(pinRepo()).verify(lanHost, session))
    }

    @Test
    fun `a missing session is rejected`() {
        assertFalse(installedVerifier(pinRepo()).verify(lanHost, null))
    }

    @Test
    fun `the connection's socket factory is the handshake's own, not the platform default`() {
        assertNotSame(HttpsURLConnection.getDefaultSSLSocketFactory(), opened(pinRepo()).sslSocketFactory)
    }

    @Test
    fun `readBoundedBytes returns exact bytes up to maxBytes and null on overflow`() {
        val exact = ByteArray(16) { it.toByte() }
        val ok = readBoundedBytes(exact.inputStream(), maxBytes = 16)
        assertArrayEquals(exact, ok)

        val tooLarge = ByteArray(17) { it.toByte() }
        assertNull(readBoundedBytes(tooLarge.inputStream(), maxBytes = 16))
    }

    @Test
    fun `truncated Content-Length text and binary Satellite responses are rejected as unreachable`() {
        val truncatedTextConn =
            mockk<HttpsURLConnection>(relaxed = true) {
                every { responseCode } returns 200
                every { contentEncoding } returns null
                every { contentLengthLong } returns 100L
                every { inputStream } returns "{\"ok\":true".toByteArray(Charsets.UTF_8).inputStream()
            }
        val textClient =
            SatelliteHttpClient(
                pins = pinRepo(),
                log = NoOpCoreLogSink(),
                watch = {},
                dial = { truncatedTextConn },
            )
        val textReply = textClient.getServerCapabilities(lanHost, 9877)
        assertEquals(0, textReply.status)

        val truncatedBinConn =
            mockk<HttpsURLConnection>(relaxed = true) {
                every { responseCode } returns 200
                every { contentEncoding } returns null
                every { contentLengthLong } returns 64L
                every { contentType } returns "image/png"
                every { inputStream } returns ByteArray(16) { 1 }.inputStream()
            }
        val binClient =
            SatelliteHttpClient(
                pins = pinRepo(),
                log = NoOpCoreLogSink(),
                watch = {},
                dial = { truncatedBinConn },
            )
        val binReply =
            binClient.screenBytes(
                ip = lanHost,
                port = 9877,
                route = ScreenRoute.AppArt("app1", ScreenRoute.ART_VARIANT_COVER),
                deviceId = "dev-1",
                hmacProof = "proof",
                acceptLanguage = "en",
            )
        assertEquals(0, binReply.status)
        assertEquals(0, binReply.bytes.size)
    }

    @Test
    fun `304 Not Modified and 204 No Content with non-zero Content-Length are not rejected as truncated`() {
        val notModifiedConn =
            mockk<HttpsURLConnection>(relaxed = true) {
                every { responseCode } returns 304
                every { contentEncoding } returns null
                every { contentLengthLong } returns 4096L
                every { getHeaderField("ETag") } returns "\"etag-v1\""
                every { inputStream } returns ByteArray(0).inputStream()
                every { errorStream } returns null
            }
        val textClient =
            SatelliteHttpClient(
                pins = pinRepo(),
                log = NoOpCoreLogSink(),
                watch = {},
                dial = { notModifiedConn },
            )
        val notModifiedReply = textClient.getCatalog(lanHost, 9877, acceptLanguage = "en", etag = "\"etag-v1\"")
        assertEquals(304, notModifiedReply.status)
        assertEquals("\"etag-v1\"", notModifiedReply.etag)
        assertEquals("", notModifiedReply.body)

        val noContentConn =
            mockk<HttpsURLConnection>(relaxed = true) {
                every { responseCode } returns 204
                every { contentEncoding } returns null
                every { contentLengthLong } returns 128L
                every { inputStream } returns ByteArray(0).inputStream()
                every { errorStream } returns null
            }
        val noContentClient =
            SatelliteHttpClient(
                pins = pinRepo(),
                log = NoOpCoreLogSink(),
                watch = {},
                dial = { noContentConn },
            )
        val noContentText = noContentClient.getServerCapabilities(lanHost, 9877)
        assertEquals(204, noContentText.status)

        val noContentBin =
            noContentClient.screenBytes(
                ip = lanHost,
                port = 9877,
                route = ScreenRoute.AppArt("app1", ScreenRoute.ART_VARIANT_COVER),
                deviceId = "dev-1",
                hmacProof = "proof",
                acceptLanguage = "en",
            )
        assertEquals(204, noContentBin.status)
        assertEquals(0, noContentBin.bytes.size)
    }
}
