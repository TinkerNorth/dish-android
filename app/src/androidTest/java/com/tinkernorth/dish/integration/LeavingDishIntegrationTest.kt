// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ServiceLife
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.dishAsItWasLeft
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.ui.connections.ConnectionsActivity
import com.tinkernorth.dish.ui.main.BaseInputOverlayActivity
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import com.tinkernorth.dish.ui.settings.SettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * What leaving Dish does to a controller in Direct mode: whether it keeps reaching the satellite
 * with Background chosen, is let go cleanly with Pause, and plays on as a picture-in-picture tile,
 * with Android's own home action. [DirectPadDeviceTest] says what the pad is and what an emulator
 * cannot show.
 */
@RunWith(AndroidJUnit4::class)
class LeavingDishIntegrationTest : DirectPadDeviceTest() {
    private fun canFloat(): Boolean {
        val isOldEnough = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        return isOldEnough && context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    private fun <A : Activity> ActivityScenario<A>.isATile(): Boolean {
        val tile = AtomicBoolean()
        onActivity { tile.set(it.isInPictureInPictureMode) }
        return tile.get()
    }

    // The pill offers these only while a Direct pad plays, and a pad stops playing for a moment
    // whenever its session is put afresh, as binding it on the main screen can ask. So the tap waits
    // for the offer, and lands in the same pass on the main thread that sees it.
    private fun <A : Activity> ActivityScenario<A>.tapOnThePill(
        @IdRes button: Int,
        @StringRes labelRes: Int,
    ) {
        val label = context.getString(labelRes)
        val tapped =
            await {
                readNow { tryTapPillButton(it, button) } ||
                    tapComposeAction(label)
            }
        assertTrue(
            "the streaming pill should offer '$label' while a Direct pad plays; " +
                "visible=${dumpVisibleText(context.packageName)}",
            tapped,
        )
    }

    private fun tryTapPillButton(
        activity: Activity,
        @IdRes button: Int,
    ): Boolean {
        val tap = activity.findViewById<View?>(button)
        return tap != null && tap.isShown && tap.isEnabled && tap.performClick()
    }

    private fun tapComposeAction(label: String): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        val button = findClickableButton(root, label) ?: return false
        return button.isEnabled && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun <A : Activity> ActivityScenario<A>.tapThePill() = tapOnThePill(R.id.btnPillFloat, R.string.streaming_notification_float)

    private fun <A : Activity> ActivityScenario<A>.tapBackgroundOnThePill() =
        tapOnThePill(R.id.btnPillBackground, R.string.settings_leave_background)

    // The way a person comes back: Dish's icon, which resumes the task as it was left.
    private fun comeBackToDish() {
        context.startActivity(dishAsItWasLeft(context))
        assertTrue("Dish should be back on screen", await { presence() == DishPresence.ON_SCREEN })
    }

    private fun <A : Activity> ActivityScenario<A>.tileStatus(): String {
        val status = AtomicReference("")
        onActivity { status.set(it.findViewById<TextView>(R.id.tvTileStatus).text.toString()) }
        return status.get()
    }

    // Asked of the screen itself, whatever stage it is in: a scenario answers only for a screen
    // in a steady one.
    private fun mainScreenIsATile(): Boolean {
        val tile = AtomicBoolean()
        instrumentation.runOnMainSync { tile.set(isAnyMainActivityInPip()) }
        return tile.get()
    }

    private fun isAnyMainActivityInPip(): Boolean {
        val screens = ActivityLifecycleMonitorRegistry.getInstance()
        val mains = Stage.entries.flatMap(screens::getActivitiesInStage).filterIsInstance<MainActivity>()
        return mains.any(Activity::isInPictureInPictureMode)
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

    private fun closeConnections() {
        instrumentation.runOnMainSync {
            ActivityLifecycleMonitorRegistry
                .getInstance()
                .getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<ConnectionsActivity>()
                .forEach(Activity::finish)
        }
    }

    private fun tapConnectOnConnectionsScreen(): Boolean {
        if (!resumedScreens().any { it is ConnectionsActivity }) return false
        return tapComposeAction(context.getString(R.string.pc_action_connect))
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
            awaitStopButton().actionIntent.send()

            assertTrue("background play should end with the service", await { !isStreaming() })
            assertTrue("the service should end", await { AppSingletons.serviceLiveness.state.value == ServiceLife.GONE })
            val notificationWent = await { streamingNotificationById() == null }
            assertTrue("the streaming notification should go; it still reads: ${streamingNotificationText()}", notificationWent)
            assertTrue("no mark is left for play that was stopped", await { !markerFile().exists() })
            assertTrue(
                "the button the pad held should be released on the satellite",
                await { satellite.gamepadButtons.lastOrNull() == NEUTRAL },
            )
            val reportsBefore = satellite.gamepadButtons.size
            key(KeyEvent.KEYCODE_BUTTON_B, KeyEvent.ACTION_DOWN)
            Thread.sleep(QUIET_MS)
            assertEquals("a pad that was stopped sends nothing", reportsBefore, satellite.gamepadButtons.size)
        }
    }

    // Stop closes the link and nothing reconnects a link the person closed, so no pad is left
    // waiting for it and nothing in between reads as reconnecting.
    @Test
    fun afterAStopWhileAwayNoPadWaitsForTheLinkItClosed() {
        aDirectPadBoundToASatellite()
        choose(LeaveBehavior.BACKGROUND)
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue(await(condition = ::isPlaying))
            goHome()
            assertTrue(await { presence() == DishPresence.OFF_SCREEN })
            awaitStopButton().actionIntent.send()

            assertTrue("background play should end", await { !isStreaming() })
            val nobodyWaits =
                await {
                    AppSingletons.play.state.value.waitingForTheLink
                        .isEmpty()
                }
            assertTrue(
                "no pad should wait for a link Stop closed; waiting: ${AppSingletons.play.state.value.waitingForTheLink}",
                nobodyWaits,
            )
        }
    }

