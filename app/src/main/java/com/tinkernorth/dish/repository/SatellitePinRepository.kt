// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.core.net.DroppedPins
import com.tinkernorth.dish.core.net.HostPinStore
import com.tinkernorth.dish.core.net.TofuVerdict
import com.tinkernorth.dish.core.net.Unpinned
import com.tinkernorth.dish.core.net.tofuVerdict
import com.tinkernorth.dish.source.connection.SatelliteConnection
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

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
    ) : HostPinStore {
        private val prefs by lazy {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).also(::dropPinsFiledUnderSatelliteIds)
        }

        // Guards every write and [dropped], so a check and the write it allows are one step.
        private val lock = Any()

        private val dropped = HashMap<String, DroppedPins>()

        override fun pinnedFingerprint(hostId: String): String? = prefs.getString(keyPref(hostId), null)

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
        override fun drops(hostId: String): Int = synchronized(lock) { dropped[hostId]?.count ?: 0 }

        /**
         * The verdict on [presented], from a handshake with [hostId] that began after [dropsAtStart]
         * of its pin's [drops], as [unpinned] says when the host holds no pin. A pin it earns is
         * written in the same step as the check, so no drop falls between them.
         */
        override fun settle(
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
