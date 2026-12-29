// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.PanelHdrFormat
import com.tinkernorth.dish.core.model.ProbedDisplayMode
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.hotpath.overlay.DisplayModeInfo
import com.tinkernorth.dish.hotpath.overlay.preferredDisplayModeIdForFps
import com.tinkernorth.dish.ui.main.LiveFormatTransitionGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayProbeAndModeSwitchingTest {
    @Test
    fun `bestDisplayPanelOf discovers true native 4K 120 Hz HDR10 mode even when Android TV UI runs at 1080p60`() {
        val modes =
            listOf(
                ProbedDisplayMode(modeId = 1, width = 1920, height = 1080, refreshHz = 60f, hdrFormats = emptySet()),
                ProbedDisplayMode(modeId = 2, width = 3840, height = 2160, refreshHz = 60f, hdrFormats = setOf(PanelHdrFormat.HDR10)),
                ProbedDisplayMode(
                    modeId = 3,
                    width = 3840,
                    height = 2160,
                    refreshHz = 120f,
                    hdrFormats = setOf(PanelHdrFormat.HDR10, PanelHdrFormat.DOLBY_VISION),
                ),
            )
        val panel =
            bestDisplayPanelOf(
                modes = modes,
                fallbackMode = modes.first(),
                displayHdrFormats = setOf(PanelHdrFormat.HDR10),
                isHdrDisplay = true,
                desiredMaxLuminance = 1000f,
                sdkInt = 34,
            )
        assertEquals(3840, panel.width)
        assertEquals(2160, panel.height)
        assertEquals(120, panel.refreshHz)
        assertTrue(panel.hdr10)
        assertEquals(1000, panel.maxLuminanceNits)
        assertEquals(setOf(60, 120), panel.supportedRefreshRatesHz)
        assertEquals("3840\u00D72160 \u00B7 120 Hz \u00B7 HDR10", formatPanelAutoSummary(panel, "HDR10", "SDR"))
    }

    @Test
    fun `bestDisplayPanelOf preserves high refresh rates up to 240 Hz without clamping at 120 Hz`() {
        val modes =
            listOf(
                ProbedDisplayMode(modeId = 1, width = 2560, height = 1440, refreshHz = 60f),
                ProbedDisplayMode(modeId = 2, width = 2560, height = 1440, refreshHz = 144f),
                ProbedDisplayMode(modeId = 3, width = 2560, height = 1440, refreshHz = 240f, hdrFormats = setOf(PanelHdrFormat.HDR10)),
            )
        val panel =
            bestDisplayPanelOf(
                modes = modes,
                fallbackMode = modes.first(),
                displayHdrFormats = emptySet(),
                isHdrDisplay = true,
                desiredMaxLuminance = 600f,
                sdkInt = 34,
            )
        assertEquals(2560, panel.width)
        assertEquals(1440, panel.height)
        assertEquals(240, panel.refreshHz)
        assertTrue(panel.hdr10)
    }

    @Test
    fun `preferredDisplayModeIdForFps switches across resolution and HDR modes cleanly and reverts to SDR`() {
        val mode1080p60 = DisplayModeInfo(modeId = 1, width = 1920, height = 1080, refreshRate = 60f, hdr10 = false)
        val mode4k60Hdr = DisplayModeInfo(modeId = 3, width = 3840, height = 2160, refreshRate = 60f, hdr10 = true)
        val mode4k60Sdr = DisplayModeInfo(modeId = 2, width = 3840, height = 2160, refreshRate = 60f, hdr10 = false)
        val mode4k120Hdr = DisplayModeInfo(modeId = 4, width = 3840, height = 2160, refreshRate = 120f, hdr10 = true)
        val modes = listOf(mode1080p60, mode4k60Hdr, mode4k60Sdr, mode4k120Hdr)
        // TV running at 1080p60 UI mode switches to 4K 120 Hz HDR10 mode.
        assertEquals(
            4,
            preferredDisplayModeIdForFps(
                modes = modes,
                current = mode1080p60,
                targetFps = 120,
                targetWidth = 3840,
                targetHeight = 2160,
                preferHdr10 = true,
            ),
        )
        // Switching stream back to 4K 60 Hz SDR selects non-HDR mode 2 even when HDR mode 3 appears earlier.
        assertEquals(
            2,
            preferredDisplayModeIdForFps(
                modes = modes,
                current = mode4k120Hdr,
                targetFps = 60,
                targetWidth = 3840,
                targetHeight = 2160,
                preferHdr10 = false,
            ),
        )
    }

    @Test
    fun `preferredDisplayModeIdForFps prefers exact 60_00 Hz over 59_94 Hz and avoids 4K to 1080p HDMI downgrade`() {
        val mode4k5994 = DisplayModeInfo(modeId = 162, width = 3840, height = 2160, refreshRate = 59.94006f, hdr10 = false)
        val mode4k6000 = DisplayModeInfo(modeId = 161, width = 3840, height = 2160, refreshRate = 60.000004f, hdr10 = false)
        val mode1080p60 = DisplayModeInfo(modeId = 160, width = 1920, height = 1080, refreshRate = 60.000004f, hdr10 = false)
        val mode1080p120 = DisplayModeInfo(modeId = 148, width = 1920, height = 1080, refreshRate = 120f, hdr10 = false)
        val modes = listOf(mode4k5994, mode4k6000, mode1080p60, mode1080p120)

        // Shield TV at default 59.94 Hz streaming 4K60 switches cleanly ONCE to exact 60.00 Hz (LIVE-AND-4).
        assertEquals(
            161,
            preferredDisplayModeIdForFps(
                modes = modes,
                current = mode4k5994,
                targetFps = 60,
                targetWidth = 3840,
                targetHeight = 2160,
                preferHdr10 = false,
                currentPreferredModeId = 0,
            ),
        )

        // Once on exact 60.00 Hz mode 161, re-evaluating retains preferredDisplayModeId = 161 (zero oscillation).
        assertEquals(
            161,
            preferredDisplayModeIdForFps(
                modes = modes,
                current = mode4k6000,
                targetFps = 60,
                targetWidth = 3840,
                targetHeight = 2160,
                preferHdr10 = false,
                currentPreferredModeId = 161,
            ),
        )

        // Streaming 1080p60 on a 4K60 TV MUST stay at 4K (mode 161) and NEVER downgrade to 1080p (mode 160) (RES-9).
        assertEquals(
            161,
            preferredDisplayModeIdForFps(
                modes = modes,
                current = mode4k5994,
                targetFps = 60,
                targetWidth = 1920,
                targetHeight = 1080,
                preferHdr10 = false,
                currentPreferredModeId = 0,
            ),
        )

        // Streaming 1080p120 on a 4K60/1080p120 TV MAY switch to 1080p120 (mode 148) because 120 > 60.
        assertEquals(
            148,
            preferredDisplayModeIdForFps(
                modes = modes,
                current = mode4k6000,
                targetFps = 120,
                targetWidth = 1920,
                targetHeight = 1080,
                preferHdr10 = false,
                currentPreferredModeId = 161,
            ),
        )
    }

    @Test
    fun `LiveFormatTransitionGuard suppresses stale 500 ms poll format until onFormat converges or grace elapses`() {
        val guard = LiveFormatTransitionGuard(graceWindowMs = 2_500L)
        guard.beginTransition(expectedWidth = 3840, expectedHeight = 2160, expectedHdr10 = true, nowMs = 1_000L)

        // Stale pre-transition 1080p SDR decoder status is suppressed at +500 ms.
        val staleStatus =
            ViewerStatus(
                phase = ViewerPhase.STREAMING,
                hdr10Active = false,
                outputWidth = 1920,
                outputHeight = 1080,
            )
        assertTrue(guard.shouldSuppressStaleDecoderFormat(staleStatus, nowMs = 1_500L))
        assertTrue(guard.isPending)

        // Once decoder emits matching 4K HDR10 onFormat, guard clears immediately.
        val convergedStatus =
            ViewerStatus(
                phase = ViewerPhase.STREAMING,
                hdr10Active = true,
                outputWidth = 3840,
                outputHeight = 2160,
            )
        assertFalse(guard.shouldSuppressStaleDecoderFormat(convergedStatus, nowMs = 1_700L))
        assertFalse(guard.isPending)

        // If host falls back and never emits the requested format, guard expires cleanly after graceWindowMs.
        guard.beginTransition(expectedWidth = 3840, expectedHeight = 2160, expectedHdr10 = true, nowMs = 5_000L)
        assertTrue(guard.shouldSuppressStaleDecoderFormat(staleStatus, nowMs = 7_000L))
        assertFalse(guard.shouldSuppressStaleDecoderFormat(staleStatus, nowMs = 7_500L))
        assertFalse(guard.isPending)
    }
}
