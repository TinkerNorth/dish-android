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

// Whether the on-screen pad shows its title bar or gives that room to the controls.
@Singleton
class PadTitleBarStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : AbstractStateSource<Boolean>(
            initialState = readTitleBarShown(context),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun setShown(shown: Boolean) {
            prefs.edit { putBoolean(KEY_TITLE_BAR_SHOWN, shown) }
            setState(shown)
        }

        companion object {
            const val PREFS_NAME = "user_preferences"
            const val KEY_TITLE_BAR_SHOWN = "pad_title_bar_shown"
            const val DEFAULT_SHOWN = true
        }
    }

private fun readTitleBarShown(context: Context): Boolean {
    val prefs = context.getSharedPreferences(PadTitleBarStore.PREFS_NAME, Context.MODE_PRIVATE)
    return prefs.getBoolean(PadTitleBarStore.KEY_TITLE_BAR_SHOWN, PadTitleBarStore.DEFAULT_SHOWN)
}
