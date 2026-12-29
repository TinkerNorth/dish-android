// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayControlsChromeEvent
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlayOverlayEvent
import com.tinkernorth.dish.composer.PlayOverlayFrame
import com.tinkernorth.dish.composer.SoftKeyboardModifierState
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.StreamSoundStrategyPreference
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.overlay.PlayInputRouter
import com.tinkernorth.dish.hotpath.overlay.ScreenMouseTouchEngine
import com.tinkernorth.dish.hotpath.overlay.ViewportCoordinateMapper
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.inputrate.InputRateStore
import com.tinkernorth.dish.source.screen.isUserLocalSoundMuted
import com.tinkernorth.dish.ui.common.FoldAwareSession
import com.tinkernorth.dish.ui.main.overlay.PlaySurfaceAudioPanelCallbacks
import com.tinkernorth.dish.ui.main.overlay.PlaySurfaceMultiStreamPanelCallbacks
import com.tinkernorth.dish.ui.main.overlay.PlaySurfaceOverlayHostCallbacks
import com.tinkernorth.dish.ui.main.overlay.PlaySurfaceVideoPanelCallbacks

internal class PlaySurfaceRuntime(
    val binding: ActivityPlaySurfaceBinding,
    val commandBar: PlaySurfaceCommandBarBinder,
    val media: PlaySurfaceMediaAdapter,
    val input: PlayInputStack,
    val exclusions: PlayGestureExclusionBinder?,
    val foldAwareSession: FoldAwareSession,
) {
    val layers: PlaySurfaceInputLayers get() = input.layers
    val inputBridge: PlaySurfaceInputBridge get() = input.inputBridge
    val mouseEngine: ScreenMouseTouchEngine get() = input.mouseEngine
}

internal class PlaySurfaceRuntimeRequest(
    val context: Context,
    val owner: LifecycleOwner,
    val binding: ActivityPlaySurfaceBinding,
    val connectionId: String,
    val isMoonlight: Boolean,
    val viewModel: PlaySurfaceViewModel,
    val playDeps: PlaySurfaceActivityDeps,
    val baseServices: PlaySurfaceBaseServices,
    val hostHooks: PlaySurfaceHostHooks,
)

internal class PlaySurfaceBaseServices(
    val hub: ConnectionCoordinator,
    val satellite: SatelliteConnectionManager,
    val moonlight: MoonlightConnectionManager,
    val capabilityComposer: CapabilityComposer,
    val inputRateStore: InputRateStore,
    val viewportMapper: ViewportCoordinateMapper,
    val foldAwareSession: FoldAwareSession,
)

internal class PlaySurfaceHostHooks(
    val mediaHost: PlaySurfaceMediaHost,
    val mouseCanvasCallback: PlayMouseCanvasCallback,
    val onLeaveStream: () -> Unit,
    val onToggleSoftKeyboard: () -> Unit,
    val onToggleArranging: (Boolean) -> Unit,
    val onResetZoom: () -> Unit,
    val onPulseMouseDock: (Int) -> Unit,
    val onScrollMouseDock: (Int) -> Unit,
)

internal fun buildPlaySurfaceRuntime(req: PlaySurfaceRuntimeRequest): PlaySurfaceRuntime {
    val isTv = req.playDeps.tvFormFactor.isTelevision
    val inputStack = buildPlayInputStack(req, isTv)
    val cmdDispatcher = PlayCommandBarActionDispatcher(req, inputStack)
    val commandBar =
        PlaySurfaceCommandBarBinder(
            context = req.context,
            binding = req.binding,
            isTelevision = isTv,
            isLocalSoundMuted = cmdDispatcher::isLocalSoundMuted,
            callbacks = cmdDispatcher.toCallbacks(),
        )
    val backend =
        if (req.isMoonlight) {
            MoonlightPlayStreamBackend(req.baseServices.hub, req.baseServices.moonlight)
        } else {
            SatellitePlayStreamBackend(req.baseServices.hub, req.playDeps.screenController, req.playDeps.hostFeaturesStore)
        }
    val media =
        PlaySurfaceMediaAdapter(
            connectionId = req.connectionId,
            backend = backend,
            host = req.hostHooks.mediaHost,
            sink =
                PlayMediaOverlaySink(
                    onPcName = req.viewModel::updatePcName,
                    onStateUpdate = req.viewModel::onMediaUpdate,
                    onSoundOff = req.viewModel::showSoundOff,
                    onSoundFailed = req.viewModel::showSoundFailed,
                ),
        )
    val exclusions = if (!isTv) PlayGestureExclusionBinder(req.context, req.binding.layerContainer) else null
    return PlaySurfaceRuntime(
        binding = req.binding,
        commandBar = commandBar,
        media = media,
        input = inputStack,
        exclusions = exclusions,
        foldAwareSession = req.baseServices.foldAwareSession,
    )
}

