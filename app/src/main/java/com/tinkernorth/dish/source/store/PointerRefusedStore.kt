// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Tracks active UIPI pointer-refused edges (`MSG_POINTER_REFUSED 0x0017`) per live native
 * satellite session handle. Populated from the native bridge thread via [FeedbackRouter];
 * read by [MouseOverlayActivity] to show and automatically dismiss its persistent ErrorBanner.
 */
@Singleton
class PointerRefusedStore
    @Inject
    constructor() : AbstractStateSource<Set<Int>>(emptySet()) {
        fun setRefused(
            sessionHandle: Int,
            refused: Boolean,
        ) {
            if (sessionHandle <= 0) return
            setState { current ->
                when {
                    refused && sessionHandle !in current -> current + sessionHandle
                    !refused && sessionHandle in current -> current - sessionHandle
                    else -> current
                }
            }
        }

        fun clearSession(sessionHandle: Int) {
            if (sessionHandle <= 0) return
            setState { current -> if (sessionHandle in current) current - sessionHandle else current }
        }

        fun isRefused(sessionHandle: Int): Boolean = sessionHandle > 0 && sessionHandle in state.value
    }
