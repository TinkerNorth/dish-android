// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.WindowInsetsCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlayOverlayEvent
import com.tinkernorth.dish.composer.PlayOverlayFrame
import com.tinkernorth.dish.composer.PlayOverlayStackState
import com.tinkernorth.dish.composer.SoftKeyboardModifierState
import com.tinkernorth.dish.composer.reducePlayOverlay
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.overlay.CaptureTransition
import com.tinkernorth.dish.hotpath.overlay.PointerCaptureArbiter
import com.tinkernorth.dish.hotpath.overlay.ViewportCoordinateMapper
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.store.LastPadSkinStore
import com.tinkernorth.dish.source.store.MicMuteStore
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.PadArrangementStore
import com.tinkernorth.dish.source.store.PlayControlModeStore
import com.tinkernorth.dish.source.store.PlayTelemetryPreferenceStore
import com.tinkernorth.dish.source.store.PointerRefusedStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.store.VirtualPadFeedbackStore
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.ui.common.FoldAwareSession
import com.tinkernorth.dish.ui.common.Posture
import com.tinkernorth.dish.ui.common.installImmersiveFrame
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Full-screen video-player play surface (D-91, D-96) hosting a PC's picture on a
 * [android.view.SurfaceView] centered on true black (`dish_picture_ground`) with zero persistent
 * chrome at rest, optional zero-latency View touch layers, translucent Command Overlay, and
 * opt-in 2 Hz Live Telemetry HUD.
 */
@AndroidEntryPoint
class PlaySurfaceActivity : BaseInputOverlayActivity() {
    @Inject lateinit var screenController: ScreenController

    @Inject lateinit var hostFeaturesStore: SatelliteHostFeaturesStore

    @Inject lateinit var virtualFeedback: VirtualPadFeedbackStore

    @Inject lateinit var micMute: MicMuteStore

    @Inject lateinit var padArrangements: PadArrangementStore

    @Inject lateinit var lastPadSkin: LastPadSkinStore

    @Inject lateinit var mouseSurfaceStore: MouseSurfaceStore

    @Inject lateinit var pointerRefusedStore: PointerRefusedStore

    @Inject lateinit var telemetryPreferenceStore: PlayTelemetryPreferenceStore

    @Inject lateinit var tvFormFactor: TvFormFactor

    @Inject lateinit var streamSettingsRepository: StreamSettingsRepository

    @Inject lateinit var viewerDeviceSource: ViewerDeviceSource

    @Inject lateinit var moonlightHostFacts: MoonlightHostFactsStore

    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    @Inject lateinit var controlModeStore: PlayControlModeStore

    private var runtime: PlaySurfaceRuntime? = null

    private val viewportMapper = ViewportCoordinateMapper()
    private val captureArbiter = PointerCaptureArbiter()
    private val lifecycleTracker = PlaySurfaceLifecycleTracker()
    private var overlayNav = PlayOverlayStackState()
    private var preAutoHideMode: PlayControlMode? = null
    private var userExplicitNone: Boolean = false
    private var windowFocused: Boolean = false

    private val pictureLayoutListener = PlayPictureLayoutListener(::fitSurfaceToContainer)
    private val mouseCanvasCallback =
        PlaySurfaceMouseCallback(
            onToggleKeyboard = ::togglePlayKeyboard,
            onSummonOverlay = ::summonCommandOverlayFromChrome,
            onViewportChanged = ::applyCurrentViewportZoom,
        )
    private val pipChangeListener = Consumer<PictureInPictureModeChangedInfo> { info -> handlePipChange(info.isInPictureInPictureMode) }
    private val isMoonlightSession: Boolean get() = connectionId.startsWith(MoonlightConnection.ID_PREFIX)

    override fun rootView(): View = checkNotNull(runtime).binding.root

    override val resendIntervalNs: Long = RESEND_INTERVAL_NS_DEFAULT

    override val showsMicChip: Boolean get() = false

    override val showsStreamingPill: Boolean get() = false

    override val requiresBoundSlot: Boolean get() = false

    override val usesDoubleBackGuard: Boolean get() = false

