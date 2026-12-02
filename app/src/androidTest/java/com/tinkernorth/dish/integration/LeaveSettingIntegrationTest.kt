// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.os.Build
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.settings.SettingsActivity
import org.junit.Assert.assertEquals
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
 */
@RunWith(AndroidJUnit4::class)
class LeaveSettingIntegrationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Before
    fun setUp() {
        AppSingletons.grab()
        assumeTrue("Android asks for notifications from API 33", Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
    }

    private fun ActivityScenario<SettingsActivity>.warningVisibility(): Int {
        val visibility = AtomicInteger()
        onActivity { visibility.set(it.findViewById<View>(R.id.tvLeaveNotificationsOff).visibility) }
        return visibility.get()
    }

    // Android's own prompt belongs to another app, so it is reached the way an accessibility
    // service would: the button is found by the id the permission controller gives it.
    private fun tapAllowInThePrompt(): Boolean {
        val window = instrumentation.uiAutomation.rootInActiveWindow ?: return false
        val allow = window.findAccessibilityNodeInfosByViewId(ALLOW_BUTTON).firstOrNull() ?: return false
        return allow.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun whatIsOnScreen(): String {
        val window = instrumentation.uiAutomation.rootInActiveWindow ?: return "no window"
        return namedNodesUnder(window).joinToString()
    }

    private fun namedNodesUnder(node: AccessibilityNodeInfo): List<String> {
        val children = (0 until node.childCount).mapNotNull(node::getChild)
        val own = listOfNotNull(node.viewIdResourceName)
        return own + children.flatMap(::namedNodesUnder)
    }

    @Test
    fun choosingBackgroundWithNotificationsOffAsksForThemAndAgreeingClearsTheWarning() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            assertEquals("pausing needs no notification", View.GONE, scenario.warningVisibility())

            scenario.onActivity { it.findViewById<View>(R.id.chipLeaveBackground).performClick() }

            assertTrue(
                "Android's prompt should come up over the screen",
                await(timeoutMs = PROMPT_TIMEOUT_MS) { scenario.state == Lifecycle.State.STARTED },
            )
            assertEquals("unanswered, the setting says what is missing", View.VISIBLE, scenario.warningVisibility())
            assertTrue(
                "the prompt should offer Allow; on screen: ${whatIsOnScreen()}",
                await(timeoutMs = PROMPT_TIMEOUT_MS, condition = ::tapAllowInThePrompt),
            )
            assertTrue("the screen should be back in front", await { scenario.state == Lifecycle.State.RESUMED })
            assertEquals("with notifications allowed there is nothing to warn of", View.GONE, scenario.warningVisibility())
        }
    }

    private companion object {
        const val PROMPT_TIMEOUT_MS = 10_000L
        const val ALLOW_BUTTON = "com.android.permissioncontroller:id/permission_allow_button"
    }
}
