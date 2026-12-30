// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.di.USER_PREFERENCES_NAME
import com.tinkernorth.dish.di.UserPrefs
import javax.inject.Inject
import javax.inject.Singleton

// Whether the on-screen pad shows its title bar or gives that room to the controls.
@Singleton
class PadTitleBarStore
    @Inject
    constructor(
        @UserPrefs private val prefs: SharedPreferences,
    ) : AbstractStateSource<Boolean>(
            initialState = prefs.getBoolean(KEY_TITLE_BAR_SHOWN, DEFAULT_SHOWN),
        ) {
        internal constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun setShown(shown: Boolean) {
            prefs.edit { putBoolean(KEY_TITLE_BAR_SHOWN, shown) }
            setState(shown)
        }

        companion object {
            const val PREFS_NAME = USER_PREFERENCES_NAME
            const val KEY_TITLE_BAR_SHOWN = "pad_title_bar_shown"
            const val DEFAULT_SHOWN = true
        }
    }
