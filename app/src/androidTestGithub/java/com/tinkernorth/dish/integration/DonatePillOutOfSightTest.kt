// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Activity
import android.content.Intent
import android.view.View
import androidx.core.net.toUri
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.common.DRIFT_STEP_MS
import com.tinkernorth.dish.ui.main.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * D-63: The floating donate pill and toolbar heart are permanently retired. Settings dims cleanly
 * while a Direct pad streams and keeps frame draws bounded beneath the dim overlay.
 */
@RunWith(AndroidJUnit4::class)
class DonatePillOutOfSightTest : DirectPadDeviceTest() {
    @get:Rule val fullScreenNotice = FullScreenNoticeConfirmed()

    @Test
    fun settingsDimsCleanlyWithNoFloatingDonatePillAndWakesOnTap() {
        aDirectPadBoundToASatellite()
        val intent =
            Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java)
                .setData("dish://settings".toUri())
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            assertTrue("the pad should play", await(condition = ::padPlays))
            assertTrue("the screen should dim", scenario.dims())
            assertTrue("the dim should take the status bar away", await { !scenario.showsTheStatusBar() })
            assertTrue("the hints should go dark", await(HINTS_TIMEOUT_MS) { !scenario.showsTapToWake() })

            val watched = scenario.watch { Thread.sleep(WATCH_MS) }
            val steps = WATCH_MS / DRIFT_STEP_MS
            assertTrue("the window drew ${watched.draws} times in $steps steps", watched.draws <= steps + DRAWS_BESIDE_THE_STEPS)

            tapTheMiddleOf(scenario)
            assertTrue("a tap should wake the screen", await { !scenario.isDimmed() })
        }
    }

    private fun <A : Activity> ActivityScenario<A>.showsTapToWake(): Boolean = readNow(::showsTapToWakeIn)

    private fun showsTapToWakeIn(activity: Activity): Boolean = activity.findViewById<View>(R.id.tvLowPowerTapToWake).isShown

    private companion object {
        const val HINTS_TIMEOUT_MS = 20_000L
        const val WATCH_MS = 10_000L
        const val DRAWS_BESIDE_THE_STEPS = 3
    }
}
