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
data class MotionPreference(
    val slotId: String,
    val enabled: Boolean,
)

@Singleton
class MotionPreferenceRepository
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) : KeyedRepository<String, MotionPreference> {
        private val prefs by lazy {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
        private val storage =
            SafeJsonPref(
                prefsProvider = { prefs },
                key = KEY_LIST,
                json = json,
                serializer = ListSerializer(MotionPreference.serializer()),
                empty = emptyList(),
                logTag = TAG,
                decodeFailureMessage =
                    "Failed to decode motion-preference list; treating as empty. " +
                        "User-facing impact: all per-slot motion toggles reset to default.",
            )
        private val writeLock = Any()

        val isUnreadable: Boolean get() = storage.isUnreadable

        override fun keyOf(value: MotionPreference): String = value.slotId

        override fun get(key: String): MotionPreference? = all().firstOrNull { it.slotId == key }

        override fun all(): List<MotionPreference> = storage.read()

        override fun put(
            key: String,
            value: MotionPreference,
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
            const val TAG = "MotionPreferenceRepository"
            const val PREFS_NAME = "motion_preferences"
            const val KEY_LIST = "preferences"
        }
    }
