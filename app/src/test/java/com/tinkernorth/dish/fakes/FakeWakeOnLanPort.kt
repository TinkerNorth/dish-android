// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.fakes

import com.tinkernorth.dish.core.net.WakeOnLanPort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class WakeRequest(
    val connectionId: String,
    val macAddress: String,
    val hostIp: String?,
)

/** Deterministic named fake for [WakeOnLanPort]. */
class FakeWakeOnLanPort : WakeOnLanPort {
    private val _wakingConnectionIds = MutableStateFlow<Set<String>>(emptySet())
    override val wakingConnectionIds: StateFlow<Set<String>> = _wakingConnectionIds.asStateFlow()

    val requests = mutableListOf<WakeRequest>()
    val cancelledIds = mutableListOf<String>()

    override fun wakePc(
        connectionId: String,
        macAddress: String,
        hostIp: String?,
        reconnect: (String) -> Unit,
        isReachable: (String) -> Boolean,
    ) {
        requests.add(WakeRequest(connectionId, macAddress, hostIp))
        _wakingConnectionIds.update { it + connectionId }
    }

    override fun cancel(connectionId: String) {
        cancelledIds.add(connectionId)
        _wakingConnectionIds.update { it - connectionId }
    }
}
