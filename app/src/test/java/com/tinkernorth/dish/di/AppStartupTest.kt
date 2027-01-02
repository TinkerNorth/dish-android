// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.di

import android.app.Application
import androidx.lifecycle.Lifecycle
import com.tinkernorth.dish.hotpath.input.PhysicalSlotBindingObserver
import com.tinkernorth.dish.runtime.CrashReportingController
import com.tinkernorth.dish.runtime.ScreenSoundFocus
import com.tinkernorth.dish.runtime.SoundAloneCoordinator
import com.tinkernorth.dish.runtime.StreamingActions
import com.tinkernorth.dish.runtime.StreamingLifecycle
import com.tinkernorth.dish.runtime.StreamingServiceController
import com.tinkernorth.dish.runtime.WakeStateController
import com.tinkernorth.dish.source.audio.MicEngine
import com.tinkernorth.dish.source.audio.SpeakerEngine
import com.tinkernorth.dish.source.notification.NotificationAccessSource
import com.tinkernorth.dish.source.notification.NotificationChannels
import com.tinkernorth.dish.source.notification.StoppedNotice
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.system.BackgroundPlayLedger
import com.tinkernorth.dish.source.system.DishShortcutsController
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.system.PresenceSource
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.ui.system.DishTileStateObserver
import com.tinkernorth.dish.ui.widget.DishWidgetUpdater
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class RecordingProcessInitializer(
    override val order: Int,
    private val label: String,
    private val log: MutableList<String>,
) : ProcessInitializer {
    override fun install(screens: Lifecycle) {
        log.add(label)
    }
}

private class RecordingNativeInitializer(
    override val order: Int,
    private val label: String,
    private val log: MutableList<String>,
) : NativeStartupInitializer {
    override fun install(context: NativeStartupContext) {
        log.add(label)
    }
}

private class AlphaTiedNativeInitializer(
    private val log: MutableList<String>,
) : NativeStartupInitializer {
    override val order: Int = 50

    override fun install(context: NativeStartupContext) {
        log.add("alpha")
    }
}

private class BetaTiedNativeInitializer(
    private val log: MutableList<String>,
) : NativeStartupInitializer {
    override val order: Int = 50

    override fun install(context: NativeStartupContext) {
        log.add("beta")
    }
}

class AppStartupTest {
    private val runner = StartupRunner()

    @Test
    fun `process initializers run in ascending order regardless of set iteration order`() {
        val log = mutableListOf<String>()
        val screens = mockk<Lifecycle>(relaxed = true)
        val initializers: Set<ProcessInitializer> =
            linkedSetOf(
                RecordingProcessInitializer(30, "third", log),
                RecordingProcessInitializer(10, "first", log),
                RecordingProcessInitializer(20, "second", log),
            )

        runner.runProcessDefaults(initializers, screens)

        assertEquals(listOf("first", "second", "third"), log)
    }

    @Test
    fun `native initializers run in ascending order with deterministic class-name tie breaking`() {
        val log = mutableListOf<String>()
        val context =
            NativeStartupContext(
                application = mockk<Application>(relaxed = true),
                screens = mockk<Lifecycle>(relaxed = true),
                streaming = mockk<Lifecycle>(relaxed = true),
                processScope = CoroutineScope(SupervisorJob()),
            )
        val initializers: Set<NativeStartupInitializer> =
            linkedSetOf(
                RecordingNativeInitializer(70, "last", log),
                BetaTiedNativeInitializer(log),
                AlphaTiedNativeInitializer(log),
                RecordingNativeInitializer(10, "first", log),
            )

        runner.runNativeBacked(initializers, context)

        assertEquals(listOf("first", "alpha", "beta", "last"), log)
    }

    @Test
    fun `process defaults apply theme and channels before registering screen observers`() {
        val theme = mockk<ThemePreferenceStore>(relaxed = true)
        val channels = mockk<NotificationChannels>(relaxed = true)
        val access = mockk<NotificationAccessSource>(relaxed = true)
        val stopped = mockk<StoppedNotice>(relaxed = true)
        val crash = mockk<CrashReportingController>(relaxed = true)
        val updates = mockk<UpdateNotices>(relaxed = true)
        val screens = mockk<Lifecycle>(relaxed = true)

        ProcessDefaultsInitializer(theme, channels, access, stopped, crash, updates, TvFormFactor(isTelevision = false)).install(screens)

        verifyOrder {
            theme.applyPersistedMode()
            channels.declare()
            access.install()
            screens.addObserver(access)
            screens.addObserver(stopped)
            screens.addObserver(crash)
            screens.addObserver(updates)
        }
    }

