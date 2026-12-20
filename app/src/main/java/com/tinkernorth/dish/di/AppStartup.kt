// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.di

import android.app.Application
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Qualifier
import javax.inject.Singleton

/** Marks startup initializers deferred until after the first drawn frame (or headless/activity fallback). */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DeferredStartup

/**
 * Process-wide startup step that runs before the native library is touched, so theme,
 * notification channels, crash reporting opt-in, and non-native probes still install even when
 * `libsatellite.so` fails to load on a mismatched ABI.
 */
interface ProcessInitializer {
    val order: Int

    fun install(screens: Lifecycle)
}

/**
 * Runtime context passed to every native-backed startup step.
 *
 * Two lifecycles: [screens] is STARTED while a screen of Dish is visible (a tile counts), and
 * [streaming] while streaming runs, which outlives the screens for a Direct pad once the person
 * chose background play.
 */
class NativeStartupContext(
    val application: Application,
    val screens: Lifecycle,
    val streaming: Lifecycle,
    val processScope: CoroutineScope,
)

/** Startup step that depends on the native library or wires native-backed observers. */
interface NativeStartupInitializer {
    val order: Int

    fun install(context: NativeStartupContext)
}

/**
 * Single-shot gate that runs deferred post-first-frame initializers exactly once per process.
 *
 * Activity launches call [onActivityCreated] before the first Activity finishes `onCreate()`,
 * suppressing [onHeadlessTimeout] so deferred initializers never run ahead of Frame 1. Once
 * [onFirstFrameDrawn] arrives (strictly after Frame 1 draws and `reportFullyDrawn()` completes),
 * or [onActivityFallbackTimeout] fires for non-dashboard/redirected Activities, the gate triggers
 * once. Headless process starts (services, widgets, tiles, broadcasts) never call
 * [onActivityCreated] and run deterministically on [onHeadlessTimeout].
 */
class DeferredStartupGate(
    private val runDeferred: () -> Unit,
    private val cancelPendingTriggers: () -> Unit = ::noOpCancelTriggers,
) {
    private val activityStarted = AtomicBoolean(false)
    private val ran = AtomicBoolean(false)

    val hasRun: Boolean get() = ran.get()

    val hasActivityStarted: Boolean get() = activityStarted.get()

    fun onActivityCreated() {
        activityStarted.set(true)
    }

    fun onFirstFrameDrawn() = triggerOnce()

    fun onHeadlessTimeout() {
        if (activityStarted.get()) return
        triggerOnce()
    }

    fun onActivityFallbackTimeout() = triggerOnce()

    private fun triggerOnce() {
        if (!ran.compareAndSet(false, true)) return
        cancelPendingTriggers()
        runDeferred()
    }
}

private fun noOpCancelTriggers() = Unit

/** Runs multibound startup steps in explicit order with deterministic class-name tie-breaking. */
@Singleton
class StartupRunner
    @Inject
    constructor() {
        fun runProcessDefaults(
            initializers: Set<ProcessInitializer>,
            screens: Lifecycle,
        ) {
            for (initializer in initializers.sortedWith(PROCESS_ORDER)) {
                initializer.install(screens)
            }
        }

        fun runNativeBacked(
            initializers: Set<NativeStartupInitializer>,
            context: NativeStartupContext,
        ) {
            for (initializer in initializers.sortedWith(NATIVE_ORDER)) {
                initializer.install(context)
            }
        }

        private companion object {
            val PROCESS_ORDER: Comparator<ProcessInitializer> =
                compareBy<ProcessInitializer> { it.order }.thenBy { it.javaClass.name }

            val NATIVE_ORDER: Comparator<NativeStartupInitializer> =
                compareBy<NativeStartupInitializer> { it.order }.thenBy { it.javaClass.name }
        }
    }
