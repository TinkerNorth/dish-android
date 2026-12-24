// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The newest screen epoch each live native session handle was told about (`MSG_SCREEN_STATE
 * 0x0018`). Written from the native bridge thread; the screen controller reads `GET /api/screen`
 * when a notice names an epoch it has not read.
 */
@Singleton
class ScreenNoticeStore
    @Inject
    constructor() : AbstractStateSource<Map<Int, Long>>(emptyMap()) {
        fun note(
            sessionHandle: Int,
            epoch: Long,
        ) {
            if (sessionHandle <= 0) return
            setState { current -> if (current[sessionHandle] == epoch) current else current + (sessionHandle to epoch) }
        }

        fun clearSession(sessionHandle: Int) {
            setState { current -> if (sessionHandle in current) current - sessionHandle else current }
        }
    }
