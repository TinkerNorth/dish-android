// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

// Per-slot rumble on/off, defaulting to on. Kept as its own SharedPreferences
// store (rather than riding the descriptor) so RumbleRouter can suppress delivery
// locally without changing the wire caps; the host still advertises rumble.
@Singleton
class RumbleEnabledStore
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

        // Absent entry collapses to DEFAULT_ENABLED; hot paths scan the volatile disabled array
        // without touching StateFlow or Map lookups.
        fun isEnabled(slotId: String): Boolean = slotEnabledIn(disabledSlots, slotId)

        companion object {
            const val DEFAULT_ENABLED: Boolean = true
            private const val PREFS_NAME = "user_preferences"
            private const val PREFIX = "rumble_enabled:"
        }
    }
