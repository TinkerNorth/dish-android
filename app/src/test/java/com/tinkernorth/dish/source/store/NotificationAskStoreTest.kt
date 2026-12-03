// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.repository.mapBackedPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationAskStoreTest {
    @Test
    fun `a fresh install has asked nothing`() {
        val (ctx, _) = mapBackedPrefs()

        assertEquals(NotificationAsks(), NotificationAskStore(ctx).state.value)
    }

    @Test
    fun `showing Android's prompt is remembered`() {
        val (ctx, backing) = mapBackedPrefs()
        val store = NotificationAskStore(ctx)

        store.notePromptShown()

        assertTrue(store.state.value.promptShown)
        assertEquals(true, backing[PROMPT_KEY])
    }

    @Test
    fun `an answer to the offer is remembered`() {
        val (ctx, backing) = mapBackedPrefs()
        val store = NotificationAskStore(ctx)

        store.noteOfferAnswered()

        assertTrue(store.state.value.offerAnswered)
        assertEquals(true, backing[OFFER_KEY])
    }

    @Test
    fun `the store hydrates what it remembered`() {
        val (ctx, _) = mapBackedPrefs(mutableMapOf(PROMPT_KEY to true, OFFER_KEY to true))

        assertEquals(NotificationAsks(promptShown = true, offerAnswered = true), NotificationAskStore(ctx).state.value)
    }

    @Test
    fun `it keeps to a file of its own, the one backups leave out`() {
        val (ctx, _) = mapBackedPrefs()

        NotificationAskStore(ctx).notePromptShown()

        verifyOnlyPrefsFile(ctx, NOTIFICATION_ASKS_FILE)
    }

    private companion object {
        const val PROMPT_KEY = "prompt_shown"
        const val OFFER_KEY = "offer_answered"
    }
}
