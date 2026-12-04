// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.net

import android.util.Log
import com.tinkernorth.dish.repository.SatellitePinRepository
import com.tinkernorth.dish.repository.TofuVerdict
import com.tinkernorth.dish.repository.Unpinned
import com.tinkernorth.dish.repository.sha256FingerprintHex
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLSession
import javax.net.ssl.X509TrustManager

/**
 * Trust-on-first-use for a LAN host that presents a self-signed certificate: the first
 * handshake with [hostId] pins the presented certificate's SHA-256 fingerprint, every later
 * one must present that same certificate or the handshake fails. There is no CA to validate
 * against (satellite and Moonlight hosts mint their own certificate), so the pin is the
 * whole validation and the trust decision lives here, inside the handshake, rather than in a
 * verifier that runs after a permissive one completed.
 *
 * TRADEOFF: the first contact has no prior pin, so that one handshake is unauthenticated (an
 * attacker already on-path at pairing time can still impersonate). Both gateways document
 * this at their pairing entry points.
 *
 * A host that holds no pin is trusted as [unpinned] says. Whatever it says, a handshake that began
 * before its host's pin was dropped pins nothing, so a request on its way when its host was
 * forgotten cannot pin it again.
 *
 * Marker on the class: lint's CustomX509TrustManager reports every X509TrustManager written in
 * source, whatever it checks, because the platform trust store is the safer place for a trust
 * decision. That store needs the certificate in hand before the first handshake, and a
 * certificate you do not have yet is what trust-on-first-use is for, so no platform-managed
 * form of this exists. The check it guards against, a manager that accepts anything, is what
 * [checkServerTrusted] refuses to be.
 */
@Suppress("CustomX509TrustManager")
internal class TofuTrustManager(
    private val hostId: String,
    private val pins: SatellitePinRepository,
    private val unpinned: Unpinned,
    private val onMismatch: () -> Unit = {},
) : X509TrustManager {
    // Only ever the client side of a handshake; a peer asking this side to vouch for a
    // client certificate is outside the contract, so it is refused, never waved through.
    override fun checkClientTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
    ): Unit = throw CertificateException("client certificates are not accepted")

    // The fingerprint of the certificate this handshake accepted, pinned or matched: null before
    // the handshake, and after one that was refused.
    private var accepted: String? = null

    // How many times the host's pin had been dropped when this connection was set up: a drop after
    // that, a Forget while the request was on its way, leaves this handshake nothing to pin.
    private val dropsAtStart = pins.drops(hostId)

    override fun checkServerTrusted(
        chain: Array<out X509Certificate>?,
        authType: String?,
    ) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("the host presented no certificate")
        val presented = sha256FingerprintHex(leaf.encoded)
        when (pins.settle(hostId, presented, unpinned, dropsAtStart)) {
            TofuVerdict.TRUST_FIRST_USE -> Log.i(TAG, "pinned a certificate on first use")
            TofuVerdict.MATCH -> Unit
            TofuVerdict.MISMATCH -> {
                Log.e(TAG, "cert pin MISMATCH, aborting (possible MITM)")
                onMismatch()
                throw CertificateException("cert pin mismatch")
            }
            TofuVerdict.FORGOTTEN -> {
                Log.w(TAG, "the host was forgotten; trusting nothing it presents")
                throw CertificateException("host forgotten")
            }
        }
        accepted = presented
    }

    /**
     * Whether [session] carries the certificate this handshake accepted. The verifier a connection
     * installs asks this rather than the pin store again: the store can move between the handshake
     * and the verifier (a Forget drops the pin while the unpair it sends is on the wire), and the
     * verdict is this handshake's.
     */
    fun accepted(session: SSLSession?): Boolean {
        val cert = session?.peerCertificates?.firstOrNull() ?: return false
        return accepted != null && accepted == sha256FingerprintHex(cert.encoded)
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private companion object {
        const val TAG = "TofuTrustManager"
    }
}
