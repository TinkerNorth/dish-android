// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import javax.inject.Inject
import javax.inject.Singleton

data class SatelliteMotionBackendStatus(
    val sinkSupportedForType: Boolean,
    val backendOk: Boolean,
)

@Singleton
class SatelliteMotionBackendStatusStore
    @Inject
    constructor() :
    AbstractStateSource<Map<Pair<String, String>, SatelliteMotionBackendStatus>>(emptyMap()) {
        fun statusFor(
            connectionId: String,
            slotId: String,
        ): SatelliteMotionBackendStatus? = state.value[connectionId to slotId]

        fun setStatus(
            connectionId: String,
            slotId: String,
            status: SatelliteMotionBackendStatus,
        ) {
            setState { it + ((connectionId to slotId) to status) }
        }

        fun clear(
            connectionId: String,
            slotId: String,
        ) {
            setState { withoutEntry(it, connectionId to slotId) }
        }

        fun clearConnection(connectionId: String) {
            setState { current -> current.filterNot { (k, _) -> k.first == connectionId } }
        }

        fun migrateConnection(
            oldId: String,
            newId: String,
        ) {
            if (oldId == newId) return
            setState { current ->
                val moved = current.filterKeys { it.first == oldId }
                if (moved.isEmpty()) return@setState current
                val remaining = current.filterNot { (k, _) -> k.first == oldId }
                remaining + moved.mapKeys { (k, _) -> newId to k.second }
            }
        }

        fun slotStatusesFor(
            connectionId: String,
            boundSlotIds: List<String>,
        ): Map<String, SatelliteMotionBackendStatus> {
            val snapshot = state.value
            val out = mutableMapOf<String, SatelliteMotionBackendStatus>()
            for (slotId in boundSlotIds) {
                val status = snapshot[connectionId to slotId] ?: continue
                out[slotId] = status
            }
            return out
        }
    }
