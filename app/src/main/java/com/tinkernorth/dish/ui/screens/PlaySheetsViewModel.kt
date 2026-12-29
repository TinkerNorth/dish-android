// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.composer.LocalPictureEnding
import com.tinkernorth.dish.composer.MultiStreamJoinPrompt
import com.tinkernorth.dish.composer.PendingPlayOrigin
import com.tinkernorth.dish.composer.PendingTilePlay
import com.tinkernorth.dish.composer.PlayAutoBindContext
import com.tinkernorth.dish.composer.PlayAutoBindUndoToken
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.PlayDomainEvent
import com.tinkernorth.dish.composer.PlayLaunchCoordinator
import com.tinkernorth.dish.composer.PlayLaunchState
import com.tinkernorth.dish.composer.TvTakeoverPrompt
import com.tinkernorth.dish.core.model.CastOverlayMode
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.source.screen.PcScreen
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import javax.inject.Inject

@Immutable
data class PlaySessionUiState(
    val shownInRun: Set<String> = emptySet(),
    val pendingPlays: Map<String, PendingTilePlay> = emptyMap(),
    val localEndings: Map<String, LocalPictureEnding> = emptyMap(),
    val showOnPickerConnectionId: String? = null,
    val removedCastTargets: Map<String, Set<String>> = emptyMap(),
    val castCompanionConnectionId: String? = null,
    val rosterConnectionId: String? = null,
    val tvOverlayModes: Map<String, CastOverlayMode> = emptyMap(),
    val pendingMultiStreamJoin: MultiStreamJoinPromptUi? = null,
    val pendingTakeoverPrompt: TvTakeoverPromptUi? = null,
)

private data class PlaySheetSelections(
    val showOnPickerConnectionId: String? = null,
    val castCompanionConnectionId: String? = null,
    val rosterConnectionId: String? = null,
)

/**
 * ViewModel-scoped Layer-4 holder for Play UI sheets (Show-On picker, Cast Companion, Stream Roster)
 * and UI projection over pure Layer-3 [PlayLaunchCoordinator]. Replaces `@Singleton`
 * `PlaySessionCoordinator` so zero `@Singleton` lives in `ui/`.
 */
