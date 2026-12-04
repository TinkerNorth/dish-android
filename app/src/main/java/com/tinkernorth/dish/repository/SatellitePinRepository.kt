// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.source.connection.SatelliteConnection
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

// Result of comparing a presented cert fingerprint against what its host is trusted by.
enum class TofuVerdict {
    TRUST_FIRST_USE,
    MATCH,
    MISMATCH,

    // The host was forgotten and nothing it presents is trusted: the handshake began before the
    // Forget, or the host held no pin when it was forgotten.
    FORGOTTEN,
}

/** What a handshake with a host that holds no pin trusts. */
enum class Unpinned {
    /**
     * The certificate presented, which is pinned: trust on first use. Not by a handshake that
     * began before the host's pin was dropped: a request already on its way when its host was
     * forgotten pins nothing.
     */
    FIRST_USE,

    /**
     * Once the host's pin has been dropped in this process, the certificate it held then and no
     * other, and nothing is pinned; if it held none, nothing at all. Until then, [FIRST_USE].
     */
    LAST_PIN,
}

// What the drops of one host's pin in this process left: how many there were, and the fingerprint
// the latest took away, null when it found none.
data class DroppedPins(
    val count: Int,
    val last: String?,
)

// Pure TOFU decision: no prior pin trusts this first contact; otherwise the
// presented fingerprint must equal the stored one (hex, case-insensitive).
fun tofuVerdict(
    stored: String?,
    presented: String,
): TofuVerdict =
    when {
        stored == null -> TofuVerdict.TRUST_FIRST_USE
        stored.equals(presented, ignoreCase = true) -> TofuVerdict.MATCH
        else -> TofuVerdict.MISMATCH
    }

// The same decision for a handshake that began after [dropsAtStart] drops of its host's pin, given
// what the drops so far left: a host with a pin answers to it alone, whatever was dropped before.
fun tofuVerdict(
    pinned: String?,
    dropped: DroppedPins?,
    presented: String,
    unpinned: Unpinned,
    dropsAtStart: Int,
): TofuVerdict =
    when {
        pinned != null -> tofuVerdict(pinned, presented)
        unpinned == Unpinned.LAST_PIN && dropped != null ->
            dropped.last?.let { tofuVerdict(it, presented) } ?: TofuVerdict.FORGOTTEN
        (dropped?.count ?: 0) != dropsAtStart -> TofuVerdict.FORGOTTEN
        else -> TofuVerdict.TRUST_FIRST_USE
    }

// Lowercase hex SHA-256 of a DER-encoded cert. Pure so the verifier and tests share it.
fun sha256FingerprintHex(certDer: ByteArray): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(certDer)
        .joinToString("") { "%02x".format(it) }

// One SHA-256 cert fingerprint per host (TOFU pin): a satellite's address, a Moonlight host's id.
// Per-key storage (vs. one JSON list) so forget is a single prefs edit and per-key writes are
// atomic. Co-tenants the connection_store prefs with SatelliteSharedKeyRepository.
//
// It also keeps, for this process only, what each host's drops left ([DroppedPins]): the requests a
// Forget sends, and the ones already on their way when it came, all run in the process that
// forgot, and [settle] holds them to it.
@Singleton
class SatellitePinRepository
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) {
        private val prefs by lazy {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also(::dropPinsFiledUnderSatelliteIds)
        }

        // Guards every write and [dropped], so a check and the write it allows are one step.
        private val lock = Any()

        private val dropped = HashMap<String, DroppedPins>()

        fun pinnedFingerprint(hostId: String): String? = prefs.getString(keyPref(hostId), null)

        fun pin(
            hostId: String,
            fingerprintHex: String,
        ) {
            synchronized(lock) { prefs.edit { putString(keyPref(hostId), fingerprintHex) } }
        }

        fun forget(hostId: String) {
            synchronized(lock) {
                val last = pinnedFingerprint(hostId)
                prefs.edit { remove(keyPref(hostId)) }
                dropped[hostId] = DroppedPins(count = drops(hostId) + 1, last = last)
            }
        }

        /** How many times [hostId]'s pin has been dropped in this process. */
        fun drops(hostId: String): Int = synchronized(lock) { dropped[hostId]?.count ?: 0 }

        /**
         * The verdict on [presented], from a handshake with [hostId] that began after [dropsAtStart]
         * of its pin's [drops], as [unpinned] says when the host holds no pin. A pin it earns is
         * written in the same step as the check, so no drop falls between them.
         */
        fun settle(
            hostId: String,
            presented: String,
            unpinned: Unpinned,
            dropsAtStart: Int,
        ): TofuVerdict =
            synchronized(lock) {
                val verdict = tofuVerdict(pinnedFingerprint(hostId), dropped[hostId], presented, unpinned, dropsAtStart)
                if (verdict == TofuVerdict.TRUST_FIRST_USE) prefs.edit { putString(keyPref(hostId), presented) }
                verdict
            }

        private fun keyPref(id: String): String = "$KEY_PREFIX$id"

        // Until 2.10.0 a satellite's capabilities read filed a second pin under the satellite's id,
        // which no Forget dropped and nothing reads now.
        private fun dropPinsFiledUnderSatelliteIds(prefs: SharedPreferences) {
            val filedUnderIds = prefs.all.keys.filter { it.startsWith(SATELLITE_ID_KEY_PREFIX) }
            if (filedUnderIds.isEmpty()) return
            prefs.edit { filedUnderIds.forEach { remove(it) } }
        }

        private companion object {
            const val PREFS_NAME = "connection_store"
            const val KEY_PREFIX = "satellite_cert_pin:"
            const val SATELLITE_ID_KEY_PREFIX = KEY_PREFIX + SatelliteConnection.ID_PREFIX
        }
    }
