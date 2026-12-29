// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SeparateScreenReason

/**
 * Authoritative D-112 live-session action kinds derived from one unified occupancy formula
 * (`PcLiveSessionReducer`, arch/02). Works identically for Admin AND Guest callers even when
 * `multiStream.streams[]` is privacy-filtered to caller-own entries!
 */
enum class PcLiveActionKind {
    PLAY,
    JOIN_STREAM,
    START_NEW_SCREEN,
    RETURN_TO_STREAM,
    LEAVE_STREAM,
    OPEN_REMOTE,
    PULL_TO_THIS_DEVICE,
    STOP_CASTING,
}

data class PcLiveSessionState(
    val effectiveStreamCount: Int,
    val otherActiveViewers: Int,
    val viewingHere: Boolean,
    val castingElsewhere: Boolean,
    val castTargetName: String?,
    val activeAppId: String?,
    val activeAppName: String?,
    val joinableDisplayId: String?,
    val canStartSeparateScreen: Boolean,
    val separateScreenReason: SeparateScreenReason?,
    val isAdmin: Boolean,
    val multiStreamSupported: Boolean,
    val primaryAction: PcLiveActionKind,
    val secondaryAction: PcLiveActionKind?,
) {
    val hasActiveOtherStream: Boolean get() = !viewingHere && effectiveStreamCount > 0
}

/**
 * Computes authoritative live session occupancy across ALL sources (`activeStreamCount`,
 * `sessions[].viewerCount`, `displays[].attachCount`, `streams.size`, and legacy `video` place)
 * so Guest callers (whose `GET /api/screen` omits peer stream entries for privacy) ALWAYS detect
 * live sessions on another device (e.g. Shield) and present `Join stream` / `Start new screen`!
 */
fun effectiveActiveStreamCountFor(
    state: ScreenState?,
    viewingHere: Boolean,
): Int {
    if (state == null) return if (viewingHere) 1 else 0
    val fromMeta = state.multiStream?.activeStreamCount ?: 0
    val fromCapacity = state.capacity?.activeStreams ?: 0
    val fromSessions = state.sessions.sumOf { it.viewerCount }
    val fromDisplays = state.displays.sumOf { it.attachCount }
    val fromStreams = state.streams.size
    val legacyOccupied =
        when (state.video) {
            ScreenPlace.Here -> if (viewingHere) 1 else 0
            ScreenPlace.AnotherDevice, is ScreenPlace.Cast -> 1
            ScreenPlace.Nowhere -> 0
        }
    return maxOf(fromMeta, fromCapacity, fromSessions, fromDisplays, fromStreams, legacyOccupied, if (viewingHere) 1 else 0)
}

fun resolvePcLiveSession(
    state: ScreenState?,
    viewingHere: Boolean,
): PcLiveSessionState {
    val multi = state?.multiStream
    val multiSupported = multi?.supported == true
    val count = effectiveActiveStreamCountFor(state, viewingHere)
    val otherCount = (count - if (viewingHere) 1 else 0).coerceAtLeast(0)
    val castPlace = state?.video as? ScreenPlace.Cast
    val castSession = state?.sessions?.firstOrNull { it.includesCast }
    val casting = castPlace != null || castSession != null
    val canSeparate = multi?.canStartSeparateScreen ?: multi?.virtualDisplayDriver?.canCreateVirtual ?: false
    val (activeAppId, activeAppName) = resolveLiveAppInfo(state)
    val (primary, secondary) =
        resolveLiveSessionActions(
            viewingHere = viewingHere,
            casting = casting,
            multiSupported = multiSupported,
            activeCount = count,
            canSeparate = canSeparate,
        )
    return PcLiveSessionState(
        effectiveStreamCount = count,
        otherActiveViewers = otherCount,
        viewingHere = viewingHere,
        castingElsewhere = casting,
        castTargetName = castPlace?.name ?: castSession?.castTargetName,
        activeAppId = activeAppId,
        activeAppName = activeAppName,
        joinableDisplayId = resolveJoinableDisplayId(state),
        canStartSeparateScreen = canSeparate,
        separateScreenReason = multi?.separateScreenReason,
        isAdmin = multi?.isAdmin == true,
        multiStreamSupported = multiSupported,
        primaryAction = primary,
        secondaryAction = secondary,
    )
}

private fun resolveLiveAppInfo(state: ScreenState?): Pair<String?, String?> {
    val appId = state?.app?.id ?: state?.sessions?.firstOrNull { !it.activeAppId.isNullOrBlank() }?.activeAppId
    val appName =
        appId?.let { id -> state?.apps?.firstOrNull { it.id == id }?.name }
            ?: state?.sessions?.firstOrNull { !it.activeAppName.isNullOrBlank() }?.activeAppName
    return appId to appName
}

private fun resolveJoinableDisplayId(state: ScreenState?): String? =
    state?.sessions?.firstOrNull { it.joinable }?.displayId
        ?: state?.streams?.firstOrNull()?.displayId
        ?: state?.displays?.firstOrNull { it.active }?.id

private fun resolveLiveSessionActions(
    viewingHere: Boolean,
    casting: Boolean,
    multiSupported: Boolean,
    activeCount: Int,
    canSeparate: Boolean,
): Pair<PcLiveActionKind, PcLiveActionKind?> =
    when {
        viewingHere -> PcLiveActionKind.RETURN_TO_STREAM to PcLiveActionKind.LEAVE_STREAM
        casting && !multiSupported -> PcLiveActionKind.OPEN_REMOTE to PcLiveActionKind.STOP_CASTING
        casting -> PcLiveActionKind.OPEN_REMOTE to PcLiveActionKind.PULL_TO_THIS_DEVICE
        activeCount > 0 && multiSupported ->
            PcLiveActionKind.JOIN_STREAM to (if (canSeparate) PcLiveActionKind.START_NEW_SCREEN else null)
        activeCount > 0 -> PcLiveActionKind.PULL_TO_THIS_DEVICE to PcLiveActionKind.LEAVE_STREAM
        else -> PcLiveActionKind.PLAY to null
    }
