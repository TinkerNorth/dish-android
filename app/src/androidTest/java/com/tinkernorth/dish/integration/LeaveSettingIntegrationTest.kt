// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What leaving does and Dish's notifications are separate settings: choosing a leave behaviour
 * never asks for notifications, even one that carries on with them off.
 */
@RunWith(AndroidJUnit4::class)
class LeaveSettingIntegrationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Before
    fun setUp() {
        AppSingletons.grab()
        assumeTrue("Android asks for notifications from API 33", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    }

    private fun canFloat(): Boolean = context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun settingsIntent(): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("dish://settings"))

    @Test
    fun choosingBackgroundWithNotificationsOffAsksNothing() {
        ActivityScenario.launch<MainActivity>(settingsIntent()).use { scenario ->
            AppSingletons.leaveBehavior.setBehavior(LeaveBehavior.PAUSE)
            AppSingletons.leaveBehavior.setBehavior(LeaveBehavior.BACKGROUND)

            Thread.sleep(QUIET_MS)
            assertFalse("choosing what leaving does asked for notifications: ${onTopOfDishsTasks(context)}", androidsPromptIsUp(context))
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            closeDishsTasks(context)
        }
    }

    @Test
    fun choosingTheTileWithNotificationsOffAsksNothing() {
        assumeTrue("this device has no picture-in-picture", canFloat())
        ActivityScenario.launch<MainActivity>(settingsIntent()).use { scenario ->
            AppSingletons.leaveBehavior.setBehavior(LeaveBehavior.TILE)

            Thread.sleep(QUIET_MS)
            assertFalse("choosing what leaving does asked for notifications: ${onTopOfDishsTasks(context)}", androidsPromptIsUp(context))
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            closeDishsTasks(context)
        }
    }
}
