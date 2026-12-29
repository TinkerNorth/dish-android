// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.ScreenGrant
import javax.inject.Inject
import javax.inject.Singleton

/** Every PC whose session was asked about its screen, keyed by connection id. */
@Singleton
class PcScreenStore
    @Inject
    constructor() : AbstractStateSource<Map<String, PcScreen>>(emptyMap()) {
        fun screenOf(connectionId: String): PcScreen? = state.value[connectionId]

        fun update(
            connectionId: String,
            grant: ScreenGrant,
            change: (PcScreen) -> PcScreen,
        ) {
            setState { screens -> screens + (connectionId to change(screens[connectionId] ?: PcScreen(grant))) }
        }

        fun clearConnection(connectionId: String) {
            setState { screens -> screens - connectionId }
        }
    }
