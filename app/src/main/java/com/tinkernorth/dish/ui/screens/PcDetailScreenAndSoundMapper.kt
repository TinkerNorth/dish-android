// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LeavingPcAct
import com.tinkernorth.dish.composer.LeavingTvNote
import com.tinkernorth.dish.composer.PcDetailScreenRowStatus
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.formatPictureFigures
import com.tinkernorth.dish.composer.leavingTvNoteFor
import com.tinkernorth.dish.composer.pcDetailScreenRowStatusFor
import com.tinkernorth.dish.composer.playCardFactsFor
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.net.SATELLITE_VERSION_FOR_SCREEN
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.toDishList

private data class ScreenRowDisplay(
    val label: String,
    val hint: String?,
    val starting: Boolean,
)

internal fun PcDetailUi.withScreenAndSound(
    context: Context,
    input: PcScreenAndSoundInput,
): PcDetailUi {
    val video = input.screen?.state?.video ?: ScreenPlace.Nowhere
    val disconnectTvNote =
        (leavingTvNoteFor(LeavingPcAct.DISCONNECT, video) as? LeavingTvNote.StaysOn)?.let {
            context.getString(R.string.dish_the_screen_stays_on_s, it.tvName)
        }
    val forgetTvNote =
        (leavingTvNoteFor(LeavingPcAct.FORGET, video) as? LeavingTvNote.AlsoStopsOn)?.let {
            context.getString(R.string.dish_also_stops_the_screen_on_s, it.tvName)
        }
    val built = buildPcScreenAndSoundUi(context, input)
    return copy(
        screenAndSound = built,
        disconnectTvStaysNote = disconnectTvNote,
        forgetAlsoStopsTvNote = forgetTvNote,
        scrollToScreenAndSoundToken = input.scrollToScreenAndSoundToken,
        canOpenLibrary = built.allowed || built.showAppsWhenNotAllowed,
        canConfigureStreamQuality = built.allowed || built.showAppsWhenNotAllowed,
    )
}

internal fun buildPcScreenAndSoundUi(
    context: Context,
    input: PcScreenAndSoundInput,
): PcScreenAndSoundUi {
    val cardInput = cardInputOf(input)
    val rowStatus = pcDetailScreenRowStatusFor(cardInput)
    val facts = playCardFactsFor(cardInput)
    val state = input.screen?.state
    val holdsViewer = input.screen?.viewing != null
    val pictureHere = state?.video == ScreenPlace.Here && holdsViewer
    val pictureShowing = pictureHere || state?.video == ScreenPlace.AnotherDevice || state?.video is ScreenPlace.Cast
    val display = screenRowDisplayFor(context, rowStatus)
    val allowed = rowStatus is PcDetailScreenRowStatus.Allowed
    val allowedSubStatus = (rowStatus as? PcDetailScreenRowStatus.Allowed)?.cardStatus?.let { playStatusUiFor(context, it) }
    val showRememberedOfflineApps = showOfflineAppsFor(allowed, cardInput.linkState, input.rememberedApps.isNotEmpty())
    val (showOnChoice, showOnSummary, showOnCastId) = resolveShowOn(context, state?.video, holdsViewer, input.isTelevision)
    val tail = if (allowedSubStatus != null && facts.tailSoundOff) context.getString(R.string.dish_sound_off) else null
    val hostPipeline =
        if (allowed) {
            resolveHostPipeline(context, input.hostFeatures, state?.stream, input.viewerStatus)
        } else {
            null
        }
    val figures = if (allowed && pictureHere) resolvePictureFigures(input.screen.viewing.picture, input.viewerStatus) else null

    return PcScreenAndSoundUi(
        screenLabel = display.label,
        screenHint = display.hint,
        screenStarting = display.starting,
        allowed = allowed,
        allowedSubStatus = allowedSubStatus,
        allowedSubStatusTailMuted = tail,
        apps = buildAppRows(context, state, input.rememberedApps, allowed, showRememberedOfflineApps, pictureShowing, cardInput.linkState),
        showAppsWhenNotAllowed = showRememberedOfflineApps,
        showOnChoice = showOnChoice,
        showOnSummary = showOnSummary,
        showOnCurrentCastId = showOnCastId,
        showOnPickerOpen = allowed && input.showOnPickerOpen,
        searchingTvs = input.searchingTvs,
        castTargets = visibleCastTargetsFor(input),
        soundSupported = input.hostFeatures?.sound ?: true,
        soundChoice = resolveSoundChoice(state?.audio?.route, state?.audio?.on, holdsViewer),
        offerSoundThisPhone = !input.isTelevision && !pictureHere,
        offerSoundOff = pictureShowing,
        actionsEnabled = cardInput.linkState != PlayCardLinkState.STOPPED_RESPONDING,
        hostPipelineSummary = hostPipeline?.summary,
        hostPipelineSoftwareEncodingNote = hostPipeline?.softwareEncodingNote,
        pictureFigures = figures,
    )
}

private fun cardInputOf(input: PcScreenAndSoundInput) =
    playCardInputFor(
        row = input.row,
        screen = input.screen,
        hostFeatures = input.hostFeatures,
        rememberedApps = input.rememberedApps,
        localPictureEnding = input.localPictureEnding,
        pendingTilePlay = input.pendingTilePlay,
        isTelevision = input.isTelevision,
    )

private fun showOfflineAppsFor(
    allowed: Boolean,
    linkState: PlayCardLinkState,
    hasRememberedApps: Boolean,
): Boolean {
    if (allowed || !hasRememberedApps) return false
    return linkState == PlayCardLinkState.NOT_CONNECTED || linkState == PlayCardLinkState.CONNECTING
}

