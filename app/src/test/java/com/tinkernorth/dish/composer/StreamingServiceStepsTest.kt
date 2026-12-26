// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamingServiceStepsTest {
    @Test
    fun `every plain start intent is answered with a promotion`() {
        assertEquals(ServiceAnswer.PROMOTE, serviceAnswerFor(StreamingCommand.REASSERT))
    }

    @Test
    fun `an unknown or missing action still promotes`() {
        for (action in listOf(null, "", "com.tinkernorth.dish.action.SOMETHING_ELSE")) {
            assertEquals(action.toString(), ServiceAnswer.PROMOTE, serviceAnswerFor(streamingCommandFor(action)))
        }
    }

    // An older build's notification still sends its buttons to the service: they get the same answer
    // as the buttons' broadcasts, and none of them is taken for the controller's start.
    @Test
    fun `a button's action is handed to the buttons, not taken for a start`() {
        for (command in listOf(
            StreamingCommand.STOP_ALL,
            StreamingCommand.TOGGLE_MIC,
            StreamingCommand.NOTE_DISMISSAL,
            StreamingCommand.TOGGLE_SOUND_PLAY_PAUSE,
            StreamingCommand.STOP_SOUND,
            StreamingCommand.DISMISS_PAUSED_SOUND,
        )) {
            assertEquals(command.name, ServiceAnswer.HAND_TO_THE_BUTTONS, serviceAnswerFor(command))
        }
    }

    @Test
    fun `each button's action reads as its own command`() {
        assertEquals(StreamingCommand.STOP_ALL, streamingCommandFor(StreamingService.ACTION_STOP_ALL))
        assertEquals(StreamingCommand.TOGGLE_MIC, streamingCommandFor(StreamingService.ACTION_TOGGLE_MIC))
        assertEquals(StreamingCommand.NOTE_DISMISSAL, streamingCommandFor(StreamingService.ACTION_NOTICE_DISMISSED))
        assertEquals(StreamingCommand.TOGGLE_SOUND_PLAY_PAUSE, streamingCommandFor(StreamingService.ACTION_TOGGLE_SOUND_PLAY_PAUSE))
        assertEquals(StreamingCommand.STOP_SOUND, streamingCommandFor(StreamingService.ACTION_STOP_SOUND))
        assertEquals(StreamingCommand.DISMISS_PAUSED_SOUND, streamingCommandFor(StreamingService.ACTION_DISMISS_PAUSED_SOUND))
    }
}
