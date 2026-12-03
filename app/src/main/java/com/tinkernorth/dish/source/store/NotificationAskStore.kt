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

// What Dish has asked this phone about notifications: whether Android's prompt was shown, which is
// how Dish tells a prompt Android will still show from one it now answers by itself, and whether
// the offer that explains them was answered.
data class NotificationAsks(
    val promptShown: Boolean = false,
    val offerAnswered: Boolean = false,
)

// A file of its own, which every backup leaves out (backup_rules.xml, data_extraction_rules.xml):
// restored onto another phone it would say Android there had been asked.
@Singleton
class NotificationAskStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : AbstractStateSource<NotificationAsks>(readAsks(prefsOf(context))) {
        private val prefs: SharedPreferences = prefsOf(context)

        fun notePromptShown() {
            prefs.edit { putBoolean(KEY_PROMPT_SHOWN, true) }
            setState { asks -> asks.copy(promptShown = true) }
        }

        fun noteOfferAnswered() {
            prefs.edit { putBoolean(KEY_OFFER_ANSWERED, true) }
            setState { asks -> asks.copy(offerAnswered = true) }
        }

        companion object {
            const val PREFS_NAME = "notification_asks"
            const val KEY_PROMPT_SHOWN = "prompt_shown"
            const val KEY_OFFER_ANSWERED = "offer_answered"
        }
    }

private fun prefsOf(context: Context): SharedPreferences =
    context.getSharedPreferences(NotificationAskStore.PREFS_NAME, Context.MODE_PRIVATE)

private fun readAsks(prefs: SharedPreferences): NotificationAsks =
    NotificationAsks(
        promptShown = prefs.getBoolean(NotificationAskStore.KEY_PROMPT_SHOWN, false),
        offerAnswered = prefs.getBoolean(NotificationAskStore.KEY_OFFER_ANSWERED, false),
    )
