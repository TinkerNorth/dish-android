// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.StreamPatchResult
import com.tinkernorth.dish.core.model.StreamsRoster

/**
 * Pure Protocol v8 session state reconciliation reducer (arch/02):
 * - Merges `PATCH /api/screen/streams/:id` (`fastPath` 1/2/3) updates cleanly into live stream state.
 * - Reconciles `GET /api/screen` and `GET /api/screen/streams` roster snapshots without dropping
 *   v8 stream credentials or wiping active audio/captured channel telemetry.
 * - Enforces terminal `StayDown` on `EndReason.ADMIN_STOPPED` (`14`) & `SESSION_CLOSED`.
 */
fun applyPatchToV8Stream(
    current: ScreenStream,
    patch: StreamPatchResult,
): ScreenStream =
    current.copy(
        video = patch.video ?: current.video,
        hasSound = if (patch.streamId > 0L) patch.hasSound else current.hasSound,
        audioChannels = if (patch.audioChannels > 0) patch.audioChannels else current.audioChannels,
        capturedChannels = patch.capturedChannels ?: current.capturedChannels,
        soundStrategy = patch.soundStrategy ?: current.soundStrategy,
    )

fun reconcileV8ScreenStateCore(
    state: ScreenState,
    activeV8Stream: ScreenStream?,
): Pair<ScreenState, ScreenStream?> {
    if (activeV8Stream == null) return state to null
    val hostCaptured = state.multiStream?.capturedAudioChannels
    if (state.stream != null) {
        val mergedTop =
            if (state.stream.capturedChannels == null && hostCaptured != null) {
                state.stream.copy(capturedChannels = hostCaptured)
            } else {
                state.stream
            }
        return state.copy(stream = mergedTop) to null
    }
    val matchingEntry = state.streams.firstOrNull { it.id == activeV8Stream.id }
    if (matchingEntry == null) return state to null
    val enrichedV8 =
        activeV8Stream.copy(
            hasSound = matchingEntry.hasAudio,
            audioChannels = matchingEntry.audioChannels.takeIf { it > 0 } ?: activeV8Stream.audioChannels,
            capturedChannels = hostCaptured ?: activeV8Stream.capturedChannels,
        )
    val markedStreams = state.streams.map { if (it.id == enrichedV8.id) it.copy(isSelf = true) else it }
    val markedRoster = state.roster.map { if (it.streamId == enrichedV8.id) it.copy(isSelf = true) else it }
    val effectiveVideo = if (enrichedV8.video != null) ScreenPlace.Here else state.video
    val effectiveAudio = if (enrichedV8.hasSound) state.audio.copy(on = ScreenPlace.Here) else state.audio
    val merged =
        state.copy(
            video = effectiveVideo,
            audio = effectiveAudio,
            stream = enrichedV8,
            streams = markedStreams,
            roster = markedRoster,
        )
    return merged to enrichedV8
}

fun mergeStreamsRosterIntoState(
    state: ScreenState,
    roster: StreamsRoster,
): ScreenState =
    state.copy(
        multiStream =
            roster.meta.copy(
                supported = state.multiStream?.supported ?: roster.meta.supported,
            ),
        capacity = roster.capacity,
        displays = if (roster.displays.isNotEmpty()) roster.displays else state.displays,
        streams = roster.streams,
        roster = roster.roster,
        sessions = if (roster.sessions.isNotEmpty()) roster.sessions else state.sessions,
    )

/** Returns true when a stream termination reason must stay down without auto-reconnecting (ERR-WIRE-13). */
fun isTerminalStayDownEndReason(reason: EndReason?): Boolean =
    reason == EndReason.ADMIN_STOPPED ||
        reason == EndReason.SESSION_CLOSED ||
        reason == EndReason.DISABLED_BY_HOST ||
        reason == EndReason.TAKEN_OVER

/**
 * Returns true when a `Play` ask (without forcing this device) will land the picture on this
 * device: no known video placement yet, currently [ScreenPlace.Nowhere], or claiming
 * [ScreenPlace.Here] while no viewer is holding the picture locally.
 */
fun willPlayLandOnThisDevice(
    video: ScreenPlace?,
    viewingPictureHere: Boolean,
): Boolean =
    video == null ||
        video == ScreenPlace.Nowhere ||
        (video == ScreenPlace.Here && !viewingPictureHere)
