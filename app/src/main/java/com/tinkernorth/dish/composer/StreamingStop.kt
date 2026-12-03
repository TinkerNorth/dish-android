// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import javax.inject.Inject
import javax.inject.Singleton

internal enum class StopStep { END_THE_RUN, QUIET_THE_SERVICE, CLOSE_SESSIONS, RELEASE_DIRECT, LET_THE_SERVICE_GO }

internal val STOP_STEPS: List<StopStep> =
    listOf(
        StopStep.END_THE_RUN,
        StopStep.QUIET_THE_SERVICE,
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
        private val hub: ConnectionCoordinator,
        private val satellite: SatelliteConnectionManager,
        private val btRegistry: BluetoothGamepadRegistry,
        private val usbGamepadManager: UsbGamepadManager,
    ) {
        fun stopEverything() = STOP_STEPS.forEach(::take)

        private fun take(step: StopStep) =
            when (step) {
                StopStep.END_THE_RUN -> streaming.stopByThePerson()
                StopStep.QUIET_THE_SERVICE -> service.quiet()
                StopStep.CLOSE_SESSIONS -> closeSessions()
                StopStep.RELEASE_DIRECT -> usbGamepadManager.releaseAllDirect()
                StopStep.LET_THE_SERVICE_GO -> service.letGo()
            }

        private fun closeSessions() {
            val sessions = sessionsToStop(hub.connections.value)
            sessions.satelliteIds.forEach(satellite::disconnect)
            sessions.bluetoothIds.forEach(btRegistry::stop)
        }
    }
