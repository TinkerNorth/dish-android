// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-slot light bar follow-game preference (D-88), defaulting to on (`Follow game`).
 * Combined with [GlobalFeatureSettingsStore.lightBarFollowsGame] in [FeedbackRouter] and
 * [CapabilityComposer] so turning off either the global master or an individual controller
 * suppresses light bar output cleanly without replugging the virtual pad.
 */
@Singleton
class LightBarEnabledStore
    internal constructor(
        private val prefs: SharedPreferences?,
        initial: Map<String, Boolean>,
    ) : AbstractStateSource<Map<String, Boolean>>(initialState = initial) {
        @Inject
        constructor(
            @ApplicationContext context: Context,
        ) : this(
            prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
            initial = readSlotFlags(context, PREFIX),
        )

        internal constructor(prefs: SharedPreferences?) : this(
            prefs = prefs,
            initial = emptyMap(),
        )

        @Volatile
        private var disabledSlots: Array<String> = disabledSlotArrayOf(initial)

        fun setEnabled(
            slotId: String,
            enabled: Boolean,
        ) {
            prefs?.edit { putBoolean(slotFlagKey(PREFIX, slotId), enabled) }
            setState { it + (slotId to enabled) }
            disabledSlots = disabledSlotArrayOf(state.value)
        }

        /**
         * Carries an explicit per-controller light bar preference across USB Standard <-> Direct
         * twin-slot transitions so turning off a controller's light bar survives path switches.
         */
        fun migrate(
            fromSlotId: String,
            toSlotId: String,
        ) {
            if (fromSlotId == toSlotId) return
            val existing = state.value[fromSlotId] ?: return
            prefs?.edit {
                putBoolean(slotFlagKey(PREFIX, toSlotId), existing)
                remove(slotFlagKey(PREFIX, fromSlotId))
            }
            setState { (it - fromSlotId) + (toSlotId to existing) }
            disabledSlots = disabledSlotArrayOf(state.value)
        }

        // Absent entry collapses to DEFAULT_ENABLED; hot paths scan the volatile disabled array
        // without touching StateFlow or Map lookups.
        fun isEnabled(slotId: String): Boolean = slotEnabledIn(disabledSlots, slotId)

        companion object {
            const val DEFAULT_ENABLED: Boolean = true
            private const val PREFS_NAME = "user_preferences"
            private const val PREFIX = "lightbar_enabled:"
        }
    }
