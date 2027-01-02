// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.di

import androidx.lifecycle.Lifecycle
import com.tinkernorth.dish.bench.HotPathBenchController
import com.tinkernorth.dish.composer.AwayMeter
import com.tinkernorth.dish.composer.CatalogPrewarmer
import com.tinkernorth.dish.composer.DiagnosticsLogRecorder
import com.tinkernorth.dish.composer.HostCapabilitiesProbe
import com.tinkernorth.dish.composer.IdleStopController
import com.tinkernorth.dish.composer.LinkHistoryRecorder
import com.tinkernorth.dish.composer.MoonlightBindingRestoreController
import com.tinkernorth.dish.composer.SlotTopologyController
import com.tinkernorth.dish.composer.TrackpadPickGateway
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
import com.tinkernorth.dish.runtime.CrashReportingController
import com.tinkernorth.dish.runtime.MoonlightSessionController
import com.tinkernorth.dish.runtime.RumbleLifecycleController
import com.tinkernorth.dish.runtime.ScreenSoundFocus
import com.tinkernorth.dish.runtime.SoundAloneCoordinator
import com.tinkernorth.dish.runtime.StreamingActions
import com.tinkernorth.dish.runtime.StreamingLifecycle
import com.tinkernorth.dish.runtime.StreamingServiceController
import com.tinkernorth.dish.runtime.WakeStateController
import com.tinkernorth.dish.source.audio.MicEngine
import com.tinkernorth.dish.source.audio.PadAudioRouteResolver
import com.tinkernorth.dish.source.audio.SpeakerEngine
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.SteamBleManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.controllerdb.ControllerDbUpdater
import com.tinkernorth.dish.source.inputrate.InputRateStore
import com.tinkernorth.dish.source.notification.LeaveAnnouncer
import com.tinkernorth.dish.source.notification.NotificationAccessSource
import com.tinkernorth.dish.source.notification.NotificationChannels
import com.tinkernorth.dish.source.notification.StoppedNotice
import com.tinkernorth.dish.source.screen.ScreenController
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
import com.tinkernorth.dish.source.system.DishShortcutsController
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.system.NetworkStateObserver
import com.tinkernorth.dish.source.system.PresenceSource
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.source.usb.PollRateSampler
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.ui.system.DishTileStateObserver
import com.tinkernorth.dish.ui.widget.DishWidgetUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

private const val ORDER_PROCESS_DEFAULTS = 10
private const val ORDER_SATELLITE_METADATA = 20

private const val ORDER_STREAMING_CORE = 10
private const val ORDER_SESSION_OBSERVERS = 20
private const val ORDER_HARDWARE_INPUT = 30
private const val ORDER_INPUT_LIFECYCLE = 35
private const val ORDER_BLUETOOTH_OBSERVERS = 38
private const val ORDER_AUDIO_ENGINES = 40
private const val ORDER_NATIVE_BRIDGES = 50
private const val ORDER_BACKGROUND_LIFECYCLE = 60
private const val ORDER_DIAGNOSTICS_AND_DB = 70
private const val ORDER_SYSTEM_ECOSYSTEM = 80

/** Theme, notification channels, crash reporting opt-in, and release notices (independent of native). */
@Singleton
class ProcessDefaultsInitializer
    @Inject
    constructor(
        private val themePreferenceStore: ThemePreferenceStore,
        private val notificationChannels: NotificationChannels,
        private val notificationAccess: NotificationAccessSource,
        private val stoppedNotice: StoppedNotice,
        private val crashReportingController: CrashReportingController,
        private val updateNotices: UpdateNotices,
        private val tvFormFactor: TvFormFactor,
    ) : ProcessInitializer {
        override val order: Int = ORDER_PROCESS_DEFAULTS

        override fun install(screens: Lifecycle) {
            // AppCompatDelegate default night mode is process-wide; apply here before any Activity
            // inflates so the first frame already matches the user's pick.
            themePreferenceStore.applyPersistedMode()
            if (tvFormFactor.policy.postsNotifications) {
                // Before anything can post: the channels, and whether Android shows what goes on them.
                notificationChannels.declare()
                notificationAccess.install()
                screens.addObserver(notificationAccess)
                screens.addObserver(stoppedNotice)
            }
            // Must install before the native-load try so the opt-in applies even when load fails.
            screens.addObserver(crashReportingController)
            // The GitHub build's release check runs only while the app is on screen; the Play build
            // binds a no-op here.
            screens.addObserver(updateNotices)
        }
    }

