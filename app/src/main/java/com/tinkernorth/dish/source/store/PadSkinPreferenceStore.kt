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

/**
 * User-selected on-screen controller skin override (D-88).
 *
 * `null` means Auto (follow the bound emulated controller type); a non-null [GamepadSkin]
 * pins the on-screen gamepad surface and PadArrange to that skin.
 */
@Singleton
class PadSkinPreferenceStore
    @Inject
    constructor(
        @UserPrefs private val prefs: SharedPreferences?,
    ) : AbstractStateSource<GamepadSkin?>(initialState = readPreferredPadSkin(prefs)) {
        internal constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        val preferredSkin: GamepadSkin? get() = state.value

        fun setPreferredSkin(skin: GamepadSkin?) {
            prefs?.edit {
                if (skin == null) {
                    remove(KEY_PREFERRED_SKIN)
                } else {
                    putString(KEY_PREFERRED_SKIN, skin.toStorageValue())
                }
            }
            setState(skin)
        }

        companion object {
            const val PREFS_NAME = USER_PREFERENCES_NAME
            const val KEY_PREFERRED_SKIN = "pad_skin_override"
        }
    }

private fun readPreferredPadSkin(prefs: SharedPreferences?): GamepadSkin? {
    val stored = prefs?.getString(PadSkinPreferenceStore.KEY_PREFERRED_SKIN, null) ?: return null
    return gamepadSkinFromStorage(stored)
}
