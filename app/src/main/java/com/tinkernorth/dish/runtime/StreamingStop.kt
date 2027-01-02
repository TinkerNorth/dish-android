// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import com.tinkernorth.dish.hotpath.input.RumbleRouter
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.disconnectAll
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import javax.inject.Inject
import javax.inject.Singleton

internal enum class StopStep { QUIET_THE_SERVICE, END_THE_RUN, CLOSE_SESSIONS, RELEASE_DIRECT, LET_THE_SERVICE_GO }

internal val STOP_STEPS: List<StopStep> =
    listOf(
        StopStep.QUIET_THE_SERVICE,
        StopStep.END_THE_RUN,
        StopStep.CLOSE_SESSIONS,
        StopStep.RELEASE_DIRECT,
        StopStep.LET_THE_SERVICE_GO,
    )

// Stop, from the notification or the tile. Main thread only.
@Singleton
class StreamingStop
    @Inject
    constructor(
        private val streaming: StreamingLifecycle,
        private val service: StreamingServiceHandle,
        private val satellite: SatelliteConnectionManager,
        private val moonlight: MoonlightConnectionManager,
        private val btRegistry: BluetoothGamepadRegistry,
        private val usbGamepadManager: UsbGamepadManager,
        private val screenController: ScreenController,
        private val soundAlone: SoundAloneCoordinator,
        private val rumble: RumbleRouter,
    ) {
        fun stopEverything() = STOP_STEPS.forEach(::take)

        private fun take(step: StopStep) =
            when (step) {
                StopStep.QUIET_THE_SERVICE -> service.quiet()
                StopStep.END_THE_RUN -> streaming.stopByThePerson()
                StopStep.CLOSE_SESSIONS -> closeSessions()
                StopStep.RELEASE_DIRECT -> usbGamepadManager.releaseAllDirect()
                StopStep.LET_THE_SERVICE_GO -> service.letGo()
            }

        // Asked of the managers themselves, not of the connections summary, which follows them a
        // moment later and says nothing of a satellite waiting to retry. Active PC screen, sound,
        // and Moonlight streams are stopped immediately rather than waiting on ACCESS_GRACE_MS.
        // Motors are silenced after session disconnects (so no in-flight packet can re-start a
        // motor) and before RELEASE_DIRECT hands back claimed USB devices.
        private fun closeSessions() {
            soundAlone.clearOnStopAll()
            screenController.stopAllImmediately()
            satellite.disconnectAll()
            moonlight.disconnectAll()
            btRegistry.disconnectAll()
            rumble.cancelAll()
        }
    }