/** Warms satellite catalogs and probes host capabilities once links become Live. */
@Singleton
class SatelliteMetadataInitializer
    @Inject
    constructor(
        private val catalogPrewarmer: CatalogPrewarmer,
        private val hostCapabilitiesProbe: HostCapabilitiesProbe,
    ) : ProcessInitializer {
        override val order: Int = ORDER_SATELLITE_METADATA

        override fun install(screens: Lifecycle) {
            // Warm each satellite's catalog once its link is Live; independent of the native load.
            catalogPrewarmer.start()
            // Read live host state on the same trigger so controller-audio verdicts are present
            // even on restored sessions opened without visiting the binding screen.
            hostCapabilitiesProbe.start()
        }
    }

/** Installs presence tracking, the streaming lifecycle, stop actions, and background-play ledger. */
@Singleton
class StreamingCoreInitializer
    @Inject
    constructor(
        private val presenceSource: PresenceSource,
        private val streamingLifecycle: StreamingLifecycle,
        private val streamingActions: StreamingActions,
        private val backgroundPlayLedger: BackgroundPlayLedger,
    ) : NativeStartupInitializer {
        override val order: Int = ORDER_STREAMING_CORE

        override fun install(context: NativeStartupContext) {
            context.screens.addObserver(presenceSource)
            streamingLifecycle.install()
            // After the lifecycle a Stop ends, before any notification or tile can offer a button.
            streamingActions.install()
            backgroundPlayLedger.install()
        }
    }

/** Registers Satellite and Moonlight session and slot-topology observers. */
@Singleton
class SessionObserversInitializer
    @Inject
    constructor(
        private val connectionForegroundObserver: ConnectionForegroundObserver,
        private val foregroundDiscoveryCoordinator: com.tinkernorth.dish.runtime.ForegroundDiscoveryCoordinator,
        private val slotTopologyController: SlotTopologyController,
        private val moonlightSessionController: MoonlightSessionController,
        private val moonlightBindingRestoreController: MoonlightBindingRestoreController,
        private val screenController: ScreenController,
        private val soundAloneCoordinator: SoundAloneCoordinator,
        private val screenSoundFocus: ScreenSoundFocus,
        private val tvFormFactor: TvFormFactor,
    ) : NativeStartupInitializer {
        override val order: Int = ORDER_SESSION_OBSERVERS

        override fun install(context: NativeStartupContext) {
            val policy = tvFormFactor.policy
            context.screens.addObserver(connectionForegroundObserver)
            context.screens.addObserver(foregroundDiscoveryCoordinator)
            if (policy.forwardsControllers) {
                context.streaming.addObserver(slotTopologyController)
            }
            if (policy.supportsMoonlight) {
                context.screens.addObserver(moonlightSessionController)
                context.screens.addObserver(moonlightBindingRestoreController)
            }
            // Follows each PC that grants its screen; does nothing below the version it needs.
            screenController.start()
            if (policy.supportsSoundAlone) {
                soundAloneCoordinator.start()
            }
            screenSoundFocus.start()
        }
    }

