// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import androidx.annotation.StringRes
import com.tinkernorth.dish.R

/** How the Bluetooth host picker finds a device the phone has not paired with yet. */
enum class HostDiscovery {
    InApp,
    NeedsNearbyPermission,

    /**
     * Android 11 and older deliver discovery results only to an app holding a location permission,
     * which Dish never asks for: the picker lists paired devices and a new one pairs in the system
     * Bluetooth settings.
     */
    SystemSettings,
}

@StringRes
internal fun hostDiscoveryNote(discovery: HostDiscovery): Int? =
    when (discovery) {
        HostDiscovery.InApp -> null
        HostDiscovery.NeedsNearbyPermission -> R.string.bt_scan_permission_note
        HostDiscovery.SystemSettings -> R.string.bt_scan_system_settings_note
    }
