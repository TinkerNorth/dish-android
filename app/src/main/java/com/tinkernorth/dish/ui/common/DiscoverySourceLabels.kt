// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.DiscoverySource

@StringRes
fun discoverySourceLabelRes(source: DiscoverySource): Int =
    when (source) {
        DiscoverySource.BROADCAST -> R.string.discovery_source_broadcast
        DiscoverySource.MDNS -> R.string.discovery_source_mdns
        DiscoverySource.BOTH -> R.string.discovery_source_both
        DiscoverySource.MANUAL -> R.string.discovery_source_manual
    }
