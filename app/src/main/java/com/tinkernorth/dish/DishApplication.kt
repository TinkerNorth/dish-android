// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.StrictMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.tinkernorth.dish.bench.HotPathBenchController
import com.tinkernorth.dish.composer.AwayMeter
import com.tinkernorth.dish.composer.CatalogPrewarmer
import com.tinkernorth.dish.composer.CrashReportingController
import com.tinkernorth.dish.composer.DiagnosticsLogRecorder
import com.tinkernorth.dish.composer.HostCapabilitiesProbe
import com.tinkernorth.dish.composer.IdleStopController
import com.tinkernorth.dish.composer.LinkHistoryRecorder
import com.tinkernorth.dish.composer.MoonlightBindingRestoreController
import com.tinkernorth.dish.composer.MoonlightSessionController
import com.tinkernorth.dish.composer.SlotTopologyController
import com.tinkernorth.dish.composer.StreamingActions
import com.tinkernorth.dish.composer.StreamingLifecycle
import com.tinkernorth.dish.composer.StreamingServiceController
import com.tinkernorth.dish.composer.TrackpadPickGateway
import com.tinkernorth.dish.composer.WakeStateController
import com.tinkernorth.dish.core.jni.PhysicalInputNative
import com.tinkernorth.dish.hotpath.input.BluetoothGamepadBridge
import com.tinkernorth.dish.hotpath.input.FeedbackBridge
import com.tinkernorth.dish.hotpath.input.FeedbackRouter
import com.tinkernorth.dish.hotpath.input.MicMuteBridge
import com.tinkernorth.dish.hotpath.input.MoonlightGamepadBridge
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.PhysicalSlotBindingObserver
import com.tinkernorth.dish.hotpath.input.RumbleBridge
import com.tinkernorth.dish.hotpath.input.RumbleRouter
import com.tinkernorth.dish.source.audio.MicEngine
import com.tinkernorth.dish.source.audio.PadAudioRouteResolver
import com.tinkernorth.dish.source.audio.SpeakerEngine
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.SteamBleManager
import com.tinkernorth.dish.source.controllerdb.ControllerDbUpdater
import com.tinkernorth.dish.source.inputrate.InputRateStore
import com.tinkernorth.dish.source.notification.LeaveAnnouncer
import com.tinkernorth.dish.source.notification.NotificationAccessSource
import com.tinkernorth.dish.source.notification.NotificationChannels
import com.tinkernorth.dish.source.notification.StoppedNotice
import com.tinkernorth.dish.source.sensor.PhysicalBatterySource
import com.tinkernorth.dish.source.sensor.PhysicalMotionSource
import com.tinkernorth.dish.source.sensor.VirtualBatterySource
import com.tinkernorth.dish.source.store.LatencyProfilingStore
import com.tinkernorth.dish.source.store.MicMuteStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.system.BackgroundPlayLedger
import com.tinkernorth.dish.source.system.BluetoothAdapterStateObserver
import com.tinkernorth.dish.source.system.BluetoothBondMonitor
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.source.system.ConnectionForegroundObserver
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.system.NetworkStateObserver
import com.tinkernorth.dish.source.system.PresenceSource
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.source.usb.PollRateSampler
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class DishApplication : Application() {
    @Inject lateinit var connectionForegroundObserver: ConnectionForegroundObserver

    @Inject lateinit var physicalSlotBindingObserver: PhysicalSlotBindingObserver

    @Inject lateinit var physicalBatterySource: PhysicalBatterySource

    @Inject lateinit var virtualBatterySource: VirtualBatterySource

    @Inject lateinit var physicalMotionSource: PhysicalMotionSource

    @Inject lateinit var physicalGamepadRegistry: PhysicalGamepadRegistry

    @Inject lateinit var wakeStateController: WakeStateController

    @Inject lateinit var btRegistry: BluetoothGamepadRegistry

    @Inject lateinit var bluetoothBondMonitor: BluetoothBondMonitor

    @Inject lateinit var catalogPrewarmer: CatalogPrewarmer

    @Inject lateinit var hostCapabilitiesProbe: HostCapabilitiesProbe

    @Inject lateinit var bluetoothAdapterStateObserver: BluetoothAdapterStateObserver

    @Inject lateinit var bluetoothPermissionStateObserver: BluetoothPermissionStateObserver

    @Inject lateinit var micPermissionGate: MicPermissionGate

    @Inject lateinit var micMuteStore: MicMuteStore

    @Inject lateinit var micEngine: MicEngine

    @Inject lateinit var speakerEngine: SpeakerEngine

    @Inject lateinit var padAudioRouteResolver: PadAudioRouteResolver

    @Inject lateinit var networkStateObserver: NetworkStateObserver

    @Inject lateinit var updateNotices: UpdateNotices

    @Inject lateinit var streamingServiceController: StreamingServiceController

    @Inject lateinit var slotTopologyController: SlotTopologyController

    @Inject lateinit var trackpadPickGateway: TrackpadPickGateway

    @Inject lateinit var moonlightSessionController: MoonlightSessionController

    @Inject lateinit var moonlightBindingRestoreController: MoonlightBindingRestoreController

    @Inject lateinit var crashReportingController: CrashReportingController

    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    @Inject lateinit var usbGamepadManager: UsbGamepadManager

    @Inject lateinit var steamBleManager: SteamBleManager

    @Inject lateinit var pollRateSampler: PollRateSampler

    @Inject lateinit var inputRateStore: InputRateStore

    @Inject lateinit var rumbleRouter: RumbleRouter

    @Inject lateinit var feedbackRouter: FeedbackRouter

    @Inject lateinit var moonlightManager: com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager

    @Inject lateinit var physicalInputNative: PhysicalInputNative

    @Inject lateinit var latencyProfilingStore: LatencyProfilingStore

    @Inject lateinit var diagnosticsLogRecorder: DiagnosticsLogRecorder

    @Inject lateinit var linkHistoryRecorder: LinkHistoryRecorder

    @Inject lateinit var controllerDbUpdater: ControllerDbUpdater

    @Inject lateinit var presenceSource: PresenceSource

    @Inject lateinit var streamingLifecycle: StreamingLifecycle

    @Inject lateinit var idleStopController: IdleStopController

    @Inject lateinit var backgroundPlayLedger: BackgroundPlayLedger

    @Inject lateinit var leaveAnnouncer: LeaveAnnouncer

    @Inject lateinit var awayMeter: AwayMeter

    @Inject lateinit var notificationChannels: NotificationChannels

    @Inject lateinit var notificationAccess: NotificationAccessSource

    @Inject lateinit var streamingActions: StreamingActions

    @Inject lateinit var stoppedNotice: StoppedNotice

    // Exposed so StreamingService (framework-owned lifecycle) can reuse the Hilt singleton scope.
    @Inject lateinit var processScope: CoroutineScope

    override fun onCreate() {
        super.onCreate()
        installStrictModeIfDebuggable()
        installProcessWideDefaults()
        installNativeBacked()
    }

    // A change of language is a change of configuration: the channels' names follow it.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        notificationChannels.declare()
    }

    private fun installProcessWideDefaults() {
        // AppCompatDelegate default night mode is process-wide; apply here before any Activity
        // inflates so the first frame already matches the user's pick.
        themePreferenceStore.applyPersistedMode()
        // Before anything can post: the channels, and whether Android shows what goes on them.
        notificationChannels.declare()
        notificationAccess.install()
        ProcessLifecycleOwner.get().lifecycle.addObserver(notificationAccess)
        ProcessLifecycleOwner.get().lifecycle.addObserver(stoppedNotice)
        // Must install before the native-load try so the opt-in applies even when load fails.
        ProcessLifecycleOwner.get().lifecycle.addObserver(crashReportingController)
        // The GitHub build's release check runs only while the app is on screen; the Play build
        // binds a no-op here.
        ProcessLifecycleOwner.get().lifecycle.addObserver(updateNotices)
        // Warm each satellite's catalog once its link is Live; independent of the native load.
        catalogPrewarmer.start()
        // And read its live host state on the same trigger. The controller-audio verdict lives
        // only in that document, so a session restored without anyone opening the binding screen
        // would otherwise stream with the microphone and the controller speaker switched off.
        hostCapabilitiesProbe.start()
    }

    // Missing ABI on sideloaded builds throws UnsatisfiedLinkError on the first native ref; route
    // to NativeUnavailableActivity instead of crashing.
    private fun installNativeBacked() {
        try {
            installNativeBackedObservers()
            HotPathBenchController.install(this, processScope)
            diagnosticsLogRecorder.install()
            linkHistoryRecorder.install()
            // The controller database's active rows reach native, and its update checks start.
            controllerDbUpdater.start()
            // A pad attached at launch was classified before those rows reached native.
            processScope.launch(Dispatchers.Main) {
                controllerDbUpdater.active.filterNotNull().collect { usbGamepadManager.reconsiderUnclaimed() }
            }
            // Re-arm latency profiling only if the user previously left it on (they accepted the
            // warning then). Default is false, so a fresh install keeps the hot path
            // measurement-free.
            physicalInputNative.setHotPathBench(latencyProfilingStore.state.value)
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

    // Two lifecycles: [screens] is STARTED while a screen of Dish is visible (a tile counts), and
    // [streaming] while streaming runs, which outlives the screens for a Direct pad once the person
    // chose background play. What a Direct pad needs to keep playing follows streaming; what only
    // makes sense with a screen, or needs one by Android's rules, follows the screens.
    private fun installNativeBackedObservers() {
        val screens = ProcessLifecycleOwner.get().lifecycle
        screens.addObserver(presenceSource)
        streamingLifecycle.install()
        // After the lifecycle a Stop ends, before any notification or tile can offer a button.
        streamingActions.install()
        backgroundPlayLedger.install()
        val streaming = streamingLifecycle.lifecycle
        installSessionObservers(screens, streaming)
        installInputSources(screens, streaming)
        installAudioEngines(screens)
        installNativeBridges()
        screens.addObserver(networkStateObserver)
        streaming.addObserver(streamingServiceController)
        idleStopController.install()
        leaveAnnouncer.install()
        awayMeter.install()
    }

    private fun installSessionObservers(
        screens: Lifecycle,
        streaming: Lifecycle,
    ) {
        screens.addObserver(connectionForegroundObserver)
        streaming.addObserver(slotTopologyController)
        screens.addObserver(moonlightSessionController)
        screens.addObserver(moonlightBindingRestoreController)
    }

    // The installs here are process-scoped so bindings survive the MainActivity →
    // GamepadOverlayActivity handoff, and so the capability model is composed whether or not a
    // screen is up.
    private fun installInputSources(
        screens: Lifecycle,
        streaming: Lifecycle,
    ) {
        physicalGamepadRegistry.install()
        usbGamepadManager.install()
        steamBleManager.install()
        pollRateSampler.install()
        inputRateStore.install()
        padAudioRouteResolver.install()
        streaming.addObserver(physicalSlotBindingObserver)
        streaming.addObserver(physicalBatterySource)
        screens.addObserver(virtualBatterySource)
        screens.addObserver(physicalMotionSource)
        streaming.addObserver(wakeStateController)
        screens.addObserver(bluetoothBondMonitor)
        screens.addObserver(bluetoothAdapterStateObserver)
        screens.addObserver(bluetoothPermissionStateObserver)
    }

    // Both engines follow the screens, not streaming: Android lets a microphone start only while
    // Dish is visible, and from Android 17 holds controller sound to the same rule. A tile is
    // visible, so both work there. Capture registers after the permission gate so the first plan
    // it sees already carries a re-read grant.
    private fun installAudioEngines(screens: Lifecycle) {
        screens.addObserver(micPermissionGate)
        screens.addObserver(micEngine)
        screens.addObserver(speakerEngine)
    }

    private fun installNativeBridges() {
        BluetoothGamepadBridge.install(btRegistry)
        MoonlightGamepadBridge.install(moonlightManager)
        RumbleBridge.install(rumbleRouter)
        FeedbackBridge.install(feedbackRouter)
        // A Direct-claimed DualSense's own mute button, coming up from the report decoder that
        // owns its latch, into the same per-slot holder the on-screen button writes.
        MicMuteBridge.install(micMuteStore::setPadMuted)
    }

    companion object {
        @Volatile var nativeLoadFailed: Boolean = false
            private set
    }
}