/** Installs process-scoped physical gamepad, USB, BLE, polling, audio-route, and trackpad sources. */
@Singleton
class HardwareInputInitializer
    @Inject
    constructor(
        private val physicalGamepadRegistry: PhysicalGamepadRegistry,
        private val usbGamepadManager: UsbGamepadManager,
        private val steamBleManager: SteamBleManager,
        private val pollRateSampler: PollRateSampler,
        private val inputRateStore: InputRateStore,
        private val padAudioRouteResolver: PadAudioRouteResolver,
        private val trackpadPickGateway: TrackpadPickGateway,
        private val tvFormFactor: TvFormFactor,
    ) : NativeStartupInitializer {
        override val order: Int = ORDER_HARDWARE_INPUT

        override fun install(context: NativeStartupContext) {
            if (!tvFormFactor.policy.forwardsControllers) return
            physicalGamepadRegistry.install()
            usbGamepadManager.install()
            steamBleManager.install()
            pollRateSampler.install()
            inputRateStore.install()
            padAudioRouteResolver.install()
            trackpadPickGateway.start()
        }
    }

/** Registers slot-binding, battery, motion, and wake-state observers on the two lifecycles. */
@Singleton
class InputLifecycleObserversInitializer
    @Inject
    constructor(
        private val physicalSlotBindingObserver: PhysicalSlotBindingObserver,
        private val physicalBatterySource: PhysicalBatterySource,
        private val virtualBatterySource: VirtualBatterySource,
        private val physicalMotionSource: PhysicalMotionSource,
        private val rumbleLifecycleController: RumbleLifecycleController,
        private val wakeStateController: WakeStateController,
        private val tvFormFactor: TvFormFactor,
    ) : NativeStartupInitializer {
        override val order: Int = ORDER_INPUT_LIFECYCLE

        override fun install(context: NativeStartupContext) {
            if (tvFormFactor.policy.forwardsControllers) {
                context.streaming.addObserver(physicalSlotBindingObserver)
                context.streaming.addObserver(physicalBatterySource)
                context.screens.addObserver(virtualBatterySource)
                context.screens.addObserver(physicalMotionSource)
                rumbleLifecycleController.start()
                context.streaming.addObserver(rumbleLifecycleController)
            }
            context.streaming.addObserver(wakeStateController)
        }
    }

/** Registers screen-scoped Bluetooth bond, adapter, and permission observers. */
@Singleton
class BluetoothObserversInitializer
    @Inject
    constructor(
        private val bluetoothBondMonitor: BluetoothBondMonitor,
        private val bluetoothAdapterStateObserver: BluetoothAdapterStateObserver,
        private val bluetoothPermissionStateObserver: BluetoothPermissionStateObserver,
        private val tvFormFactor: TvFormFactor,
    ) : NativeStartupInitializer {
        override val order: Int = ORDER_BLUETOOTH_OBSERVERS

        override fun install(context: NativeStartupContext) {
            if (!tvFormFactor.policy.supportsBluetoothHosts) return
            context.screens.addObserver(bluetoothBondMonitor)
            context.screens.addObserver(bluetoothAdapterStateObserver)
            context.screens.addObserver(bluetoothPermissionStateObserver)
        }
    }

/**
 * Registers microphone permission gate and both audio engines on the screens lifecycle.
 * Capture registers after the permission gate so the first plan it sees carries a re-read grant.
 */
@Singleton
class AudioEnginesInitializer
    @Inject
    constructor(
        private val micPermissionGate: MicPermissionGate,
        private val micEngine: MicEngine,
        private val speakerEngine: SpeakerEngine,
        private val tvFormFactor: TvFormFactor,
    ) : NativeStartupInitializer {
        override val order: Int = ORDER_AUDIO_ENGINES

        override fun install(context: NativeStartupContext) {
            if (!tvFormFactor.policy.forwardsControllers) return
            context.screens.addObserver(micPermissionGate)
            context.screens.addObserver(micEngine)
            context.screens.addObserver(speakerEngine)
        }
    }

