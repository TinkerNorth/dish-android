// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.di.USER_PREFERENCES_NAME
import com.tinkernorth.dish.di.UserPrefs
import javax.inject.Inject
import javax.inject.Singleton

// Per-slot microphone on/off, defaulting to OFF. Unlike the rumble and motion toggles
// this one is opt-IN: capture needs an explicit ask before it can cost the user a
// permission prompt, and a microphone nobody asked for must never end up advertised.
// The toggle gates the descriptor's `mic` cap too, so a slot that will not capture also
// stops the host sending it a mute lamp.
@Singleton
class MicEnabledStore
    @Inject
    constructor(
        @UserPrefs private val prefs: SharedPreferences,
    ) : AbstractStateSource<Map<String, Boolean>>(initialState = readSlotFlags(prefs, PREFIX)) {
        internal constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun setEnabled(
            slotId: String,
            enabled: Boolean,
        ) {
            prefs.edit { putBoolean(slotFlagKey(PREFIX, slotId), enabled) }
            setState { it + (slotId to enabled) }
        }

        // Absent entry collapses to DEFAULT_ENABLED; the raw map keeps absence distinct.
        fun isEnabled(slotId: String): Boolean = state.value[slotId] ?: DEFAULT_ENABLED

        companion object {
            const val DEFAULT_ENABLED: Boolean = false
            private const val PREFS_NAME = USER_PREFERENCES_NAME
            private const val PREFIX = "mic_enabled:"
        }
    }