private fun visibleCastTargetsFor(input: PcScreenAndSoundInput): DishList<PcCastTargetUi> =
    input.castTargets
        .filterNot { it.id in input.removedCastTargetIds }
        .map { PcCastTargetUi(id = it.id, name = it.name) }
        .toDishList()

private fun screenRowDisplayFor(
    context: Context,
    rowStatus: PcDetailScreenRowStatus,
): ScreenRowDisplay =
    when (rowStatus) {
        is PcDetailScreenRowStatus.Allowed -> ScreenRowDisplay(context.getString(R.string.dish_allowed), null, starting = false)
        PcDetailScreenRowStatus.ScreenOffOnPc ->
            ScreenRowDisplay(
                context.getString(R.string.dish_screen_off_on_the_pc),
                context.getString(R.string.dish_turn_on_allow_screen_and_sound_in_satellite_on_the_pc),
                starting = false,
            )
        PcDetailScreenRowStatus.ScreenNotSupported ->
            ScreenRowDisplay(
                context.getString(R.string.dish_screen_not_supported),
                context.getString(R.string.dish_open_settings_in_satellite_on_the_pc_to_see_why),
                starting = false,
            )
        PcDetailScreenRowStatus.ScreenNotAvailable ->
            ScreenRowDisplay(
                context.getString(R.string.dish_screen_not_available),
                context.getString(R.string.dish_open_settings_in_satellite_on_the_pc_to_see_why),
                starting = false,
            )
        PcDetailScreenRowStatus.NeedsSatellite ->
            ScreenRowDisplay(
                context.getString(R.string.dish_needs_satellite_v_or_later, SATELLITE_VERSION_FOR_SCREEN),
                null,
                starting = false,
            )
        is PcDetailScreenRowStatus.NotAvailable ->
            if (rowStatus.starting) {
                ScreenRowDisplay(context.getString(R.string.dish_starting), null, starting = true)
            } else {
                ScreenRowDisplay(context.getString(R.string.dish_not_available), null, starting = false)
            }
    }

private fun buildAppRows(
    context: Context,
    state: ScreenState?,
    rememberedApps: List<ScreenApp>,
    allowed: Boolean,
    showRememberedOfflineApps: Boolean,
    pictureShowing: Boolean,
    linkState: PlayCardLinkState,
): DishList<PcDetailAppRowUi> {
    val rawApps =
        when {
            allowed && !state?.apps.isNullOrEmpty() -> state.apps
            allowed || showRememberedOfflineApps -> rememberedApps
            else -> emptyList()
        }
    val currentAppId = if (allowed && pictureShowing) state?.app?.id else null
    val enabled = linkState != PlayCardLinkState.STOPPED_RESPONDING
    return rawApps
        .map { app ->
            val isDesktop = app.kind == ScreenAppKind.DESKTOP
            val running = allowed && !isDesktop && app.running
            val closing = allowed && !isDesktop && app.closing
            val selected = currentAppId != null && app.id == currentAppId
            PcDetailAppRowUi(
                id = app.id,
                name = appDisplayNameFor(context, app.kind, app.name),
                iconRes = appIconResFor(app.kind),
                running = running,
                closing = closing,
                selected = selected,
                canClose = allowed && !isDesktop && (running || closing),
                isCurrentPictureApp = selected,
                enabled = enabled,
            )
        }.toDishList()
}

private fun resolveShowOn(
    context: Context,
    video: ScreenPlace?,
    holdsViewer: Boolean,
    isTelevision: Boolean,
): Triple<PcDetailShowOnChoice, String, String?> =
    when (video) {
        ScreenPlace.Here ->
            if (holdsViewer) {
                val thisDeviceRes = if (isTelevision) R.string.dish_this_tv else R.string.dish_this_phone
                Triple(PcDetailShowOnChoice.THIS_PHONE, context.getString(thisDeviceRes), null)
            } else {
                Triple(PcDetailShowOnChoice.OFF, context.getString(R.string.dish_off), null)
            }
        is ScreenPlace.Cast -> Triple(PcDetailShowOnChoice.CAST_TV, video.name, video.target)
        ScreenPlace.AnotherDevice ->
            Triple(PcDetailShowOnChoice.ANOTHER_DEVICE, context.getString(R.string.dish_on_another_device), null)
        else -> Triple(PcDetailShowOnChoice.OFF, context.getString(R.string.dish_off), null)
    }

private fun resolveSoundChoice(
    route: SoundRoute?,
    on: ScreenPlace?,
    holdsViewer: Boolean,
): PcDetailSoundChoice =
    when (route) {
        SoundRoute.OFF -> PcDetailSoundChoice.OFF
        SoundRoute.ONE_DEVICE ->
            when (on) {
                ScreenPlace.Here -> if (holdsViewer) PcDetailSoundChoice.THIS_PHONE else PcDetailSoundChoice.WITH_THE_SCREEN
                ScreenPlace.AnotherDevice -> PcDetailSoundChoice.ANOTHER_DEVICE
                else -> PcDetailSoundChoice.WITH_THE_SCREEN
            }
        else -> PcDetailSoundChoice.WITH_THE_SCREEN
    }

internal fun resolvePictureFigures(
    video: StreamVideo?,
    status: ViewerStatus?,
): String? {
    val streamVideo = video ?: return null
    val shown = status?.numbers?.shownPerSecond?.toInt() ?: 0
    val fps = if (shown > 0) shown else streamVideo.fps
    val delayMs = (status?.numbers?.latencyUs ?: 0L) / 1_000L
    return formatPictureFigures(streamVideo.width, streamVideo.height, fps, delayMs)
}
