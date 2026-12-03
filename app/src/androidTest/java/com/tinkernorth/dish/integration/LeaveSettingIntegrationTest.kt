// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.Manifest
import android.app.ActivityManager
import android.os.Build
import android.view.View
import androidx.lifecycle.Lifecycle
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
import java.util.concurrent.atomic.AtomicInteger

/**
 * The notification is how Dish shows it is still streaming off screen and where its Stop button
 * lives, and from Android 13 an app has it only by asking. On a fresh install nothing has asked:
 * choosing a leave behaviour that carries on is the moment Dish does, and until a person agrees
 * the setting says what is missing.
 *
 * Android's prompt is another app's screen, opened on top of Dish's own task. It is recognised
 * here by what Android says is on top of that task, which needs nothing read out of the prompt.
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

    private fun dishsTasks(): List<ActivityManager.AppTask> = context.getSystemService(ActivityManager::class.java).appTasks

    private fun onTopOfDishsTasks(): List<String> = dishsTasks().mapNotNull { it.taskInfo?.topActivity?.className }

    private fun androidsPromptIsUp(): Boolean = onTopOfDishsTasks().any { it.endsWith(ANDROIDS_PROMPT) }

    private fun ActivityScenario<SettingsActivity>.warningVisibility(): Int {
        val visibility = AtomicInteger()
        onActivity { visibility.set(it.findViewById<View>(R.id.tvLeaveNotificationsOff).visibility) }
        return visibility.get()
    }

    private fun ActivityScenario<SettingsActivity>.chooseBackground() =
        onActivity { it.findViewById<View>(R.id.chipLeaveBackground).performClick() }

    @Test
    fun choosingBackgroundWithNotificationsOffBringsUpAndroidsPromptAndTheSettingWarns() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            assertEquals("pausing needs no notification", View.GONE, scenario.warningVisibility())
            assertFalse("nothing has asked yet", androidsPromptIsUp())

            scenario.chooseBackground()

            assertTrue(
                "Android's prompt should come up; on top of Dish's tasks: ${onTopOfDishsTasks()}",
                await(timeoutMs = PROMPT_TIMEOUT_MS, condition = ::androidsPromptIsUp),
            )
            assertEquals("unanswered, the setting says what is missing", View.VISIBLE, scenario.warningVisibility())
            dishsTasks().forEach(ActivityManager.AppTask::finishAndRemoveTask)
        }
    }

    @Test
    fun withNotificationsAllowedChoosingBackgroundAsksNothingAndWarnsOfNothing() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.chooseBackground()

            Thread.sleep(QUIET_MS)
            assertFalse("there is nothing to ask for", androidsPromptIsUp())
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            assertEquals("with notifications allowed there is nothing to warn of", View.GONE, scenario.warningVisibility())
        }
    }

    private companion object {
        const val ANDROIDS_PROMPT = "GrantPermissionsActivity"
        const val PROMPT_TIMEOUT_MS = 20_000L
        const val QUIET_MS = 1_500L
    }
}
