// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.core.model.StreamHdrProfile
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.source.store.PlayTelemetryHudMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaySurfaceLifecycleTest {
    @Test
    fun userLeaveHintThenStopStopsViewerAndClosesSurface() {
        val tracker = PlaySurfaceLifecycleTracker()
        assertFalse(tracker.onStart())
        tracker.onResume()

        tracker.onUserLeaveHint(inPictureInPictureMode = false)
        assertTrue(tracker.userLeavingHint)

        val action = tracker.onStop(isFinishing = false, isChangingConfigurations = false)
        assertEquals(PlaySurfaceStopAction.STOP_VIEWER_AND_CLOSE, action)
        assertFalse(tracker.needsTransientRestoreOnStart)
    }

    @Test
    fun transientStopWithoutUserLeaveHintPreservesViewerAndRestoresSurfaceAndDisplayModeOnStart() {
        val tracker = PlaySurfaceLifecycleTracker()
        assertFalse(tracker.onStart())
        tracker.onResume()

        val action = tracker.onStop(isFinishing = false, isChangingConfigurations = false)
        assertEquals(PlaySurfaceStopAction.DETACH_SURFACE_TRANSIENT, action)
        assertTrue(tracker.needsTransientRestoreOnStart)

        assertTrue(tracker.onStart())
        assertFalse(tracker.needsTransientRestoreOnStart)

        val video =
            StreamVideo(
                codec = VideoCodec.HEVC,
                width = 3840,
                height = 2160,
                fps = 60,
                hdr = StreamHdrProfile.HDR10,
            )
        val plan =
            planMediaRestoreAfterTransientStop(
                surfaceClosed = false,
                hasConnection = true,
                currentlyAttached = false,
                holderSurfaceValid = true,
                currentVideo = video,
            )

        assertTrue(plan.attachHolderSurface)
        assertEquals(video, plan.videoToRestore)
    }

    @Test
    fun canceledLeaveGestureClearedOnResumeDoesNotCauseLaterTransientPauseToStopViewer() {
        val tracker = PlaySurfaceLifecycleTracker()
        tracker.onStart()
        tracker.onResume()

        // User starts home/recents gesture (onUserLeaveHint), then cancels and returns to onResume.
        tracker.onUserLeaveHint(inPictureInPictureMode = false)
        assertTrue(tracker.userLeavingHint)
        tracker.onResume()
        assertFalse(tracker.userLeavingHint)

        // Later system permission dialog triggers onStop without onUserLeaveHint -> stays alive.
        val action = tracker.onStop(isFinishing = false, isChangingConfigurations = false)
        assertEquals(PlaySurfaceStopAction.DETACH_SURFACE_TRANSIENT, action)
        assertTrue(tracker.onStart())
    }

    @Test
    fun configChangeAndPipKeepViewerOrFollowDedicatedPipFlow() {
        val tracker = PlaySurfaceLifecycleTracker()
        tracker.onStart()
        tracker.onUserLeaveHint(inPictureInPictureMode = true)
        assertFalse(tracker.userLeavingHint)

        assertEquals(
            PlaySurfaceStopAction.KEEP_ALIVE_CONFIG_CHANGE,
            tracker.onStop(isFinishing = false, isChangingConfigurations = true),
        )
        assertFalse(tracker.needsTransientRestoreOnStart)

        assertEquals(
            PlaySurfaceStopAction.STOP_VIEWER_AND_CLOSE,
            tracker.onStop(isFinishing = true, isChangingConfigurations = false),
        )
    }

    @Test
    fun restorePlanSkipsAttachWhenAlreadyAttachedOrSurfaceDestroyedAndSkipsAllWhenClosed() {
        val video = StreamVideo(codec = VideoCodec.HEVC, width = 1920, height = 1080, fps = 120, hdr = StreamHdrProfile.SDR)

        // Surface destroyed across pause: do not attach invalid surface, still restore display mode.
        val destroyedPlan =
            planMediaRestoreAfterTransientStop(
                surfaceClosed = false,
                hasConnection = true,
                currentlyAttached = false,
                holderSurfaceValid = false,
                currentVideo = video,
            )
        assertFalse(destroyedPlan.attachHolderSurface)
        assertEquals(video, destroyedPlan.videoToRestore)

        // Surface already re-attached by surfaceCreated: do not re-attach, still restore display mode.
        val attachedPlan =
            planMediaRestoreAfterTransientStop(
                surfaceClosed = false,
                hasConnection = true,
                currentlyAttached = true,
                holderSurfaceValid = true,
                currentVideo = video,
            )
        assertFalse(attachedPlan.attachHolderSurface)
        assertEquals(video, attachedPlan.videoToRestore)

        // Surface closed (viewer already stopped): no-op.
        val closedPlan =
            planMediaRestoreAfterTransientStop(
                surfaceClosed = true,
                hasConnection = true,
                currentlyAttached = false,
                holderSurfaceValid = true,
                currentVideo = video,
            )
        assertFalse(closedPlan.attachHolderSurface)
        assertNull(closedPlan.videoToRestore)
    }

    @Test
    fun playPillDefaultActionsAreSafeBeforeMediaAndInputBridgeBind() {
        val defaults = PlayPillActions()
        defaults.onLeaveStream()
        defaults.onMuteSound()
        defaults.onRestoreSound()
        defaults.onOverlayDismissed()
        defaults.onCloseAppConfirmed(
            ScreenApp(id = "steam", kind = ScreenAppKind.STEAM_BIG_PICTURE, name = "Steam", running = true),
            false,
        )
        assertEquals(PlayTelemetryHudMode.OFF, defaults.onCycleTelemetry())
        assertEquals(SessionMode.GAME, defaults.onToggleSessionMode())
    }
}