    override fun installImmersiveInsets(root: View) {
        installImmersiveFrame(root, ::applyPlaySurfaceInsets)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Lock PlaySurfaceActivity and all its Views/Dialogs/Compose sheets to Dark-Cinema (DRIFT-011).
        delegate.localNightMode = AppCompatDelegate.MODE_NIGHT_YES
        super.onCreate(savedInstanceState)
        val resolvedConnectionId = intent.getStringExtra(EXTRA_CONNECTION_ID)
        if (resolvedConnectionId.isNullOrBlank()) {
            finish()
            return
        }
        connectionId = resolvedConnectionId
        val binding = ActivityPlaySurfaceBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val initialMode =
            resolveInitialPlayControlMode(
                isTelevision = tvFormFactor.isTelevision,
                savedInstanceState = savedInstanceState,
                stateModeKey = STATE_PLAY_MODE,
                intent = intent,
                extraLayerKey = EXTRA_PLAY_LAYER,
                storedMode = controlModeStore.modeFor(connectionId, currentActiveAppId()),
            )
        val rt = buildPlaySurfaceRuntime(binding, initialMode)
        runtime = rt
        installBaseScaffolding()
        setPointerCaptureArbiter(::reconcilePointerCapture)
        bindPlaySurfaceRuntime(rt, initialMode)
    }

