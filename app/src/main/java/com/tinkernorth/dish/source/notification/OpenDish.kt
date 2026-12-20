// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.notification

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import com.tinkernorth.dish.ui.main.MainActivity

// What a tap on one of Dish's notifications does: bring Dish back as it was left. Android resumes
// a task where it stands only for an intent equal to the one the task was started with, which for
// an app opened from the home screen is the launcher's: the main action, the launcher category
// and the main screen's own name, nothing else. An intent that only names the main screen lays a
// second copy of it over whatever screen a person was on. So does the one PackageManager hands
// out for a package on Android 9, which carries the package name as well and so equals nothing.
internal fun dishAsItWasLeft(context: Context): Intent =
    theLaunchersIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

// The intent a launcher starts Dish with. Whatever starts or reaches the main screen from outside
// is built on it, so the task is never left holding an intent a later tap would not equal.
internal fun theLaunchersIntent(context: Context): Intent =
    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClass(context, MainActivity::class.java)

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

// Explicit internal deep-link intent targeting MainActivity (used by launcher shortcuts, Quick
// Settings tiles, and home-screen widgets without constructing an external browser view intent).
// External apps and XML shortcuts still enter via MainActivity's dish:// intent-filter.
internal fun dishDeepLinkIntent(
    context: Context,
    uriString: String,
): Intent =
    theLaunchersIntent(context)
        .setData(uriString.toUri())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
