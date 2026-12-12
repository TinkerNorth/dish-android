// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.repository.gamepadSkinFromStorage
import com.tinkernorth.dish.repository.toStorageValue
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

// The style the on-screen pad last played as. Arrangements are kept per style, so the arranger
// opened from Settings starts on the pad a person actually plays with.
@Singleton
class LastPadSkinStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : AbstractStateSource<GamepadSkin>(
            initialState = readLastPadSkin(context),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun played(skin: GamepadSkin) {
            prefs.edit { putString(KEY_LAST_SKIN, skin.toStorageValue()) }
            setState(skin)
        }

        companion object {
            const val PREFS_NAME = "user_preferences"
            const val KEY_LAST_SKIN = "pad_last_skin"

            // The style the dashboard gives an on-screen pad with no binding yet.
            val DEFAULT_SKIN = GamepadSkin.Xbox360
        }
    }

private fun readLastPadSkin(context: Context): GamepadSkin {
    val prefs = context.getSharedPreferences(LastPadSkinStore.PREFS_NAME, Context.MODE_PRIVATE)
    val stored = prefs.getString(LastPadSkinStore.KEY_LAST_SKIN, null)
    return stored?.let(::gamepadSkinFromStorage) ?: LastPadSkinStore.DEFAULT_SKIN
}
