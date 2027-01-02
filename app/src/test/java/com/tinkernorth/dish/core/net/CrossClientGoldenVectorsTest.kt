// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.net.moonlight.parseMoonlightCert
import com.tinkernorth.dish.core.net.moonlight.parseResponseHead
import com.tinkernorth.dish.core.net.moonlight.sha256FingerprintHex
import com.tinkernorth.dish.core.net.moonlight.signatureOf
import com.tinkernorth.dish.source.connection.moonlight.MoonlightHttp11Client
import com.tinkernorth.dish.ui.connections.HostPortProblem
import com.tinkernorth.dish.ui.connections.HostPortResult
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.parseHostPort
import com.tinkernorth.dish.ui.kit.fallbackMonogramFor
import com.tinkernorth.dish.ui.main.parseDishDeepLinkParts
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.cert.CertificateException
import java.time.Instant
import java.util.Base64
import java.util.Locale

/**
 * Cross-client golden-vector contract parity suite (`103a` §4.3) verifying:
 * 1. Canonical 34-vector `D-115` `FallbackArt` monogram JSON (`fallback-art-monogram.json`).
 * 2. `HostAddressParser` edge vectors (IPv4, bracketed IPv6, zone IDs, CGNAT, octal/hex rejection).
 * 3. Moonlight RTSP / HTTP / mDNS `0xC0 0x0C` & malformed DER / Y2050 `GeneralizedTime` ASN.1 cert.
 * 4. Protocol v6/v7/v8 negative & boundary rejection vectors.
 */
class CrossClientGoldenVectorsTest {
    private val goldenJson = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class MonogramContract(
        val decision: String,
        val vectors: List<MonogramVector>,
    )

    @Serializable
    private data class MonogramVector(
        val id: Int,
        val title: String,
        val monogram: String,
    )

