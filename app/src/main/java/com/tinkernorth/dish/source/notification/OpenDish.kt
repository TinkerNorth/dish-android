// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.notification

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.tinkernorth.dish.ui.main.MainActivity

// What a tap on one of Dish's notifications does: bring Dish back as it was left. The launcher's
// own intent resumes the task where it stands. An intent that names the main screen would lay a
// second copy of it over whatever screen a person was on, and Back would then walk through both.
internal fun dishAsItWasLeft(context: Context): Intent =
    context.packageManager.getLaunchIntentForPackage(context.packageName)
        ?: Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

internal fun openDishAsItWasLeft(
    context: Context,
    requestCode: Int,
): PendingIntent =
    PendingIntent.getActivity(
        context,
        requestCode,
        dishAsItWasLeft(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
