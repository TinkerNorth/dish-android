// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.StreamVideo
import javax.inject.Inject
import javax.inject.Singleton

/** What this device is viewing of a PC. */
data class Viewing(
    val streamId: Long,
    // Null for a stream that carries only sound.
    val picture: StreamVideo?,
    val sound: Boolean,
    val phase: ViewerPhase = ViewerPhase.OPENING,
    val hostHidesItsScreen: Boolean = false,
)

/** One PC's screen as the interface sees it. */
data class PcScreen(
    val grant: ScreenGrant,
    // As last read; null before the first read and without the grant.
    val state: ScreenState? = null,
    val viewing: Viewing? = null,
    // How the last viewing ended when this device did not end it itself, for as long as the PC says so
    // and the person has not read it.
    val ended: EndedViewing? = null,
)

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
