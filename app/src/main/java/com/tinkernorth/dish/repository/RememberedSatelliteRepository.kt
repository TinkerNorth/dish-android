// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import android.content.Context
import com.tinkernorth.dish.architecture.interfaces.KeyedRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RememberedSatelliteRepository
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) : KeyedRepository<String, RememberedSatellite> {
        private val prefs by lazy {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        private val storage =
            SafeJsonPref(
                prefsProvider = { prefs },
                key = KEY_SATELLITES,
                json = json,
                serializer = ListSerializer(RememberedSatellite.serializer()),
                empty = emptyList(),
                logTag = TAG,
                decodeFailureMessage =
                    "Failed to decode satellite list; treating as empty. " +
                        "User-facing impact: every remembered satellite is forgotten.",
            )

        // SharedPreferences is atomic per key; read-modify-write of the list is not.
        private val writeLock = Any()

        private val _entries = MutableStateFlow(storage.read())

        // Observable mirror so derived state reacts to remember/forget instead of re-reading prefs on a tick.
        val entries: StateFlow<List<RememberedSatellite>> = _entries.asStateFlow()

        override fun keyOf(value: RememberedSatellite): String = value.id

        override fun get(key: String): RememberedSatellite? = _entries.value.firstOrNull { it.id == key }

        override fun all(): List<RememberedSatellite> = _entries.value

        override fun put(
            key: String,
            value: RememberedSatellite,
        ) {
            synchronized(writeLock) {
                val list = _entries.value.toMutableList()
                list.removeAll { it.id == key }
                list += value
                val updated = list.toList()
                if (storage.write(updated)) _entries.value = updated
            }
        }

        override fun remove(key: String) {
            synchronized(writeLock) {
                val list = _entries.value.filterNot { it.id == key }
                if (storage.write(list)) _entries.value = list
            }
        }

        override fun clear() {
            synchronized(writeLock) {
                storage.clear()
                _entries.value = emptyList()
            }
        }

        private companion object {
            const val TAG = "RememberedSatelliteRepo"
            const val PREFS_NAME = "connection_store"
            const val KEY_SATELLITES = "satellite_list"
        }
    }