    @Test
    fun `streaming core installs streamingLifecycle before streamingActions and backgroundPlayLedger`() {
        val presence = mockk<PresenceSource>(relaxed = true)
        val lifecycle = mockk<StreamingLifecycle>(relaxed = true)
        val actions = mockk<StreamingActions>(relaxed = true)
        val ledger = mockk<BackgroundPlayLedger>(relaxed = true)
        val screens = mockk<Lifecycle>(relaxed = true)
        val context =
            NativeStartupContext(
                application = mockk<Application>(relaxed = true),
                screens = screens,
                streaming = mockk<Lifecycle>(relaxed = true),
                processScope = CoroutineScope(SupervisorJob()),
            )

        StreamingCoreInitializer(presence, lifecycle, actions, ledger).install(context)

        verifyOrder {
            screens.addObserver(presence)
            lifecycle.install()
            actions.install()
            ledger.install()
        }
    }

    @Test
    fun `audio engines register micPermissionGate before micEngine and speakerEngine`() {
        val gate = mockk<MicPermissionGate>(relaxed = true)
        val mic = mockk<MicEngine>(relaxed = true)
        val speaker = mockk<SpeakerEngine>(relaxed = true)
        val screens = mockk<Lifecycle>(relaxed = true)
        val context =
            NativeStartupContext(
                application = mockk<Application>(relaxed = true),
                screens = screens,
                streaming = mockk<Lifecycle>(relaxed = true),
                processScope = CoroutineScope(SupervisorJob()),
            )

        AudioEnginesInitializer(gate, mic, speaker, TvFormFactor(isTelevision = false)).install(context)

        verifyOrder {
            screens.addObserver(gate)
            screens.addObserver(mic)
            screens.addObserver(speaker)
        }
    }

    @Test
    fun `session observers start following the PCs that grant their screens`() {
        val screen = mockk<ScreenController>(relaxed = true)
        val soundAlone = mockk<SoundAloneCoordinator>(relaxed = true)
        val soundFocus = mockk<ScreenSoundFocus>(relaxed = true)
        val context =
            NativeStartupContext(
                application = mockk<Application>(relaxed = true),
                screens = mockk<Lifecycle>(relaxed = true),
                streaming = mockk<Lifecycle>(relaxed = true),
                processScope = CoroutineScope(SupervisorJob()),
            )

        SessionObserversInitializer(
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            screen,
            soundAlone,
            soundFocus,
            TvFormFactor(isTelevision = false),
        ).install(context)

        verify(exactly = 1) { screen.start() }
        verify(exactly = 1) { soundAlone.start() }
        verify(exactly = 1) { soundFocus.start() }
    }

    @Test
    fun `TV startup omits soundAlone, notifications, background service, controller DB, and system ecosystem`() {
        val tv = TvFormFactor(isTelevision = true)
        val channels = mockk<NotificationChannels>(relaxed = true)
        val access = mockk<NotificationAccessSource>(relaxed = true)
        val stopped = mockk<StoppedNotice>(relaxed = true)
        val screens = mockk<Lifecycle>(relaxed = true)
        ProcessDefaultsInitializer(mockk(relaxed = true), channels, access, stopped, mockk(relaxed = true), mockk(relaxed = true), tv)
            .install(screens)
        verify(exactly = 0) { channels.declare() }
        verify(exactly = 0) { access.install() }

        val screen = mockk<ScreenController>(relaxed = true)
        val soundAlone = mockk<SoundAloneCoordinator>(relaxed = true)
        val soundFocus = mockk<ScreenSoundFocus>(relaxed = true)
        val streaming = mockk<Lifecycle>(relaxed = true)
        val ctx =
            NativeStartupContext(
                application = mockk<Application>(relaxed = true),
                screens = screens,
                streaming = streaming,
                processScope = CoroutineScope(SupervisorJob()),
            )
        SessionObserversInitializer(
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            screen,
            soundAlone,
            soundFocus,
            tv,
        ).install(ctx)
        verify(exactly = 1) { screen.start() }
        verify(exactly = 0) { soundAlone.start() }

        val serviceCtrl = mockk<StreamingServiceController>(relaxed = true)
        BackgroundLifecycleInitializer(
            mockk(relaxed = true),
            serviceCtrl,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            tv,
        ).install(ctx)
        verify(exactly = 0) { streaming.addObserver(serviceCtrl) }

        val shortcuts = mockk<DishShortcutsController>(relaxed = true)
        val tiles = mockk<DishTileStateObserver>(relaxed = true)
        val widgets = mockk<DishWidgetUpdater>(relaxed = true)
        SystemEcosystemInitializer(shortcuts, tiles, widgets, tv).install(ctx)
        verify(exactly = 0) { shortcuts.start() }
        verify(exactly = 0) { tiles.start() }
        verify(exactly = 0) { widgets.start() }
    }

