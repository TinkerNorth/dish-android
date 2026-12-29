// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.effectiveActiveStreamCountFor
import com.tinkernorth.dish.core.model.CastOverlayMode
import com.tinkernorth.dish.core.model.CastTarget
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.toDishList

/**
 * Isolated leaf composable inside [ShellOverlaysLeaf] hosting Protocol v8 multi-stream join,
 * TV takeover confirmation (AND-P1-4), Home Play destination sheet, Cast Companion Remote,
 * and Admin Host Roster sheets without touching [MainShellComposeRoot].
 */
@Composable
internal fun ShellPlayOverlaysLeaf(sources: MainShellComposeSources) {
    val playSheets = sources.sessionVms.playSheets ?: return
    val playState by playSheets.state.collectAsStateWithLifecycle()
    val navState by sources.sessionVms.nav.state
        .collectAsStateWithLifecycle()

    val takeover = playState.pendingTakeoverPrompt
    if (takeover != null) {
        val placeLabel = takeover.currentPlaceLabel.ifBlank { stringResource(id = R.string.dish_on_another_device) }
        TvTakeoverConfirmDialog(
            prompt = takeover.copy(currentPlaceLabel = placeLabel),
            onConfirmTakeOver = playSheets::confirmTvTakeover,
            onDismiss = playSheets::dismissTvTakeover,
        )
    }

    val joinPrompt = playState.pendingMultiStreamJoin
    if (joinPrompt != null) {
        ShellMultiStreamJoinLeaf(joinPrompt = joinPrompt, playSheets = playSheets)
    }

    val pickerId = playState.showOnPickerConnectionId
    val handledByPcDetail = navState.place == DishPlace.CONNECTIONS && navState.selectedConnectionId == pickerId
    if (pickerId != null && !handledByPcDetail) {
        val removedIds =
            remember(playState.removedCastTargets[pickerId]) {
                playState.removedCastTargets[pickerId]
                    .orEmpty()
                    .toList()
                    .toDishList()
            }
        HomePlayDestinationSheetLeaf(
            connectionId = pickerId,
            sources = sources,
            playSheets = playSheets,
            removedCastIds = removedIds,
        )
    }

    val companionId = playState.castCompanionConnectionId
    if (companionId != null) {
        ShellCastCompanionLeaf(
            connectionId = companionId,
            sources = sources,
            playSheets = playSheets,
            tvOverlayMode = playState.tvOverlayModes[companionId] ?: CastOverlayMode.INTRO,
        )
    }

    val rosterId = playState.rosterConnectionId
    if (rosterId != null) {
        ShellStreamRosterLeaf(
            rosterId = rosterId,
            sources = sources,
            playSheets = playSheets,
        )
    }
}

@Composable
private fun ShellMultiStreamJoinLeaf(
    joinPrompt: MultiStreamJoinPromptUi,
    playSheets: PlaySheetsViewModel,
) {
    val streamDeps = LocalMainShellStreamDeps.current
    val panel =
        streamDeps
            ?.streamSettings
            ?.panelState
            ?.collectAsStateWithLifecycle()
            ?.value
    val limitText =
        if (joinPrompt.virtualLimitError != null) {
            stringResource(id = R.string.multistream_virtual_limit_body)
        } else {
            null
        }
    MultiStreamJoinSheet(
        ui = joinPrompt.copy(virtualLimitError = limitText),
        onWatchTogether = playSheets::joinWatchTogether,
        onCreateVirtualScreen = {
            playSheets.joinCreateVirtualScreen(
                width = panel?.width ?: 1920,
                height = panel?.height ?: 1080,
                refreshHz = panel?.refreshHz ?: 60,
                hdr10 = panel?.hdr10 == true,
            )
        },
        onTakeOver = playSheets::joinTakeOver,
        onDismiss = playSheets::dismissMultiStreamJoin,
    )
}

@Composable
private fun ShellStreamRosterLeaf(
    rosterId: String,
    sources: MainShellComposeSources,
    playSheets: PlaySheetsViewModel,
) {
    val screenController = sources.screenServices?.screenController ?: return
    val screens by screenController.screens.state.collectAsStateWithLifecycle()
    val state = screens[rosterId]?.state
    val multi = state?.multiStream
    val pcName =
        sources.hostServices.hub
            .summary(rosterId)
            ?.label
            .orEmpty()
    val ui =
        StreamRosterUi(
            pcName = pcName,
            isAdmin = multi?.isAdmin == true,
            panicMuted = multi?.panicMuted == true,
            members =
                state
                    ?.roster
                    .orEmpty()
                    .map { m ->
                        StreamRosterMemberUi(
                            streamId = m.streamId,
                            deviceName = m.deviceName,
                            displayName = m.displayName,
                            videoSummary = m.videoSummary,
                            inputMode = m.inputMode,
                            isSelf = m.isSelf,
                        )
                    }.toDishList(),
        )
    StreamRosterSheet(
        ui = ui,
        onCyclePolicy = { streamId, next -> playSheets.setStreamInputPolicy(rosterId, streamId, next) },
        onRemoveViewer = { streamId -> playSheets.removeViewerStream(rosterId, streamId) },
        onTogglePanicMute = { muted -> playSheets.setRosterPanicMute(rosterId, muted) },
        onDismiss = playSheets::closeStreamRoster,
    )
}