    // Stop holds the satellite down against Dish's own reconnects. Connecting the PC again on the
    // Connections screen is the person asking for it back, so the bound pad resumes playing.
    @Test
    fun afterAStopConnectingThePcBringsItsSatelliteBack() {
        aDirectPadBoundToASatellite()
        choose(LeaveBehavior.BACKGROUND)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue(await(condition = ::isPlaying))
            goHome()
            assertTrue(await { presence() == DishPresence.OFF_SCREEN })
            awaitStopButton().actionIntent.send()
            assertTrue("background play should end", await { !isStreaming() })
            comeBackToDish()

            scenario.onActivity { it.startActivity(Intent(it, ConnectionsActivity::class.java)) }
            assertTrue("Connections should open", await { resumedScreens().any { it is ConnectionsActivity } })
            assertTrue("the PC card should offer Connect after Stop", await(condition = ::tapConnectOnConnectionsScreen))

            val playsAgain = await(condition = ::isPlaying)
            closeConnections()
            assertTrue("the pad should play again; its link reads ${AppSingletons.hub.boundConnection(DIRECT_SLOT)?.live}", playsAgain)
        }
    }

    @Test
    fun aStopWhileDishIsATileLeavesTheTileSayingNothingIsStreaming() {
        assumeTrue("this device has no picture-in-picture", canFloat())
        choose(LeaveBehavior.BACKGROUND)
        aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue(await(condition = ::isPlaying))
            scenario.tapThePill()
            assertTrue(await { scenario.isATile() })
            awaitStopButton().actionIntent.send()

            val nothing = context.getString(R.string.tile_nothing_to_stream)
            val saysNothing = await { scenario.tileStatus() == nothing }
            assertTrue(
                "the tile should say nothing is streaming; it says ${scenario.tileStatus()}, " +
                    "play ${AppSingletons.play.state.value}, links ${AppSingletons.hub.connections.value.map { it.live }}",
                saysNothing,
            )
        }
    }

    // A Stop on a notification a person still sees after its service ended must not start the
    // service again, which would put a fresh notification in front of them.
    @Test
    fun aStopOnAServiceThatHasEndedDoesNotStartItAgain() {
        aDirectPadBoundToASatellite()
        choose(LeaveBehavior.BACKGROUND)
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue(await(condition = ::isPlaying))
            goHome()
            assertTrue(await { presence() == DishPresence.OFF_SCREEN })
            val stop = awaitStopButton().actionIntent
            stop.send()
            assertTrue("the first Stop should end the service", await { AppSingletons.serviceLiveness.state.value == ServiceLife.GONE })

            val seen = Collections.synchronizedSet(mutableSetOf<ServiceLife>())
            val watch = CoroutineScope(Dispatchers.Unconfined).launch { AppSingletons.serviceLiveness.state.collect(seen::add) }
            try {
                stop.send()
                Thread.sleep(QUIET_MS)
            } finally {
                watch.cancel()
            }

            assertEquals("a Stop on an ended service started it: $seen", setOf(ServiceLife.GONE), seen.toSet())
            assertEquals("nothing should be posted", null, streamingNotificationById())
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
        choose(LeaveBehavior.PAUSE)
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

    // On Dish 1.0, MainActivity hosts the Compose DishSessionBar in the docked chrome slot rather
    // than the legacy XML streaming pill: all its action buttons must appear and stay above the
    // bottom navigation chrome inside window bounds.
    @Test
    fun withADirectPadPlayingTheStreamingPillFitsTheRoomScreensLeaveForIt() {
        val pcName = aDirectPadBoundToASatellite().server().name
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue(await(condition = ::isPlaying))
            assertTrue(
                "the session bar should show its buttons within chrome bounds",
                await { sessionBarShowsButtonsAboveNav(pcName) },
            )
        }
    }

    private fun sessionBarShowsButtonsAboveNav(pcName: String): Boolean {
        val root = activeWindowRoot(context.packageName) ?: return false
        val rootBounds = visibleBounds(root)
        val requiredLabels =
            buildList {
                add(context.getString(R.string.settings_leave_background))
                add(context.getString(R.string.session_bar_dim))
                add(context.getString(R.string.session_bar_open_mouse_on, pcName))
                if (canFloat()) add(context.getString(R.string.streaming_notification_float))
            }
        val buttons =
            requiredLabels.map { label ->
                val node = findClickableButton(root, label) ?: return false
                if (!node.isEnabled) return false
                visibleBounds(node)
            }
        val navBounds = findVisibleNodeWithExactText(root, context.getString(R.string.nav_home))?.let(::visibleBounds)
        return buttons.all { bounds ->
            bounds.width() > 0 &&
                bounds.height() > 0 &&
                bounds.left >= rootBounds.left &&
                bounds.right <= rootBounds.right &&
                bounds.bottom <= rootBounds.bottom &&
                (navBounds == null || !Rect.intersects(bounds, navBounds))
        }
    }

    // The input overlays float like every other screen: their own touch controls stop in a tile,
    // the Direct pad playing behind them does not.
    @Test
    fun fromTheMouseScreenThePillFloatsItAndTheDirectPadPlaysOn() {
        assumeTrue("this device has no picture-in-picture", canFloat())
        val satellite = aDirectPadBoundToASatellite()
        val mouse =
            Intent(context, MouseOverlayActivity::class.java)
                .putExtra(BaseInputOverlayActivity.EXTRA_CONNECTION_ID, satelliteConnectionIdFor(satellite.server()))
        ActivityScenario.launch<MouseOverlayActivity>(mouse).use { scenario ->
            assertTrue("the pad should play while the mouse screen is in front", await(condition = ::isPlaying))

            scenario.tapThePill()

            assertTrue("a tap on the mouse screen's streaming pill should float it", await { scenario.isATile() })
            assertTrue("Dish should read as a tile", await { presence() == DishPresence.TILE })
            assertTrue(
                "a press made while the mouse screen is a tile should reach the satellite",
                satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_B, XUSB_B),
            )
            assertEquals(context.getString(R.string.tile_streaming), scenario.tileStatus())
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
    fun withPauseChosenClosingTheTileReleasesWhatTheDirectPadHeld() {
        assumeTrue("this device has no picture-in-picture", canFloat())
        choose(LeaveBehavior.PAUSE)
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

    // Android's own close on the tile closes the window, as Home leaves the screen: with background
    // play chosen the pad plays on. Ending play is the Stop button's.
    @Test
    fun withBackgroundChosenClosingTheTileLeavesTheDirectPadPlaying() {
        assumeTrue("this device has no picture-in-picture", canFloat())
        choose(LeaveBehavior.BACKGROUND)
        val satellite = aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue(await(condition = ::isPlaying))
            scenario.tapThePill()
            assertTrue(await { scenario.isATile() })

            scenario.onActivity(Activity::finish)

            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            assertTrue("streaming should carry on", isStreaming())
            assertTrue(
                "a press made after the tile closed should reach the satellite",
                satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_B, XUSB_B),
            )
        }
    }

    @Test
    fun withNothingChosenGoingHomeKeepsADirectPadPlaying() {
        val satellite = aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))

            goHome()

            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            assertTrue("streaming should carry on", isStreaming())
            assertTrue(
                "a press made after going home should reach the satellite",
                satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_B, XUSB_B),
            )
        }
    }

    @Test
    fun withPauseChosenThePillsBackgroundButtonLeavesTheDirectPadPlaying() {
        choose(LeaveBehavior.PAUSE)
        val satellite = aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))

            scenario.tapBackgroundOnThePill()

            assertTrue("Dish should step into the background", await { presence() == DishPresence.OFF_SCREEN })
            assertFalse("the background is not the tile", scenario.isATile())
            assertTrue("streaming should carry on", isStreaming())
            assertTrue(
                "a press made in the background should reach the satellite",
                satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_B, XUSB_B),
            )
        }
    }

    @Test
    fun afterTheBackgroundButtonsTripGoingHomeDoesWhatWasChosenAgain() {
        choose(LeaveBehavior.PAUSE)
        val satellite = aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue(await(condition = ::isPlaying))
            scenario.tapBackgroundOnThePill()
            assertTrue(await { presence() == DishPresence.OFF_SCREEN })
            comeBackToDish()
            assertTrue("the pad should play again on screen", await(condition = ::isPlaying))
            assertTrue(satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A))

            goHome()

            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            assertTrue("streaming should stop, as Pause says", await { !isStreaming() })
            assertTrue(
                "the button the pad held should be released on the satellite",
                await { satellite.gamepadButtons.lastOrNull() == NEUTRAL },
            )
        }
    }

    // Android refuses to move a pinned app back, so the tap asks nothing of a departure that never
    // happened, and the next departure does what was chosen.
    @Test
    fun aBackgroundTapAndroidRefusesLeavesTheNextDepartureToTheChoice() {
        choose(LeaveBehavior.PAUSE)
        aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            scenario.pin()
            try {
                scenario.tapBackgroundOnThePill()
                Thread.sleep(QUIET_MS)
                assertEquals("a pinned Dish stays on screen", DishPresence.ON_SCREEN, presence())
                assertEquals(LeaveBehavior.PAUSE, AppSingletons.play.state.value.leaveBehavior)
            } finally {
                unpin()
            }

            goHome()

            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            val stopped = await { !isStreaming() }
            assertTrue("streaming should stop, as Pause says", stopped)
        }
    }

    private fun <A : Activity> ActivityScenario<A>.pin() {
        val task = AtomicInteger()
        onActivity { task.set(it.taskId) }
        val said = shell("am task lock ${task.get()}")
        val pinned = await { lockTaskState() != ActivityManager.LOCK_TASK_MODE_NONE }
        assertTrue("Dish should be pinned; the shell said \"$said\"", pinned)
    }

    private fun unpin() {
        val said = shell("am task lock stop")
        val unpinned = await { lockTaskState() == ActivityManager.LOCK_TASK_MODE_NONE }
        assertTrue("Dish should be unpinned; the shell said \"$said\"", unpinned)
    }

    private fun lockTaskState(): Int = context.getSystemService(ActivityManager::class.java).lockTaskModeState

    // Android still has the tile set to float on leaving when the tap moves Dish back: the plan that
    // turns it off follows the ask a moment later.
    @Test
    fun withTheTileChosenThePillsBackgroundButtonStepsIntoTheBackgroundNotATile() {
        assumeTrue("Android floats an app on leaving from API 31", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        assumeTrue("this device has no picture-in-picture", canFloat())
        choose(LeaveBehavior.TILE)
        val satellite = aDirectPadBoundToASatellite()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))

            scenario.tapBackgroundOnThePill()

            val stepped = await { presence() == DishPresence.OFF_SCREEN }
            assertTrue("Dish should step into the background, but reads ${presence()}", stepped)
            Thread.sleep(QUIET_MS)
            assertFalse("the background is not the tile", scenario.isATile())
            assertEquals(DishPresence.OFF_SCREEN, presence())
            assertTrue("streaming should carry on", isStreaming())
            assertTrue(
                "a press made in the background should reach the satellite",
                satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_B, XUSB_B),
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

            scenario.onActivity { it.startActivity(Intent(it, SettingsActivity::class.java)) }

            assertTrue("Settings should open", await { resumedScreens().any { it is SettingsActivity } })
            Thread.sleep(QUIET_MS)
            val floated = mainScreenIsATile()
            closeSettings()
            assertTrue("the main screen should come back to the front", await { resumedScreens().any { it is MainActivity } })
            assertFalse("the screen left behind must not float", floated)
            assertEquals(DishPresence.ON_SCREEN, presence())
        }
    }
}
