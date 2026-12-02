// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.core.jni.ControllerRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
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

private fun JsonObject.tally(name: String): Long? = runCatching { this[name]?.jsonPrimitive?.long }.getOrNull()

// The two tallies out of a native session's statistics. A session that is gone answers with
// nothing to parse, which is no count.
internal fun heartbeatCountOf(
    json: Json,
    session: Int,
    raw: String,
): HeartbeatCount? {
    val stats = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
    val sent = stats.tally("pings") ?: return null
    val answered = stats.tally("acks") ?: return null
    return HeartbeatCount(session, sent, answered)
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
        private val json: Json,
    ) {
        fun countsFor(slotIds: Set<String>): Map<String, HeartbeatCount> {
            val bindings = hub.bindings.value
            val links = slotIds.mapNotNullTo(mutableSetOf(), bindings::get)
            return links.mapNotNull(::countOf).toMap()
        }

        private fun countOf(connectionId: String): Pair<String, HeartbeatCount>? {
            val session = satellite.get(connectionId) ?: return null
            val count = heartbeatCountOf(json, session.handle, controllers.sessionStatsJson(session.handle)) ?: return null
            return connectionId to count
        }
    }
