// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Activity
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

// Fifteen quiet seconds, then the five-second countdown, on the slowest emulator CI runs.
internal const val DIM_TIMEOUT_MS = 40_000L
private const val WINDOW_FOCUS_TIMEOUT_MS = 10_000L
private const val TAP_MS = 50L

// What a look saw, how often the window drew while it looked, and how many frames reached the
// screen. Android 9 sends a frame for every draw, but Android 17 sends none for a draw that changes
// nothing on screen, so there a view animating beneath the dim shows in the draws alone.
internal data class Watched<T>(
    val seen: T,
    val draws: Int,
    val frames: Int,
)

// A measurement, taken once the main thread has gone idle, so the screen has settled.
internal fun <A : Activity, T : Any> ActivityScenario<A>.read(look: (A) -> T): T {
    val seen = AtomicReference<T>()
    onActivity { seen.set(look(it)) }
    return seen.get()
}

// A look a test waits on, taken as soon as the main thread is free. Off the main thread,
// onActivity first waits for it to go idle, and on a slow emulator a view that animates without
// end, such as the donate heart once animators are on, can keep it busy for longer than a woken
// screen takes to dim again. On the main thread, onActivity runs at once.
internal fun <A : Activity, T : Any> ActivityScenario<A>.readNow(look: (A) -> T): T {
    val seen = AtomicReference<T>()
    InstrumentationRegistry.getInstrumentation().runOnMainSync { onActivity { seen.set(look(it)) } }
    return seen.get()
}

internal fun <A : Activity> ActivityScenario<A>.dims(): Boolean = await(DIM_TIMEOUT_MS) { isDimmed() }

internal fun <A : Activity> ActivityScenario<A>.isDimmed(): Boolean = readNow { it.findViewById<View>(R.id.flLowPowerOverlay).isShown }

internal fun <A : Activity> ActivityScenario<A>.showsTheStatusBar(): Boolean = readNow(::showsTheStatusBarOver)

// Read with the window's view, as a listener is handed them: below Android 11 the window's insets
// alone keep the bars' room whether they show or not, as a screen drawn edge to edge asks.
private fun showsTheStatusBarOver(activity: Activity): Boolean {
    val decor = activity.window.decorView
    val insets = decor.rootWindowInsets ?: return false
    return WindowInsetsCompat.toWindowInsetsCompat(insets, decor).isVisible(WindowInsetsCompat.Type.statusBars())
}

internal fun <A : Activity, T> ActivityScenario<A>.watch(look: () -> T): Watched<T> {
    val draws = AtomicInteger()
    val frames = AtomicInteger()
    val drawCounter = DrawCounter(draws)
    val frameCounter = FrameCounter(frames)
    onActivity { startCounting(it, drawCounter, frameCounter) }
    val seen = look()
    onActivity { stopCounting(it, drawCounter, frameCounter) }
    return Watched(seen, draws.get(), frames.get())
}

private class DrawCounter(
    private val draws: AtomicInteger,
) : ViewTreeObserver.OnDrawListener {
    override fun onDraw() {
        draws.incrementAndGet()
    }
}

private class FrameCounter(
    private val frames: AtomicInteger,
) : Window.OnFrameMetricsAvailableListener {
    override fun onFrameMetricsAvailable(
        window: Window?,
        frameMetrics: android.view.FrameMetrics?,
        dropCountSinceLastInvocation: Int,
    ) {
        frames.incrementAndGet()
    }
}

private fun startCounting(
    activity: Activity,
    drawCounter: ViewTreeObserver.OnDrawListener,
    frameCounter: Window.OnFrameMetricsAvailableListener,
) {
    activity.window.decorView.viewTreeObserver
        .addOnDrawListener(drawCounter)
    activity.window.addOnFrameMetricsAvailableListener(frameCounter, Handler(Looper.getMainLooper()))
}

private fun stopCounting(
    activity: Activity,
    drawCounter: ViewTreeObserver.OnDrawListener,
    frameCounter: Window.OnFrameMetricsAvailableListener,
) {
    activity.window.decorView.viewTreeObserver
        .removeOnDrawListener(drawCounter)
    activity.window.removeOnFrameMetricsAvailableListener(frameCounter)
}

internal fun onScreen(view: View): Rect {
    val corner = IntArray(2)
    view.getLocationOnScreen(corner)
    return Rect(corner[0], corner[1], corner[0] + view.width, corner[1] + view.height)
}

internal fun <A : Activity> tapTheMiddleOf(scenario: ActivityScenario<A>) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    check(
        await(WINDOW_FOCUS_TIMEOUT_MS) {
            scenario.readNow(::isAttachedAndLaidOut)
        },
    ) { "Activity window never attached and laid out before tapping" }
    val window = scenario.readNow { onScreen(it.window.decorView) }
    val x = window.exactCenterX()
    val y = window.exactCenterY()
    val downAt = SystemClock.uptimeMillis()
    val down = MotionEvent.obtain(downAt, downAt, MotionEvent.ACTION_DOWN, x, y, 0)
    val up = MotionEvent.obtain(downAt, downAt + TAP_MS, MotionEvent.ACTION_UP, x, y, 0)
    instrumentation.sendPointerSync(down)
    instrumentation.sendPointerSync(up)
    down.recycle()
    up.recycle()
}

// ImmersiveModeConfirmation on fresh emulators steals window focus while remaining non-touch-modal,
// so taps on the dimmed surface still reach the activity once the decor view is attached and sized.
private fun isAttachedAndLaidOut(activity: Activity): Boolean {
    val decor = activity.window.decorView
    return decor.isAttachedToWindow && decor.width > 0 && decor.height > 0
}
