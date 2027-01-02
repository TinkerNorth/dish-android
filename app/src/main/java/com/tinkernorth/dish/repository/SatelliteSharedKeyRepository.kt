// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.interfaces.Repository
import com.tinkernorth.dish.core.net.bytesToHex
import com.tinkernorth.dish.core.net.hexToBytes
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

// Per-key storage (vs. one JSON list) so forget is a single prefs edit; per-key writes are atomic.
// Sealed before it reaches the prefs file, which anything with the app's files can read.
// Also persists explicit PC pairing refusals (NOT_PAIRED / BAD_PROOF / UNPAIRED) in the same
// non-backed-up file so restarts preserve "Needs pairing" without confusing a restored backup's
// keyless remembered PCs with a refused PC.
@Singleton
class SatelliteSharedKeyRepository
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val sealer: SecretSealer,
    ) : Repository<String, String> {
        private val prefs by lazy {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        private val _keyedIds = MutableStateFlow(readKeyedIds())
        val keyedIds: StateFlow<Set<String>> = _keyedIds.asStateFlow()

        private val _refusedIds = MutableStateFlow(readRefusedIds())
        val refusedIds: StateFlow<Set<String>> = _refusedIds.asStateFlow()

        override fun get(key: String): String? = opened(key, keyPref(key), prefs.getString(keyPref(key), null))

        override fun all(): List<String> =
            prefs.all.keys
                .filter { it.startsWith(KEY_PREFIX) }
                .mapNotNull { pref ->
                    val id = pref.removePrefix(KEY_PREFIX)
                    opened(id, pref, prefs.getString(pref, null))
                }

        override fun put(
            key: String,
            value: String,
        ) {
            prefs.edit {
                putString(keyPref(key), sealed(value))
                remove(refusedPref(key))
            }
            _keyedIds.update { it + key }
            _refusedIds.update { it - key }
        }

        override fun remove(key: String) {
            prefs.edit { remove(keyPref(key)) }
            _keyedIds.update { it - key }
        }

        override fun clear() {
            prefs.edit {
                for (k in prefs.all.keys.filter { it.startsWith(KEY_PREFIX) || it.startsWith(REFUSED_PREFIX) }) {
                    remove(k)
                }
            }
            _keyedIds.value = emptySet()
            _refusedIds.value = emptySet()
        }

        fun markRefused(id: String) {
            prefs.edit { putBoolean(refusedPref(id), true) }
            _refusedIds.update { it + id }
        }

        fun clearRefused(id: String) {
            prefs.edit { remove(refusedPref(id)) }
            _refusedIds.update { it - id }
        }

        fun isRefused(id: String): Boolean = id in _refusedIds.value

        fun refusedIdsSnapshot(): Set<String> = _refusedIds.value

        private fun readKeyedIds(): Set<String> =
            prefs.all.keys
                .filter { it.startsWith(KEY_PREFIX) }
                .mapTo(linkedSetOf()) { it.removePrefix(KEY_PREFIX) }

        private fun readRefusedIds(): Set<String> =
            prefs.all.entries
                .filter { (key, value) -> key.startsWith(REFUSED_PREFIX) && value == true }
                .mapTo(linkedSetOf()) { (key, _) -> key.removePrefix(REFUSED_PREFIX) }

        private fun sealed(keyHex: String): String = SEALED_PREFIX + bytesToHex(sealer.seal(keyHex.toByteArray(Charsets.US_ASCII)))

        private fun opened(
            id: String,
            pref: String,
            stored: String?,
        ): String? {
            if (stored == null) return null
            if (!stored.startsWith(SEALED_PREFIX)) {
                prefs.edit { putString(pref, sealed(stored)) }
                return stored
            }
            val plain = sealer.open(hexToBytes(stored.removePrefix(SEALED_PREFIX)))
            if (plain == null) {
                Log.w(TAG, "dropping a sealed key that no longer opens")
                prefs.edit { remove(pref) }
                _keyedIds.update { it - id }
                return null
            }
            return String(plain, Charsets.US_ASCII)
        }

        private fun keyPref(id: String): String = "$KEY_PREFIX$id"

        private fun refusedPref(id: String): String = "$REFUSED_PREFIX$id"

        private companion object {
            const val TAG = "SatelliteSharedKeys"
            const val PREFS_NAME = "connection_store"
            const val KEY_PREFIX = "satellite_shared_key:"
            const val REFUSED_PREFIX = "satellite_refused:"
            const val SEALED_PREFIX = "sealed:"
        }
    }