    @Test
    fun `D-115 fallback-art-monogram json matches all 34 canonical cross-client vectors`() {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("contracts/fallback-art-monogram.json"))
        val contract =
            goldenJson.decodeFromString(
                MonogramContract.serializer(),
                stream.bufferedReader(Charsets.UTF_8).use { it.readText() },
            )
        assertEquals("D-115", contract.decision)
        assertEquals(34, contract.vectors.size)
        val savedLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            for (v in contract.vectors) {
                val actual = fallbackMonogramFor(v.title)
                assertEquals("D-115 vector #${v.id} '${v.title}'", v.monogram, actual)
            }
        } finally {
            Locale.setDefault(savedLocale)
        }
    }

    @Test
    fun `HostAddressParser matches cross-client accepted and rejected edge vectors`() {
        val valid =
            listOf(
                Triple("192.168.1.20", ParsedHostPort("192.168.1.20", 9443, isIpv6 = false), "IPv4 default"),
                Triple("100.64.0.1", ParsedHostPort("100.64.0.1", 9443, isIpv6 = false), "Tailscale CGNAT"),
                Triple("100.64.0.1:65535", ParsedHostPort("100.64.0.1", 65535, isIpv6 = false), "max port"),
                Triple("100.64.0.1:1", ParsedHostPort("100.64.0.1", 1, isIpv6 = false), "min port"),
                Triple("gaming-pc.local", ParsedHostPort("gaming-pc.local", 9443, isIpv6 = false), "mDNS .local"),
                Triple("gaming-pc.local:47989", ParsedHostPort("gaming-pc.local", 47989, isIpv6 = false), "mDNS with port"),
                Triple("[::1]:9876", ParsedHostPort("::1", 9876, isIpv6 = true), "bracketed IPv6 loopback"),
                Triple("[fe80::1%eth0]", ParsedHostPort("fe80::1%eth0", 9443, isIpv6 = true), "IPv6 link-local zone"),
                Triple("[fe80::1%eth0]:9443", ParsedHostPort("fe80::1%eth0", 9443, isIpv6 = true), "IPv6 link-local zone + port"),
                Triple("fe80::1%eth0", ParsedHostPort("fe80::1%eth0", 9443, isIpv6 = true), "bare IPv6 link-local zone"),
                Triple("fe80::1%br-lan_0.1", ParsedHostPort("fe80::1%br-lan_0.1", 9443, isIpv6 = true), "bare IPv6 zone punctuation"),
            )
        for ((raw, expected, label) in valid) {
            assertEquals(label, HostPortResult.Accepted(expected), parseHostPort(raw, defaultPort = 9443))
        }
        assertTrue(isPrivateLanHost("100.64.0.1"))
        assertTrue(isPrivateLanHost("gaming-pc.local"))

        val invalid =
            listOf(
                "" to HostPortProblem.HOST_MISSING,
                "   \t\r\n" to HostPortProblem.HOST_MISSING,
                "0177.0.0.1" to HostPortProblem.HOST_INVALID,
                "0x7f000001" to HostPortProblem.HOST_INVALID,
                "0x7f.0.0.1" to HostPortProblem.HOST_INVALID,
                "192.168.1.1:0" to HostPortProblem.PORT_INVALID,
                "192.168.1.1:65536" to HostPortProblem.PORT_INVALID,
                "192.168.1.1:-1" to HostPortProblem.PORT_INVALID,
                "192.168.1.1:+80" to HostPortProblem.PORT_INVALID,
                "[::1]:0" to HostPortProblem.PORT_INVALID,
                "[::1]:65536" to HostPortProblem.PORT_INVALID,
                "[::1]:+80" to HostPortProblem.PORT_INVALID,
                "[fe80::1%]" to HostPortProblem.HOST_INVALID,
                "fe80::1%" to HostPortProblem.HOST_INVALID,
                "fe80::1%eth0:9443" to HostPortProblem.HOST_INVALID,
                "fe80::1%eth0/api?x=1#frag" to HostPortProblem.HOST_INVALID,
                "fe80::1%eth0\r\nHost: evil" to HostPortProblem.HOST_INVALID,
                "fe80::1%eth0%eth1" to HostPortProblem.HOST_INVALID,
                "192.168.1.1\r\nEvil" to HostPortProblem.HOST_INVALID,
                "192.168.1.1/api?x=1" to HostPortProblem.HOST_INVALID,
                "user@192.168.1.1" to HostPortProblem.HOST_INVALID,
                "host.local." to HostPortProblem.HOST_INVALID,
            )
        for ((raw, expected) in invalid) {
            assertEquals("raw='$raw'", HostPortResult.Rejected(expected), parseHostPort(raw, defaultPort = 9443))
        }
        assertTrue(parseHostPort("192.168.1.1\r\nHost: evil", defaultPort = 9443) is HostPortResult.Rejected)
        // Deep-link control-char & bad-version rejection.
        assertNull(parseDishDeepLinkParts("dish", "pair-relay", queryParams = mapOf("pin" to "1234", "host" to "\r\n")))
        assertNull(parseDishDeepLinkParts("dish", "pc", pathSegments = listOf("bad\r\nid")))
    }

    @Test
    fun `Moonlight RTSP, HTTP framing, malformed DER 0xC0 0x0C, and Y2050 GeneralizedTime cert vectors hold`() {
        val rtspUpper =
            parseResponseHead(
                listOf(
                    "RTSP/1.0 200 OK",
                    "CSEQ: 7",
                    "Transport: unicast;SERVER_PORT=48010;mode=play",
                    "X-SS-Connect-Data: 4270471497",
                ),
            )
        assertNotNull(rtspUpper)
        assertEquals(48010, rtspUpper!!.serverPort())
        assertEquals(4_270_471_497L.toInt(), rtspUpper.enetConnectData())

        // Out-of-range RTSP server_port (0 and 65536) rejected.
        assertNull(parseResponseHead(listOf("RTSP/1.0 200 OK", "Transport: unicast;server_port=0"))!!.serverPort())
        assertNull(parseResponseHead(listOf("RTSP/1.0 200 OK", "Transport: unicast;server_port=65536"))!!.serverPort())
        assertNull(parseResponseHead(listOf("HTTP/1.1 200 OK")))

        // HTTP/1.1 framing rejects conflicting Content-Length, >1 MiB body without Content-Length, truncated chunked, compound TE.
        val http = MoonlightHttp11Client(connectTimeoutMs = 100, defaultReadTimeoutMs = 100)
        val conflicting = "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nContent-Length: 8\r\n\r\n12345678"
        assertEquals(0, http.readReply(ByteArrayInputStream(conflicting.toByteArray(Charsets.ISO_8859_1))).status)
        val truncatedChunked = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\nA\r\nabc"
        assertEquals(0, http.readReply(ByteArrayInputStream(truncatedChunked.toByteArray(Charsets.ISO_8859_1))).status)
        val compoundTe = "HTTP/1.1 200 OK\r\nTransfer-Encoding: gzip, chunked\r\n\r\n0\r\n\r\n"
        assertEquals(0, http.readReply(ByteArrayInputStream(compoundTe.toByteArray(Charsets.ISO_8859_1))).status)
        val oversizedHeader = "HTTP/1.1 200 OK\r\n" + "X-Pad: " + "a".repeat(20_000) + "\r\n\r\n"
        assertEquals(0, http.readReply(ByteArrayInputStream(oversizedHeader.toByteArray(Charsets.ISO_8859_1))).status)

        // Malformed DER including mDNS self-pointer pattern (0xC0 0x0C) and indefinite length (0x80) rejected.
        val badDers =
            listOf(
                byteArrayOf(),
                byteArrayOf(0x30),
                byteArrayOf(0x30, 0x80.toByte(), 0x00, 0x00),
                byteArrayOf(0xC0.toByte(), 0x0C, 0xC0.toByte(), 0x0C),
            )
        for (der in badDers) {
            val pem = "-----BEGIN CERTIFICATE-----\n${Base64.getEncoder().encodeToString(der)}\n-----END CERTIFICATE-----\n"
            assertThrows(CertificateException::class.java) {
                parseMoonlightCert(pem)
            }
        }

        // Y2050 GeneralizedTime ASN.1 X.509 certificate parses cleanly (RFC 5280 §4.1.2.5.2).
        val y2050Cert =
            HeldCertificate
                .Builder()
                .commonName("NVIDIA GameStream Client")
                .validityInterval(
                    Instant.parse("2026-01-01T00:00:00Z").toEpochMilli(),
                    Instant.parse("2050-06-15T12:00:00Z").toEpochMilli(),
                ).build()
        val pem = y2050Cert.certificatePem()
        val parsed = parseMoonlightCert(pem)
        assertTrue(parsed.notAfter.toInstant().isAfter(Instant.parse("2050-01-01T00:00:00Z")))
        assertTrue(signatureOf(pem).isNotEmpty())
        assertEquals(64, sha256FingerprintHex(pem).length)
    }

    @Test
    fun `Protocol v6 v7 v8 negative and boundary rejection vectors hold`() {
        // SessionCrypto boundary validation.
        val goodKey = ByteArray(PAIRING_KEY_BYTES) { it.toByte() }
        val goodSaltV6 = ByteArray(SESSION_SALT_BYTES) { 1 }
        val goodSaltV7 = ByteArray(SESSION_SALT_BYTES_V7) { 2 }
        val goodToken = ByteArray(TOKEN_BYTES) { 3 }
        assertEquals(32, deriveSessionKey(goodKey, goodSaltV6, goodToken).size)
        assertEquals(32, deriveSessionKey(goodKey, goodSaltV7, goodToken).size)
        assertFalse(isValidSessionSaltSize(0))
        assertFalse(isValidSessionSaltSize(16))
        assertThrows(IllegalArgumentException::class.java) { deriveSessionKey(ByteArray(31), goodSaltV6, goodToken) }
        assertThrows(IllegalArgumentException::class.java) { deriveSessionKey(goodKey, ByteArray(12), goodToken) }
        assertThrows(IllegalArgumentException::class.java) { deriveSessionKey(goodKey, goodSaltV6, ByteArray(3)) }

        // Protocol version boundaries.
        assertEquals(DishProtocolCompat.UNKNOWN, dishProtocolCompatFor(null))
        assertEquals(DishProtocolCompat.UNKNOWN, dishProtocolCompatFor(0))
        assertEquals(DishProtocolCompat.UNKNOWN, dishProtocolCompatFor(-1))
        assertEquals(DishProtocolCompat.SATELLITE_UPDATE_REQUIRED, dishProtocolCompatFor(1, min = 2, current = 8))
        assertEquals(DishProtocolCompat.SATELLITE_UPDATE_AVAILABLE, dishProtocolCompatFor(6, min = 1, current = 8))
        assertEquals(DishProtocolCompat.CURRENT, dishProtocolCompatFor(8, min = 1, current = 8))
        assertEquals(DishProtocolCompat.APP_UPDATE_REQUIRED, dishProtocolCompatFor(9, min = 1, current = 8))
        assertNull(dishProtocolSpeakFor(1, min = 2, current = 8))
        assertEquals(8, dishProtocolSpeakFor(null, min = 1, current = 8))
        assertEquals(8, dishProtocolSpeakFor(99, min = 1, current = 8))

        // Protocol v8 forward-compatibility (unknown JSON fields) & malformed/unreachable refusals.
        val json = Json { ignoreUnknownKeys = true }
        val futureBody =
            """{"epoch":7,"protocolVersion":8,"futureFlag":true,"video":{"on":"self","futureArr":[1,2]},""" +
                """"audio":{"route":"picture","on":"self"}}"""
        val ok = screenStateAnswer(json, HttpReply(200, futureBody, etag = null)) as ScreenAnswer.Ok
        assertEquals(7, ok.value.epoch)
        assertEquals(ScreenAnswer.Unreachable, screenStateAnswer(json, HttpReply(0, "", etag = null)))
        assertEquals(ScreenAnswer.Refused(200), screenStateAnswer(json, HttpReply(200, "{not-json", etag = null)))
    }
}
