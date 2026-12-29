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

data class OnboardingState(
    val welcomeCompleted: Boolean,
)

@Singleton
class OnboardingPreferenceStore
    @Inject
    constructor(
        @UserPrefs private val prefs: SharedPreferences,
    ) : AbstractStateSource<OnboardingState>(
            initialState = OnboardingState(welcomeCompleted = prefs.getBoolean(KEY_WELCOME_COMPLETED, false)),
        ) {
        internal constructor(context: Context) : this(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))

        fun markWelcomeCompleted() {
            prefs.edit { putBoolean(KEY_WELCOME_COMPLETED, true) }
            setState(state.value.copy(welcomeCompleted = true))
        }

        fun resetWelcome() {
            prefs.edit { putBoolean(KEY_WELCOME_COMPLETED, false) }
            setState(OnboardingState(welcomeCompleted = false))
        }

        companion object {
            const val PREFS_NAME = USER_PREFERENCES_NAME
            const val KEY_WELCOME_COMPLETED = "onboarding_welcome_completed"
        }
    }