@Composable
private fun HomePlayDestinationSheetLeaf(
    connectionId: String,
    sources: MainShellComposeSources,
    playSheets: PlaySheetsViewModel,
    removedCastIds: DishList<String>,
) {
    val dispatcher = sources.dispatcher
    val screenController = sources.screenServices?.screenController ?: return
    val screens by screenController.screens.state.collectAsStateWithLifecycle()
    val connUi by sources.viewModels.connections.ui
        .collectAsStateWithLifecycle()
    var pollState by remember(connectionId) { mutableStateOf(HomeCastPollState(searching = true)) }
    LaunchedEffect(connectionId, screenController) {
        pollState = HomeCastPollState(searching = true)
        castTargetsFlowFor(sources, connectionId)?.collect { answer -> pollState = reduceHomeCastPoll(pollState, answer) }
    }
    val screen = screens[connectionId]
    val video = screen?.state?.video
    val holdsViewer = screen?.viewing != null
    val currentChoice =
        when (video) {
            ScreenPlace.Here -> if (holdsViewer) PcDetailShowOnChoice.THIS_PHONE else PcDetailShowOnChoice.OFF
            is ScreenPlace.Cast -> PcDetailShowOnChoice.CAST_TV
            ScreenPlace.AnotherDevice -> PcDetailShowOnChoice.ANOTHER_DEVICE
            else -> PcDetailShowOnChoice.OFF
        }
    val activeCastId = (video as? ScreenPlace.Cast)?.target
    val pcName =
        sources.hostServices.hub
            .summary(connectionId)
            ?.label
            .orEmpty()
    val sheetUi =
        PlayDestinationSheetUi(
            pcName = pcName,
            currentChoice = currentChoice,
            searchingTvs = pollState.searching,
            castBlocked = pollState.castBlocked,
            targets =
                pollState.targets
                    .filterNot { it.id in removedCastIds }
                    .map { t ->
                        PlayDestinationCastUi(
                            id = t.id,
                            name = t.name,
                            model = t.model,
                            capabilityTier = t.capabilityTier,
                            nativeDish = t.nativeDish,
                            isSelected = activeCastId == t.id,
                        )
                    }.toDishList(),
        )
    val actions =
        remember(connectionId, connUi, dispatcher, playSheets, pollState.targets) {
            HomeDestinationActionHandler(connectionId, connUi, dispatcher, playSheets, pollState.targets)
        }
    PlayDestinationSheet(
        ui = sheetUi,
        onSelectOff = actions::selectOff,
        onSelectThisDevice = actions::selectThisDevice,
        onSelectCast = actions::selectCast,
        onDismiss = playSheets::closeShowOnPicker,
    )
}

private data class HomeCastPollState(
    val searching: Boolean = false,
    val castBlocked: Boolean = false,
    val targets: List<CastTarget> = emptyList(),
)

private fun reduceHomeCastPoll(
    previous: HomeCastPollState,
    answer: ScreenAnswer<com.tinkernorth.dish.core.model.CastTargets>,
): HomeCastPollState =
    when (answer) {
        is ScreenAnswer.Ok ->
            HomeCastPollState(
                searching = false,
                castBlocked = answer.value.castBlocked,
                targets = answer.value.targets,
            )
        else -> previous.copy(searching = false)
    }

private class HomeDestinationActionHandler(
    private val connectionId: String,
    private val connUi: com.tinkernorth.dish.ui.connections.ConnectionsUiState,
    private val dispatcher: ShellCommandDispatcher,
    private val playSheets: PlaySheetsViewModel,
    private val targets: List<CastTarget>,
) {
    fun selectOff() {
        playSheets.closeShowOnPicker()
        playSheets.onStopPicture(connectionId)
    }

    fun selectThisDevice() {
        playSheets.closeShowOnPicker()
        playSheets.onShowHere(connectionId, dispatcher.buildPlayAutoBindContext(connectionId, connUi))
    }

    fun selectCast(targetId: String) {
        val targetName = targets.firstOrNull { it.id == targetId }?.name
        playSheets.onShowOnCast(
            connectionId = connectionId,
            targetId = targetId,
            bindContext = dispatcher.buildPlayAutoBindContext(connectionId, connUi),
            targetName = targetName,
        )
    }
}

