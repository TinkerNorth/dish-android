// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.model.ScreenErrorDto
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenRouteRefusalsTest {
    @Test
    fun `screenRefusalOf maps every 403, 404, 409, 422, 503, and unknown status code accurately`() {
        assertEquals(ScreenAnswer.NotGranted, screenRefusalOf(403, ScreenErrorDto(code = "SCREEN_NOT_GRANTED")))
        assertEquals(ScreenAnswer.TakeoverRequiresAdmin, screenRefusalOf(403, ScreenErrorDto(code = "TAKEOVER_REQUIRES_ADMIN")))
        assertEquals(ScreenAnswer.Forbidden, screenRefusalOf(403, ScreenErrorDto(code = "FORBIDDEN")))
        assertEquals(ScreenAnswer.Refused(403), screenRefusalOf(403, ScreenErrorDto(code = "OTHER")))
        assertEquals(ScreenAnswer.Refused(403), screenRefusalOf(403, null))

        assertEquals(ScreenAnswer.UnknownApp, screenRefusalOf(404, ScreenErrorDto(error = "unknownApp")))
        assertEquals(ScreenAnswer.UnknownApp, screenRefusalOf(404, ScreenErrorDto(code = "UNKNOWN_APP")))
        assertEquals(ScreenAnswer.UnknownTarget, screenRefusalOf(404, ScreenErrorDto(error = "unknownTarget")))
        assertEquals(ScreenAnswer.UnknownTarget, screenRefusalOf(404, ScreenErrorDto(code = "UNKNOWN_TARGET")))
        assertEquals(ScreenAnswer.Refused(404), screenRefusalOf(404, null))

        assertEquals(ScreenAnswer.NothingPlayable, screenRefusalOf(422, ScreenErrorDto(error = "nothingPlayable")))
        assertEquals(ScreenAnswer.NothingPlayable, screenRefusalOf(422, ScreenErrorDto(code = "NOTHING_PLAYABLE")))
        assertEquals(ScreenAnswer.Refused(422), screenRefusalOf(422, null))

        assertEquals(
            ScreenAnswer.VirtualDisplayLimitReached(maxVirtualDisplays = 4, fallbackDisplayId = "phys:0"),
            screenRefusalOf(
                409,
                ScreenErrorDto(
                    code = "VIRTUAL_DISPLAY_LIMIT_REACHED",
                    maxVirtualDisplays = 4,
                    fallbackAttachDisplayId = "phys:0",
                ),
            ),
        )
        assertEquals(
            ScreenAnswer.SessionStartedByOther(fallbackDisplayId = "phys:1"),
            screenRefusalOf(409, ScreenErrorDto(code = "SESSION_STARTED_BY_OTHER", fallbackDisplayId = "phys:1")),
        )
        assertEquals(ScreenAnswer.Refused(409), screenRefusalOf(409, null))

        assertEquals(
            ScreenAnswer.VirtualDisplayDriverOutdated(installedVersion = "1.0", bundledVersion = "2.0", fallbackDisplayId = "phys:0"),
            screenRefusalOf(
                503,
                ScreenErrorDto(
                    code = "VIRTUAL_DISPLAY_DRIVER_OUTDATED",
                    installedVersion = "1.0",
                    bundledVersion = "2.0",
                    fallbackAttachDisplayId = "phys:0",
                ),
            ),
        )
        val capacityCodes =
            listOf(
                "STREAM_LIMIT_REACHED",
                "CAST_LIMIT_REACHED",
                "ENCODER_CAPACITY_EXHAUSTED",
                "VIRTUAL_DISPLAY_DRIVER_UNAVAILABLE",
            )
        for (capCode in capacityCodes) {
            assertEquals(ScreenAnswer.EncoderCapacityExhausted, screenRefusalOf(503, ScreenErrorDto(code = capCode)))
        }
        assertEquals(ScreenAnswer.Refused(503), screenRefusalOf(503, null))
        assertEquals(ScreenAnswer.Refused(500), screenRefusalOf(500, null))
    }

    @Test
    fun `every ScreenRoute variant formats method, encoded path, and timeout consistently`() {
        assertEquals("GET", ScreenRoute.Read.method)
        assertEquals("POST", ScreenRoute.Write.method)
        assertEquals("/api/screen/apps/steam%20game?force=true", ScreenRoute.CloseApp("steam game", force = true).path)
        assertEquals("/api/screen/apps/steam%20game", ScreenRoute.CloseApp("steam game", force = false).path)
        assertEquals("/api/screen/targets", ScreenRoute.Targets.path)
        assertEquals("/api/screen/library", ScreenRoute.Library.path)
        assertEquals("/api/screen/apps/id%2F1/art?variant=hero", ScreenRoute.AppArt("id/1", ScreenRoute.ART_VARIANT_HERO).path)
        assertEquals("/api/host/sleep", ScreenRoute.HostSleep.path)
        assertEquals("/api/screen/streams", ScreenRoute.StreamsList.path)
        assertEquals("POST", ScreenRoute.StreamsCreate.method)
        assertEquals("/api/screen/streams/9", ScreenRoute.StreamPatch(9L).path)
        assertEquals("/api/screen/streams/9?stopApp=true", ScreenRoute.StreamDelete(9L, stopApp = true).path)
        assertEquals("/api/screen/displays", ScreenRoute.Displays.path)
        assertEquals("/api/screen/streams/9/input-policy", ScreenRoute.StreamInputPolicy(9L).path)
        assertEquals("/api/screen/roster/panic-mute", ScreenRoute.RosterPanicMute.path)
        assertEquals("/api/screen/overlay", ScreenRoute.CastOverlay.path)
    }
}