internal fun createPlayOverlayHostCallbacks(
    viewModel: PlaySurfaceViewModel,
    playDeps: PlaySurfaceActivityDeps,
    rt: PlaySurfaceRuntime,
    hooks: PlaySurfaceHostHooks,
): PlaySurfaceOverlayHostCallbacks {
    val dispatcher = PlayOverlayHostActionDispatcher(viewModel, playDeps, rt, hooks)
    return dispatcher.toCallbacks()
}

private fun buildPlayInputStack(
    req: PlaySurfaceRuntimeRequest,
    isTv: Boolean,
): PlayInputStack {
    val satSink =
        if (req.isMoonlight) null else SatellitePlayInputSink(req.connectionId, req.baseServices.satellite, req.playDeps.nativeGateway)
    val mlSink = if (req.isMoonlight) MoonlightPlayInputSink(req.connectionId, req.baseServices.moonlight) else null
    val router = PlayInputRouter(isMoonlight = req.isMoonlight, satellite = satSink, moonlight = mlSink)
    val mouseEngine = ScreenMouseTouchEngine(req.baseServices.viewportMapper, router)
    val bridgeSink = PlayBridgeActionSink(req.viewModel, req.binding.root, req.hostHooks.onToggleSoftKeyboard)
    val inputBridge =
        PlaySurfaceInputBridge(
            connectionId = req.connectionId,
            isTelevision = isTv,
            cursorSink = req.binding.playCursorOverlay,
            mapper = req.baseServices.viewportMapper,
            router = router,
            nativeGateway = req.playDeps.nativeGateway,
            sessionSource = LivePlaySessionHandleSource(req.baseServices.satellite, req.playDeps.screenController),
            callbacks = bridgeSink.toCallbacks(),
        )
    req.binding.playImeProxy.imeListener = inputBridge
    val padStores = req.playDeps.padStores
    val stores =
        PlaySurfacePadStores(
            controlModeStore = req.playDeps.controlModeStore,
            inputRateStore = req.baseServices.inputRateStore,
            virtualFeedback = padStores.virtualFeedback,
            micMute = padStores.micMute,
            padArrangements = padStores.padArrangements,
            lastPadSkin = padStores.lastPadSkin,
            mouseSurfaceStore = padStores.mouseSurfaceStore,
            pointerRefusedStore = padStores.pointerRefusedStore,
        )
    val layerDeps =
        PlaySurfaceLayerDeps(
            hub = req.baseServices.hub,
            satellite = req.baseServices.satellite,
            capabilityComposer = req.baseServices.capabilityComposer,
            router = router,
            moonlightSink = mlSink,
            mouseEngine = mouseEngine,
            stores = stores,
        )
    val layers = PlaySurfaceInputLayers(req.owner, req.binding, req.connectionId, layerDeps, req.hostHooks.mouseCanvasCallback)
    return PlayInputStack(inputBridge = inputBridge, layers = layers, mouseEngine = mouseEngine)
}

