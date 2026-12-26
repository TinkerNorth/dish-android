// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.MessageQueue
import android.os.StrictMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.tinkernorth.dish.composer.StreamingLifecycle
import com.tinkernorth.dish.di.DeferredStartup
import com.tinkernorth.dish.di.DeferredStartupGate
import com.tinkernorth.dish.di.NativeStartupContext
import com.tinkernorth.dish.di.NativeStartupInitializer
import com.tinkernorth.dish.di.ProcessInitializer
import com.tinkernorth.dish.di.StartupRunner
import com.tinkernorth.dish.source.notification.NotificationChannels
import com.tinkernorth.dish.source.system.TvFormFactor
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject
import javax.inject.Provider

@HiltAndroidApp
class DishApplication : Application() {
    @Inject lateinit var startupRunner: StartupRunner

    @Inject lateinit var processInitializers: Set<@JvmSuppressWildcards ProcessInitializer>

    // Deferred behind Provider so non-frame-1 singletons (catalog/capabilities probes, controller DB
    // updater, diagnostics/history recorders, launcher shortcuts, QS tiles, widget updater, audio
    // engines) are neither instantiated nor started until after Frame 1 renders.
    @Inject
    @DeferredStartup
    lateinit var deferredProcessInitializers: Provider<Set<@JvmSuppressWildcards ProcessInitializer>>

    // Resolved lazily inside installNativeBacked() so an UnsatisfiedLinkError on a mismatched ABI
    // is caught and routed to NativeUnavailableActivity instead of crashing during Hilt injection.
    @Inject lateinit var nativeInitializers: Provider<Set<@JvmSuppressWildcards NativeStartupInitializer>>

    @Inject
    @DeferredStartup
    lateinit var deferredNativeInitializers: Provider<Set<@JvmSuppressWildcards NativeStartupInitializer>>

    @Inject lateinit var streamingLifecycle: Provider<StreamingLifecycle>

    @Inject lateinit var notificationChannels: NotificationChannels

    @Inject lateinit var tvFormFactor: TvFormFactor

    // Exposed so StreamingService and MoonlightSessionService (framework-owned lifecycles) can
    // reuse the Hilt singleton scope.
    @Inject lateinit var processScope: CoroutineScope

    private val mainHandler = Handler(Looper.getMainLooper())
    private var processScreensLifecycle: Lifecycle? = null
    private var deferredGate: DeferredStartupGate? = null
    private var firstActivityTracker: FirstActivityLifecycleTracker? = null
    private var postFirstFrameIdleHandler: PostFirstFrameIdleHandler? = null
    private val headlessFallbackRunnable = Runnable(::onDeferredHeadlessTimeout)
    private val activityFallbackRunnable = Runnable(::onDeferredActivityFallbackTimeout)

    override fun onCreate() {
        super.onCreate()
        installStrictModeIfDebuggable()
        val screens = ProcessLifecycleOwner.get().lifecycle
        processScreensLifecycle = screens
        startupRunner.runProcessDefaults(processInitializers, screens)
        installNativeBacked(screens)
        scheduleDeferredStartup()
    }

    /** Called by [com.tinkernorth.dish.ui.main.MainActivity] strictly after Frame 1 has drawn and reported fully drawn. */
    fun onFirstFrameDrawn() {
        val gate = deferredGate ?: return
        if (gate.hasRun || postFirstFrameIdleHandler != null) return
        val idleHandler = PostFirstFrameIdleHandler(gate)
        postFirstFrameIdleHandler = idleHandler
        Looper.getMainLooper().queue.addIdleHandler(idleHandler)
    }

