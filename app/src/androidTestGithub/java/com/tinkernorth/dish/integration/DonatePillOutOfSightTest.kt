// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.ui.common.DRIFT_STEP_MS
import com.tinkernorth.dish.ui.settings.SettingsActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The donate pill while nobody can see it. The GitHub build floats the pill over the window's
 * content on the screens whose layout has no place for it, Settings among them, so it sits beside
 * the dim rather than inside the screen the dim hides, and its heart beats on an endless animator.
 * A pad that pauses when Dish is left holds the screen on, so Settings dims.
 */
@RunWith(AndroidJUnit4::class)
class DonatePillOutOfSightTest : DirectPadDeviceTest() {
    private val animatorScaleBefore = shell("settings get global $ANIMATOR_SCALE")

    // The app's graph, grabbed for every integration test, puts the pill away so it covers nothing,
    // and CI's emulators run with animators off, under which the heart never beats.
    @Before
    fun bringBackThePillAndItsHeartbeat() {
        donatePillMemory().edit().remove(DISMISSED_AT).commit()
        shell("settings put global $ANIMATOR_SCALE 1")
    }

    @After
    fun putThemAwayAgain() {
        donatePillMemory().edit().putLong(DISMISSED_AT, System.currentTimeMillis()).commit()
        shell(animatorScaleSetBackTo(animatorScaleBefore))
    }

    @Test
    fun theDimHidesTheFloatingDonatePillAndWakingBringsItBack() {
        choose(LeaveBehavior.PAUSE)
        aDirectPadBoundToASatellite()
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            assertTrue("the pad should play", await(condition = ::padPlays))
            assertTrue("the pill should show before the dim", await { scenario.showsTheDonatePill() })
            val before = scenario.whereThePillRests()
            assertTrue("the screen should dim", scenario.dims())
            assertTrue("the dim should take the status bar away", await { !scenario.showsTheStatusBar() })

            assertFalse("the dim should hide the pill", scenario.showsTheDonatePill())
            assertEquals("the pill should keep its place beneath the dim", before, scenario.whereThePillRests())

            tapTheMiddleOf(scenario)
            assertTrue("a tap should wake the screen", await { !scenario.isDimmed() })
            assertTrue("waking should bring the pill back", await { scenario.showsTheDonatePill() })
            assertEquals("the pill should come back where it was", before, scenario.whereThePillRests())
        }
    }

    @Test
    fun theHeartRestsBeneathTheDimAndBeatsAgainOnWaking() {
        choose(LeaveBehavior.PAUSE)
        aDirectPadBoundToASatellite()
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            assertTrue("the pad should play", await(condition = ::padPlays))
            assertTrue("the pill should show before the dim", await { scenario.showsTheDonatePill() })
            assertTrue("the heart should beat while the pill shows", scenario.heartBeats())
            assertTrue("the screen should dim", scenario.dims())
            assertTrue("the hints should go dark", await(HINTS_TIMEOUT_MS) { !scenario.showsTapToWake() })

            val watched = scenario.watch { Thread.sleep(WATCH_MS) }
            val steps = WATCH_MS / DRIFT_STEP_MS
            assertTrue("the window drew ${watched.draws} times in $steps steps", watched.draws <= steps + DRAWS_BESIDE_THE_STEPS)
            assertTrue("the window sent ${watched.frames} frames in $steps steps", watched.frames <= steps + DRAWS_BESIDE_THE_STEPS)

            tapTheMiddleOf(scenario)
            assertTrue("a tap should wake the screen", await { !scenario.isDimmed() })
            assertTrue("the heart should beat again on waking", await { scenario.heartBeats() })
        }
    }

    @Test
    fun theHeartRestsWhileItsScreenIsStoppedAndBeatsAgainOnReturn() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            assertTrue("the pill should show", await { scenario.showsTheDonatePill() })
            assertTrue("the heart should beat while the pill shows", scenario.heartBeats())

            scenario.moveToState(Lifecycle.State.CREATED)
            assertFalse("the heart should rest while its screen is stopped", scenario.heartBeats())

            scenario.moveToState(Lifecycle.State.RESUMED)
            assertTrue("the heart should beat again on return", await { scenario.heartBeats() })
        }
    }

    private fun donatePillMemory() = context.getSharedPreferences(DONATE_PILL_PREFS, Context.MODE_PRIVATE)

    private fun animatorScaleSetBackTo(value: String): String =
        if (value == UNSET) "settings delete global $ANIMATOR_SCALE" else "settings put global $ANIMATOR_SCALE $value"

    private fun <A : Activity> ActivityScenario<A>.showsTheDonatePill(): Boolean = readNow(::showsTheDonatePillIn)

    private fun showsTheDonatePillIn(activity: Activity): Boolean = activity.findViewById<View>(R.id.donatePill)?.isShown == true

    private fun <A : Activity> ActivityScenario<A>.showsTapToWake(): Boolean = readNow(::showsTapToWakeIn)

    private fun showsTapToWakeIn(activity: Activity): Boolean = activity.findViewById<View>(R.id.tvLowPowerTapToWake).isShown

    // Read once the window has nothing left to lay out, so a move the bars set off has landed.
    private fun <A : Activity> ActivityScenario<A>.whereThePillRests(): Rect {
        val isAtRest = await { readNow(::pillIsAtRest) }
        assertTrue("the pill should come to rest, laid out and slid in: ${readNow(::pillMotion)}", isAtRest)
        return readNow { onScreen(it.findViewById(R.id.donatePill)) }
    }

    private fun pillIsAtRest(activity: Activity): Boolean {
        val pill = activity.findViewById<View>(R.id.donatePill)
        val isLaidOut = !activity.window.decorView.isLayoutRequested
        return isLaidOut && pill.translationY == 0f && pill.alpha == 1f
    }

    private fun pillMotion(activity: Activity): String {
        val pill = activity.findViewById<View>(R.id.donatePill)
        val isLaidOut = !activity.window.decorView.isLayoutRequested
        return "laid out $isLaidOut, translationY ${pill.translationY}, alpha ${pill.alpha}"
    }

    private fun <A : Activity> ActivityScenario<A>.heartBeats(): Boolean {
        val sizes = (1..HEART_LOOKS).map { heartSizeAfter(HEART_LOOK_MS) }
        return sizes.distinct().size > 1
    }

    private fun <A : Activity> ActivityScenario<A>.heartSizeAfter(waitMs: Long): Float {
        Thread.sleep(waitMs)
        return readNow { it.findViewById<View>(R.id.donatePillHeart).scaleX }
    }

    private companion object {
        const val DONATE_PILL_PREFS = "user_preferences"
        const val DISMISSED_AT = "donate_pill_dismissed_at"
        const val ANIMATOR_SCALE = "animator_duration_scale"
        const val UNSET = "null"
        const val HINTS_TIMEOUT_MS = 20_000L
        const val WATCH_MS = 10_000L
        const val DRAWS_BESIDE_THE_STEPS = 3
        const val HEART_LOOKS = 5
        const val HEART_LOOK_MS = 100L
    }
}
