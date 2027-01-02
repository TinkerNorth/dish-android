// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.repository.SafeJsonPref
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class StickTestRecord(
    val driftAtMs: Long? = null,
    val driftLeft: Float? = null,
    val driftRight: Float? = null,
    val suggestedDeadzone: Float? = null,
    val rangeAtMs: Long? = null,
    val reachLeft: Float? = null,
    val reachRight: Float? = null,
    val circularityLeft: Float? = null,
    val circularityRight: Float? = null,
)

@Singleton
class StickTestHistoryStore private constructor(
    private val storage: SafeJsonPref<Map<String, StickTestRecord>>,
) : AbstractStateSource<Map<String, StickTestRecord>>(storage.read()) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        json: Json,
    ) : this(createStickHistoryStorage(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE), json))

    fun recordFor(key: String): StickTestRecord? = state.value[key]

    fun noteDrift(
        key: String,
        left: Float,
        right: Float,
        suggestedDeadzone: Float,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        update(key) { it.copy(driftAtMs = nowMs, driftLeft = left, driftRight = right, suggestedDeadzone = suggestedDeadzone) }
    }

    fun noteRange(
        key: String,
        reachLeft: Float,
        reachRight: Float,
        circularityLeft: Float?,
        circularityRight: Float?,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        update(key) {
            it.copy(
                rangeAtMs = nowMs,
                reachLeft = reachLeft,
                reachRight = reachRight,
                circularityLeft = circularityLeft,
                circularityRight = circularityRight,
            )
        }
    }

    private fun update(
        key: String,
        transform: (StickTestRecord) -> StickTestRecord,
    ) {
        val next = state.value + (key to transform(state.value[key] ?: StickTestRecord()))
        if (storage.write(next)) setState(next)
    }

    companion object {
        const val PREFS_NAME = "stick_test_history"
        const val KEY = "records"
    }
}

fun stickHistoryKeyFor(
    vendorId: Int,
    productId: Int,
    name: String,
): String = if (vendorId != 0 && productId != 0) "$vendorId:$productId" else name

private val STICK_HISTORY_SERIALIZER = MapSerializer(String.serializer(), StickTestRecord.serializer())

private fun createStickHistoryStorage(
    prefs: SharedPreferences,
    json: Json,
): SafeJsonPref<Map<String, StickTestRecord>> =
    SafeJsonPref(
        prefsProvider = { prefs },
        key = StickTestHistoryStore.KEY,
        json = json,
        serializer = STICK_HISTORY_SERIALIZER,
        empty = emptyMap(),
        logTag = "StickTestHistoryStore",
        decodeFailureMessage = "Failed to decode stick test history; treating as empty.",
    )