@HiltViewModel
class PlaySheetsViewModel
    @Inject
    constructor(
        private val launchCoordinator: PlayLaunchCoordinator,
    ) : ViewModel() {
        private val selections = MutableStateFlow(PlaySheetSelections())

        val events: Flow<PlayDomainEvent> get() = launchCoordinator.events

        val state: StateFlow<PlaySessionUiState> =
            combine(
                launchCoordinator.state,
                launchCoordinator.localEndingsFlow,
                launchCoordinator.pendingMultiStreamJoin,
                launchCoordinator.pendingTakeoverPrompt,
                selections,
                ::assemblePlaySessionUiState,
            ).stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue =
                    assemblePlaySessionUiState(
                        launch = launchCoordinator.state.value,
                        localEndings = launchCoordinator.localEndingsFlow.value,
                        joinPrompt = launchCoordinator.pendingMultiStreamJoin.value,
                        takeoverPrompt = launchCoordinator.pendingTakeoverPrompt.value,
                        sheets = selections.value,
                    ),
            )

        fun notePlayCardsVisible(ids: Set<String>) = launchCoordinator.notePlayCardsVisible(ids)

        fun openShowOnPicker(connectionId: String) {
            launchCoordinator.clearRemovedCastTargets(connectionId)
            selections.update { it.copy(showOnPickerConnectionId = connectionId) }
        }

        fun closeShowOnPicker() {
            selections.update { it.copy(showOnPickerConnectionId = null) }
        }

        fun openCastCompanion(connectionId: String) {
            selections.update { it.copy(castCompanionConnectionId = connectionId, showOnPickerConnectionId = null) }
        }

        fun closeCastCompanion() {
            selections.update { it.copy(castCompanionConnectionId = null) }
        }

        fun openStreamRoster(connectionId: String) {
            selections.update { it.copy(rosterConnectionId = connectionId) }
            launchCoordinator.refreshRoster(connectionId)
        }

        fun closeStreamRoster() {
            selections.update { it.copy(rosterConnectionId = null) }
        }

        fun onNavigationChanged(
            place: DishPlace,
            selectedConnectionId: String?,
            editingBinding: Boolean,
        ) = launchCoordinator.onNavigationChanged(place.toPlayOriginScope(), selectedConnectionId, editingBinding)

        fun onAppLeftForeground() = launchCoordinator.onAppLeftForeground()

        fun onTileOrAppPlay(
            connectionId: String,
            appId: String,
            linkState: PlayCardLinkState,
            origin: PendingPlayOrigin,
            bindContext: PlayAutoBindContext,
        ) = launchCoordinator.onTileOrAppPlay(connectionId, appId, linkState, origin, bindContext)

        fun reconcilePendingPlays(
            linkStates: Map<String, PlayCardLinkState>,
            screens: Map<String, PcScreen>,
            hostFeatures: Map<String, HostFeatureSet>,
            bindContextFor: (String) -> PlayAutoBindContext?,
        ) = launchCoordinator.reconcilePendingPlays(linkStates, screens, hostFeatures, bindContextFor)

        fun onShowHere(
            connectionId: String,
            bindContext: PlayAutoBindContext,
        ) = launchCoordinator.onShowHere(connectionId, bindContext)

        fun onReturnToStream(connectionId: String) = launchCoordinator.onReturnToStream(connectionId)

        fun onLeaveStream(connectionId: String) = launchCoordinator.onLeaveStream(connectionId)

        fun onShowOnCast(
            connectionId: String,
            targetId: String,
            bindContext: PlayAutoBindContext,
            targetName: String? = null,
        ) = launchCoordinator.onShowOnCast(connectionId, targetId, bindContext, targetName, ::closeShowOnPicker)

        fun onStopPicture(connectionId: String) = launchCoordinator.onStopPicture(connectionId)

        fun onSoundHereToggle(
            connectionId: String,
            currentlyOn: Boolean,
        ) = launchCoordinator.onSoundHereToggle(connectionId, currentlyOn)

        fun onSoundWithScreen(connectionId: String) = launchCoordinator.onSoundWithScreen(connectionId)

        fun onSoundOff(connectionId: String) = launchCoordinator.onSoundOff(connectionId)

        fun onCloseApp(
            connectionId: String,
            appId: String,
        ) = launchCoordinator.onCloseApp(connectionId, appId)

        fun setCastTvOverlay(
            connectionId: String,
            mode: CastOverlayMode,
        ) = launchCoordinator.setCastTvOverlay(connectionId, mode)

        fun setStreamInputPolicy(
            connectionId: String,
            streamId: Long,
            mode: InputControlMode,
        ) = launchCoordinator.setStreamInputPolicy(connectionId, streamId, mode)

        fun removeViewerStream(
            connectionId: String,
            streamId: Long,
        ) = launchCoordinator.removeViewerStream(connectionId, streamId)

        fun setRosterPanicMute(
            connectionId: String,
            muted: Boolean,
        ) = launchCoordinator.setRosterPanicMute(connectionId, muted)

        fun sleepPc(connectionId: String) = launchCoordinator.sleepPc(connectionId)

        fun wakePc(
            connectionId: String,
            macAddress: String,
            hostIp: String?,
        ) = launchCoordinator.wakePc(connectionId, macAddress, hostIp)

        fun onJoinActiveStream(
            connectionId: String,
            bindContext: PlayAutoBindContext,
        ) = launchCoordinator.onJoinActiveStream(connectionId, bindContext)

        fun onStartNewScreen(
            connectionId: String,
            bindContext: PlayAutoBindContext,
            width: Int = 1920,
            height: Int = 1080,
            refreshHz: Int = 60,
            hdr10: Boolean = false,
        ) = launchCoordinator.onStartNewScreen(connectionId, bindContext, width, height, refreshHz, hdr10)

        fun joinWatchTogether() = launchCoordinator.joinWatchTogether()

        fun joinCreateVirtualScreen(
            width: Int,
            height: Int,
            refreshHz: Int,
            hdr10: Boolean,
        ) = launchCoordinator.joinCreateVirtualScreen(width, height, refreshHz, hdr10)

        fun joinTakeOver() = launchCoordinator.joinTakeOver()

        fun dismissMultiStreamJoin() = launchCoordinator.dismissMultiStreamJoin()

        fun confirmTvTakeover() = launchCoordinator.confirmTvTakeover()

        fun dismissTvTakeover() = launchCoordinator.dismissTvTakeover()

        fun undoAutoBind(token: PlayAutoBindUndoToken) = launchCoordinator.undoAutoBind(token)

        fun flushSoundEndedMessagesWhileInView(screens: Map<String, PcScreen>) =
            launchCoordinator.flushSoundEndedMessagesWhileInView(screens)
    }

private fun assemblePlaySessionUiState(
    launch: PlayLaunchState,
    localEndings: Map<String, LocalPictureEnding>,
    joinPrompt: MultiStreamJoinPrompt?,
    takeoverPrompt: TvTakeoverPrompt?,
    sheets: PlaySheetSelections,
): PlaySessionUiState =
    PlaySessionUiState(
        shownInRun = launch.shownInRun,
        pendingPlays = launch.pendingPlays,
        localEndings = localEndings,
        showOnPickerConnectionId = sheets.showOnPickerConnectionId,
        removedCastTargets = launch.removedCastTargets,
        castCompanionConnectionId = sheets.castCompanionConnectionId,
        rosterConnectionId = sheets.rosterConnectionId,
        tvOverlayModes = launch.tvOverlayModes,
        pendingMultiStreamJoin = joinPrompt?.toUi(),
        pendingTakeoverPrompt = takeoverPrompt?.toUi(),
    )

private fun MultiStreamJoinPrompt.toUi(): MultiStreamJoinPromptUi =
    MultiStreamJoinPromptUi(
        connectionId = connectionId,
        pcName = pcName,
        appId = appId,
        appName = appName,
        activeDisplayId = activeDisplayId,
        activeViewerCount = activeViewerCount,
        canCreateVirtual = canCreateVirtual,
        isAdmin = isAdmin,
        virtualLimitError = if (virtualLimitReached) "" else null,
        fallbackDisplayId = fallbackDisplayId,
        separateScreenReason = separateScreenReason,
        isBusy = isBusy,
        bindContext = bindContext,
    )

private fun TvTakeoverPrompt.toUi(): TvTakeoverPromptUi =
    TvTakeoverPromptUi(
        connectionId = connectionId,
        pcName = pcName,
        appId = appId,
        currentPlaceLabel = currentPlaceLabel,
        bindContext = bindContext,
    )
