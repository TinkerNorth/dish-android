// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection.moonlight

import android.util.Log
import com.tinkernorth.dish.core.net.TofuTrustManager
import com.tinkernorth.dish.core.net.moonlight.MoonlightIdentity
import com.tinkernorth.dish.core.net.moonlight.MoonlightIdentityKeyManager
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.Unpinned
import com.tinkernorth.dish.repository.sha256FingerprintHex
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory

/**
 * Opens the Moonlight HTTP (47989, plaintext) and HTTPS (47984, mutual-TLS)
 * requests. HTTPS presents the dish's client certificate (the host authorises
 * paired clients purely by the client cert, Wolf custom-https.cpp) and pins the
 * host cert on first use, mirroring the satellite
 * [com.tinkernorth.dish.core.net.SatelliteHttpClient] TOFU verifier.
 *
 * Both halves ride one raw socket per request via [MoonlightHttp11Client],
 * which carries the reasoning for keeping the platform URL stack out of this
 * path: cleartext is denied to it app-wide, and its connection pool cannot
 * reuse a connection whose per-host verifier differs, so it leaked one open TLS
 * session per call. [getHttps] documents what that did to real hosts.
 *
 * All methods BLOCK; call from Dispatchers.IO. This is runtime plumbing; the URL
 * building and XML parsing it drives are unit-tested separately.
 */
