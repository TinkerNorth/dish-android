// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.main.MainActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Notifications card in Compose Settings: opening Settings with notifications off does not
 * ambush the user with Android's permission prompt.
 */
@RunWith(AndroidJUnit4::class)
class NotificationsSettingIntegrationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Before
    fun setUp() {
        AppSingletons.grab()
        assumeTrue("Android asks for notifications from API 33", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    }

    private fun settingsIntent(): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("dish://settings"))

    @Test
    fun withNotificationsOffOpeningSettingsAsksNothing() {
        ActivityScenario.launch<MainActivity>(settingsIntent()).use { scenario ->
            scenario.onActivity { assertNotNull(it.findViewById<View>(R.id.composeMainShell)) }
            assertFalse("nothing has asked yet", androidsPromptIsUp(context))
        }
    }

    @Test
    fun withNotificationsAllowedSettingsOpensCleanly() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch<MainActivity>(settingsIntent()).use { scenario ->
            scenario.onActivity { assertNotNull(it.findViewById<View>(R.id.composeMainShell)) }
        }
    }
}
