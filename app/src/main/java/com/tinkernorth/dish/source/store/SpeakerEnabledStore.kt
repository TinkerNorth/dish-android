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

// Per-slot controller-sound on/off, defaulting to on like rumble: the emulated pad
// carries a speaker endpoint, so a game that writes to it should be heard. Unlike rumble
// this toggle also gates the descriptor's `speaker` cap, because the return stream costs
// bandwidth the whole time: a slot that will not play must not be sent audio at all.
@Singleton
class SpeakerEnabledStore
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
            const val DEFAULT_ENABLED: Boolean = true
            private const val PREFS_NAME = USER_PREFERENCES_NAME
            private const val PREFIX = "speaker_enabled:"
        }
    }
