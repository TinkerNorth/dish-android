// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.fakes

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.SatellitePairingPort

internal class FakeSatellitePairingPort : SatellitePairingPort {
    val pairWithPinCalls = mutableListOf<Pair<DiscoveredServer, String>>()
    val requestApprovalCalls = mutableListOf<Pair<DiscoveredServer, String>>()
    val cancelPairingCalls = mutableListOf<String>()
    val serversById = mutableMapOf<String, DiscoveredServer>()

    override fun pairWithPin(
        server: DiscoveredServer,
        pin: String,
    ) {
        pairWithPinCalls.add(server to pin)
    }

    override fun requestApproval(
        server: DiscoveredServer,
        clientPin: String,
    ) {
        requestApprovalCalls.add(server to clientPin)
    }

    override fun cancelPairing(id: String) {
        cancelPairingCalls.add(id)
    }

    override fun resolveServerForPairing(connectionId: String): DiscoveredServer? = serversById[connectionId]
}