/** Installs all static JNI upcall bridges that connect native threads to Kotlin routers. */
@Singleton
class NativeBridgesInitializer
    @Inject
    constructor(
        private val btRegistry: BluetoothGamepadRegistry,
        private val moonlightManager: MoonlightConnectionManager,
        private val rumbleRouter: RumbleRouter,
        private val feedbackRouter: FeedbackRouter,
        private val micMuteStore: MicMuteStore,
    ) : NativeStartupInitializer {
        override val order: Int = ORDER_NATIVE_BRIDGES

        override fun install(context: NativeStartupContext) {
            BluetoothGamepadBridge.install(btRegistry)
            MoonlightGamepadBridge.install(moonlightManager)
            RumbleBridge.install(rumbleRouter)
            FeedbackBridge.install(feedbackRouter)
            // A Direct-claimed DualSense's own mute button, coming up from the report decoder that
            // owns its latch, into the same per-slot holder the on-screen button writes.
            MicMuteBridge.install(micMuteStore::setPadMuted)
        }
    }

/** Installs network, foreground-service, idle-stop, leave-announcer, and away-meter controllers. */
@Singleton
class BackgroundLifecycleInitializer
    @Inject
    constructor(
        private val networkStateObserver: NetworkStateObserver,
        private val streamingServiceController: StreamingServiceController,
        private val idleStopController: IdleStopController,
        private val leaveAnnouncer: LeaveAnnouncer,
        private val awayMeter: AwayMeter,
        private val tvFormFactor: TvFormFactor,
    ) : NativeStartupInitializer {
        override val order: Int = ORDER_BACKGROUND_LIFECYCLE

        override fun install(context: NativeStartupContext) {
            context.screens.addObserver(networkStateObserver)
            if (!tvFormFactor.policy.startsBackgroundService) return
            context.streaming.addObserver(streamingServiceController)
            idleStopController.install()
            leaveAnnouncer.install()
            awayMeter.install()
        }
    }

/** Installs bench harness, diagnostics/history recorders, controller DB sync, and latency profiling. */
@Singleton
class DiagnosticsAndDatabaseInitializer
    @Inject
    constructor(
        private val diagnosticsLogRecorder: DiagnosticsLogRecorder,
        private val linkHistoryRecorder: LinkHistoryRecorder,
        private val controllerDbUpdater: ControllerDbUpdater,
        private val usbGamepadManager: UsbGamepadManager,
        private val physicalInputNative: PhysicalInputNative,
        private val latencyProfilingStore: LatencyProfilingStore,
        private val tvFormFactor: TvFormFactor,
    ) : NativeStartupInitializer {
        override val order: Int = ORDER_DIAGNOSTICS_AND_DB

        override fun install(context: NativeStartupContext) {
            HotPathBenchController.install(context.application, context.processScope)
            diagnosticsLogRecorder.install()
            linkHistoryRecorder.install()
            if (tvFormFactor.policy.showsControllerDatabase) {
                // The controller database's active rows reach native, and its update checks start.
                controllerDbUpdater.start()
                // A pad attached at launch was classified before those rows reached native.
                context.processScope.launch(Dispatchers.Main) {
                    controllerDbUpdater.active.filterNotNull().collect { usbGamepadManager.reconsiderUnclaimed() }
                }
            }
            // Re-arm latency profiling only if the user previously left it on (they accepted the
            // warning then). Default is false, so a fresh install keeps the hot path
            // measurement-free.
            physicalInputNative.setHotPathBench(latencyProfilingStore.state.value)
        }
    }

/** Starts dynamic launcher shortcuts, Quick Settings tile state observers, and widget updates. */
@Singleton
class SystemEcosystemInitializer
    @Inject
    constructor(
        private val shortcutsController: DishShortcutsController,
        private val tileStateObserver: DishTileStateObserver,
        private val widgetUpdater: DishWidgetUpdater,
        private val tvFormFactor: TvFormFactor,
    ) : NativeStartupInitializer {
        override val order: Int = ORDER_SYSTEM_ECOSYSTEM

        override fun install(context: NativeStartupContext) {
            if (!tvFormFactor.policy.supportsSystemEcosystem) return
            shortcutsController.start()
            tileStateObserver.start()
            widgetUpdater.start()
        }
    }
