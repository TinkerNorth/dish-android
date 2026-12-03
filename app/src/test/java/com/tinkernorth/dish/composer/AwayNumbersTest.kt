// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.source.connection.HeartbeatCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AwayNumbersTest {
    private fun away(
        atMs: Long,
        heartbeats: Map<String, HeartbeatCount> = emptyMap(),
        isLinkDown: Boolean = false,
    ) = AwayMoment(isAway = true, isLinkDown = isLinkDown, heartbeats = heartbeats, atMs = atMs)

    private fun back(
        atMs: Long,
        heartbeats: Map<String, HeartbeatCount> = emptyMap(),
    ) = AwayMoment(isAway = false, isLinkDown = false, heartbeats = heartbeats, atMs = atMs)

    private fun pc(
        sent: Long,
        answered: Long,
        session: Int = SESSION,
    ) = mapOf(PC to HeartbeatCount(session, sent, answered))

    private fun told(vararg moments: AwayMoment): AwayNumbers? = moments.fold(AwayWatch(), ::awayWatchAfter).ended

    @Test
    fun `nothing is told before Dish has been away`() {
        assertNull(told(back(atMs = 0)))
    }

    @Test
    fun `nothing is told while Dish is still away`() {
        assertNull(told(away(atMs = 0), away(atMs = TEN_MINUTES)))
    }

    @Test
    fun `coming back tells the minutes away, rounded down`() {
        val numbers = told(away(atMs = START), back(atMs = START + TEN_MINUTES + HALF_A_MINUTE))

        assertEquals(10, numbers?.minutes)
    }

    @Test
    fun `a trip shorter than a minute is not worth telling`() {
        assertNull(told(away(atMs = START), back(atMs = START + HALF_A_MINUTE)))
    }

    @Test
    fun `a trip of exactly a minute is told`() {
        assertEquals(1, told(away(atMs = START), back(atMs = START + AWAY_WORTH_TELLING_MS))?.minutes)
    }

    @Test
    fun `the checks counted are those sent and answered while away, not before`() {
        val numbers =
            told(
                away(atMs = START, heartbeats = pc(sent = 100, answered = 99)),
                away(atMs = START + HALF_A_MINUTE, heartbeats = pc(sent = 115, answered = 114)),
                back(atMs = START + TEN_MINUTES, heartbeats = pc(sent = 400, answered = 396)),
            )

        assertEquals(300L, numbers?.checksSent)
        assertEquals(297L, numbers?.checksAnswered)
    }

    @Test
    fun `a session that reopened while away is counted from its own start`() {
        val numbers =
            told(
                away(atMs = START, heartbeats = pc(sent = 100, answered = 100)),
                away(atMs = START + HALF_A_MINUTE, heartbeats = pc(sent = 110, answered = 108)),
                back(atMs = START + TEN_MINUTES, heartbeats = pc(sent = 250, answered = 249, session = REOPENED)),
            )

        assertEquals(260L, numbers?.checksSent)
        assertEquals(257L, numbers?.checksAnswered)
    }

    @Test
    fun `a link whose session is gone at a look keeps what was counted and adds nothing`() {
        val numbers =
            told(
                away(atMs = START, heartbeats = pc(sent = 100, answered = 100)),
                away(atMs = START + HALF_A_MINUTE, heartbeats = pc(sent = 110, answered = 110)),
                away(atMs = START + 2 * HALF_A_MINUTE, isLinkDown = true),
                back(atMs = START + TEN_MINUTES),
            )

        assertEquals(10L, numbers?.checksSent)
        assertEquals(10L, numbers?.checksAnswered)
    }

    @Test
    fun `a link first seen while away is no evidence of what it sent before`() {
        val numbers =
            told(
                away(atMs = START),
                away(atMs = START + HALF_A_MINUTE, heartbeats = pc(sent = 500, answered = 500)),
                back(atMs = START + TEN_MINUTES, heartbeats = pc(sent = 520, answered = 519)),
            )

        assertEquals(20L, numbers?.checksSent)
        assertEquals(19L, numbers?.checksAnswered)
    }

    @Test
    fun `two links are counted together`() {
        val numbers =
            told(
                away(atMs = START, heartbeats = pc(sent = 10, answered = 10) + mapOf(DEN to HeartbeatCount(OTHER_SESSION, 50, 50))),
                back(
                    atMs = START + TEN_MINUTES,
                    heartbeats =
                        pc(sent = 40, answered = 39) + mapOf(DEN to HeartbeatCount(OTHER_SESSION, 90, 85)),
                ),
            )

        assertEquals(70L, numbers?.checksSent)
        assertEquals(64L, numbers?.checksAnswered)
    }

    @Test
    fun `an answer to a check sent before leaving never makes more answers than checks`() {
        val numbers =
            told(
                away(atMs = START, heartbeats = pc(sent = 100, answered = 99)),
                back(atMs = START + TEN_MINUTES, heartbeats = pc(sent = 400, answered = 400)),
            )

        assertEquals(300L, numbers?.checksSent)
        assertEquals(300L, numbers?.checksAnswered)
    }

    @Test
    fun `a link that went down and came back is one drop`() {
        val numbers =
            told(
                away(atMs = START),
                away(atMs = START + HALF_A_MINUTE, isLinkDown = true),
                away(atMs = START + 2 * HALF_A_MINUTE, isLinkDown = true),
                away(atMs = START + 3 * HALF_A_MINUTE),
                back(atMs = START + TEN_MINUTES),
            )

        assertEquals(1, numbers?.drops)
    }

    @Test
    fun `each time the link goes down is a drop of its own`() {
        val numbers =
            told(
                away(atMs = START),
                away(atMs = START + HALF_A_MINUTE, isLinkDown = true),
                away(atMs = START + 2 * HALF_A_MINUTE),
                away(atMs = START + 3 * HALF_A_MINUTE, isLinkDown = true),
                back(atMs = START + TEN_MINUTES),
            )

        assertEquals(2, numbers?.drops)
    }

    @Test
    fun `a link that stayed up dropped no times`() {
        assertEquals(0, told(away(atMs = START), back(atMs = START + TEN_MINUTES))?.drops)
    }

    @Test
    fun `what was told once is not told again, and the next trip starts from nothing`() {
        val afterTheFirst =
            listOf(
                away(atMs = START, heartbeats = pc(sent = 0, answered = 0)),
                back(atMs = START + TEN_MINUTES, heartbeats = pc(sent = 300, answered = 300)),
            ).fold(AwayWatch(), ::awayWatchAfter)
        val stillBack = awayWatchAfter(afterTheFirst, back(atMs = START + TEN_MINUTES + 1))
        val second =
            listOf(
                away(atMs = START + 2 * TEN_MINUTES, heartbeats = pc(sent = 900, answered = 900)),
                back(atMs = START + 2 * TEN_MINUTES + 2 * AWAY_WORTH_TELLING_MS, heartbeats = pc(sent = 960, answered = 960)),
            ).fold(stillBack, ::awayWatchAfter)

        assertNull(stillBack.ended)
        assertEquals(AwayNumbers(minutes = 2, checksSent = 60, checksAnswered = 60, drops = 0), second.ended)
    }

    private companion object {
        const val PC = "sat:pc"
        const val DEN = "sat:den"
        const val SESSION = 1
        const val REOPENED = 2
        const val OTHER_SESSION = 7
        const val START = 5_000_000L
        const val HALF_A_MINUTE = 30_000L
        const val TEN_MINUTES = 600_000L
    }
}
