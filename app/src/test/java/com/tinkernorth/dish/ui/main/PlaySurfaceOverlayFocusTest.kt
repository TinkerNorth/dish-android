// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.composer.PlayOverlayAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaySurfaceOverlayFocusTest {
    private val tvActions =
        listOf(
            PlayOverlayAction.RESUME,
            PlayOverlayAction.LEAVE_STREAM,
            PlayOverlayAction.CLOSE_APP,
            PlayOverlayAction.MOVE_SCREEN,
            PlayOverlayAction.TELEMETRY,
            PlayOverlayAction.SOUND,
            PlayOverlayAction.QUALITY,
            PlayOverlayAction.MODE,
        )

    @Test
    fun openingOverlayWithRestoreFocusExplicitlyTargetsLeaveStream() {
        val target =
            resolveTvOverlayFocusTarget(
                visibleActions = tvActions,
                defaultFocus = PlayOverlayAction.LEAVE_STREAM,
                currentFocus = null,
                resetFocus = false,
                restoreFocus = PlayOverlayAction.LEAVE_STREAM,
            )
        assertEquals(PlayOverlayAction.LEAVE_STREAM, target)
    }

    @Test
    fun returningFromSubSheetRestoresCallerActionAndFallsBackWhenActionDisappeared() {
        val restored =
            resolveTvOverlayFocusTarget(
                visibleActions = tvActions,
                defaultFocus = PlayOverlayAction.LEAVE_STREAM,
                currentFocus = PlayOverlayAction.LEAVE_STREAM,
                resetFocus = false,
                restoreFocus = PlayOverlayAction.TELEMETRY,
            )
        assertEquals(PlayOverlayAction.TELEMETRY, restored)

        val desktopActions = tvActions.filter { it != PlayOverlayAction.CLOSE_APP }
        val fallback =
            resolveTvOverlayFocusTarget(
                visibleActions = desktopActions,
                defaultFocus = PlayOverlayAction.LEAVE_STREAM,
                currentFocus = PlayOverlayAction.CLOSE_APP,
                resetFocus = false,
                restoreFocus = PlayOverlayAction.CLOSE_APP,
            )
        assertEquals(PlayOverlayAction.LEAVE_STREAM, fallback)
    }

    @Test
    fun liveRefreshWhileOverlayOpenPreservesMovedDpadFocusAndRecoversRemovedAction() {
        val unchanged =
            resolveTvOverlayFocusTarget(
                visibleActions = tvActions,
                defaultFocus = PlayOverlayAction.LEAVE_STREAM,
                currentFocus = PlayOverlayAction.TELEMETRY,
                resetFocus = false,
                restoreFocus = null,
            )
        assertNull(unchanged)

        val withoutClose = tvActions.filter { it != PlayOverlayAction.CLOSE_APP }
        val recovered =
            resolveTvOverlayFocusTarget(
                visibleActions = withoutClose,
                defaultFocus = PlayOverlayAction.LEAVE_STREAM,
                currentFocus = PlayOverlayAction.CLOSE_APP,
                resetFocus = false,
                restoreFocus = null,
            )
        assertEquals(PlayOverlayAction.LEAVE_STREAM, recovered)
    }
}
