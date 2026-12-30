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

// Dedicated prefs file (not connection_store.xml) so the opt-in choice survives reinstall via cloud backup.
@Singleton
class CrashReportingStore
    @Inject
    constructor(
        @UserPrefs private val prefs: SharedPreferences,
    ) : AbstractStateSource<Boolean>(
            initialState = prefs.getBoolean(KEY_COLLECTION_ENABLED, DEFAULT_ENABLED),
        ) {
        internal constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun setEnabled(enabled: Boolean) {
            prefs.edit { putBoolean(KEY_COLLECTION_ENABLED, enabled) }
            setState(enabled)
        }

        companion object {
            const val PREFS_NAME = USER_PREFERENCES_NAME
            const val KEY_COLLECTION_ENABLED = "crashlytics_collection_enabled"
            const val DEFAULT_ENABLED = false
        }
    }
