// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.ScreenStream
import java.util.concurrent.atomic.AtomicReference

/**
 * Pure, lock-free ledger reconciling PC-reported stream endings against local viewer failures and
 * user acknowledgements so an already-read ending is never shown twice and a local failure survives
 * until superseded by a newer host epoch or a fresh viewer open.
 */
class ScreenEndLedger {
    private data class LedgerState(
        val ownEnd: EndedViewing? = null,
        val acknowledgedEpoch: Long? = null,
    )

    private val state = AtomicReference(LedgerState())

    /** Clears any local failure when a new stream opens cleanly. */
    fun clearOwnEnd() {
        state.updateAndGet { it.copy(ownEnd = null) }
    }

    /** Records a local viewer open/decode failure and returns the unread ending to display. */
    fun recordViewerFailure(
        stream: ScreenStream,
        appId: String?,
        epoch: Long,
    ): EndedViewing? {
        val what = if (stream.video != null) EndedPart.PICTURE else EndedPart.SOUND
        val ended = EndedViewing(EndReason.VIEWER_FAILED, what, appId, epoch)
        val snap = state.updateAndGet { it.copy(ownEnd = ended) }
        return unreadOf(ended, snap.acknowledgedEpoch)
    }

    /** Records a terminal stay-down ending (e.g. `ADMIN_STOPPED`) at `lastEpoch + 1`. */
    fun recordTerminalStayDown(
        reason: EndReason,
        stream: ScreenStream,
        appId: String?,
        lastEpoch: Long,
    ): EndedViewing? {
        val what = if (stream.video != null) EndedPart.PICTURE else EndedPart.SOUND
        val ended = EndedViewing(reason, what, appId, lastEpoch + 1L)
        val snap = state.updateAndGet { it.copy(ownEnd = ended) }
        return unreadOf(ended, snap.acknowledgedEpoch)
    }

    /** Resolves which ending (host-reported vs. local failure) should be visible right now. */
    fun visibleEndFor(hostReported: EndedViewing?): EndedViewing? {
        val snap = state.get()
        val chosen = newestEnd(hostReported, snap.ownEnd)
        return unreadOf(chosen, snap.acknowledgedEpoch)
    }

    /** Filters an ad-hoc fallback ending against [LedgerState.acknowledgedEpoch]. */
    fun visibleFallbackEnd(fallback: EndedViewing?): EndedViewing? = unreadOf(fallback, state.get().acknowledgedEpoch)

    /** Marks [ended] as acknowledged by the user and clears any local failure. */
    fun acknowledge(ended: EndedViewing?) {
        val target = ended ?: return
        state.updateAndGet { it.copy(ownEnd = null, acknowledgedEpoch = target.epoch) }
    }

    private fun newestEnd(
        hostReported: EndedViewing?,
        ownEnd: EndedViewing?,
    ): EndedViewing? {
        ownEnd ?: return hostReported
        return if (hostReported != null && hostReported.epoch > ownEnd.epoch) hostReported else ownEnd
    }

    private fun unreadOf(
        ended: EndedViewing?,
        acknowledgedEpoch: Long?,
    ): EndedViewing? = ended?.takeIf { it.epoch != acknowledgedEpoch }
}