private class PlayBridgeActionSink(
    private val viewModel: PlaySurfaceViewModel,
    private val rootView: View,
    private val toggleSoftKeyboard: () -> Unit,
) {
    fun summonOverlay() = viewModel.dispatchOverlay(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))

    fun onModifiersChanged(mods: SoftKeyboardModifierState) {
        viewModel.dispatchChrome(PlayControlsChromeEvent.ModifiersChanged(mods))
    }

    fun performContextClickHaptic() {
        rootView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun toCallbacks(): PlayInputBridgeCallbacks =
        PlayInputBridgeCallbacks(
            onSummonOverlay = ::summonOverlay,
            onSessionModeChanged = viewModel::updateSessionMode,
            onRequestToggleKeyboard = toggleSoftKeyboard,
            onModifierStateChanged = ::onModifiersChanged,
            onPerformContextClickHaptic = ::performContextClickHaptic,
        )
}

private class PlayCommandBarActionDispatcher(
    private val req: PlaySurfaceRuntimeRequest,
    private val inputStack: PlayInputStack,
) {
    private val vm: PlaySurfaceViewModel get() = req.viewModel

    fun isLocalSoundMuted(): Boolean = !req.isMoonlight && req.playDeps.screenController.isUserLocalSoundMuted(req.connectionId)

    fun summonOverlay() = vm.dispatchOverlay(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))

    fun dismissOverlay() = vm.dispatchOverlay(PlayOverlayEvent.DismissAll)

    fun closeAppConfirmed(
        app: ScreenApp,
        force: Boolean,
    ) {
        vm.startClosingApp(app, force, ::quitMoonlightIfNeeded)
    }

    private fun quitMoonlightIfNeeded() {
        if (!req.isMoonlight) return
        req.baseServices.moonlight
            .get(req.connectionId)
            ?.host
            ?.value
            ?.let(req.baseServices.moonlight::quitHostApp)
    }

    fun cycleTelemetry() {
        vm.cycleTelemetryMode()
    }

    fun toggleSessionMode() {
        val next = inputStack.inputBridge.toggleSessionMode()
        vm.updateSessionMode(next, announce = true)
    }

    fun openVideoStream() {
        val event = playOverlayEventForPeerOrPush(vm.overlayNav.value, PlayOverlayFrame.VideoStream, PlayOverlayAction.QUALITY)
        vm.dispatchOverlay(event)
    }

    fun openAudioStream() {
        val event = playOverlayEventForPeerOrPush(vm.overlayNav.value, PlayOverlayFrame.AudioStream, PlayOverlayAction.SOUND)
        vm.dispatchOverlay(event)
    }

    fun openMoveScreen() {
        if (!req.isMoonlight) {
            vm.dispatchOverlay(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.MoveScreen, PlayOverlayAction.MOVE_SCREEN))
        }
    }

    fun openViewers() {
        if (!req.isMoonlight) {
            vm.dispatchOverlay(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.ViewersRoster, PlayOverlayAction.VIEWERS))
        }
    }

    fun openControls() =
        vm.dispatchOverlay(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.ControlsQuickPill, PlayOverlayAction.CONTROLS))

    fun toCallbacks(): PlayCommandBarCallbacks =
        PlayCommandBarCallbacks(
            nav =
                PlayCommandBarNavCallbacks(
                    onSummonOverlay = ::summonOverlay,
                    onDismissOverlay = ::dismissOverlay,
                    onLeaveStream = req.hostHooks.onLeaveStream,
                    onCloseAppConfirmed = ::closeAppConfirmed,
                    onCycleTelemetry = ::cycleTelemetry,
                    onMuteSound = vm::muteSoundHere,
                    onRestoreSound = vm::restoreSoundHere,
                    onToggleSessionMode = ::toggleSessionMode,
                ),
            sheets =
                PlayCommandBarSheetCallbacks(
                    onOpenVideoStream = ::openVideoStream,
                    onOpenAudioStream = ::openAudioStream,
                    onOpenMoveScreen = ::openMoveScreen,
                    onOpenViewers = ::openViewers,
                    onOpenControls = ::openControls,
                ),
        )
}

