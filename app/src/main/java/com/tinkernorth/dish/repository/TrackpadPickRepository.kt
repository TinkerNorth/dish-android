// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.repository

import android.content.Context
import com.tinkernorth.dish.architecture.interfaces.KeyedRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class TrackpadPickPreference(
    val slotId: String,
    val pick: String,
)

@Singleton
class TrackpadPickRepository
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) : KeyedRepository<String, TrackpadPickPreference> {
        private val prefs by lazy {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
        private val storage =
            SafeJsonPref(
                prefsProvider = { prefs },
                key = KEY_LIST,
                json = json,
                serializer = ListSerializer(TrackpadPickPreference.serializer()),
                empty = emptyList(),
                logTag = TAG,
                decodeFailureMessage =
                    "Failed to decode trackpad-pick list; treating as empty. " +
                        "User-facing impact: every Steam Controller's trackpad pick resets to its default.",
            )
        private val writeLock = Any()

        val isUnreadable: Boolean get() = storage.isUnreadable

        override fun keyOf(value: TrackpadPickPreference): String = value.slotId

        override fun get(key: String): TrackpadPickPreference? = all().firstOrNull { it.slotId == key }

        override fun all(): List<TrackpadPickPreference> = storage.read()

        override fun put(
            key: String,
            value: TrackpadPickPreference,
        ) {
            synchronized(writeLock) {
                val list = all().toMutableList()
                list.removeAll { it.slotId == key }
                list += value
                storage.write(list)
            }
        }

        override fun remove(key: String) {
            synchronized(writeLock) {
                val list = all().filterNot { it.slotId == key }
                storage.write(list)
            }
        }

        override fun clear() {
            synchronized(writeLock) {
                storage.clear()
            }
        }

        private companion object {
            const val TAG = "TrackpadPickRepository"
            const val PREFS_NAME = "trackpad_pick_preferences"
            const val KEY_LIST = "preferences"
        }
    }
