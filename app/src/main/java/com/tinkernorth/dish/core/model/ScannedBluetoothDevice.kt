// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/** Pure value model of a discovered Bluetooth host device shown in the Bluetooth pairing sheet. */
data class ScannedBluetoothDevice(
    val mac: String,
    val name: String?,
    val bonded: Boolean,
)
