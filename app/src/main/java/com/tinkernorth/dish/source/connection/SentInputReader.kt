// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import javax.inject.Inject
import javax.inject.Singleton

// A slot whose sent count rose between two looks: input went out in between. A slot seen for the
// first time is no evidence either way.
internal fun hasSentInputSince(
    before: Map<String, Long>,
    now: Map<String, Long>,
): Boolean = now.any { (slot, count) -> before[slot]?.let { count > it } == true }

// How many gamepad reports each slot has sent to its host. A report goes out only when the pad's
// state changed, so a count that rises means a person is playing, whichever kind of host it is.
// Each transport already keeps its own tally; this reads them and adds nothing to the send path.
@Singleton
class SentInputReader
    @Inject
    constructor(
        private val hub: ConnectionCoordinator,
        private val satellite: SatelliteConnectionManager,
        private val bt: BluetoothGamepadRegistry,
        private val moonlight: MoonlightConnectionManager,
        private val controllers: ControllerRepository,
    ) {
        fun countsFor(slotIds: Set<String>): Map<String, Long> = slotIds.associateWith(::countFor)

        private fun countFor(slotId: String): Long {
            val connectionId = hub.bindings.value[slotId] ?: return NOTHING_SENT
            val host = hub.summary(connectionId) ?: return NOTHING_SENT
            return when (host.kind) {
                ConnectionKind.SATELLITE -> sentToSatellite(slotId, connectionId)
                ConnectionKind.BLUETOOTH -> bt.reportsSent(connectionId)
                ConnectionKind.MOONLIGHT -> sentToMoonlight(slotId, connectionId)
            }
        }

        private fun sentToSatellite(
            slotId: String,
            connectionId: String,
        ): Long {
            val session = satellite.get(connectionId) ?: return NOTHING_SENT
            val controller = session.slots.value[slotId] ?: return NOTHING_SENT
            return controllers.getSlotSendCount(session.handle, controller.controllerIndex)
        }

        private fun sentToMoonlight(
            slotId: String,
            connectionId: String,
        ): Long {
            val session = moonlight.get(connectionId) ?: return NOTHING_SENT
            val pad = session.padFor(slotId) ?: return NOTHING_SENT
            return session.reportsSentFor(pad.number)
        }

        private companion object {
            const val NOTHING_SENT = 0L
        }
    }
