// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import kotlinx.coroutines.flow.StateFlow

/** Narrow seam over slot-binding and reconnect orchestration for Layer-3 play coordinators. */
interface BindingOrchestratorPort {
    val bindings: StateFlow<Map<String, String>>
    val satTypes: StateFlow<Map<Pair<String, String>, Int>>

    fun bind(
        slotId: String,
        connectionId: String,
        controllerType: Int,
    ): Boolean

    fun unbind(slotId: String)

    fun reconnectForThePerson(connectionId: String?)
}
