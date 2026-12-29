// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.fakes

import com.tinkernorth.dish.composer.BindingOrchestratorPort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class BindCall(
    val slotId: String,
    val connectionId: String,
    val controllerType: Int,
)

/** Deterministic named fake for [BindingOrchestratorPort]. */
class FakeBindingOrchestrator : BindingOrchestratorPort {
    val mutableBindings = MutableStateFlow<Map<String, String>>(emptyMap())
    val mutableSatTypes = MutableStateFlow<Map<Pair<String, String>, Int>>(emptyMap())

    override val bindings: StateFlow<Map<String, String>> = mutableBindings.asStateFlow()
    override val satTypes: StateFlow<Map<Pair<String, String>, Int>> = mutableSatTypes.asStateFlow()

    val bindCalls = mutableListOf<BindCall>()
    val unbindCalls = mutableListOf<String>()
    val reconnectCalls = mutableListOf<String?>()
    var allowBind: Boolean = true

    override fun bind(
        slotId: String,
        connectionId: String,
        controllerType: Int,
    ): Boolean {
        bindCalls.add(BindCall(slotId, connectionId, controllerType))
        if (!allowBind) return false
        mutableBindings.value = mutableBindings.value + (slotId to connectionId)
        mutableSatTypes.value = mutableSatTypes.value + ((connectionId to slotId) to controllerType)
        return true
    }

    override fun unbind(slotId: String) {
        unbindCalls.add(slotId)
        mutableBindings.value = mutableBindings.value - slotId
    }

    override fun reconnectForThePerson(connectionId: String?) {
        reconnectCalls.add(connectionId)
    }
}
