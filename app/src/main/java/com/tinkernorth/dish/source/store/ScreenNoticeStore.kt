// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import javax.inject.Inject
import javax.inject.Singleton

/** An epoch a PC named, and how many times it has said so in a row. */
data class ScreenNotice(
    val epoch: Long,
    val times: Int = 1,
)

/**
 * The newest screen epoch each live native session handle was told about (`MSG_SCREEN_STATE
 * 0x0018`). A PC says one again with every heartbeat until it is read, and each time is news here.
 * Written from the native bridge thread; the screen controller reads `GET /api/screen` when a notice
 * names an epoch it has not read.
 */
@Singleton
class ScreenNoticeStore
    @Inject
    constructor() : AbstractStateSource<Map<Int, ScreenNotice>>(emptyMap()) {
        fun note(
            sessionHandle: Int,
            epoch: Long,
        ) {
            if (sessionHandle <= 0) return
            setState { current ->
                val again = current[sessionHandle]?.takeIf { it.epoch == epoch }
                current + (sessionHandle to (again?.copy(times = again.times + 1) ?: ScreenNotice(epoch)))
            }
        }

        fun clearSession(sessionHandle: Int) {
            setState { current -> if (sessionHandle in current) current - sessionHandle else current }
        }
    }
