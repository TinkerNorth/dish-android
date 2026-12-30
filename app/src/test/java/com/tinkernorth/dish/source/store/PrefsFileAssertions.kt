// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import android.content.Context
import io.mockk.verify

// Backup schema, spelled out rather than read from the stores: a user's restored preferences
// come back only under the file names and keys the build that wrote them used.
internal const val USER_PREFERENCES_FILE = "user_preferences"

// What Dish asked this phone about notifications: kept out of every backup.
internal const val NOTIFICATION_ASKS_FILE = "notification_asks"

// What Android on this phone was asked about the local network: kept out of every backup.
internal const val LOCAL_NETWORK_ASKS_FILE = "local_network_asks"

// The id this install goes by with a PC, one file each: kept out of every backup.
internal const val SATELLITE_IDENTITY_FILE = "satellite"
internal const val MOONLIGHT_IDENTITY_FILE = "moonlight"

// A store reads and writes its one file and no other.
internal fun verifyOnlyPrefsFile(
    context: Context,
    fileName: String,
) {
    verify { context.getSharedPreferences(fileName, Context.MODE_PRIVATE) }
    verify(exactly = 0) { context.getSharedPreferences(neq(fileName), any()) }
}
