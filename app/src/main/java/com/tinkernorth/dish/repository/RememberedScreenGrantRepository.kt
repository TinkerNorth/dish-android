// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.interfaces.KeyedRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** What a PC last answered when it was asked for its screen. */
@Serializable
data class RememberedScreenGrant(
    val id: String,
    val granted: Boolean,
    // The PC's own word for it, null when it granted or gave none.
    val denyReason: String? = null,
)

// Remembers across starts whether a PC granted its screen (or why it did not); the last-offered
// app list lives alongside it in RememberedScreenAppsRepository, never live screen contents. Stored
// in the pairing's own file, which no backup takes.
@Singleton
class RememberedScreenGrantRepository
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) : KeyedRepository<String, RememberedScreenGrant> {
        private val prefs by lazy {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        // SharedPreferences is atomic per key; read-modify-write of the list is not.
        private val writeLock = Any()

        private val _entries = MutableStateFlow(readAllFromPrefs())

        val entries: StateFlow<Map<String, RememberedScreenGrant>> = _entries.asStateFlow()

        override fun keyOf(value: RememberedScreenGrant): String = value.id

        override fun get(key: String): RememberedScreenGrant? = _entries.value[key]

        override fun all(): List<RememberedScreenGrant> = _entries.value.values.toList()

        override fun put(
            key: String,
            value: RememberedScreenGrant,
        ) = change { it + (key to value) }

        override fun remove(key: String) = change { it - key }

        override fun clear() = change { emptyMap() }

        /** What [fromId] answered is what [toId] did: one PC, known by a new id. */
        fun move(
            fromId: String,
            toId: String,
        ) = change { known ->
            val moved = known[fromId]?.copy(id = toId)
            if (moved == null) known else mapOf(toId to moved) + (known - fromId)
        }

        // Every connect brings the answer again, nearly always the one already held.
        private fun change(step: (Map<String, RememberedScreenGrant>) -> Map<String, RememberedScreenGrant>) {
            synchronized(writeLock) {
                val before = _entries.value
                val after = step(before)
                if (after == before) return
                val raw = json.encodeToString(ListSerializer(RememberedScreenGrant.serializer()), after.values.toList())
                prefs.edit { putString(KEY_GRANTS, raw) }
                _entries.value = after
            }
        }

        private fun readAllFromPrefs(): Map<String, RememberedScreenGrant> {
            val raw = prefs.getString(KEY_GRANTS, null) ?: return emptyMap()
            return runCatching { json.decodeFromString(ListSerializer(RememberedScreenGrant.serializer()), raw) }
                .getOrElse { err ->
                    Log.w(
                        TAG,
                        "Failed to decode the remembered screen grants; treating them as empty. " +
                            "User-facing impact: a PC's screen is offered again only once that PC has answered. " +
                            "Cause: ${err.javaClass.simpleName}",
                    )
                    emptyList()
                }.associateBy { it.id }
        }

        private companion object {
            const val TAG = "RememberedScreenGrants"
            const val PREFS_NAME = "connection_store"
            const val KEY_GRANTS = "screen_grants"
        }
    }
