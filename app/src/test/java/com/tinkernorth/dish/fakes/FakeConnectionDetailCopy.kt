// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.fakes

import com.tinkernorth.dish.composer.ConnectionDetailCopy

/** Pure JVM fake for [ConnectionDetailCopy] used by `ConnectionsComposer` unit tests. */
class FakeConnectionDetailCopy : ConnectionDetailCopy {
    override fun btRowDetail(
        profileName: String,
        mac: String,
    ): String = "$profileName • $mac"

    override fun btTransientReadyToPair(): String = "Ready to pair. Find this device on your host"

    override fun btTransientAcquiring(): String = "Acquiring HID profile…"

    override fun btTransientIdle(): String = "Idle"

    override fun defaultBluetoothGamepadLabel(): String = "Bluetooth gamepad"

    override fun discoveredRowDetail(
        ip: String,
        udpPort: Int,
    ): String = "$ip • UDP $udpPort"

    override fun moonlightRowDetail(endpoint: String): String = endpoint
}
