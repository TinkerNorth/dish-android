// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SCREEN

/**
 * Maps an ending to the play card status, or null when the ending says nothing on the card.
 * Only picture endings reach the card; takenOver, shutdown, and restarted say nothing of their own;
 * Screen off on the PC comes from the refused grant alone, never from an ending.
 */
fun pictureEndingStatusFor(ended: EndedViewing?): PlayCardStatus? {
    if (ended == null || ended.what != EndedPart.PICTURE) return null
    return when (ended.reason) {
        EndReason.TAKEN_OVER,
        EndReason.SHUTDOWN,
        EndReason.RESTARTED,
        -> null
        EndReason.APP_EXITED,
        EndReason.CLOSED,
        -> PlayCardStatus.AppClosed
        EndReason.LAUNCH_FAILED -> PlayCardStatus.CouldntStart
        EndReason.CAPTURE_FAILED,
        EndReason.ENCODER_FAILED,
        EndReason.VIEWER_FAILED,
        -> PlayCardStatus.CouldntShow
        EndReason.VIEWER_LOST,
        EndReason.SESSION_CLOSED,
        -> PlayCardStatus.PictureConnectionLost
        EndReason.STOPPED,
        EndReason.DISABLED_BY_HOST,
        -> PlayCardStatus.Stopped
        EndReason.ADMIN_STOPPED -> PlayCardStatus.AdminStopped
    }
}

fun pcDetailScreenRowStatusFor(input: PlayCardInput): PcDetailScreenRowStatus {
    if (isUnreachableLink(input.linkState)) {
        val starting =
            input.pendingTilePlay &&
                (input.linkState == PlayCardLinkState.NOT_CONNECTED || input.linkState == PlayCardLinkState.CONNECTING)
        return PcDetailScreenRowStatus.NotAvailable(starting = starting)
    }
    return when (refusalStatusFor(input.hostFeatures, input.grant)) {
        PlayCardStatus.NeedsSatellite -> PcDetailScreenRowStatus.NeedsSatellite
        PlayCardStatus.ScreenOffOnPc -> PcDetailScreenRowStatus.ScreenOffOnPc
        PlayCardStatus.ScreenNotSupported -> PcDetailScreenRowStatus.ScreenNotSupported
        PlayCardStatus.ScreenNotAvailable -> PcDetailScreenRowStatus.ScreenNotAvailable
        null -> grantedOrPendingDetailStatus(input)
        else -> PcDetailScreenRowStatus.ScreenNotAvailable
    }
}

private fun grantedOrPendingDetailStatus(input: PlayCardInput): PcDetailScreenRowStatus {
    if (!input.grant.granted) return PcDetailScreenRowStatus.NotAvailable(starting = input.pendingTilePlay)
    val extra = playCardFactsFor(input).status.takeUnless { it == PlayCardStatus.Ready }
    return PcDetailScreenRowStatus.Allowed(cardStatus = extra)
}

internal fun isUnreachableLink(linkState: PlayCardLinkState): Boolean =
    linkState != PlayCardLinkState.ONLINE && linkState != PlayCardLinkState.STOPPED_RESPONDING

internal fun refusalStatusFor(
    features: HostFeatureSet?,
    grant: ScreenGrant,
): PlayCardStatus? =
    when {
        features != null && features.protocolVersion > 0 && features.protocolVersion < DISH_PROTOCOL_SCREEN ->
            PlayCardStatus.NeedsSatellite
        features != null && features.protocolVersion >= DISH_PROTOCOL_SCREEN && !features.screen ->
            PlayCardStatus.ScreenNotSupported
        grant.asked && !grant.granted ->
            denyReasonStatusFor(grant.denyReason)
        else -> null
    }

private fun denyReasonStatusFor(denyReason: String?): PlayCardStatus =
    when (denyReason) {
        ScreenGrant.DENY_DISABLED_BY_HOST -> PlayCardStatus.ScreenOffOnPc
        ScreenGrant.DENY_NOT_SUPPORTED -> PlayCardStatus.ScreenNotSupported
        ScreenGrant.DENY_BACKEND_UNAVAILABLE -> PlayCardStatus.ScreenNotAvailable
        else -> PlayCardStatus.ScreenNotAvailable
    }

internal fun resolvePlayStatus(
    linkState: PlayCardLinkState,
    refusal: PlayCardStatus?,
    state: ScreenState?,
    picturePlace: ScreenPlace,
    localEnding: EndedViewing?,
    pendingTilePlay: Boolean,
): PlayCardStatus =
    when {
        linkState == PlayCardLinkState.STOPPED_RESPONDING -> PlayCardStatus.StoppedResponding
        isLiveWaitingLink(linkState) && pendingTilePlay -> PlayCardStatus.Starting
        isUnreachableLink(linkState) -> unreachableStatusFor(linkState)
        refusal != null -> refusal
        state == null -> if (pendingTilePlay) PlayCardStatus.Starting else PlayCardStatus.Connecting
        state.app?.starting == true || pendingTilePlay -> PlayCardStatus.Starting
        picturePlace is ScreenPlace.Cast -> PlayCardStatus.OnTv(picturePlace.name)
        picturePlace == ScreenPlace.AnotherDevice -> PlayCardStatus.OnAnotherDevice
        else -> pictureEndingStatusFor(newestPictureEnding(state.ended, localEnding)) ?: PlayCardStatus.Ready
    }

private fun isLiveWaitingLink(linkState: PlayCardLinkState): Boolean =
    linkState == PlayCardLinkState.NOT_CONNECTED || linkState == PlayCardLinkState.CONNECTING

private fun newestPictureEnding(
    serverEnded: EndedViewing?,
    localEnded: EndedViewing?,
): EndedViewing? {
    val serverPic = serverEnded?.takeIf { it.what == EndedPart.PICTURE }
    val localPic = localEnded?.takeIf { it.what == EndedPart.PICTURE }
    return when {
        serverPic == null -> localPic
        localPic == null -> serverPic
        localPic.epoch >= serverPic.epoch -> localPic
        else -> serverPic
    }
}

private fun unreachableStatusFor(linkState: PlayCardLinkState): PlayCardStatus =
    when (linkState) {
        PlayCardLinkState.NOT_CONNECTED -> PlayCardStatus.NotConnected
        PlayCardLinkState.CONNECTING -> PlayCardStatus.Connecting
        PlayCardLinkState.OFFLINE -> PlayCardStatus.Offline
        PlayCardLinkState.CONNECTION_LOST -> PlayCardStatus.PcConnectionLost
        PlayCardLinkState.PC_IS_BUSY -> PlayCardStatus.PcIsBusy
        PlayCardLinkState.NEEDS_PAIRING -> PlayCardStatus.NeedsPairing
        PlayCardLinkState.SECURITY_IDENTITY_CHANGED -> PlayCardStatus.SecurityIdentityChanged
        PlayCardLinkState.SATELLITE_UPDATE_NEEDED,
        PlayCardLinkState.DISH_UPDATE_NEEDED,
        -> PlayCardStatus.UpdateNeeded
        PlayCardLinkState.ONLINE,
        PlayCardLinkState.STOPPED_RESPONDING,
        -> PlayCardStatus.Ready
    }
