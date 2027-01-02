// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.notification.StatusBarNotification
import android.view.KeyEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.source.notification.STOPPED_NOTICE_ID
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.ui.diagnostics.DiagnosticsActivity
import com.tinkernorth.dish.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/**
 * What Dish's streaming notification says and does while a controller in Direct mode streams,
 * read back from Android itself: its title and words state by state, its running timer, what a
 * tap on it brings back, the line an idle stop leaves behind, and that swiping Dish out of the
 * recent apps does not end play a person asked to keep. [DirectPadDeviceTest] says what the pad
 * is and what an emulator cannot show.
 */
@RunWith(AndroidJUnit4::class)
class StreamingNotificationIntegrationTest : DirectPadDeviceTest() {
    private fun notifications(): NotificationManager = context.getSystemService(NotificationManager::class.java)

    private fun Notification.title(): String? = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun Notification.words(): String? = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    private fun Notification.hasARunningTimer(): Boolean = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)

    private fun host(): String =
        AppSingletons.hub.connections.value
            .first()
            .label

    private fun buttonNamed(title: String): Notification.Action? =
        streamingNotification()?.actions?.firstOrNull { it.title.toString() == title }

    private fun stoppedNotice(): StatusBarNotification? = notifications().activeNotifications.firstOrNull { it.id == STOPPED_NOTICE_ID }

    private fun screensOf(kind: Class<*>): Int {
        val count = AtomicInteger()
        instrumentation.runOnMainSync { count.set(countAliveScreens(kind)) }
        return count.get()
    }

    private fun countAliveScreens(kind: Class<*>): Int {
        val screens = ActivityLifecycleMonitorRegistry.getInstance()
        val alive = Stage.entries.filter { it != Stage.DESTROYED }.flatMap(screens::getActivitiesInStage)
        return alive.count(kind::isInstance)
    }

    // A tap in the shade is sent by Android itself. Sent from here, a background start has to be
    // allowed by the sender, which from Android 14 it says in so many words. Before Android 10,
    // Android holds back for five seconds a screen that an app in the background starts after the
    // home action; the shade lifts that hold before it sends a tap, and a tap from here waits it out.
    private fun tap(intent: PendingIntent) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) Thread.sleep(HOME_HOLD_MS)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            intent.send()
            return
        }
        val allowed = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(allowedFromTheBackground())
        intent.send(context, 0, null, null, null, null, allowed.toBundle())
    }

    private fun allowedFromTheBackground(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
        } else {
            ALLOWED_AS_ANDROID_14_SPELLS_IT
        }

    private fun streamingToTheBackground(): FakeSatellite {
        val satellite = aDirectPadBoundToASatellite()
        choose(LeaveBehavior.BACKGROUND)
        return satellite
    }

    @Test
    fun theNotificationIsHeadedByItsStateAndCountsTheTimeSinceDishLeft() {
        val satellite = streamingToTheBackground()
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            assertTrue("a press should reach the satellite", satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A))
            val streaming = context.resources.getQuantityString(R.plurals.streaming_notification_body, 1, 1, host())
            assertTrue("on screen it should say what streams", await { streamingNotification()?.words() == streaming })
            assertEquals(context.getString(R.string.streaming_notification_title), streamingNotification()?.title())
            assertFalse("with Dish in front there is no time away to count", streamingNotification()?.hasARunningTimer() == true)
            val leftAt = System.currentTimeMillis()

            goHome()

            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            assertTrue("it should say it streams in the background", await { streamingNotificationText() == backgroundBody() })
            val away = streamingNotification()
            assertEquals(context.getString(R.string.streaming_notification_title), away?.title())
            assertTrue("it should count the time since Dish left", away?.hasARunningTimer() == true)
            assertTrue("the timer should start when Dish left, was ${away?.`when`} against $leftAt", (away?.`when` ?: 0) >= leftAt)
        }
    }

    @Test
    fun whileItStreamsInTheBackgroundTheNotificationIsOneAndroidCanShowLive() {
        assumeTrue("live notifications arrived with API 36", Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA)
        streamingToTheBackground()
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            assertTrue("the streaming notification should post while Dish is on screen", await { streamingNotification() != null })
            assertFalse("with Dish in front it asks for nothing more", streamingNotification()?.hasPromotableCharacteristics() == true)

            goHome()

            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            assertTrue(
                "off screen it should be a notification Android can promote",
                await { streamingNotification()?.hasPromotableCharacteristics() == true },
            )
        }
    }

    @Test
    fun aLinkThatDropsWhileAwayIsSaidInTheTitleAndTheWords() {
        val satellite = streamingToTheBackground()
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            assertTrue("a press should reach the satellite", satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A))
            val waiting = context.getString(R.string.streaming_notification_body_reconnecting, host())
            goHome()
            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            val showsBackground = await { streamingNotificationText() == backgroundBody() }
            assertTrue(
                "the notification should say it streams in the background, was \"${streamingNotificationText()}\"",
                showsBackground,
            )

            satellite.close()

            assertTrue(
                "it should say it is waiting for the host, was \"${streamingNotificationText()}\"",
                await(timeoutMs = LINK_DEATH_TIMEOUT_MS) { streamingNotificationText() == waiting },
            )
            assertEquals(context.getString(R.string.streaming_notification_title_reconnecting), streamingNotification()?.title())
            assertTrue("background play should wait for the link, not end", isStreaming())
        }
    }

    @Test
    fun backgroundPlayThatIdlesOutLeavesALineBehindUntilDishIsOpened() {
        streamingToTheBackground()
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            goHome()
            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            assertTrue("the streaming notification should still be posted off screen", await { streamingNotification() != null })

            AppSingletons.streaming.stopForIdle()

            assertTrue("background play should end", await { !isStreaming() })
            assertTrue("the streaming notification should go with its service", await { streamingNotification() == null })
            assertTrue("a line should be left to say why", await { stoppedNotice() != null })
            val left = stoppedNotice()?.notification
            assertEquals(context.getString(R.string.streaming_notification_title_stopped), left?.title())
            assertEquals("a person can swipe it away", 0, (left?.flags ?: 0) and Notification.FLAG_ONGOING_EVENT)
        }

        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("Dish should read as on screen again", await { presence() == DishPresence.ON_SCREEN })
            assertTrue("with Dish in front the line has done its job", await { stoppedNotice() == null })
        }
    }

    @Test
    fun aTapOnTheNotificationBringsDishBackWhereItWasLeft() {
        streamingToTheBackground()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            scenario.onActivity { it.startActivity(Intent(it, DiagnosticsActivity::class.java)) }
            assertTrue("Diagnostics should open", await { resumedScreens().any { it is DiagnosticsActivity } })
            goHome()
            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            assertTrue("the notification should open Dish", await { streamingNotification()?.contentIntent != null })

            tap(requireNotNull(streamingNotification()?.contentIntent) { "the notification should still be there to tap" })

            val resumedDiagnostics = await { resumedScreens().any { it is DiagnosticsActivity } }
            assertTrue(
                "Dish should come back on the screen it was left on " +
                    "(resumed=${resumedScreens().map { it.javaClass.simpleName }}, presence=${presence()})",
                resumedDiagnostics,
            )
            assertEquals("no second main screen is laid over it", 1, screensOf(MainActivity::class.java))
            assertEquals("no second diagnostics screen is laid over it", 1, screensOf(DiagnosticsActivity::class.java))
        }
    }

    @Test
    fun theFloatingTileButtonBringsDishBackAsATileAndThePadPlaysOn() {
        assumeTrue("picture-in-picture arrived with API 26", Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        assumeTrue(
            "this device has no picture-in-picture",
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE),
        )
        val satellite = streamingToTheBackground()
        // Not closed through the scenario: the button hands the main screen a new intent, and the
        // scenario stops following a screen whose intent is no longer the one it launched.
        ActivityScenario.launch(MainActivity::class.java)
        try {
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            assertTrue("a press should reach the satellite", satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A))
            goHome()
            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })
            val float = context.getString(R.string.streaming_notification_float)
            assertTrue("off screen the notification should offer the tile", await { buttonNamed(float) != null })

            tap(requireNotNull(buttonNamed(float)?.actionIntent) { "the tile button should still be there to tap" })

            assertTrue("Dish should come back as a tile", await { presence() == DishPresence.TILE })
            assertTrue(
                "a press made while Dish is a tile should reach the satellite",
                satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_B, XUSB_B),
            )
            assertTrue("as a tile the notification offers no tile", await { streamingNotification() != null && buttonNamed(float) == null })
        } finally {
            closeEveryScreen()
        }
    }

    @Test
    fun swipingDishOutOfTheRecentAppsKeepsThePlayAPersonAskedToKeep() {
        val satellite = streamingToTheBackground()
        ActivityScenario.launch(MainActivity::class.java).use {
            assertTrue("the pad should play while Dish is on screen", await(condition = ::isPlaying))
            assertTrue("a press should reach the satellite", satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_A, XUSB_A))
            goHome()
            assertTrue("Dish should read as off screen", await { presence() == DishPresence.OFF_SCREEN })

            context.getSystemService(ActivityManager::class.java).appTasks.forEach(ActivityManager.AppTask::finishAndRemoveTask)
            Thread.sleep(QUIET_MS)

            assertTrue("streaming should carry on", isStreaming())
            assertTrue("the notification should still be there to stop it from", streamingNotification() != null)
            assertTrue(
                "a press made after the swipe should reach the satellite",
                satellite.comesToSeeHeld(KeyEvent.KEYCODE_BUTTON_B, XUSB_B),
            )
        }
    }

    private companion object {
        const val LINK_DEATH_TIMEOUT_MS = 40_000L

        // How long Android 9 and earlier hold back a screen started from the background after the
        // home action (ActivityManagerService's APP_SWITCH_DELAY_TIME), with a margin.
        const val HOME_HOLD_MS = 5_500L

        // The value of ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED, the only spelling
        // Android 14 and 15 know; Android 16 replaced it and marks it deprecated.
        const val ALLOWED_AS_ANDROID_14_SPELLS_IT = 1
    }
}
