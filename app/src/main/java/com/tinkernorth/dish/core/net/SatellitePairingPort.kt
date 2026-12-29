// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.DiscoveredServer

/**
 * Pure Layer-1 pairing contract consumed by `SatellitePairingViewModel` across both
 * `MainActivity` and the setup wizard so pairing UI never depends on concrete connection managers.
 */
interface SatellitePairingPort {
    fun pairWithPin(
        server: DiscoveredServer,
        pin: String,
    )

    fun requestApproval(
        server: DiscoveredServer,
        clientPin: String,
    )

    fun cancelPairing(id: String)

    fun resolveServerForPairing(connectionId: String): DiscoveredServer?
}
