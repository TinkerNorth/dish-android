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
    val target = Rect()
    // Poll with readNow() rather than read(): ActivityScenario.onActivity waits for the main
    // thread to go idle, which repeating animations or diagnostics updates can starve past the
    // focus timeout on a busy CI emulator.
    val ready =
        await(WINDOW_FOCUS_TIMEOUT_MS) {
            scenario.readNow { readDimTapBounds(it, target) }
        }
    check(ready) {
        val state = scenario.readNow(::describeDimTapReadiness)
        val activePkg = instrumentation.uiAutomation.rootInActiveWindow?.packageName
        "The focused activity never showed a laid-out dim surface to tap ($state, activeWindow=$activePkg)"
    }
    val x = target.exactCenterX()
    val y = target.exactCenterY()
    val downAt = SystemClock.uptimeMillis()
    val down = MotionEvent.obtain(downAt, downAt, MotionEvent.ACTION_DOWN, x, y, 0)
    val up = MotionEvent.obtain(downAt, downAt + TAP_MS, MotionEvent.ACTION_UP, x, y, 0)
    // sendPointerSync synchronizes window input transactions before DOWN and after UP.
    try {
        instrumentation.sendPointerSync(down)
        instrumentation.sendPointerSync(up)
    } finally {
        down.recycle()
        up.recycle()
    }
}

private fun readDimTapBounds(
    activity: Activity,
    target: Rect,
): Boolean {
    val decor = activity.window.decorView
    val dim = activity.findViewById<View>(R.id.flLowPowerOverlay)
    if (!decor.hasWindowFocus() || !readyForTap(decor) || !readyForTap(dim)) return false
    target.set(onScreen(dim))
    return true
}

private fun describeDimTapReadiness(activity: Activity): String {
    val decor = activity.window.decorView
    val dim = activity.findViewById<View>(R.id.flLowPowerOverlay)
    return "focus=${decor.hasWindowFocus()}, " +
        "decor=[attached=${decor.isAttachedToWindow}, shown=${decor.isShown}, laidOut=${decor.isLaidOut}, " +
        "layoutReq=${decor.isLayoutRequested}, ${decor.width}x${decor.height}], " +
        "dim=[attached=${dim.isAttachedToWindow}, shown=${dim.isShown}, laidOut=${dim.isLaidOut}, " +
        "layoutReq=${dim.isLayoutRequested}, ${dim.width}x${dim.height}]"
}

private fun readyForTap(view: View): Boolean {
    if (!view.isAttachedToWindow || !view.isShown || !view.isLaidOut) return false
    return !view.isLayoutRequested && view.width > 0 && view.height > 0
}
