// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.DiscoveredServer

/** Pure LAN discovery source port implemented by Android NSD mDNS discovery in `source/connection/`. */
interface LanDiscoverySource {
    suspend fun discover(timeoutMs: Int): List<DiscoveredServer>
}
