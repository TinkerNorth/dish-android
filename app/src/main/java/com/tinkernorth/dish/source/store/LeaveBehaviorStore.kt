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

// What happens to the controllers when Dish stops being the screen in front.
enum class LeaveBehavior { PAUSE, TILE, BACKGROUND }

internal val DEFAULT_LEAVE_BEHAVIOR: LeaveBehavior = LeaveBehavior.BACKGROUND

// Storage values are user-facing through cloud-backup of user_preferences.xml; renaming
// is a schema migration. Add new values, do not rename existing ones.
private const val STORAGE_PAUSE = "pause"
private const val STORAGE_TILE = "tile"
private const val STORAGE_BACKGROUND = "background"

internal fun LeaveBehavior.toStorageValue(): String =
    when (this) {
        LeaveBehavior.PAUSE -> STORAGE_PAUSE
        LeaveBehavior.TILE -> STORAGE_TILE
        LeaveBehavior.BACKGROUND -> STORAGE_BACKGROUND
    }

internal fun leaveBehaviorFromStorage(value: String?): LeaveBehavior =
    when (value) {
        STORAGE_PAUSE -> LeaveBehavior.PAUSE
        STORAGE_TILE -> LeaveBehavior.TILE
        STORAGE_BACKGROUND -> LeaveBehavior.BACKGROUND
        else -> DEFAULT_LEAVE_BEHAVIOR
    }

@Singleton
class LeaveBehaviorStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : AbstractStateSource<LeaveBehavior>(
            initialState = readInitialLeaveBehavior(context),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        fun setBehavior(behavior: LeaveBehavior) {
            prefs.edit { putString(KEY_LEAVE_BEHAVIOR, behavior.toStorageValue()) }
            setState(behavior)
        }

        companion object {
            const val PREFS_NAME = "user_preferences"
            const val KEY_LEAVE_BEHAVIOR = "leave_behavior"
        }
    }

private fun readInitialLeaveBehavior(context: Context): LeaveBehavior {
    val prefs = context.getSharedPreferences(LeaveBehaviorStore.PREFS_NAME, Context.MODE_PRIVATE)
    return leaveBehaviorFromStorage(prefs.getString(LeaveBehaviorStore.KEY_LEAVE_BEHAVIOR, null))
}
