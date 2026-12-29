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

@Singleton
class BluetoothPermissionBannerStore
    @Inject
    constructor(
        @UserPrefs private val prefs: SharedPreferences,
    ) : AbstractStateSource<Boolean>(
            initialState = prefs.getBoolean(KEY_BANNER_DISMISSED, false),
        ) {
        internal constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun markDismissed() {
            prefs.edit { putBoolean(KEY_BANNER_DISMISSED, true) }
            setState(true)
        }

        companion object {
            const val PREFS_NAME = USER_PREFERENCES_NAME
            const val KEY_BANNER_DISMISSED = "bt_permission_banner_dismissed"
        }
    }
