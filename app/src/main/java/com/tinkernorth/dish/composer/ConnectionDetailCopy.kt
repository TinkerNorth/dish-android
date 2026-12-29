// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

/**
 * Pure copy formatter injected into [ConnectionsComposer] so Layer-2 composers never import
 * `android.content.Context` or `com.tinkernorth.dish.R`.
 */
interface ConnectionDetailCopy {
    fun btRowDetail(
        profileName: String,
        mac: String,
    ): String

    fun btTransientReadyToPair(): String

    fun btTransientAcquiring(): String

    fun btTransientIdle(): String

    fun defaultBluetoothGamepadLabel(): String

    fun discoveredRowDetail(
        ip: String,
        udpPort: Int,
    ): String

    fun moonlightRowDetail(endpoint: String): String
}
