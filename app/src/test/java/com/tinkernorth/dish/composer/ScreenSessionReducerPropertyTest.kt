// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.ActiveStreamInfo
import com.tinkernorth.dish.core.model.DisplaySourceInfo
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.HostSoundStrategy
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.MultiStreamMeta
import com.tinkernorth.dish.core.model.RosterMemberInfo
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamCapacity
import com.tinkernorth.dish.core.model.StreamPatchResult
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.StreamsRoster
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.fakes.PropGen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenSessionReducerPropertyTest {
    @Test
    fun `reconcile, patch, and roster merge preserve credentials and occupancy invariants across 2000 steps`() {
        val rng = PropGen()
        var stream = initialTestStream()
        var state = initialTestScreenState()

        for (step in 0 until 2_000) {
            val op = rng.nextInt(5)
            rng.record("op=$op")
            val ctx = rng.failureContext(step)
            when (op) {
                0 -> stream = verifyPatchStep(stream, rng, ctx)
                1 -> state = verifyReconcileStep(state, stream, rng, ctx)
                2 -> state = verifyRosterMergeStep(state, rng, step, ctx)
                3 -> verifyEndReasonStep(rng, ctx)
                else -> verifyLandOnDeviceStep(rng, ctx)
            }
        }
    }
}

private fun initialTestStream(): ScreenStream =
    ScreenStream(
        id = 42L,
        port = 9880,
        saltHex = "aa".repeat(16),
        viewerTag = "bb".repeat(8),
        cipher = MediaCipher.AES_256_GCM,
        video = StreamVideo(VideoCodec.HEVC, 1920, 1080, 60),
        hasSound = true,
        audioChannels = 2,
        reportEveryFrames = 1,
        maxFrameBytes = 1024,
    )

private fun initialTestScreenState(): ScreenState =
    ScreenState(
        epoch = 1,
        video = ScreenPlace.Nowhere,
        audio = ScreenSound(on = ScreenPlace.Nowhere, route = SoundRoute.WITH_THE_PICTURE),
        multiStream = MultiStreamMeta(supported = true, capturedAudioChannels = 6),
        displays = listOf(DisplaySourceInfo("phys:0", "Primary", active = true, attachCount = 1)),
    )

private fun verifyPatchStep(
    stream: ScreenStream,
    rng: PropGen,
    ctx: String,
): ScreenStream {
    val newVideo =
        if (rng.nextBoolean()) {
            StreamVideo(rng.pick(VideoCodec.entries), 1280 + rng.nextInt(2560), 720 + rng.nextInt(1440), 60)
        } else {
            null
        }
    val patchCh = if (rng.nextBoolean()) 2 * (1 + rng.nextInt(4)) else 0
    val patch =
        StreamPatchResult(
            fastPath = 1 + rng.nextInt(3),
            streamId = if (rng.nextBoolean()) stream.id else 0L,
            video = newVideo,
            hasSound = rng.nextBoolean(),
            audioChannels = patchCh,
            capturedChannels = if (rng.nextBoolean()) 2 * (1 + rng.nextInt(4)) else null,
            soundStrategy = if (rng.nextBoolean()) rng.pick(HostSoundStrategy.entries) else null,
        )
    val next = applyPatchToV8Stream(stream, patch)
    assertEquals("$ctx id", stream.id, next.id)
    assertEquals("$ctx salt", stream.saltHex, next.saltHex)
    assertEquals("$ctx tag", stream.viewerTag, next.viewerTag)
    val expectedCh = if (patchCh > 0) patchCh else stream.audioChannels
    assertEquals("$ctx ch", expectedCh, next.audioChannels)
    if (newVideo != null) assertEquals("$ctx video", newVideo, next.video)
    return next
}

