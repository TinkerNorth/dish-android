// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.StrictMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.tinkernorth.dish.composer.StreamingLifecycle
import com.tinkernorth.dish.di.NativeStartupContext
import com.tinkernorth.dish.di.NativeStartupInitializer
import com.tinkernorth.dish.di.ProcessInitializer
import com.tinkernorth.dish.di.StartupRunner
import com.tinkernorth.dish.source.notification.NotificationChannels
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject
import javax.inject.Provider

@HiltAndroidApp
class DishApplication : Application() {
    @Inject lateinit var startupRunner: StartupRunner

    @Inject lateinit var processInitializers: Set<@JvmSuppressWildcards ProcessInitializer>

    // Resolved lazily inside installNativeBacked() so an UnsatisfiedLinkError on a mismatched ABI
    // is caught and routed to NativeUnavailableActivity instead of crashing during Hilt injection.
    @Inject lateinit var nativeInitializers: Provider<Set<@JvmSuppressWildcards NativeStartupInitializer>>

    @Inject lateinit var streamingLifecycle: Provider<StreamingLifecycle>

    @Inject lateinit var notificationChannels: NotificationChannels

    // Exposed so StreamingService and MoonlightSessionService (framework-owned lifecycles) can
    // reuse the Hilt singleton scope.
    @Inject lateinit var processScope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        installStrictModeIfDebuggable()
        val screens = ProcessLifecycleOwner.get().lifecycle
        startupRunner.runProcessDefaults(processInitializers, screens)
        installNativeBacked(screens)
    }

    // A change of language is a change of configuration: the channels' names follow it.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        notificationChannels.declare()
    }

    // Missing ABI on sideloaded builds throws UnsatisfiedLinkError on the first native ref; route
    // to NativeUnavailableActivity instead of crashing.
    private fun installNativeBacked(screens: Lifecycle) {
        try {
            val context =
                NativeStartupContext(
                    application = this,
                    screens = screens,
                    streaming = streamingLifecycle.get().lifecycle,
                    processScope = processScope,
                )
            startupRunner.runNativeBacked(nativeInitializers.get(), context)
        } catch (t: UnsatisfiedLinkError) {
            nativeLoadFailed = true
            android.util.Log.e(
                "DishApplication",
                "Satellite native library failed to load, falling back to NativeUnavailableActivity",
                t,
            )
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
        @Volatile var nativeLoadFailed: Boolean = false
            private set
    }
}