@Singleton
class MoonlightHttpGateway
    @Inject
    constructor(
        private val identity: MoonlightIdentity,
        private val pins: SatellitePinRepository,
    ) {
        data class Reply(
            val status: Int,
            val body: String,
        ) {
            val unreachable: Boolean get() = status == 0 || body.isBlank()
            val ok: Boolean get() = status in 200..299
        }

        data class BinaryReply(
            val status: Int,
            val bytes: ByteArray,
            val etag: String? = null,
            val contentType: String? = null,
        ) {
            val ok: Boolean get() = status in 200..299 && bytes.isNotEmpty()

            override fun equals(other: Any?): Boolean {
                if (this === other) return true
                if (other !is BinaryReply) return false
                return status == other.status &&
                    bytes.contentEquals(other.bytes) &&
                    etag == other.etag &&
                    contentType == other.contentType
            }

            override fun hashCode(): Int {
                var result = status
                result = 31 * result + bytes.contentHashCode()
                result = 31 * result + (etag?.hashCode() ?: 0)
                return 31 * result + (contentType?.hashCode() ?: 0)
            }
        }

        private val plain = MoonlightHttp11Client(TIMEOUT_MS, TIMEOUT_MS)

        /**
         * The dish's client credential, served from the identity as it is; see
         * [MoonlightIdentityKeyManager] for why no KeyStore sits in between. The
         * SSLContext that presents it is deliberately not cached; see [openTls].
         */
        private val clientCredential: Array<KeyManager> = arrayOf(MoonlightIdentityKeyManager(identity))

        /**
         * Plaintext GET (serverinfo / pair phases 1-4).
         *
         * Goes over a raw socket, not the URL stack: those phases are plaintext by
         * protocol and res/xml/network_security_config.xml denies cleartext to the
         * URL stack app-wide on purpose. [MoonlightHttp11Client] documents why
         * the carve-out is scoped this way and why it is safe.
         *
         * [readTimeoutMs] is the caller's to raise for a request the host holds
         * open on purpose; see [PAIR_PIN_TIMEOUT_MS].
         */
        fun getHttp(
            url: String,
            readTimeoutMs: Int = TIMEOUT_MS,
        ): Reply = plain.get(url, readTimeoutMs)

        /** [getHttp] on a [line] the caller can hang up from another thread; see [hangingUpOnCancel]. */
        internal fun getHttpOn(
            line: CallLine,
            url: String,
            readTimeoutMs: Int = TIMEOUT_MS,
        ): Reply = plain.get(url, readTimeoutMs, line)

        /**
         * Mutual-TLS GET (serverinfo / applist / launch / resume / cancel), over
         * its own socket, closed as soon as the host has answered.
         *
         * This used to ride HttpsURLConnection, and against a real Sunshine host
         * every call after the first one timed out. The URL stack pools
         * connections and reuses one only when the Address matches, and an
         * Address carries the SSLSocketFactory and HostnameVerifier instances.
         * Both were built per call, the verifier necessarily per host, so no two
         * calls ever matched: each one dialled a fresh TLS connection, and
         * `disconnect()` parked the old one in the pool instead of closing it.
         * The host was left holding one idle session per call we had made
         * (measured on the host's own socket table: eleven, none of them closed
         * by us until the app's process died), and its HTTPS listener answered
         * nothing at all from then on, ours or anyone else's, so every later
         * request sat in its TLS handshake until the read timeout. One socket
         * per request, closed here, with the `Connection: close`
         * [MoonlightHttp11Client] already sends, leaves the host holding nothing
         * of ours between calls, which is how the plaintext half has always
         * behaved and the half that never had this problem.
         *
         * Holding nothing of ours has to include the TLS session itself, which
         * is what [openTls] is careful about.
         */
        fun getHttps(
            urlString: String,
            hostId: String,
        ): Reply = getHttpsOn(CallLine(), urlString, hostId)

        /** Mutual-TLS binary GET (e.g., `/appasset?appid=...&AssetType=2&AssetIdx=0` box art). */
        fun getHttpsBytes(
            urlString: String,
            hostId: String,
        ): BinaryReply =
            MoonlightHttp11Client(HTTPS_TIMEOUT_MS, HTTPS_TIMEOUT_MS) { socket, host, port ->
                openTls(socket, host, port, arrayOf(TofuTrustManager(hostId, pins, Unpinned.FIRST_USE)))
            }.getBytes(urlString)

        /** [getHttps] on a [line] the caller can hang up from another thread; see [hangingUpOnCancel]. */
        internal fun getHttpsOn(
            line: CallLine,
            urlString: String,
            hostId: String,
        ): Reply =
            MoonlightHttp11Client(HTTPS_TIMEOUT_MS, HTTPS_TIMEOUT_MS) { socket, host, port ->
                openTls(socket, host, port, arrayOf(TofuTrustManager(hostId, pins, Unpinned.FIRST_USE)))
            }.get(urlString, line = line)

        /**
         * [getHttpsOn], trusting [certificate] and nothing else, whatever is pinned: the certificate
         * the first four phases of a pairing proved, for its fifth. The platform's own trust manager
         * checks it, with that certificate as its only anchor, and nothing is pinned.
         */
        internal fun getHttpsTrustingOn(
            line: CallLine,
            urlString: String,
            certificate: X509Certificate,
        ): Reply =
            MoonlightHttp11Client(HTTPS_TIMEOUT_MS, HTTPS_TIMEOUT_MS) { socket, host, port ->
                openTls(socket, host, port, trustingOnly(certificate))
            }.get(urlString, line = line)

        /**
         * Pin [certificate] for [hostId] in place of whatever was pinned: a pairing proved it, which
         * outranks a pin written for a host since rebuilt.
         */
        fun pinProven(
            hostId: String,
            certificate: X509Certificate,
        ) {
            Log.i(TAG, "pinning the certificate a pairing proved for $hostId")
            pins.pin(hostId, sha256FingerprintHex(certificate.encoded))
        }

        /**
         * Drop the pinned certificate for [hostId], re-arming TOFU for it. Lives
         * here because the thing that reads a pin should be the thing that clears
         * one. Both callers are moments that settle which machine the host is:
         * forgetting the host, and folding two records of it into one.
         */
        fun forgetPin(hostId: String) {
            if (pins.pinnedFingerprint(hostId) == null) return
            Log.i(TAG, "dropping pinned cert for $hostId")
            pins.forget(hostId)
        }

        /**
         * File the pins of one host's two ids under [toHostId], the id it is filed under now, keeping
         * the one [trustedHostId] held: the id of the record that describes the machine it trusts,
         * which may hold none. Two pins that disagree are two machines, or one that changed its
         * certificate, so neither is kept. Returns whether they agreed.
         */
        fun foldPins(
            fromHostId: String,
            toHostId: String,
            trustedHostId: String,
        ): Boolean {
            val moving = pins.pinnedFingerprint(fromHostId)
            val staying = pins.pinnedFingerprint(toHostId)
            val agree = moving == null || staying == null || moving == staying
            val kept = pins.pinnedFingerprint(trustedHostId)?.takeIf { agree }
            val keeping = if (kept != null) "one" else "none"
            Log.i(TAG, "pins of $fromHostId and $toHostId ${if (agree) "agree" else "disagree"}; keeping $keeping")
            forgetPin(fromHostId)
            if (kept != staying) {
                forgetPin(toHostId)
                kept?.let { pins.pin(toHostId, it) }
            }
            return agree
        }

        /**
         * Hands back a handshaken TLS socket that presents the dish's client
         * certificate, or throws once the host's certificate fails [trust]
         * (which decides inside the handshake, so a mismatch never completes
         * one). Throwing is the rejection: [MoonlightHttp11Client] never writes
         * a request through a socket it did not get back.
         *
         * A FRESH SSLContext PER CONNECTION, and that is the whole point of
         * building it here rather than once. An SSLContext owns the client
         * session cache, so a cached factory hands every call after the first
         * one a session to resume, and a resumed session is the one thing a
         * Moonlight host cannot survive: it carries the peer identity forward
         * instead of asking for the certificate again, so the host's verify
         * callback never runs and Sunshine answers with a fatal
         * `internal_error` alert (RFC 8446 alert 80) and logs nothing at all.
         * Measured against a live Sunshine 2026.x host, at TLS 1.2 as well as
         * TLS 1.3: a full handshake is served, a resumed one is killed. The
         * gateway is a singleton and the identity outlives the process, so
         * without this every mutual-TLS call but the very first one failed.
         * (The HttpsURLConnection version this replaced never hit it only by
         * accident: it built a whole SSLContext per call.) Cheap, too, since
         * [clientCredential] carries the part that is not.
         */
        private fun openTls(
            socket: Socket,
            host: String,
            port: Int,
            trust: Array<TrustManager>,
        ): Socket {
            val tls = mutualTlsFactory(trust).createSocket(socket, host, port, true) as SSLSocket
            tls.startHandshake()
            return tls
        }

        /** A context of its own, and with it a session cache that is always empty. */
        private fun mutualTlsFactory(trust: Array<TrustManager>): SSLSocketFactory =
            SSLContext
                .getInstance("TLS")
                .apply { init(clientCredential, trust, SecureRandom()) }
                .socketFactory

        // The platform's trust manager, with [certificate] as its only anchor.
        private fun trustingOnly(certificate: X509Certificate): Array<TrustManager> {
            val anchors =
                KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                    load(null)
                    setCertificateEntry(PROVEN_ALIAS, certificate)
                }
            return TrustManagerFactory
                .getInstance(TrustManagerFactory.getDefaultAlgorithm())
                .apply { init(anchors) }
                .trustManagers
        }

        companion object {
            private const val TAG = "MoonlightHttpGateway"
            private const val TIMEOUT_MS = 5_000
            private const val PROVEN_ALIAS = "proven"

            /**
             * The HTTPS half's budget. Wider than the plaintext one because every
             * call now pays for its own TLS handshake, and the dish's half of that
             * handshake is a signature from a hardware-backed keystore key: the
             * first one after a cold start waits on keystore IPC and, on a locked
             * or busy device, on the secure element itself. Still short enough to
             * fail a probe of an absent host quickly.
             */
            private const val HTTPS_TIMEOUT_MS = 10_000

            /**
             * Read timeout for pairing phase 1. The host does not answer that one
             * until a human has typed the displayed PIN into its own web UI
             * (Sunshine parks the response and only completes it on PIN entry), so
             * the ordinary 5s probe timeout tears the request down before anybody
             * could reach a browser, and the host drops its half-open pairing
             * session with it. This is the human's window, not the network's.
             */
            const val PAIR_PIN_TIMEOUT_MS = 120_000
        }
    }