    private fun bindPlaySurfaceRuntime(
        rt: PlaySurfaceRuntime,
        initialMode: PlayControlMode,
    ) {
        val binding = rt.binding
        rt.overlay.setComposeQuickPillOwned(rt.chromeController != null)
        rt.layers.install(initialMode)
        rt.chromeController?.install(initialMode)
        syncUiAdpfFrameLoop()
        rt.overlay.bindActions(createOverlayActions(rt))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            binding.root.setOnCapturedPointerListener(PlayCapturedPointerListener(rt.inputBridge))
        }
        binding.pictureSurfaceView.holder.addCallback(rt.media)
        binding.pictureFrame.addOnLayoutChangeListener(pictureLayoutListener)
        binding.pictureFrame.setOnClickListener { toggleCommandOverlayFromSurface() }
        addOnPictureInPictureModeChangedListener(pipChangeListener)
        onBackPressedDispatcher.addCallback(this) { onPlaySurfaceBackPressed() }
        startPlayMediaObservers(
            owner = this,
            isMoonlightSession = isMoonlightSession,
            connectionId = connectionId,
            moonlight = moonlight,
            screenController = screenController,
            media = rt.media,
            viewerPollMs = VIEWER_POLL_MS,
            fastPollMs = FAST_POLL_MS,
            onFastPoll = ::pollFastSurfaceState,
        )
        if (!tvFormFactor.isTelevision) {
            startPlayControlSurfaceObservers(
                owner = this,
                controlModeStore = controlModeStore,
                foldAwareSession = rt.foldAwareSession,
                gamepadRegistry = gamepadRegistry,
                chromeController = { runtime?.chromeController },
                onPosture = ::applyFoldablePosture,
                onPeripheralChanged = ::handlePeripheralAttachmentChanged,
                onHardwareMouseChanged = ::onHardwareMouseChanged,
            )
        }
    }

    private fun buildPlaySurfaceRuntime(
        binding: ActivityPlaySurfaceBinding,
        initialMode: PlayControlMode,
    ): PlaySurfaceRuntime {
        val overlay = createOverlay(binding, legacyLayerForMode(initialMode))
        val media =
            PlaySurfaceMediaController(
                activity = this,
                binding = binding,
                connectionId = connectionId,
                isMoonlightSession = isMoonlightSession,
                overlay = overlay,
                viewportMapper = viewportMapper,
                host =
                    PlayMediaHostCallbacks(
                        setPictureStill = ::setPictureStill,
                        setPictureTargetMode = ::setPictureTargetMode,
                        clearPictureTargetMode = ::clearPictureTargetMode,
                        onVideoDimensionsUpdated = ::onVideoDimensionsUpdated,
                        onCloseSurface = ::closePlaySurface,
                    ),
            )
        val sheets = createSheetControllers(overlay, media)
        val stack =
            createPlayInputStack(
                activity = this,
                binding = binding,
                connectionId = connectionId,
                isMoonlightSession = isMoonlightSession,
                viewportMapper = viewportMapper,
                bridgeCallbacks =
                    PlayInputBridgeCallbacks(
                        onSummonOverlay = ::summonCommandOverlayFromChrome,
                        onSessionModeChanged = overlay::updateSessionMode,
                        onRequestToggleKeyboard = ::togglePlayKeyboard,
                        onModifierStateChanged = ::onStickyModifierStateChanged,
                    ),
                chromeCallbacks =
                    PlayChromeCallbacks(
                        onSelectMode = ::selectControlModeByUser,
                        onSetArranging = ::setPadArranging,
                        onSummonOverlay = ::summonCommandOverlayFromChrome,
                        onViewportReset = ::applyCurrentViewportZoom,
                        onReconcileCapture = ::reconcilePointerCapture,
                    ),
                mouseCanvasCallback = mouseCanvasCallback,
            )
        return PlaySurfaceRuntime(
            binding = binding,
            overlay = overlay,
            media = media,
            sheets = sheets,
            input = stack,
            foldAwareSession = FoldAwareSession(this, this),
        )
    }

    private fun createSheetControllers(
        overlay: PlaySurfacePillController,
        media: PlaySurfaceMediaController,
    ): PlaySurfaceSheetControllers {
        val quickSettings =
            createPlayQuickSettingsController(
                activity = this,
                connectionId = connectionId,
                isMoonlight = isMoonlightSession,
                overlay = overlay,
                onLiveFormatReconfigure = media::onLiveFormatReconfigureStarted,
                onDismissOverlay = ::onChildOverlayBack,
            )
        val audioStream =
            createPlayAudioStreamController(
                activity = this,
                connectionId = connectionId,
                isMoonlight = isMoonlightSession,
                quickSettings = quickSettings,
                overlay = overlay,
                onDismissOverlay = ::onChildOverlayBack,
            )
        val multiStreamController =
            PlaySurfaceMultiStreamController(
                activity = this,
                connectionId = connectionId,
                screenController = screenController,
                onMovedToCast = ::closeWithoutLastPicture,
                onLeaveStream = ::leaveAndStopPicture,
                onDismissOverlay = ::onChildOverlayBack,
            )
        return PlaySurfaceSheetControllers(quickSettings, audioStream, multiStreamController)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val rt = runtime ?: return
        outState.putString(STATE_PLAY_LAYER, rt.layers.activeLayer.name)
        outState.putString(STATE_PLAY_MODE, rt.layers.activeMode.wireId)
    }

    override fun onStart() {
        super.onStart()
        val shouldRestoreMedia = lifecycleTracker.onStart()
        val rt = runtime ?: return
        viewerDeviceSource.observeDisplay(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else null)
        applyPlayDisplayLowLatency(window, true)
        if (shouldRestoreMedia) {
            rt.media.restoreAfterTransientStop()
        }
        rt.inputBridge.setSurfaceActive(active = true, overlayOpen = rt.overlay.isOverlayOpen)
        rt.layers.onStart()
        reconcilePointerCapture()
    }

    override fun onResume() {
        super.onResume()
        lifecycleTracker.onResume()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        lifecycleTracker.onUserLeaveHint(inPictureInPictureMode = isInPictureInPictureMode)
    }

    override fun onStop() {
        val rt = runtime
        if (rt != null) {
            rt.quickSettings.close(rt.binding.playQuickSettingsContainer)
            rt.audioStream.close(rt.binding.playAudioStreamContainer)
            rt.multiStreamController.closeAll(rt.binding.playDestinationContainer, rt.binding.playRosterContainer)
            rt.overlay.dismissPopups()
            overlayNav = PlayOverlayStackState()
            rt.layers.onStop()
        }
        val stopAction =
            lifecycleTracker.onStop(
                isFinishing = isFinishing,
                isChangingConfigurations = isChangingConfigurations,
            )
        applyPlayDisplayLowLatency(window, false)
        clearPictureTargetMode()
        rt?.media?.applyWindowColorMode(hdr10 = false)
        rt?.inputBridge?.reset()
        when (stopAction) {
            PlaySurfaceStopAction.STOP_VIEWER_AND_CLOSE -> closePlaySurface(stopViewer = true)
            PlaySurfaceStopAction.DETACH_SURFACE_TRANSIENT -> rt?.media?.detachSurface()
            PlaySurfaceStopAction.KEEP_ALIVE_CONFIG_CHANGE -> Unit
        }
        super.onStop()
    }

    override fun onDestroy() {
        removeOnPictureInPictureModeChangedListener(pipChangeListener)
        applyPlayDisplayLowLatency(window, false)
        val rt = runtime
        runtime = null
        if (rt != null) {
            val binding = rt.binding
            binding.pictureSurfaceView.holder.removeCallback(rt.media)
            binding.pictureFrame.removeOnLayoutChangeListener(pictureLayoutListener)
            rt.media.detachSurface()
            rt.chromeController?.dispose()
            rt.multiStreamController.dispose()
            rt.audioStream.dispose()
            rt.quickSettings.dispose()
            rt.overlay.dispose()
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        windowFocused = hasFocus
        val rt = runtime ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            captureArbiter.syncCaptureHeld(rt.binding.root.hasPointerCapture())
        }
        reconcilePointerCapture()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val rt = runtime ?: return super.dispatchKeyEvent(event)
        val childSheetOpen =
            (overlayNav.isAnyOpen && !overlayNav.isCommandOverlayActive) ||
                rt.audioStream.isOpen ||
                rt.quickSettings.isOpen ||
                rt.multiStreamController.isAnyOpen
        return routePlaySurfaceKeyEvent(
            event = event,
            isTelevision = tvFormFactor.isTelevision,
            childSheetOpen = childSheetOpen,
            overlay = rt.overlay,
            inputBridge = rt.inputBridge,
            onLeave = ::leaveAndStopPicture,
            superDispatch = { super.dispatchKeyEvent(event) },
        )
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val rt = runtime ?: return super.dispatchGenericMotionEvent(event)
        val blocking = isAnyBlockingChromeOpen()
        if (!blocking && rt.inputBridge.tryHandleHardwareMouseMotion(event, isCaptured = false)) {
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun onPlaySurfaceBackPressed() {
        val rt = runtime ?: return
        when {
            rt.overlay.isDialogOpen -> Unit
            overlayNav.isAnyOpen -> dispatchOverlayNav(PlayOverlayEvent.BackPressed)
            rt.overlay.isOverlayOpen -> {
                rt.overlay.dismissOverlay()
                reconcilePointerCapture()
            }
            rt.chromeController?.closeTransientChrome() == true -> Unit
            else -> dispatchOverlayNav(PlayOverlayEvent.BackPressed)
        }
    }

    private fun summonCommandOverlayFromChrome() {
        dispatchOverlayNav(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))
    }

    private fun onChildOverlayBack() {
        if (overlayNav.isAnyOpen && !overlayNav.isCommandOverlayActive) {
            dispatchOverlayNav(PlayOverlayEvent.BackPressed)
        } else {
            reconcilePointerCapture()
        }
    }

    private fun dispatchOverlayNav(event: PlayOverlayEvent) {
        val rt = runtime ?: return
        val reduction = reducePlayOverlay(overlayNav, event)
        overlayNav = reduction.state
        syncPlayOverlayViewsFromStack(
            targets =
                PlayOverlaySyncTargets(
                    binding = rt.binding,
                    overlay = rt.overlay,
                    quickSettings = rt.quickSettings,
                    audioStream = rt.audioStream,
                    multiStream = rt.multiStreamController,
                    chromeController = rt.chromeController,
                    onReconcilePointerCapture = ::reconcilePointerCapture,
                ),
            stack = reduction.state,
            effects = reduction.effects,
        )
    }

    override fun resendOneIfReady() {
        runtime?.layers?.resendIfReady(::resendDue)
    }

    private fun createOverlay(
        binding: ActivityPlaySurfaceBinding,
        initialLayer: PlayLayer,
    ): PlaySurfacePillController {
        val overlay =
            PlaySurfacePillController(
                activity = this,
                binding = binding,
                isTelevision = tvFormFactor.isTelevision,
                isSatellite = !isMoonlightSession,
                isLocalSoundMuted = { !isMoonlightSession && screenController.isUserLocalSoundMuted(connectionId) },
            )
        overlay.install(
            initialLayer = initialLayer,
            initialTelemetryMode = telemetryPreferenceStore.mode,
            pcName = hub.summary(connectionId)?.label.orEmpty(),
        )
        return overlay
    }

    private fun createOverlayActions(rt: PlaySurfaceRuntime): PlayPillActions =
        PlayPillActions(
            onLeaveStream = ::leaveAndStopPicture,
            onSelectLayer = ::switchPlayLayer,
            onMuteSound = rt.media::muteSoundHere,
            onRestoreSound = rt.media::requestSoundHere,
            onCycleTelemetry = telemetryPreferenceStore::cycleMode,
            onCloseAppConfirmed = rt.media::closeAppOnPc,
            onToggleSessionMode = rt.inputBridge::toggleSessionMode,
            onOverlayDismissed = ::onCommandOverlayDismissed,
            sheets =
                PlayPillSheetActions(
                    onOpenStreamQuality = ::openStreamQualityOverlay,
                    onOpenAudioStream = ::openAudioStreamOverlay,
                    onOpenMoveScreen = ::openMoveScreenOverlay,
                    onOpenViewers = ::openViewersOverlay,
                    onOpenControlsStrip = ::openControlsStrip,
                ),
        )

    private fun applyPlaySurfaceInsets(
        view: View,
        insets: WindowInsetsCompat,
    ): WindowInsetsCompat =
        applyPlaySurfaceWindowInsets(
            isTelevision = tvFormFactor.isTelevision,
            overlay = runtime?.overlay,
            chromeController = runtime?.chromeController,
            view = view,
            insets = insets,
        )

    private fun onHardwareMouseChanged(connected: Boolean) {
        if (connected) Unit
        handlePeripheralAttachmentChanged()
        reconcilePointerCapture()
    }

    private fun applyFoldablePosture(posture: Posture) {
        val rt = runtime ?: return
        applyPlayFoldablePosture(rt.binding, posture)
        fitSurfaceToContainer()
    }

    private fun handlePeripheralAttachmentChanged() {
        val rt = runtime ?: return
        if (tvFormFactor.isTelevision) return
        val hasPad = gamepadRegistry.hasRealPhysicalGamepadNow()
        val hasPeripheral = hasPad || gamepadRegistry.hasHardwareMouse.value
        val active = rt.layers.activeMode
        val shouldRestore = !hasPeripheral && active == PlayControlMode.NONE && !userExplicitNone
        if (hasPeripheral && active != PlayControlMode.NONE) {
            preAutoHideMode = active
            animateAutoHideTouchControlsForPeripheral(this, rt.binding, gamepadRegistry, hasPad, PAD_AUTO_HIDE_FADE_MS) {
                applyControlMode(PlayControlMode.NONE, persist = false)
            }
        } else if (shouldRestore) {
            val restore = preAutoHideMode
            if (restore != null) {
                preAutoHideMode = null
                val padLayer = rt.binding.playGamepadLayer
                padLayer.animate().cancel()
                padLayer.alpha = 1f
                applyControlMode(restore, persist = false)
            }
        }
    }

    private fun selectControlModeByUser(mode: PlayControlMode) {
        userExplicitNone = mode == PlayControlMode.NONE
        preAutoHideMode = null
        applyControlMode(mode, persist = true)
    }

    private fun applyControlMode(
        mode: PlayControlMode,
        persist: Boolean,
    ) {
        val rt = runtime ?: return
        rt.layers.setMode(mode)
        rt.overlay.onLayerChanged(rt.layers.activeLayer)
        rt.chromeController?.updateActiveMode(mode)
        syncUiAdpfFrameLoop()
        if (persist) controlModeStore.setModeFor(connectionId, currentActiveAppId(), mode)
    }

    private fun syncUiAdpfFrameLoop() {
        val rt = runtime
        val interactiveUiActive =
            (rt != null && rt.layers.activeMode != PlayControlMode.NONE) ||
                isAnyBlockingChromeOpen()
        setUiAdpfFrameLoopEnabled(interactiveUiActive)
    }

    private fun setPadArranging(enabled: Boolean) {
        runtime?.layers?.setArranging(enabled)
    }

    private fun openControlsStrip() {
        dispatchOverlayNav(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.ControlsQuickPill, PlayOverlayAction.CONTROLS))
    }

    private fun togglePlayKeyboard() {
        runtime?.chromeController?.toggleSoftKeyboard()
    }

    private fun switchPlayLayer(layer: PlayLayer) = selectControlModeByUser(modeForLegacyLayer(layer))

    private fun onStickyModifierStateChanged(mods: SoftKeyboardModifierState) {
        runtime?.chromeController?.updateModifierState(mods)
    }

    private fun currentActiveAppId(): String? =
        if (isMoonlightSession) {
            moonlight.get(connectionId)?.sessionAppId
        } else {
            screenController.screens
                .screenOf(connectionId)
                ?.state
                ?.app
                ?.id
        }

    private fun isAnyBlockingChromeOpen(): Boolean {
        val rt = runtime ?: return overlayNav.isAnyOpen
        return overlayNav.isAnyOpen ||
            rt.overlay.isOverlayOpen ||
            rt.overlay.isDialogOpen ||
            rt.quickSettings.isOpen ||
            rt.audioStream.isOpen ||
            rt.multiStreamController.isAnyOpen ||
            rt.chromeController?.isArranging == true ||
            rt.chromeController?.isImeVisible == true
    }

    private fun reconcilePointerCapture() {
        val rt = runtime ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val transition =
            captureArbiter.reconcile(
                windowHasFocus = windowFocused,
                padTouchpadNeedsCapture = padTouchpadNeedsCapture(),
                hardwareMouseConnected = gamepadRegistry.hasHardwareMouse.value,
                chromeOrImeBlocking = isAnyBlockingChromeOpen(),
            )
        when (transition) {
            CaptureTransition.REQUEST -> rt.binding.root.requestPointerCapture()
            CaptureTransition.RELEASE -> rt.binding.root.releasePointerCapture()
            CaptureTransition.NONE -> Unit
        }
        syncUiAdpfFrameLoop()
    }

    private fun onCommandOverlayDismissed() {
        if (overlayNav.isCommandOverlayActive) {
            overlayNav = PlayOverlayStackState()
            reconcilePointerCapture()
        }
    }

    private fun toggleCommandOverlayFromSurface() {
        val rt = runtime ?: return
        if (overlayNav.isAnyOpen || rt.overlay.isOverlayOpen) {
            dispatchOverlayNav(PlayOverlayEvent.DismissAll)
        } else {
            dispatchOverlayNav(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))
        }
    }

    private fun openStreamQualityOverlay() {
        dispatchOverlayNav(playOverlayEventForPeerOrPush(overlayNav, PlayOverlayFrame.VideoStream, PlayOverlayAction.QUALITY))
    }

    private fun openAudioStreamOverlay() {
        dispatchOverlayNav(playOverlayEventForPeerOrPush(overlayNav, PlayOverlayFrame.AudioStream, PlayOverlayAction.SOUND))
    }

    private fun openMoveScreenOverlay() {
        if (!isMoonlightSession && runtime != null) {
            dispatchOverlayNav(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.MoveScreen, PlayOverlayAction.MOVE_SCREEN))
        }
    }

    private fun openViewersOverlay() {
        if (!isMoonlightSession && runtime != null) {
            dispatchOverlayNav(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.ViewersRoster, PlayOverlayAction.VIEWERS))
        }
    }

    private fun pollFastSurfaceState() {
        val rt = runtime ?: return
        if (rt.media.surfaceClosed) return
        rt.chromeController?.updateOverlayOpen(rt.overlay.isOverlayOpen)
        rt.inputBridge.pollFastState(overlayOrDialogOpen = isAnyBlockingChromeOpen())
    }

    private fun onVideoDimensionsUpdated(
        width: Int,
        height: Int,
    ) {
        runtime?.inputBridge?.updateVideoDimensions(width, height)
    }

    private fun fitSurfaceToContainer() {
        val rt = runtime ?: return
        rt.media.fitSurfaceToContainer()
        rt.chromeController?.applyGestureExclusions()
    }

    private fun applyCurrentViewportZoom() {
        val rt = runtime ?: return
        rt.media.applyCurrentViewportZoom()
        rt.chromeController?.updateZoomState(viewportMapper.isZoomed)
    }

    private fun handlePipChange(inPictureInPicture: Boolean) {
        val rt = runtime ?: return
        when (playSurfacePipActionFor(inPictureInPicture, rt.media.surfaceClosed)) {
            PlaySurfacePipAction.STOP_PICTURE_KEEP_TILE -> stopPictureForPipTile(rt)
            PlaySurfacePipAction.FINISH_AFTER_PIP -> if (!isFinishing) finish()
            PlaySurfacePipAction.NONE -> Unit
        }
    }

    private fun stopPictureForPipTile(rt: PlaySurfaceRuntime) {
        if (rt.media.surfaceClosed) return
        teardownPlayDisplayAndColor(rt)
        rt.quickSettings.close(rt.binding.playQuickSettingsContainer)
        rt.audioStream.close(rt.binding.playAudioStreamContainer)
        rt.overlay.dismissPopups()
        overlayNav = PlayOverlayStackState()
        rt.layers.onStop()
        hidePlayChromeForPipTile(rt.binding)
        rt.media.stopActiveStreamViewer()
    }

    private fun leaveAndStopPicture() = closePlaySurface(stopViewer = true)

    private fun closeWithoutLastPicture() = closePlaySurface(stopViewer = false)

    private fun closePlaySurface(stopViewer: Boolean) {
        val rt = runtime ?: return
        if (rt.media.surfaceClosed) return
        teardownPlayDisplayAndColor(rt)
        rt.binding.pictureSurfaceView.visibility = View.INVISIBLE
        if (stopViewer) rt.media.stopActiveStreamViewer()
        if (!isFinishing) finish()
    }

    private fun teardownPlayDisplayAndColor(rt: PlaySurfaceRuntime) {
        rt.media.surfaceClosed = true
        applyPlayDisplayLowLatency(window, false)
        clearPictureTargetMode()
        rt.media.applyWindowColorMode(hdr10 = false)
        rt.media.detachSurface()
    }

    companion object {
        const val EXTRA_CONNECTION_ID = BaseInputOverlayActivity.EXTRA_CONNECTION_ID
        const val EXTRA_PLAY_LAYER = "extra_play_layer"

        private const val STATE_PLAY_LAYER = "state_play_layer"
        private const val STATE_PLAY_MODE = "state_play_mode"
        private const val VIEWER_POLL_MS = 500L
        private const val FAST_POLL_MS = 16L
        private const val PAD_AUTO_HIDE_FADE_MS = 200L
    }
}

private class PlaySurfaceSheetControllers(
    val quickSettings: PlayQuickSettingsController,
    val audioStream: PlayAudioStreamController,
    val multiStreamController: PlaySurfaceMultiStreamController,
)

private class PlaySurfaceRuntime(
    val binding: ActivityPlaySurfaceBinding,
    val overlay: PlaySurfacePillController,
    val media: PlaySurfaceMediaController,
    val sheets: PlaySurfaceSheetControllers,
    val input: PlayInputStack,
    val foldAwareSession: FoldAwareSession,
) {
    val layers: PlaySurfaceInputLayers get() = input.layers
    val inputBridge: PlaySurfaceInputBridge get() = input.inputBridge
    val chromeController: PlaySurfaceChromeController? get() = input.chromeController
    val quickSettings: PlayQuickSettingsController get() = sheets.quickSettings
    val audioStream: PlayAudioStreamController get() = sheets.audioStream
    val multiStreamController: PlaySurfaceMultiStreamController get() = sheets.multiStreamController
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
private class PlayCapturedPointerListener(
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