@Composable
private fun ShellCastCompanionLeaf(
    connectionId: String,
    sources: MainShellComposeSources,
    playSheets: PlaySheetsViewModel,
    tvOverlayMode: CastOverlayMode,
) {
    val context = LocalContext.current
    val dispatcher = sources.dispatcher
    val nav = sources.hostServices.nav
    val screenController = sources.screenServices?.screenController ?: return
    val screens by screenController.screens.state.collectAsStateWithLifecycle()
    val screen = screens[connectionId]
    val connUi by sources.viewModels.connections.ui
        .collectAsStateWithLifecycle()
    val state = screen?.state
    val cast = state?.video as? ScreenPlace.Cast
    val pcName =
        sources.hostServices.hub
            .summary(connectionId)
            ?.label
            .orEmpty()
    val row = knownSatelliteRowForPlay(connectionId, connUi)
    val currentApp = state?.apps?.firstOrNull { it.id == state.app?.id }
    val appName =
        currentApp?.let { appDisplayNameFor(context, it.kind, it.name) }
            ?: stringResource(id = R.string.dish_desktop)
    val privateListening =
        screen?.viewing != null &&
            state?.audio?.route == SoundRoute.ONE_DEVICE &&
            state.audio.on == ScreenPlace.Here
    val appsUi = buildCastCompanionAppsUi(context, connectionId, state)
    val ui =
        CastCompanionUi(
            connectionId = connectionId,
            pcName = pcName,
            tvName = cast?.name ?: stringResource(id = R.string.dish_show_on),
            appId = currentApp?.id?.takeIf { currentApp.kind != ScreenAppKind.DESKTOP },
            appName = appName,
            privateListening = privateListening,
            boundControllerCount = row?.summary?.boundSlotIds?.size ?: 0,
            maxControllers = row?.maxSlots ?: 0,
            tvTelemetryMode = tvOverlayMode,
            viewerCount = effectiveActiveStreamCountFor(state, viewingHere = false).coerceAtLeast(1),
            apps = appsUi,
        )
    val callbacks =
        remember(connectionId, connUi, dispatcher, nav, playSheets) {
            createCastCompanionCallbacks(connectionId, connUi, dispatcher, nav, playSheets)
        }
    CastCompanionSheet(ui = ui, callbacks = callbacks)
}

private fun buildCastCompanionAppsUi(
    context: android.content.Context,
    connectionId: String,
    state: com.tinkernorth.dish.core.model.ScreenState?,
): DishList<PcDetailAppRowUi> =
    state
        ?.apps
        .orEmpty()
        .filterNot { it.hidden }
        .map { app ->
            PcDetailAppRowUi(
                id = app.id,
                name = appDisplayNameFor(context, app.kind, app.name),
                iconRes = appIconResFor(app.kind),
                running = app.running,
                closing = app.closing,
                selected = app.id == state?.app?.id,
                canClose = app.kind != ScreenAppKind.DESKTOP && app.running,
                isCurrentPictureApp = app.id == state?.app?.id,
                hostId = connectionId,
            )
        }.toDishList()

private fun createCastCompanionCallbacks(
    connectionId: String,
    connUi: com.tinkernorth.dish.ui.connections.ConnectionsUiState,
    dispatcher: ShellCommandDispatcher,
    nav: com.tinkernorth.dish.ui.common.DishNavigator,
    playSheets: PlaySheetsViewModel,
): CastCompanionCallbacks {
    val handler = CastCompanionActionHandler(connectionId, connUi, dispatcher, nav, playSheets)
    return CastCompanionCallbacks(
        onSetPrivateListening = handler::setPrivateListening,
        onOpenGamepad = handler::openGamepad,
        onOpenMouse = handler::openMouse,
        onSelectTvTelemetry = handler::selectTvTelemetry,
        onSwitchApp = handler::switchApp,
        onPullHere = handler::pullHere,
        onStopCasting = handler::stopCasting,
        onCloseApp = handler::closeApp,
        onDismiss = playSheets::closeCastCompanion,
    )
}

private class CastCompanionActionHandler(
    private val connectionId: String,
    private val connUi: com.tinkernorth.dish.ui.connections.ConnectionsUiState,
    private val dispatcher: ShellCommandDispatcher,
    private val nav: com.tinkernorth.dish.ui.common.DishNavigator,
    private val playSheets: PlaySheetsViewModel,
) {
    fun setPrivateListening(enable: Boolean) {
        if (enable) {
            playSheets.onSoundHereToggle(connectionId, currentlyOn = false)
        } else {
            playSheets.onSoundWithScreen(connectionId)
        }
    }

    fun openGamepad() {
        nav.toGamepad(connectionId, GamepadSkin.Xbox)
    }

    fun openMouse() {
        nav.toMouse(connectionId, VIRTUAL_SLOT_ID)
    }

    fun selectTvTelemetry(mode: CastOverlayMode) {
        playSheets.setCastTvOverlay(connectionId, mode)
    }

    fun switchApp(appId: String) {
        dispatcher.handlePlayTile(connectionId, appId, connUi)
    }

    fun pullHere() {
        playSheets.onShowHere(connectionId, dispatcher.buildPlayAutoBindContext(connectionId, connUi))
    }

    fun stopCasting() {
        playSheets.onStopPicture(connectionId)
    }

    fun closeApp(appId: String) {
        playSheets.onCloseApp(connectionId, appId)
    }
}
