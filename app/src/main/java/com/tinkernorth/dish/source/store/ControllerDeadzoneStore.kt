// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.StickDeadzones
import com.tinkernorth.dish.di.USER_PREFERENCES_NAME
import com.tinkernorth.dish.di.UserPrefs
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-controller stick dead-zone fractions (M-13, D-70), applied natively via
 * `PhysicalInputNative.setDeviceDeadzones` (SlotTable::setDeadzones).
 */
@Singleton
class ControllerDeadzoneStore
    @Inject
    constructor(
        @UserPrefs private val prefs: SharedPreferences?,
    ) : AbstractStateSource<Map<String, StickDeadzones>>(initialState = readAllDeadzones(prefs)) {
        internal constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun deadzonesFor(slotId: String): StickDeadzones = state.value[slotId] ?: StickDeadzones()

        fun setDeadzones(
            slotId: String,
            left: Float,
            right: Float,
        ) {
            val clamped =
                StickDeadzones(
                    left = left.coerceIn(StickDeadzones.MIN_DEADZONE, StickDeadzones.MAX_DEADZONE),
                    right = right.coerceIn(StickDeadzones.MIN_DEADZONE, StickDeadzones.MAX_DEADZONE),
                )
            prefs?.edit {
                putFloat(LEFT_PREFIX + slotId, clamped.left)
                putFloat(RIGHT_PREFIX + slotId, clamped.right)
            }
            setState { it + (slotId to clamped) }
        }

        fun reset(slotId: String) {
            prefs?.edit {
                remove(LEFT_PREFIX + slotId)
                remove(RIGHT_PREFIX + slotId)
            }
            setState { it - slotId }
        }

        companion object {
            private const val PREFS_NAME = USER_PREFERENCES_NAME
            internal const val LEFT_PREFIX = "deadzone_left:"
            internal const val RIGHT_PREFIX = "deadzone_right:"
        }
    }

private fun readAllDeadzones(prefs: SharedPreferences?): Map<String, StickDeadzones> {
    if (prefs == null) return emptyMap()
    val slotIds = mutableSetOf<String>()
    for (key in prefs.all.keys) {
        when {
            key.startsWith(ControllerDeadzoneStore.LEFT_PREFIX) ->
                slotIds.add(key.removePrefix(ControllerDeadzoneStore.LEFT_PREFIX))
            key.startsWith(ControllerDeadzoneStore.RIGHT_PREFIX) ->
                slotIds.add(key.removePrefix(ControllerDeadzoneStore.RIGHT_PREFIX))
        }
    }
    return slotIds.associateWith { slotId ->
        StickDeadzones(
            left =
                prefs
                    .getFloat(ControllerDeadzoneStore.LEFT_PREFIX + slotId, StickDeadzones.DEFAULT_DEADZONE)
                    .coerceIn(StickDeadzones.MIN_DEADZONE, StickDeadzones.MAX_DEADZONE),
            right =
                prefs
                    .getFloat(ControllerDeadzoneStore.RIGHT_PREFIX + slotId, StickDeadzones.DEFAULT_DEADZONE)
                    .coerceIn(StickDeadzones.MIN_DEADZONE, StickDeadzones.MAX_DEADZONE),
        )
    }
}