    // A change of language is a change of configuration: the channels' names follow it.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (tvFormFactor.policy.postsNotifications) {
            notificationChannels.declare()
        }
    }

    // Missing ABI on sideloaded builds throws UnsatisfiedLinkError on the first native ref; route
    // to NativeUnavailableActivity instead of crashing.
    private fun installNativeBacked(screens: Lifecycle) {
        try {
            startupRunner.runNativeBacked(nativeInitializers.get(), nativeContext(screens))
        } catch (t: UnsatisfiedLinkError) {
            nativeLoadFailed = true
            android.util.Log.e(
                TAG,
                "Satellite native library failed to load, falling back to NativeUnavailableActivity",
                t,
            )
        }
    }

    private fun scheduleDeferredStartup() {
        val gate = DeferredStartupGate(::runDeferredInitializers, ::cancelDeferredTriggers)
        val tracker = FirstActivityLifecycleTracker(::onFirstActivityCreated)
        deferredGate = gate
        firstActivityTracker = tracker
        registerActivityLifecycleCallbacks(tracker)
        mainHandler.postDelayed(headlessFallbackRunnable, HEADLESS_DEFERRED_FALLBACK_MS)
    }

    private fun onFirstActivityCreated() {
        unregisterFirstActivityTracker()
        val gate = deferredGate ?: return
        gate.onActivityCreated()
        mainHandler.removeCallbacks(headlessFallbackRunnable)
        if (!gate.hasRun) {
            mainHandler.postDelayed(activityFallbackRunnable, ACTIVITY_DEFERRED_FALLBACK_MS)
        }
    }

    private fun unregisterFirstActivityTracker() {
        val tracker = firstActivityTracker ?: return
        firstActivityTracker = null
        unregisterActivityLifecycleCallbacks(tracker)
    }

    private fun onDeferredHeadlessTimeout() {
        deferredGate?.onHeadlessTimeout()
    }

    private fun onDeferredActivityFallbackTimeout() {
        deferredGate?.onActivityFallbackTimeout()
    }

    private fun cancelDeferredTriggers() {
        mainHandler.removeCallbacks(headlessFallbackRunnable)
        mainHandler.removeCallbacks(activityFallbackRunnable)
        unregisterFirstActivityTracker()
        postFirstFrameIdleHandler?.let { Looper.getMainLooper().queue.removeIdleHandler(it) }
        postFirstFrameIdleHandler = null
    }

    private fun runDeferredInitializers() {
        val screens = processScreensLifecycle ?: return
        startupRunner.runProcessDefaults(deferredProcessInitializers.get(), screens)
        if (nativeLoadFailed) return
        try {
            startupRunner.runNativeBacked(deferredNativeInitializers.get(), nativeContext(screens))
        } catch (t: UnsatisfiedLinkError) {
            nativeLoadFailed = true
            android.util.Log.e(TAG, "Deferred native startup failed to load native library", t)
        }
    }

    private fun nativeContext(screens: Lifecycle): NativeStartupContext =
        NativeStartupContext(
            application = this,
            screens = screens,
            streaming = streamingLifecycle.get().lifecycle,
            processScope = processScope,
        )

    private class FirstActivityLifecycleTracker(
        private val onCreated: () -> Unit,
    ) : ActivityLifecycleCallbacks {
        override fun onActivityCreated(
            activity: Activity,
            savedInstanceState: Bundle?,
        ) = onCreated()

        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityResumed(activity: Activity) = Unit

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(
            activity: Activity,
            outState: Bundle,
        ) = Unit

        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private class PostFirstFrameIdleHandler(
        private val gate: DeferredStartupGate,
    ) : MessageQueue.IdleHandler {
        override fun queueIdle(): Boolean {
            gate.onFirstFrameDrawn()
            return false
        }
    }

    private fun installStrictModeIfDebuggable() {
        val isDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!isDebuggable) return
        StrictMode.setThreadPolicy(loggingThreadPolicy())
        StrictMode.setVmPolicy(loggingVmPolicy())
    }

    // Logged rather than fatal: a debug build should surface these, not refuse to run.
    private fun loggingThreadPolicy(): StrictMode.ThreadPolicy =
        StrictMode.ThreadPolicy
            .Builder()
            .detectDiskReads()
            .detectDiskWrites()
            .detectNetwork()
            .penaltyLog()
            .build()

    private fun loggingVmPolicy(): StrictMode.VmPolicy =
        StrictMode.VmPolicy
            .Builder()
            .detectLeakedClosableObjects()
            .detectLeakedRegistrationObjects()
            .detectActivityLeaks()
            .penaltyLog()
            .build()

    companion object {
        private const val TAG = "DishApplication"
        private const val HEADLESS_DEFERRED_FALLBACK_MS = 500L
        private const val ACTIVITY_DEFERRED_FALLBACK_MS = 2_500L

        @Volatile var nativeLoadFailed: Boolean = false
            private set
    }
}