    @Test
    fun `TV startup enables USB gamepad, physical binding observers, audio engines, and wake state per D-97`() {
        val tv = TvFormFactor(isTelevision = true)
        val screens = mockk<Lifecycle>(relaxed = true)
        val streaming = mockk<Lifecycle>(relaxed = true)
        val ctx =
            NativeStartupContext(
                application = mockk<Application>(relaxed = true),
                screens = screens,
                streaming = streaming,
                processScope = CoroutineScope(SupervisorJob()),
            )
        val usb = mockk<UsbGamepadManager>(relaxed = true)
        HardwareInputInitializer(
            mockk(relaxed = true),
            usb,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            tv,
        ).install(ctx)
        verify(exactly = 1) { usb.install() }

        val slotObs = mockk<PhysicalSlotBindingObserver>(relaxed = true)
        val rumbleLifecycle = mockk<com.tinkernorth.dish.runtime.RumbleLifecycleController>(relaxed = true)
        val wakeState = mockk<WakeStateController>(relaxed = true)
        InputLifecycleObserversInitializer(
            slotObs,
            mockk(relaxed = true),
            mockk(relaxed = true),
            mockk(relaxed = true),
            rumbleLifecycle,
            wakeState,
            tv,
        ).install(ctx)
        verify(exactly = 1) { streaming.addObserver(slotObs) }
        verify(exactly = 1) { rumbleLifecycle.start() }
        verify(exactly = 1) { streaming.addObserver(rumbleLifecycle) }
        verify(exactly = 1) { streaming.addObserver(wakeState) }

        val micEngine = mockk<MicEngine>(relaxed = true)
        AudioEnginesInitializer(mockk(relaxed = true), micEngine, mockk(relaxed = true), tv).install(ctx)
        verify(exactly = 1) { screens.addObserver(micEngine) }
    }

    @Test
    fun `real initializers declare strictly ordered phases`() {
        val phone = TvFormFactor(isTelevision = false)
        val streamingCore = StreamingCoreInitializer(mockk(), mockk(), mockk(), mockk())
        val sessions = SessionObserversInitializer(mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), phone)
        val hardware = HardwareInputInitializer(mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), phone)
        val inputLifecycle = InputLifecycleObserversInitializer(mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), phone)
        val bluetooth = BluetoothObserversInitializer(mockk(), mockk(), mockk(), phone)
        val audio = AudioEnginesInitializer(mockk(), mockk(), mockk(), phone)
        val bridges = NativeBridgesInitializer(mockk(), mockk(), mockk(), mockk(), mockk())
        val background = BackgroundLifecycleInitializer(mockk(), mockk(), mockk(), mockk(), mockk(), phone)
        val diagnostics = DiagnosticsAndDatabaseInitializer(mockk(), mockk(), mockk(), mockk(), mockk(), mockk(), phone)
        val ecosystem = SystemEcosystemInitializer(mockk(), mockk(), mockk(), phone)

        val orders =
            listOf(
                streamingCore.order,
                sessions.order,
                hardware.order,
                inputLifecycle.order,
                bluetooth.order,
                audio.order,
                bridges.order,
                background.order,
                diagnostics.order,
                ecosystem.order,
            )
        assertTrue("native startup phases must be strictly ordered: $orders", orders.zipWithNext().all { (a, b) -> a < b })
    }

    @Test
    fun `deferred startup gate suppresses headless timeout once an activity starts and runs after first frame`() {
        val events = mutableListOf<String>()
        val gate =
            DeferredStartupGate(
                runDeferred = { events += "run" },
                cancelPendingTriggers = { events += "cancel" },
            )
        assertFalse(gate.hasRun)
        assertFalse(gate.hasActivityStarted)

        gate.onActivityCreated()
        assertTrue(gate.hasActivityStarted)
        gate.onHeadlessTimeout()
        assertFalse("headless timeout must not preempt an activity's first drawn frame", gate.hasRun)
        assertEquals(emptyList<String>(), events)

        gate.onFirstFrameDrawn()
        gate.onActivityFallbackTimeout()
        gate.onFirstFrameDrawn()

        assertTrue(gate.hasRun)
        assertEquals(listOf("cancel", "run"), events)
    }

    @Test
    fun `deferred startup gate runs deterministically for headless processes and redirected activities`() {
        val headlessEvents = mutableListOf<String>()
        val headlessGate =
            DeferredStartupGate(
                runDeferred = { headlessEvents += "run" },
                cancelPendingTriggers = { headlessEvents += "cancel" },
            )
        headlessGate.onHeadlessTimeout()
        headlessGate.onFirstFrameDrawn()
        assertTrue(headlessGate.hasRun)
        assertEquals(listOf("cancel", "run"), headlessEvents)

        val redirectedEvents = mutableListOf<String>()
        val redirectedGate =
            DeferredStartupGate(
                runDeferred = { redirectedEvents += "run" },
                cancelPendingTriggers = { redirectedEvents += "cancel" },
            )
        redirectedGate.onActivityCreated()
        redirectedGate.onHeadlessTimeout()
        assertFalse(redirectedGate.hasRun)
        redirectedGate.onActivityFallbackTimeout()
        redirectedGate.onFirstFrameDrawn()
        assertTrue(redirectedGate.hasRun)
        assertEquals(listOf("cancel", "run"), redirectedEvents)
    }
}
