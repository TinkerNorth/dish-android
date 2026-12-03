// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.ActivityManager
import android.content.Context

// Android's notifications prompt is another app's screen, opened on top of Dish's own task. It is
// recognised by what Android says is on top of that task, which needs nothing read out of the
// prompt itself.
internal const val ANDROIDS_PROMPT = "GrantPermissionsActivity"
internal const val PROMPT_TIMEOUT_MS = 20_000L

internal fun dishsTasks(context: Context): List<ActivityManager.AppTask> = context.getSystemService(ActivityManager::class.java).appTasks

internal fun onTopOfDishsTasks(context: Context): List<String> = dishsTasks(context).mapNotNull { it.taskInfo?.topActivity?.className }

internal fun androidsPromptIsUp(context: Context): Boolean = onTopOfDishsTasks(context).any { it.endsWith(ANDROIDS_PROMPT) }

// A prompt left up would sit over the next test's screens.
internal fun closeDishsTasks(context: Context) = dishsTasks(context).forEach(ActivityManager.AppTask::finishAndRemoveTask)
