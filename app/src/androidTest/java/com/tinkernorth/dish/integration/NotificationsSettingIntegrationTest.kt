// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.Manifest
import android.os.Build
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.settings.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

/**
 * The Notifications card in Settings, on its own: it says whether Android shows Dish's
 * notifications, and its button turns them on through Android's prompt while a fresh install has
 * not been asked. On a fresh install nothing has asked.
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

    private fun ActivityScenario<SettingsActivity>.textOf(view: Int): String {
        val text = AtomicReference("")
        onActivity { text.set(it.findViewById<TextView>(view).text.toString()) }
        return text.get()
    }

    @Test
    fun withNotificationsOffTheCardSaysSoAndItsButtonBringsUpAndroidsPrompt() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            assertEquals(context.getString(R.string.settings_notifications_off), scenario.textOf(R.id.tvNotificationsState))
            assertEquals(context.getString(R.string.settings_notifications_turn_on), scenario.textOf(R.id.btnNotifications))
            assertFalse("nothing has asked yet", androidsPromptIsUp(context))

            scenario.onActivity { it.findViewById<TextView>(R.id.btnNotifications).performClick() }

            assertTrue(
                "Android's prompt should come up; on top of Dish's tasks: ${onTopOfDishsTasks(context)}",
                await(timeoutMs = PROMPT_TIMEOUT_MS) { androidsPromptIsUp(context) },
            )
            closeDishsTasks(context)
        }
    }

    @Test
    fun withNotificationsAllowedTheCardSaysSoAndLeadsToAndroidsSettings() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            assertEquals(context.getString(R.string.settings_notifications_on), scenario.textOf(R.id.tvNotificationsState))
            assertEquals(context.getString(R.string.settings_notifications_manage), scenario.textOf(R.id.btnNotifications))
        }
    }
}
