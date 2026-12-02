// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.jni.PhysicalSlotNative
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.BackgroundPlayMarker
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.settings.SettingsActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * What leaving Dish does to a controller in Direct mode, through the real application: its two
 * lifecycles, the slot binder, the native slot table and the wire, against an in-process
 * satellite, with Android's own home action and picture-in-picture.
 *
 * An emulator has no USB port, so the pad is one the registry is told of, and its reports enter
 * the slot through the native key entry in place of a poller's read; from the slot onward it is
 * the Direct pad's own path. What this cannot show is what a phone does to a process left in the
 * background: Android never stops or throttles a process under instrumentation.
 */
@RunWith(AndroidJUnit4::class)
class LeavingDishIntegrationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private var fake: FakeSatellite? = null

    @Before
    fun setUp() {
        AppSingletons.resetConnections()
        allowNotifications()
    }

    @After
    fun tearDown() {
        AppSingletons.registry.removeUsbSynthetic(DIRECT_PAD)
        AppSingletons.resetConnections()
        fake?.close()
        fake = null
    }

    // The streaming notification is read back below, and from Android 13 it is posted only with
    // this permission. The local network, which the main screen would otherwise ask for over
    // itself (and Android floats only a screen in front), is granted with the app's graph.
    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun aDirectPadBoundToASatellite(): FakeSatellite {
        val satellite = FakeSatellite().also { fake = it }
        val server = satellite.server()
        val id = satelliteConnectionIdFor(server)
        AppSingletons.satellite.pairWithPin(server, "1234")
        assertTrue(
            "session should reach Live",
            await {
                AppSingletons.satellite
                    .get(id)
                    ?.state
                    ?.value == SatelliteSessionState.Live
            },
        )
        AppSingletons.registry.addUsbSynthetic(
            deviceId = DIRECT_PAD,
            name = "Direct pad",
            hasGyro = false,
            pollRateHz = 0,
            vendorId = XBOX_VENDOR,
            productId = XBOX_PAD,
        )
        assertTrue("the hub should take the binding", AppSingletons.hub.bind(DIRECT_SLOT, id, CONTROLLER_TYPE_XBOX))
        return satellite
    }

    private fun choose(behavior: LeaveBehavior) = AppSingletons.leaveBehavior.setBehavior(behavior)

    private fun presence(): DishPresence = AppSingletons.play.state.value.presence

    private fun isPlaying(): Boolean = AppSingletons.play.state.value.playing == setOf(DIRECT_SLOT)

    private fun isStreaming(): Boolean = AppSingletons.streaming.run.value.running

    private fun key(
        keyCode: Int,
        action: Int,
    ) = PhysicalSlotNative.processGamepadKeyEvent(DIRECT_PAD, InputDevice.SOURCE_GAMEPAD, action, keyCode)

    // UDP is lossy and the native slot binds a moment after the play state says it plays, so the
    // button is pressed afresh until the satellite's latest report holds it. It is left held.
    private fun FakeSatellite.comesToSeeHeld(
        keyCode: Int,
        bit: Int,
    ): Boolean {
        val deadline = System.currentTimeMillis() + WIRE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            key(keyCode, KeyEvent.ACTION_UP)
            key(keyCode, KeyEvent.ACTION_DOWN)
            Thread.sleep(WIRE_SETTLE_MS)
            if (holdsNow(bit)) return true
        }
        return false
    }

    private fun FakeSatellite.holdsNow(bit: Int): Boolean = (gamepadButtons.lastOrNull() ?: 0) and bit != 0

    private fun goHome() {
        val wentHome = instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        assertTrue("Android should take the home action", wentHome)
    }

    private fun canFloat(): Boolean {
        val isOldEnough = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        return isOldEnough && context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    private fun ActivityScenario<MainActivity>.isATile(): Boolean {
        val tile = AtomicBoolean()
        onActivity { tile.set(it.isInPictureInPictureMode) }
        return tile.get()
    }

    private fun ActivityScenario<MainActivity>.tapThePill() {
        val offered = AtomicBoolean()
        onActivity { activity ->
            val pill = activity.findViewById<View>(R.id.llStreamingHint)
            offered.set(pill.isClickable)
            pill.performClick()
        }
        assertTrue("the streaming pill should offer the tile while a Direct pad plays", offered.get())
    }

    private fun ActivityScenario<MainActivity>.tileStatus(): String {
        val status = AtomicReference("")
        onActivity { status.set(it.findViewById<TextView>(R.id.tvTileStatus).text.toString()) }
        return status.get()
    }

    private fun resumedScreens(): List<Activity> {
        val resumed = AtomicReference<List<Activity>>(emptyList())
        instrumentation.runOnMainSync {
            resumed.set(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).toList())
        }
        return resumed.get()
    }

    // Asked of the screen itself, whatever stage it is in: a scenario answers only for a screen
    // in a steady one.
    private fun mainScreenIsATile(): Boolean {
        val tile = AtomicBoolean()
        instrumentation.runOnMainSync {
            val screens = ActivityLifecycleMonitorRegistry.getInstance()
            val mains = Stage.entries.flatMap(screens::getActivitiesInStage).filterIsInstance<MainActivity>()
            tile.set(mains.any(Activity::isInPictureInPictureMode))
        }
        return tile.get()
    }

    private fun closeSettings() {
        instrumentation.runOnMainSync {
            ActivityLifecycleMonitorRegistry
                .getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<SettingsActivity>()
                .forEach(Activity::finish)
        }
    }

    private fun answeredChecks(): Long =
        AppSingletons.heartbeats
            .countsFor(setOf(DIRECT_SLOT))
            .values
            .sumOf { it.answered }

    private fun markerFile() = File(context.noBackupFilesDir, BackgroundPlayMarker.FILE_NAME)

    private fun streamingNotification(): Notification? {
        val notifications = context.getSystemService(NotificationManager::class.java)
        val ofTheService =
            notifications.activeNotifications.firstOrNull { it.notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0 }
        return ofTheService?.notification
    }

    private fun streamingNotificationText(): String? =
        streamingNotification()
            ?.extras
            ?.getCharSequence(Notification.EXTRA_TEXT)
            ?.toString()

    // The notification's own Stop button, as a tap on it in the shade would send it.
    private fun stopButton(): Notification.Action? {
        val stop = context.getString(R.string.streaming_notification_stop)
        return streamingNotification()?.actions?.firstOrNull { it.title.toString() == stop }
    }

    private fun backgroundBody(): String {
        val host =
            AppSingletons.hub.connections.value
                .first()
                .label
        return context.resources.getQuantityString(R.plurals.streaming_notification_body_background, 1, 1, host)
    }

    @Test
    fun withBackgroundChosenADirectPadKeepsReachingTheSatelliteAfterDishLeavesTheScreen() {
        val satellite = aDirectPadBoundToASatellite()
        choose(LeaveBehavior.BACKGROUND)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            assertTrue("a press should reach the satellite", satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A))

            goHome()

            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            assertFalse("leaving must not float Dish when the tile is not the choice", scenario.isATile())
            assertTrue("streaming should carry on", isStreaming())
            assertTrue("the pad should still be playing", isPlaying())
            assertTrue(
                "a press made off screen should reach the satellite",
                satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_B, XUSB_B),
            )
            assertTrue("background play should be marked while it lasts", await { markerFile().exists() })
            val answeredSoFar = answeredChecks()
            assertTrue("the satellite's answers should still be counted off screen", await { answeredChecks() > answeredSoFar })
            assertTrue(
                "the notification should say it streams in the background, was \"${streamingNotificationText()}\"",
                await { streamingNotificationText() == backgroundBody() },
            )
        }
    }

    @Test
    fun stopOnTheNotificationEndsBackgroundPlay() {
        val satellite = aDirectPadBoundToASatellite()
        choose(LeaveBehavior.BACKGROUND)
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            assertTrue("a press should reach the satellite", satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A))
            goHome()
            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            assertTrue("streaming should carry on", isStreaming())
            assertTrue("the notification should carry a Stop button", await { stopButton() != null })

            stopButton()?.actionIntent?.send()

            assertTrue("background play should end with the service", await { !isStreaming() })
            assertTrue("the streaming notification should go", await { streamingNotification() == null })
            assertTrue("no mark is left for play that was stopped", await { !markerFile().exists() })
            val reportsBefore = satellite.gamepadButtons.size
            key(KeyEvent.KEYCODE_BUTTON_B, KeyEvent.ACTION_DOWN)
            Thread.sleep(QUIET_MS)
            assertEquals("a pad that was stopped sends nothing", reportsBefore, satellite.gamepadButtons.size)
        }
    }

    @Test
    fun withBackgroundChosenComingBackClearsTheMarkAndThePadPlaysOn() {
        val satellite = aDirectPadBoundToASatellite()
        choose(LeaveBehavior.BACKGROUND)
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue(await(condition = ::isPlaying))
            goHome()
            assertTrue(await { presence() == DishPresence.OFF_SCREEN })
            assertTrue(await { markerFile().exists() })
        }

        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("Dish should read as on screen again", await { presence() == DishPresence.ON_SCREEN })
            assertTrue("the mark should be cleared once Dish is back", await { !markerFile().exists() })
            assertTrue(
                "the pad should still reach the satellite",
                satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A),
            )
        }
    }

    @Test
    fun withPauseChosenLeavingReleasesWhatADirectPadHeldAndSendsNothingMore() {
        val satellite = aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            assertTrue("a press should reach the satellite", satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A))

            goHome()

            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            assertFalse("leaving must not float Dish when pausing is the choice", scenario.isATile())
            assertTrue(
                "the button the pad held should be released on the satellite",
                await { satellite.gamepadButtons.lastOrNull() == NEUTRAL },
            )
            assertTrue("streaming should stop", await { !isStreaming() })
            val reportsBefore = satellite.gamepadButtons.size
            key(KeyEvent.KEYCODE_BUTTON_B, KeyEvent.ACTION_DOWN)
            Thread.sleep(QUIET_MS)
            assertEquals("a pad that was let go sends nothing", reportsBefore, satellite.gamepadButtons.size)
            assertFalse("no mark is left for play that paused", markerFile().exists())
        }
    }

    @Test
    fun floatedFromThePillADirectPadKeepsReachingTheSatelliteAndTheTileSaysSo() {
        assumeTrue("this device has no picture-in-picture", canFloat())
        val satellite = aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            assertTrue("a press should reach the satellite", satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A))

            scenario.tapThePill()

            assertTrue("a tap on the streaming pill should float Dish", await { scenario.isATile() })
            assertTrue("Dish should read as a tile", await { presence() == DishPresence.TILE })
            assertTrue("the pad should still be playing", isPlaying())
            assertTrue(
                "a press made while Dish is a tile should reach the satellite",
                satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_B, XUSB_B),
            )
            assertEquals(context.getString(R.string.tile_streaming), scenario.tileStatus())
            scenario.onActivity(::assertTheTilesDotsAreItsOwn)
        }
    }

    // Every status dot is drawn from one drawable whose colour Android shares between the views
    // that have not made it their own: the tile's green must not follow into a dot drawn later.
    private fun assertTheTilesDotsAreItsOwn(activity: Activity) {
        val dot = activity.findViewById<View>(R.id.vTileDot).background as GradientDrawable
        val mark = activity.findViewById<View>(R.id.vTilePulse)
        val drawnLater = ContextCompat.getDrawable(activity, R.drawable.dot_circle) as GradientDrawable
        assertEquals("the tile's dot is green while it streams", activity.getColor(R.color.colorSuccess), dot.color?.defaultColor)
        assertEquals(
            "the sent-input mark has its own colour",
            activity.getColor(R.color.colorPrimary),
            mark.backgroundTintList?.defaultColor,
        )
        assertEquals("a dot drawn later keeps the drawable's colour", activity.getColor(R.color.colorMuted), drawnLater.color?.defaultColor)
    }

    @Test
    fun closingTheTileReleasesWhatTheDirectPadHeld() {
        assumeTrue("this device has no picture-in-picture", canFloat())
        val satellite = aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue(await(condition = ::isPlaying))
            assertTrue(satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A))
            scenario.tapThePill()
            assertTrue(await { scenario.isATile() })
            assertTrue(await { presence() == DishPresence.TILE })

            scenario.onActivity(Activity::finish)

            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            assertTrue(
                "the button the pad held should be released on the satellite",
                await { satellite.gamepadButtons.lastOrNull() == NEUTRAL },
            )
        }
    }

    @Test
    fun withTheTileChosenGoingHomeFloatsDishByItselfAndThePadPlaysOn() {
        assumeTrue("Android floats an app on leaving from API 31", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        assumeTrue("this device has no picture-in-picture", canFloat())
        val satellite = aDirectPadBoundToASatellite()
        choose(LeaveBehavior.TILE)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            assertTrue("a press should reach the satellite", satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A))

            goHome()

            assertTrue("going home should float Dish", await { scenario.isATile() })
            assertTrue("Dish should read as a tile", await { presence() == DishPresence.TILE })
            assertTrue(
                "a press made while Dish is a tile should reach the satellite",
                satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_B, XUSB_B),
            )
        }
    }

    @Test
    fun withTheTileChosenOpeningAnotherScreenOfDishFloatsNothing() {
        assumeTrue("Android floats an app on leaving from API 31", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        assumeTrue("this device has no picture-in-picture", canFloat())
        aDirectPadBoundToASatellite()
        choose(LeaveBehavior.TILE)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))

            scenario.onActivity { it.findViewById<View>(R.id.btnSettings).performClick() }

            assertTrue("Settings should open", await { resumedScreens().any { it is SettingsActivity } })
            Thread.sleep(QUIET_MS)
            val floated = mainScreenIsATile()
            closeSettings()
            assertTrue("the main screen should come back to the front", await { resumedScreens().any { it is MainActivity } })
            assertFalse("the screen left behind must not float", floated)
            assertEquals(DishPresence.ON_SCREEN, presence())
        }
    }

    private companion object {
        const val DIRECT_PAD = -1000
        const val DIRECT_SLOT = "-1000"
        const val XBOX_VENDOR = 0x045E
        const val XBOX_PAD = 0x028E
        const val XUSB_A = 0x1000
        const val XUSB_B = 0x2000
        const val NEUTRAL = 0
        const val WIRE_TIMEOUT_MS = 20_000L
        const val WIRE_SETTLE_MS = 250L
        const val QUIET_MS = 1_500L
    }
}
