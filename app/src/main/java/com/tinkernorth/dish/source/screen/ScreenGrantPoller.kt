// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.source.store.ScreenAccess
import com.tinkernorth.dish.source.store.ScreenNotice
import com.tinkernorth.dish.source.store.ScreenNoticeStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicReference

internal interface ScreenGrantPollerHost {
    suspend fun releaseViewer()

    suspend fun readSettlingTerminal(): Boolean
}

/**
 * Tracks a PC's active [ScreenAccess] grant and epoch notices, backing off transient read errors
 * until a terminal answer arrives and clearing state after [accessGraceMs] when access disappears.
 */
internal class ScreenGrantPoller(
    private val id: String,
    private val screens: PcScreenStore,
    private val notices: ScreenNoticeStore,
    private val host: ScreenGrantPollerHost,
    private val accessGraceMs: Long = PcScreenSession.ACCESS_GRACE_MS,
    private val firstReadPauseMs: Long = PcScreenSession.FIRST_READ_PAUSE_MS,
    private val longestReadPauseMs: Long = PcScreenSession.LONGEST_READ_PAUSE_MS,
) {
    private data class PollerState(
        val access: ScreenAccess? = null,
        val lastEpoch: Long? = null,
    )

    private val state = AtomicReference(PollerState())

    val currentAccess: ScreenAccess? get() = state.get().access
    val currentGrant: ScreenGrant get() = state.get().access?.grant ?: ScreenGrant.NotAsked
    val lastEpoch: Long? get() = state.get().lastEpoch

    fun noteAdoptedEpoch(epoch: Long): ScreenAccess? = state.updateAndGet { it.copy(lastEpoch = epoch) }.access

    // Runs until the next change of access cancels it. A session that goes away for a moment (a
    // rekey, a reconnect) does not end the PC's stream, so neither does it end the viewer at once.
    suspend fun follow(now: ScreenAccess?) {
        state.updateAndGet { it.copy(access = now) }
        when {
            now == null -> {
                delay(accessGraceMs)
                host.releaseViewer()
                screens.clearConnection(id)
            }
            now.grant.granted -> readOnEveryNotice(now)
            else -> {
                host.releaseViewer()
                screens.update(id, now.grant) { PcScreen(now.grant) }
            }
        }
    }

    private suspend fun readOnEveryNotice(now: ScreenAccess) {
        screens.update(id, now.grant) { it.copy(grant = now.grant) }
        readUntilAnswered()
        noticesFor(now.handle).collect(::readIfNews)
    }

    private suspend fun readIfNews(notice: ScreenNotice) {
        if (notice.epoch != state.get().lastEpoch) readUntilAnswered()
    }

    private fun noticesFor(handle: Int): Flow<ScreenNotice> =
        notices.state
            .mapNotNull { it[handle] }
            .distinctUntilChanged()

    // Whatever kept the state from being read, a grant that stays as it is brings no news of its own.
    // Exits immediately on terminal 401 (credentials rejected) or 403 SCREEN_NOT_GRANTED.
    private suspend fun readUntilAnswered() {
        var pause = firstReadPauseMs
        while (!host.readSettlingTerminal()) {
            delay(pause)
            pause = minOf(pause * 2, longestReadPauseMs)
        }
    }
}

internal fun isTerminalReadAnswer(answer: ScreenAnswer<ScreenState>): Boolean =
    answer is ScreenAnswer.Ok ||
        answer === ScreenAnswer.NotGranted ||
        (answer is ScreenAnswer.Refused && answer.status == HttpURLConnection.HTTP_UNAUTHORIZED)
