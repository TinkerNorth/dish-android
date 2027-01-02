// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import kotlinx.coroutines.flow.StateFlow

/** Narrow seam for Wake-on-LAN packet dispatch and reconnect polling so Layer-3 coordinators stay pure. */
interface WakeOnLanPort {
    val wakingConnectionIds: StateFlow<Set<String>>

    fun wakePc(
        connectionId: String,
        macAddress: String,
        hostIp: String?,
        reconnect: (String) -> Unit,
        isReachable: (String) -> Boolean,
    )

    fun cancel(connectionId: String)
}
