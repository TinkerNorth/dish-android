// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.runtime.STREAMING_BUTTON_ACTIONS
import com.tinkernorth.dish.runtime.ServiceAnswer
import com.tinkernorth.dish.runtime.StreamingCommand
import com.tinkernorth.dish.runtime.serviceAnswerFor
import com.tinkernorth.dish.runtime.streamingCommandFor
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamingActionsTest {
    @Test
    fun `the buttons' receiver hears every action the service hands to the buttons`() {
        val handedToTheButtons =
            StreamingCommand.entries.filterTo(mutableSetOf()) { serviceAnswerFor(it) == ServiceAnswer.HAND_TO_THE_BUTTONS }
        val heard = STREAMING_BUTTON_ACTIONS.mapTo(mutableSetOf(), ::streamingCommandFor)

        assertEquals(handedToTheButtons, heard)
    }
}
