// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.ScreenGrant
import javax.inject.Inject
import javax.inject.Singleton

/** What a live session holds of the PC's screen, and the native handle it holds it on. */
data class ScreenAccess(
    val handle: Int,
    val grant: ScreenGrant,
)

/** The screen grant of every live satellite session, keyed by connection id; no entry without one. */
@Singleton
class ScreenGrantStore
    @Inject
    constructor() : AbstractStateSource<Map<String, ScreenAccess>>(emptyMap()) {
        fun accessFor(connectionId: String): ScreenAccess? = state.value[connectionId]

        fun setAccess(
            connectionId: String,
            access: ScreenAccess,
        ) {
            setState { current -> if (current[connectionId] == access) current else current + (connectionId to access) }
        }

        fun clearConnection(connectionId: String) {
            setState { current -> if (connectionId in current) current - connectionId else current }
        }
    }
