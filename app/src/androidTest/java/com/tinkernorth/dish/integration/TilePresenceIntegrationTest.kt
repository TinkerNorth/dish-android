// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.ActivityManager
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.EXTRA_FLOAT_TILE
import com.tinkernorth.dish.source.notification.theLaunchersIntent
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * What Android does with a screen of Dish that floats as a picture-in-picture tile, on the device
 * itself: the facts the tile is built on. The screen stays started but loses input focus, the
 * process is still the one in front as far as Android's importance goes, and Dish's own presence
 * reads as the tile with the status light in place of the screen.
 */
@RunWith(AndroidJUnit4::class)
class TilePresenceIntegrationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun setUp() {
        AppSingletons.grab()
        assumeTrue("picture-in-picture arrived with API 26", Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        assumeTrue(
            "this device has no picture-in-picture",
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE),
        )
    }

    private fun settingsIntent(): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("dish://settings"))

    private fun ActivityScenario<MainActivity>.float(): Boolean {
        val floated = AtomicBoolean()
        onActivity { floated.set(it.enterPictureInPictureMode(PictureInPictureParams.Builder().build())) }
        return floated.get()
    }

    private fun ActivityScenario<MainActivity>.isATile(): Boolean {
        val tile = AtomicBoolean()
        onActivity { tile.set(it.isInPictureInPictureMode) }
        return tile.get()
    }

    private fun ActivityScenario<MainActivity>.presence(): DishPresence {
        val seen = AtomicReference<DishPresence>()
        onActivity { seen.set(it.chromeDeps.gamepad.play.state.value.presence) }
        return seen.get()
    }

    private fun ActivityScenario<MainActivity>.hasFocus(): Boolean {
        val focused = AtomicBoolean()
        onActivity { focused.set(it.hasWindowFocus()) }
        return focused.get()
    }

    private fun ActivityScenario<MainActivity>.statusLightVisibility(): Int {
        val visibility = AtomicInteger()
        onActivity { visibility.set(it.findViewById<View>(R.id.llStreamTile).visibility) }
        return visibility.get()
    }

    private fun importance(): Int = ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance

    // What the streaming notification's Floating tile button sends when no main screen is left to
    // hand it to, as after Dish was swiped out of the recent apps while it streamed.
    private fun theTileAsk(): Intent = theLaunchersIntent(context).putExtra(EXTRA_FLOAT_TILE, true)

    private fun dishsPresence(): DishPresence = AppSingletons.play.state.value.presence

    @Test
    fun aScreenInFrontReadsAsOnScreenAndShowsNoStatusLight() {
        ActivityScenario.launch<MainActivity>(settingsIntent()).use { scenario ->
            assertTrue(await { scenario.presence() == DishPresence.ON_SCREEN })
            assertEquals(View.GONE, scenario.statusLightVisibility())
        }
    }

    @Test
    fun aFloatedScreenStaysStartedLosesFocusAndReadsAsTheTile() {
        ActivityScenario.launch<MainActivity>(settingsIntent()).use { scenario ->
            assertTrue(await { scenario.hasFocus() })

            assertTrue("Android refused to float the screen", scenario.float())
            assertTrue(await { scenario.isATile() })

            assertTrue(await { scenario.presence() == DishPresence.TILE })
            assertEquals(Lifecycle.State.STARTED, scenario.state)
            assertTrue(await { !scenario.hasFocus() })
            assertEquals(View.VISIBLE, scenario.statusLightVisibility())
            Log.i(TAG, "importance as a tile: ${importance()}")
            assertEquals(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND, importance())
            assertFalse(scenario.hasFocus())
        }
    }

    @Test
    fun aMainScreenStartedWithTheTileAskFloats() {
        ActivityScenario.launch<MainActivity>(theTileAsk()).use {
            assertTrue("the ask should float the screen it starts", await { dishsPresence() == DishPresence.TILE })
        }
    }

    // A task reopened from the recent apps after its screens closed starts its first screen again
    // with the intent the task was started with, marked as coming from the recent apps.
    @Test
    fun aMainScreenReopenedFromTheRecentAppsDoesNotFloatAgain() {
        val reopened = theTileAsk().addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        ActivityScenario.launch<MainActivity>(reopened).use { scenario ->
            Thread.sleep(QUIET_MS)

            assertEquals("the ask had its answer when it first came", DishPresence.ON_SCREEN, dishsPresence())
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }

    private companion object {
        const val TAG = "TilePresenceTest"
    }
}