private fun verifyReconcileStep(
    state: ScreenState,
    stream: ScreenStream,
    rng: PropGen,
    ctx: String,
): ScreenState {
    val places = listOf(ScreenPlace.Nowhere, ScreenPlace.Here, ScreenPlace.AnotherDevice)
    val includeSelf = rng.nextBoolean()
    val polledTop = if (rng.nextBoolean()) stream.copy(capturedChannels = null) else null
    val polled =
        state.copy(
            epoch = state.epoch + 1,
            video = rng.pick(places),
            stream = polledTop,
            streams =
                if (includeSelf) {
                    listOf(
                        ActiveStreamInfo(
                            id = stream.id,
                            deviceId = "d1",
                            deviceName = "Phone",
                            displayId = "phys:0",
                            displayName = "Primary",
                            hasAudio = rng.nextBoolean(),
                            audioChannels = if (rng.nextBoolean()) 6 else 0,
                        ),
                    )
                } else {
                    emptyList()
                },
            roster =
                if (includeSelf) {
                    listOf(RosterMemberInfo(streamId = stream.id, deviceId = "d1", deviceName = "Phone"))
                } else {
                    emptyList()
                },
        )
    val activeArg = if (rng.nextBoolean()) stream else null
    val (reconciled, enriched) = reconcileV8ScreenStateCore(polled, activeArg)
    assertReconcileResult(polled, activeArg, polledTop, includeSelf, reconciled, enriched, ctx)
    return reconciled
}

private fun assertReconcileResult(
    polled: ScreenState,
    activeArg: ScreenStream?,
    polledTop: ScreenStream?,
    includeSelf: Boolean,
    reconciled: ScreenState,
    enriched: ScreenStream?,
    ctx: String,
) {
    when {
        activeArg == null -> {
            assertNull(ctx, enriched)
            assertEquals(ctx, polled, reconciled)
        }
        polledTop != null -> {
            assertNull(ctx, enriched)
            assertNotNull(ctx, reconciled.stream)
        }
        includeSelf -> {
            assertNotNull(ctx, enriched)
            assertTrue("$ctx isSelf", reconciled.streams.single().isSelf)
            assertTrue("$ctx roster isSelf", reconciled.roster.single().isSelf)
            if (enriched!!.video != null) assertEquals("$ctx video here", ScreenPlace.Here, reconciled.video)
        }
        else -> assertNull(ctx, enriched)
    }
}

private fun verifyRosterMergeStep(
    state: ScreenState,
    rng: PropGen,
    step: Int,
    ctx: String,
): ScreenState {
    val hasDisplays = rng.nextBoolean()
    val roster =
        StreamsRoster(
            meta = MultiStreamMeta(supported = rng.nextBoolean(), capturedAudioChannels = 2),
            capacity = StreamCapacity(),
            displays =
                if (hasDisplays) {
                    listOf(DisplaySourceInfo("virt:${step % 3}", "Virtual", active = true, attachCount = 1))
                } else {
                    emptyList()
                },
            streams = emptyList(),
            roster = emptyList(),
            sessions = emptyList(),
        )
    val prevDisplays = state.displays
    val prevSupported = state.multiStream?.supported
    val merged = mergeStreamsRosterIntoState(state, roster)
    if (!hasDisplays) assertEquals("$ctx preserve displays", prevDisplays, merged.displays)
    if (prevSupported != null) {
        assertEquals("$ctx preserve supported", prevSupported, merged.multiStream?.supported)
    }
    return merged
}

private fun verifyEndReasonStep(
    rng: PropGen,
    ctx: String,
) {
    val reason = if (rng.nextBoolean()) rng.pick(EndReason.entries) else null
    val expectedStayDown =
        reason == EndReason.ADMIN_STOPPED ||
            reason == EndReason.SESSION_CLOSED ||
            reason == EndReason.DISABLED_BY_HOST ||
            reason == EndReason.TAKEN_OVER
    assertEquals("$ctx reason=$reason", expectedStayDown, isTerminalStayDownEndReason(reason))
}

private fun verifyLandOnDeviceStep(
    rng: PropGen,
    ctx: String,
) {
    val places = listOf(ScreenPlace.Nowhere, ScreenPlace.Here, ScreenPlace.AnotherDevice)
    val place = if (rng.nextBoolean()) rng.pick(places) else null
    val viewingHere = rng.nextBoolean()
    val lands = willPlayLandOnThisDevice(place, viewingHere)
    if (place == ScreenPlace.AnotherDevice) assertFalse(ctx, lands)
    if (place == null || place == ScreenPlace.Nowhere) assertTrue(ctx, lands)
    if (place == ScreenPlace.Here) assertEquals(ctx, !viewingHere, lands)
}
