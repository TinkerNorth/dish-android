// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.core.jni.ControllerRepository
import javax.inject.Inject
import javax.inject.Singleton

// How many heartbeat pings a Satellite session has sent and how many its host answered, since the
// session opened. [session] names the session they were read from: one that reopened counts from
// nothing again.
data class HeartbeatCount(
    val session: Int,
    val sent: Long,
    val answered: Long,
)

// The two tallies out of a native session's statistics array. A closed session answers -1.
internal fun heartbeatCountFromStats(
    session: Int,
    summary: DoubleArray,
): HeartbeatCount? {
    if (summary.size < SESSION_STATS_FIELDS) return null
    return HeartbeatCount(session, sent = summary[PINGS_INDEX].toLong(), answered = summary[ACKS_INDEX].toLong())
}

// The heartbeat tallies of the Satellite links some slots stream to, by connection id. The native
// session keeps them whether or not anyone reads them; a Bluetooth or a Moonlight host has no
// heartbeat of Dish's own to count.
@Singleton
class HeartbeatReader
    @Inject
    constructor(
        private val hub: ConnectionCoordinator,
        private val satellite: SatelliteConnectionManager,
        private val controllers: ControllerRepository,
    ) {
        fun countsFor(slotIds: Set<String>): Map<String, HeartbeatCount> {
            val bindings = hub.bindings.value
            val links = slotIds.mapNotNullTo(mutableSetOf(), bindings::get)
            return links.mapNotNull(::countOf).toMap()
        }

        private fun countOf(connectionId: String): Pair<String, HeartbeatCount>? {
            val session = satellite.get(connectionId) ?: return null
            val summary = DoubleArray(SESSION_STATS_FIELDS)
            if (controllers.readSessionStats(session.handle, summary, null) < 0) return null
            val count = heartbeatCountFromStats(session.handle, summary) ?: return null
            return connectionId to count
        }
    }

private const val SESSION_STATS_FIELDS = 10
private const val PINGS_INDEX = 7
private const val ACKS_INDEX = 8
