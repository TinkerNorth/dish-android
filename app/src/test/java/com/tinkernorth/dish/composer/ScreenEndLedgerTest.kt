// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenEndLedgerTest {
    private val pictureStream =
        ScreenStream(
            id = 10L,
            port = 9880,
            saltHex = "00".repeat(8),
            viewerTag = "tag-1",
            cipher = MediaCipher.CHACHA20_POLY1305,
            video = StreamVideo(VideoCodec.HEVC, 1920, 1080, 60),
            hasSound = true,
            reportEveryFrames = 1,
            maxFrameBytes = 1024 * 1024,
        )

    private val soundOnlyStream = pictureStream.copy(id = 11L, video = null)

    @Test
    fun `viewer failure records PICTURE vs SOUND part and survives until superseded or acknowledged`() {
        val ledger = ScreenEndLedger()

        val recorded = ledger.recordViewerFailure(pictureStream, appId = "steam", epoch = 5L)
        assertEquals(EndedViewing(EndReason.VIEWER_FAILED, EndedPart.PICTURE, "steam", 5L), recorded)
        assertEquals(recorded, ledger.visibleEndFor(hostReported = null))

        val olderHostEnd = EndedViewing(EndReason.CLOSED, EndedPart.PICTURE, "steam", 5L)
        assertEquals(recorded, ledger.visibleEndFor(olderHostEnd))

        val newerHostEnd = EndedViewing(EndReason.APP_EXITED, EndedPart.PICTURE, "steam", 6L)
        assertEquals(newerHostEnd, ledger.visibleEndFor(newerHostEnd))

        ledger.acknowledge(newerHostEnd)
        assertNull(ledger.visibleEndFor(newerHostEnd))
    }

    @Test
    fun `terminal stay-down advances epoch past lastEpoch and clearOwnEnd drops local failure`() {
        val ledger = ScreenEndLedger()

        val stayDown = ledger.recordTerminalStayDown(EndReason.ADMIN_STOPPED, soundOnlyStream, appId = null, lastEpoch = 12L)
        assertEquals(EndedViewing(EndReason.ADMIN_STOPPED, EndedPart.SOUND, null, 13L), stayDown)
        assertEquals(stayDown, ledger.visibleEndFor(hostReported = null))

        ledger.clearOwnEnd()
        assertNull(ledger.visibleEndFor(hostReported = null))
    }
}
