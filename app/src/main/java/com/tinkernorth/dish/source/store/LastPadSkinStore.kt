// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.di.USER_PREFERENCES_NAME
import com.tinkernorth.dish.di.UserPrefs
import com.tinkernorth.dish.repository.gamepadSkinFromStorage
import com.tinkernorth.dish.repository.toStorageValue
import javax.inject.Inject
import javax.inject.Singleton

// The style the on-screen pad last played as. Arrangements are kept per style, so the arranger
// opened from Settings starts on the pad a person actually plays with.
@Singleton
class LastPadSkinStore
    @Inject
    constructor(
        @UserPrefs private val prefs: SharedPreferences,
    ) : AbstractStateSource<GamepadSkin>(
            initialState = readLastPadSkin(prefs),
        ) {
        internal constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun played(skin: GamepadSkin) {
            prefs.edit { putString(KEY_LAST_SKIN, skin.toStorageValue()) }
            setState(skin)
        }

        companion object {
            const val PREFS_NAME = USER_PREFERENCES_NAME
            const val KEY_LAST_SKIN = "pad_last_skin"

            // The style the dashboard gives an on-screen pad with no binding yet.
            val DEFAULT_SKIN = GamepadSkin.Xbox360
        }
    }

private fun readLastPadSkin(prefs: SharedPreferences): GamepadSkin {
    val stored = prefs.getString(LastPadSkinStore.KEY_LAST_SKIN, null)
    return stored?.let(::gamepadSkinFromStorage) ?: LastPadSkinStore.DEFAULT_SKIN
}