private class PlayOverlayHostActionDispatcher(
    private val viewModel: PlaySurfaceViewModel,
    private val playDeps: PlaySurfaceActivityDeps,
    private val rt: PlaySurfaceRuntime,
    private val hooks: PlaySurfaceHostHooks,
) {
    private val ls: PlayLiveSettingsSession get() = viewModel.liveSettings
    private val store get() = playDeps.controlModeStore

    fun useVirtualSound() = ls.selectSoundStrategy(StreamSoundStrategyPreference.VIRTUAL)

    fun dismissActivePanel() = viewModel.dispatchOverlay(PlayOverlayEvent.BackPressed)

    fun selectMode(mode: PlayControlMode) {
        viewModel.dispatchChrome(PlayControlsChromeEvent.SelectModeByUser(mode))
    }

    fun setPillExpanded(expanded: Boolean) {
        viewModel.dispatchChrome(PlayControlsChromeEvent.SetPillExpanded(expanded))
    }

    fun summonCommandOverlay() = viewModel.dispatchOverlay(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))

    fun toggleMouseDock() = store.setMouseDockVisible(!store.state.value.mouseDockVisible)

    fun toggleNativeTouch() = store.setNativeMultiTouchEnabled(!store.state.value.nativeMultiTouchEnabled)

    fun finishArranging() = hooks.onToggleArranging(false)

    fun toggleDragLock() {
        viewModel.dispatchChrome(PlayControlsChromeEvent.ToggleDragLock)
    }

    fun toCallbacks(): PlaySurfaceOverlayHostCallbacks {
        val chromeCallbacks =
            if (!playDeps.tvFormFactor.isTelevision) buildControlsChromeCallbacks() else null
        return PlaySurfaceOverlayHostCallbacks(
            video =
                PlaySurfaceVideoPanelCallbacks(
                    onOverrideChange = ls::applyLiveVideoOverrideFromStream,
                    onEffectiveChange = ls::applyEffectiveVideoChange,
                    onResetAll = ls::resetVideoLiveToDefaults,
                    onSaveForGame = ls::saveVideoForCurrentGame,
                    onSaveForPc = ls::saveVideoForCurrentPc,
                ),
            audio =
                PlaySurfaceAudioPanelCallbacks(
                    route =
                        PlayAudioRouteCallbacks(
                            onSelectRoute = ls::selectRoute,
                            onConfirmMoveSoundHere = ls::confirmMoveSoundHere,
                            onCancelMoveSoundHere = ls::cancelMoveSoundHere,
                            onSelectLocalMute = ls::selectLocalMute,
                        ),
                    settings =
                        PlayAudioSettingCallbacks(
                            onSelectChannels = ls::selectChannels,
                            onSelectSoundStrategy = ls::selectSoundStrategy,
                            onUseVirtualSound = ::useVirtualSound,
                            onApplyStagedChanges = ls::applyStagedAudioChanges,
                            onDiscardStagedChanges = ls::discardStagedAudioChanges,
                        ),
                    scope =
                        PlayAudioScopeCallbacks(
                            onSaveForGame = ls::saveAudioForCurrentGame,
                            onSaveForPc = ls::saveAudioForCurrentPc,
                            onResetAudioDefaults = ls::resetAudioLiveToDefaults,
                        ),
                ),
            multiStream =
                PlaySurfaceMultiStreamPanelCallbacks(
                    onSelectCastTarget = viewModel::moveToCastTarget,
                    onCycleRosterPolicy = viewModel::cycleRosterPolicy,
                    onRemoveViewer = viewModel::removeViewer,
                    onTogglePanicMute = viewModel::togglePanicMute,
                    onLeaveStream = hooks.onLeaveStream,
                ),
            controlsChrome = chromeCallbacks,
            onDismissActivePanel = ::dismissActivePanel,
        )
    }

    private fun buildControlsChromeCallbacks(): PlayControlsChromeCallbacks =
        PlayControlsChromeCallbacks(
            pill =
                PlayQuickPillCallbacks(
                    onSelectMode = ::selectMode,
                    onSetPillExpanded = ::setPillExpanded,
                    onToggleKeyboard = hooks.onToggleSoftKeyboard,
                    onSummonCommandOverlay = ::summonCommandOverlay,
                    onToggleMouseDock = ::toggleMouseDock,
                    onToggleNativeTouch = ::toggleNativeTouch,
                    onToggleArranging = hooks.onToggleArranging,
                    onResetZoom = hooks.onResetZoom,
                ),
            arrange =
                PlayArrangeCallbacks(
                    onSetOpacity = store::setPadOverlayOpacity,
                    onSetScale = store::setPadOverlayScale,
                    onSetStickBehavior = store::setStickBehavior,
                    onSetHaptics = store::setPadHapticsEnabled,
                    onSetHybridPreset = store::setHybridPreset,
                    onResetOverlayDefaults = store::resetOverlayDefaults,
                    onFinishArranging = ::finishArranging,
                ),
            input =
                PlayInputBarCallbacks(
                    onMouseDockButtonPulse = hooks.onPulseMouseDock,
                    onMouseDockScroll = hooks.onScrollMouseDock,
                    onToggleDragLock = ::toggleDragLock,
                    onTapStickyModifier = rt.inputBridge::tapStickyModifier,
                    onSendSpecialKey = rt.inputBridge::sendSpecialKeyTap,
                    onSendChordShortcut = rt.inputBridge::sendChordShortcut,
                    onToggleKeyboard = hooks.onToggleSoftKeyboard,
                ),
        )
}

