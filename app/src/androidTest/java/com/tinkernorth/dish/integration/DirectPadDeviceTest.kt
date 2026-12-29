// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ServiceLife
import com.tinkernorth.dish.core.jni.PhysicalSlotNative
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.STREAMING_NOTIFICATION_ID
import com.tinkernorth.dish.source.system.BackgroundPlayMarker
import com.tinkernorth.dish.source.system.DishPresence
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import java.io.File
import java.util.concurrent.atomic.AtomicReference

internal const val DIRECT_PAD = -1000
internal const val DIRECT_SLOT = "-1000"
internal const val XUSB_A = 0x1000
internal const val XUSB_B = 0x2000
internal const val NEUTRAL = 0
internal const val QUIET_MS = 1_500L
private const val XBOX_VENDOR = 0x045E
private const val XBOX_PAD = 0x028E
private const val WIRE_TIMEOUT_MS = 20_000L
private const val WIRE_SETTLE_MS = 250L

/**
 * A controller in Direct mode streaming to an in-process satellite through the real application,
 * for the device tests of what Dish does once it is off screen.
 *
 * An emulator has no USB port, so the pad is one the registry is told of, and its reports enter
 * the slot through the native key entry in place of a poller's read; from the slot onward it is
 * the Direct pad's own path. What such a test cannot show is what a phone does to a process left
 * in the background: Android never stops or throttles a process under instrumentation.
 */
abstract class DirectPadDeviceTest {
    protected val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    protected val context get() = instrumentation.targetContext
    private var fake: FakeSatellite? = null

    // Revoking a runtime permission ends the app's process, which is the test's too, so a test
    // that needs notifications off starts without the grant instead of taking it back.
    protected open val startsWithNotificationsAllowed: Boolean get() = true

    @Before
    fun setUp() {
        AppSingletons.resetConnections()
        if (startsWithNotificationsAllowed) allowNotifications()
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
    protected fun allowNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
    }

    protected fun aDirectPadBoundToASatellite(): FakeSatellite {
        val (satellite, id) = aLiveSatellite()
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

    // The on-screen pad's slot is there whenever a screen of Dish is, and Android hands its touches
    // to the window in front alone: the pad an emulator can play that stops if Dish is left.
    protected fun theOnScreenPadBoundToASatellite(): FakeSatellite {
        val (satellite, id) = aLiveSatellite()
        assertTrue("the hub should take the binding", AppSingletons.hub.bind(VIRTUAL_SLOT_ID, id, CONTROLLER_TYPE_XBOX))
        return satellite
    }

    private fun aLiveSatellite(): Pair<FakeSatellite, String> {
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
        return satellite to id
    }

    protected fun choose(behavior: LeaveBehavior) = AppSingletons.leaveBehavior.setBehavior(behavior)

    protected fun presence(): DishPresence = AppSingletons.play.state.value.presence

    // The pad plays. A test that stays in Dish waits for this alone.
    protected fun padPlays(): Boolean = AppSingletons.play.state.value.playing == setOf(DIRECT_SLOT)

    protected fun onScreenPadPlays(): Boolean = AppSingletons.play.state.value.playing == setOf(VIRTUAL_SLOT_ID)

    // The pad plays and the service that keeps it playing off screen is up. A test waits for both
    // before it leaves Dish: on a slow emulator the service comes up a moment after the stream.
    protected fun isPlaying(): Boolean {
        val isServed = AppSingletons.serviceLiveness.state.value == ServiceLife.LIVE
        return padPlays() && isServed
    }

    protected fun isStreaming(): Boolean = AppSingletons.streaming.run.value.running

    protected fun key(
        keyCode: Int,
        action: Int,
    ) = PhysicalSlotNative.processGamepadKeyEvent(DIRECT_PAD, InputDevice.SOURCE_GAMEPAD, action, keyCode)

    // UDP is lossy and the native slot binds a moment after the play state says it plays, so the
    // button is pressed afresh until the satellite's latest report holds it. It is left held.
    protected fun FakeSatellite.comesToSeeHeld(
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

    protected fun FakeSatellite.holdsNow(bit: Int): Boolean = (gamepadButtons.lastOrNull() ?: 0) and bit != 0

    protected fun goHome() {
        val wentHome = instrumentation.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        assertTrue("Android should take the home action", wentHome)
    }

    protected fun resumedScreens(): List<Activity> {
        val resumed = AtomicReference<List<Activity>>(emptyList())
        instrumentation.runOnMainSync {
            resumed.set(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).toList())
        }
        return resumed.get()
    }

    // A screen that came back straight into a tile rests started and not resumed, a stage the
    // test scenario will not close a screen from: such a test closes its screens itself.
    protected fun closeEveryScreen() {
        instrumentation.runOnMainSync { screensAlive().forEach(Activity::finish) }
        assertTrue("every screen should close", await { screensAliveNow().isEmpty() })
    }

    private fun screensAlive(): List<Activity> {
        val screens = ActivityLifecycleMonitorRegistry.getInstance()
        return Stage.entries.filter { it != Stage.DESTROYED }.flatMap(screens::getActivitiesInStage)
    }

    private fun screensAliveNow(): List<Activity> {
        val alive = AtomicReference<List<Activity>>(emptyList())
        instrumentation.runOnMainSync { alive.set(screensAlive()) }
        return alive.get()
    }

    protected fun answeredChecks(): Long =
        AppSingletons.heartbeats
            .countsFor(setOf(DIRECT_SLOT))
            .values
            .sumOf { it.answered }

    protected fun markerFile() = File(context.noBackupFilesDir, BackgroundPlayMarker.FILE_NAME)

    protected fun streamingNotification(): Notification? {
        val notifications = context.getSystemService(NotificationManager::class.java)
        val ofTheService =
            notifications.activeNotifications.firstOrNull { it.notification.flags and Notification.FLAG_FOREGROUND_SERVICE != 0 }
        return ofTheService?.notification
    }

    protected fun streamingNotificationText(): String? =
        streamingNotification()
            ?.extras
            ?.getCharSequence(Notification.EXTRA_TEXT)
            ?.toString()

    // The streaming notification by its id, whether or not Android still marks it as the service's:
    // a person sees a leftover either way.
    protected fun streamingNotificationById(): Notification? {
        val notifications = context.getSystemService(NotificationManager::class.java)
        return notifications.activeNotifications.firstOrNull { it.id == STREAMING_NOTIFICATION_ID }?.notification
    }

    // The notification's own Stop button, as a tap on it in the shade would send it.
    protected fun stopButton(): Notification.Action? {
        val stop = context.getString(R.string.streaming_notification_stop)
        return streamingNotification()?.actions?.firstOrNull { it.title.toString() == stop }
    }

    // Waits for the Stop button and returns the same instance observed, avoiding a second read
    // racing with a concurrent notification update.
    protected fun awaitStopButton(): Notification.Action {
        val button = AtomicReference<Notification.Action?>()
        assertTrue("the notification should carry a Stop button", await { captureStopButton(button) })
        return checkNotNull(button.get())
    }

    private fun captureStopButton(target: AtomicReference<Notification.Action?>): Boolean {
        val found = stopButton()
        target.set(found)
        return found != null
    }

    protected fun backgroundBody(): String {
        val host =
            AppSingletons.hub.connections.value
                .first()
                .label
        return context.resources.getQuantityString(R.plurals.streaming_notification_body_background, 1, 1, host)
    }
}