internal class PlaySurfaceWindowMediaHost(
    private val onSetPictureStill: (Boolean) -> Unit,
    private val onSetPictureTargetMode: (Int, Int, Int, Boolean) -> Unit,
    private val onClearPictureTargetMode: () -> Unit,
    private val onVideoDims: (Int, Int) -> Unit,
    private val onFit: (StreamVideo) -> Unit,
    private val onSurfaceRate: (Surface?, Int?) -> Unit,
    private val onHdrColorMode: (Boolean) -> Unit,
    private val onClose: (Boolean) -> Unit,
) : PlaySurfaceMediaHost {
    override fun setPictureStill(still: Boolean) = onSetPictureStill(still)

    override fun setPictureTargetMode(
        width: Int,
        height: Int,
        fps: Int,
        hdr10: Boolean,
    ) = onSetPictureTargetMode(width, height, fps, hdr10)

    override fun clearPictureTargetMode() = onClearPictureTargetMode()

    override fun onVideoDimensionsUpdated(
        width: Int,
        height: Int,
    ) = onVideoDims(width, height)

    override fun onFitSurface(video: StreamVideo) = onFit(video)

    override fun applySurfaceFrameRate(
        surface: Surface?,
        fps: Int?,
    ) = onSurfaceRate(surface, fps)

    override fun applyWindowColorMode(hdr10: Boolean) = onHdrColorMode(hdr10)

    override fun onCloseSurface(stopViewer: Boolean) = onClose(stopViewer)
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
internal class PlayCapturedPointerListener(
    private val inputBridge: PlaySurfaceInputBridge,
) : View.OnCapturedPointerListener {
    override fun onCapturedPointer(
        view: View,
        event: MotionEvent,
    ): Boolean = inputBridge.tryHandleHardwareMouseMotion(event, isCaptured = true)
}

internal enum class PlaySurfacePipAction {
    NONE,
    STOP_PICTURE_KEEP_TILE,
    FINISH_AFTER_PIP,
}

internal fun playSurfacePipActionFor(
    inPictureInPicture: Boolean,
    surfaceClosed: Boolean,
): PlaySurfacePipAction =
    when {
        inPictureInPicture && !surfaceClosed -> PlaySurfacePipAction.STOP_PICTURE_KEEP_TILE
        !inPictureInPicture && surfaceClosed -> PlaySurfacePipAction.FINISH_AFTER_PIP
        else -> PlaySurfacePipAction.NONE
    }
