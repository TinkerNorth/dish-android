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

    private lateinit var binding: ActivityPlaySurfaceBinding
    private lateinit var layers: PlaySurfaceInputLayers
    private lateinit var overlay: PlaySurfacePillController
    private lateinit var media: PlaySurfaceMediaController
    private lateinit var inputBridge: PlaySurfaceInputBridge
    private lateinit var quickSettings: PlayQuickSettingsController
    private lateinit var audioStream: PlayAudioStreamController
    private lateinit var multiStreamController: PlaySurfaceMultiStreamController
    private lateinit var foldAwareSession: FoldAwareSession
    private var chromeController: PlaySurfaceChromeController? = null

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

    override fun rootView(): View = binding.root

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
        if (intent.getStringExtra(EXTRA_CONNECTION_ID).isNullOrBlank()) {
            finish()
            return
        }
        binding = ActivityPlaySurfaceBinding.inflate(layoutInflater)
        setContentView(binding.root)
        installBaseScaffolding()
        setPointerCaptureArbiter(::reconcilePointerCapture)

        val initialMode =
            resolveInitialPlayControlMode(
                isTelevision = tvFormFactor.isTelevision,
                savedInstanceState = savedInstanceState,
                stateModeKey = STATE_PLAY_MODE,
                intent = intent,
                extraLayerKey = EXTRA_PLAY_LAYER,
                storedMode = controlModeStore.modeFor(connectionId, currentActiveAppId()),
            )
        installOverlay(legacyLayerForMode(initialMode))
        installMediaAndSessionControllers()
        installInputAndChromeStack(initialMode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            binding.root.setOnCapturedPointerListener(PlayCapturedPointerListener(inputBridge))
        }
        foldAwareSession = FoldAwareSession(this, this)
        binding.pictureSurfaceView.holder.addCallback(media)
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
            media = media,
            viewerPollMs = VIEWER_POLL_MS,
            fastPollMs = FAST_POLL_MS,
            onFastPoll = ::pollFastSurfaceState,
        )
        if (!tvFormFactor.isTelevision) {
            startPlayControlSurfaceObservers(
                owner = this,
                controlModeStore = controlModeStore,
                foldAwareSession = foldAwareSession,
                gamepadRegistry = gamepadRegistry,
                chromeController = { chromeController },
                onPosture = ::applyFoldablePosture,
                onPeripheralChanged = ::handlePeripheralAttachmentChanged,
                onHardwareMouseChanged = ::onHardwareMouseChanged,
            )
        }
    }

    private fun installMediaAndSessionControllers() {
        media =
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
        quickSettings =
            createPlayQuickSettingsController(
                activity = this,
                connectionId = connectionId,
                isMoonlight = isMoonlightSession,
                overlay = overlay,
                onLiveFormatReconfigure = media::onLiveFormatReconfigureStarted,
                onDismissOverlay = ::onChildOverlayBack,
            )
        audioStream =
            createPlayAudioStreamController(
                activity = this,
                connectionId = connectionId,
                isMoonlight = isMoonlightSession,
                quickSettings = quickSettings,
                overlay = overlay,
                onDismissOverlay = ::onChildOverlayBack,
            )
        multiStreamController =
            PlaySurfaceMultiStreamController(
                activity = this,
                connectionId = connectionId,
                screenController = screenController,
                onMovedToCast = ::closeWithoutLastPicture,
                onLeaveStream = ::leaveAndStopPicture,
                onDismissOverlay = ::onChildOverlayBack,
            )
    }

    private fun installInputAndChromeStack(initialMode: PlayControlMode) {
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
        inputBridge = stack.inputBridge
        layers = stack.layers
        chromeController = stack.chromeController
        overlay.setComposeQuickPillOwned(chromeController != null)
        layers.install(initialMode)
        chromeController?.install(initialMode)
        syncUiAdpfFrameLoop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::layers.isInitialized) {
            outState.putString(STATE_PLAY_LAYER, layers.activeLayer.name)
            outState.putString(STATE_PLAY_MODE, layers.activeMode.wireId)
        }
    }

    override fun onStart() {
        super.onStart()
        val shouldRestoreMedia = lifecycleTracker.onStart()
        if (!::layers.isInitialized) return
        viewerDeviceSource.observeDisplay(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else null)
        applyPlayDisplayLowLatency(window, true)
        if (shouldRestoreMedia && ::media.isInitialized) {
            media.restoreAfterTransientStop()
        }
        inputBridge.setSurfaceActive(active = true, overlayOpen = overlay.isOverlayOpen)
        layers.onStart()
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
        if (::quickSettings.isInitialized) quickSettings.close(binding.playQuickSettingsContainer)
        if (::audioStream.isInitialized) audioStream.close(binding.playAudioStreamContainer)
        if (::multiStreamController.isInitialized) {
            multiStreamController.closeAll(binding.playDestinationContainer, binding.playRosterContainer)
        }
        if (::overlay.isInitialized) overlay.dismissPopups()
        overlayNav = PlayOverlayStackState()
        if (::layers.isInitialized) layers.onStop()
        val stopAction =
            lifecycleTracker.onStop(
                isFinishing = isFinishing,
                isChangingConfigurations = isChangingConfigurations,
            )
        applyPlayDisplayLowLatency(window, false)
        clearPictureTargetMode()
        if (::media.isInitialized) media.applyWindowColorMode(hdr10 = false)
        if (::inputBridge.isInitialized) inputBridge.reset()
        when (stopAction) {
            PlaySurfaceStopAction.STOP_VIEWER_AND_CLOSE -> closePlaySurface(stopViewer = true)
            PlaySurfaceStopAction.DETACH_SURFACE_TRANSIENT -> if (::media.isInitialized) media.detachSurface()
            PlaySurfaceStopAction.KEEP_ALIVE_CONFIG_CHANGE -> Unit
        }
        super.onStop()
    }

    override fun onDestroy() {
        removeOnPictureInPictureModeChangedListener(pipChangeListener)
        applyPlayDisplayLowLatency(window, false)
        if (::binding.isInitialized && ::media.isInitialized) {
            binding.pictureSurfaceView.holder.removeCallback(media)
            binding.pictureFrame.removeOnLayoutChangeListener(pictureLayoutListener)
        }
        if (::media.isInitialized) media.detachSurface()
        chromeController?.dispose()
        if (::multiStreamController.isInitialized) multiStreamController.dispose()
        if (::audioStream.isInitialized) audioStream.dispose()
        if (::quickSettings.isInitialized) quickSettings.dispose()
        if (::overlay.isInitialized) overlay.dispose()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        windowFocused = hasFocus
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && ::binding.isInitialized) {
            captureArbiter.syncCaptureHeld(binding.root.hasPointerCapture())
        }
        reconcilePointerCapture()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val childSheetOpen =
            (overlayNav.isAnyOpen && !overlayNav.isCommandOverlayActive) ||
                (::audioStream.isInitialized && audioStream.isOpen) ||
                (::quickSettings.isInitialized && quickSettings.isOpen) ||
                (::multiStreamController.isInitialized && multiStreamController.isAnyOpen)
        return routePlaySurfaceKeyEvent(
            event = event,
            isTelevision = tvFormFactor.isTelevision,
            childSheetOpen = childSheetOpen,
            overlay = overlay,
            inputBridge = inputBridge,
            onLeave = ::leaveAndStopPicture,
            superDispatch = { super.dispatchKeyEvent(event) },
        )
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val blocking = isAnyBlockingChromeOpen()
        if (!blocking && ::inputBridge.isInitialized && inputBridge.tryHandleHardwareMouseMotion(event, isCaptured = false)) {
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun onPlaySurfaceBackPressed() {
        if (overlay.isDialogOpen) return
        if (overlayNav.isAnyOpen) {
            dispatchOverlayNav(PlayOverlayEvent.BackPressed)
            return
        }
        if (overlay.isOverlayOpen) {
            overlay.dismissOverlay()
            reconcilePointerCapture()
            return
        }
        if (chromeController?.closeTransientChrome() == true) return
        dispatchOverlayNav(PlayOverlayEvent.BackPressed)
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
        val reduction = reducePlayOverlay(overlayNav, event)
        overlayNav = reduction.state
        syncPlayOverlayViewsFromStack(
            targets =
                PlayOverlaySyncTargets(
                    binding = binding,
                    overlay = overlay,
                    quickSettings = if (::quickSettings.isInitialized) quickSettings else null,
                    audioStream = if (::audioStream.isInitialized) audioStream else null,
                    multiStream = if (::multiStreamController.isInitialized) multiStreamController else null,
                    chromeController = chromeController,
                    onReconcilePointerCapture = ::reconcilePointerCapture,
                ),
            stack = reduction.state,
            effects = reduction.effects,
        )
    }

    override fun resendOneIfReady() = layers.resendIfReady(::resendDue)

    private fun installOverlay(initialLayer: PlayLayer) {
        overlay =
            PlaySurfacePillController(
                activity = this,
                binding = binding,
                actions =
                    PlayPillActions(
                        onLeaveStream = ::leaveAndStopPicture,
                        onSelectLayer = ::switchPlayLayer,
                        onMuteSound = media::muteSoundHere,
                        onRestoreSound = media::requestSoundHere,
                        onCycleTelemetry = telemetryPreferenceStore::cycleMode,
                        onCloseAppConfirmed = media::closeAppOnPc,
                        onToggleSessionMode = inputBridge::toggleSessionMode,
                        onOverlayDismissed = ::onCommandOverlayDismissed,
                        sheets =
                            PlayPillSheetActions(
                                onOpenStreamQuality = ::openStreamQualityOverlay,
                                onOpenAudioStream = ::openAudioStreamOverlay,
                                onOpenMoveScreen = ::openMoveScreenOverlay,
                                onOpenViewers = ::openViewersOverlay,
                                onOpenControlsStrip = ::openControlsStrip,
                            ),
                    ),
                isTelevision = tvFormFactor.isTelevision,
                isSatellite = !isMoonlightSession,
                isLocalSoundMuted = { !isMoonlightSession && screenController.isUserLocalSoundMuted(connectionId) },
            )
        overlay.install(
            initialLayer = initialLayer,
            initialTelemetryMode = telemetryPreferenceStore.mode,
            pcName = hub.summary(connectionId)?.label.orEmpty(),
        )
    }

    private fun applyPlaySurfaceInsets(
        view: View,
        insets: WindowInsetsCompat,
    ): WindowInsetsCompat =
        applyPlaySurfaceWindowInsets(
            isTelevision = tvFormFactor.isTelevision,
            overlay = if (::overlay.isInitialized) overlay else null,
            chromeController = chromeController,
            view = view,
            insets = insets,
        )

    private fun onHardwareMouseChanged(connected: Boolean) {
        if (connected) Unit
        handlePeripheralAttachmentChanged()
        reconcilePointerCapture()
    }

    private fun applyFoldablePosture(posture: Posture) {
        applyPlayFoldablePosture(binding, posture)
        fitSurfaceToContainer()
    }

    private fun handlePeripheralAttachmentChanged() {
        if (tvFormFactor.isTelevision || !::layers.isInitialized) return
        val hasPad = gamepadRegistry.hasRealPhysicalGamepadNow()
        val hasPeripheral = hasPad || gamepadRegistry.hasHardwareMouse.value
        val active = layers.activeMode
        val shouldRestore = !hasPeripheral && active == PlayControlMode.NONE && !userExplicitNone
        if (hasPeripheral && active != PlayControlMode.NONE) {
            preAutoHideMode = active
            animateAutoHideTouchControlsForPeripheral(this, binding, gamepadRegistry, hasPad, PAD_AUTO_HIDE_FADE_MS) {
                applyControlMode(PlayControlMode.NONE, persist = false)
            }
        } else if (shouldRestore) {
            val restore = preAutoHideMode
            if (restore != null) {
                preAutoHideMode = null
                binding.playGamepadLayer.animate().cancel()
                binding.playGamepadLayer.alpha = 1f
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
        layers.setMode(mode)
        overlay.onLayerChanged(layers.activeLayer)
        chromeController?.updateActiveMode(mode)
        syncUiAdpfFrameLoop()
        if (persist) controlModeStore.setModeFor(connectionId, currentActiveAppId(), mode)
    }

    private fun syncUiAdpfFrameLoop() {
        val interactiveUiActive =
            (::layers.isInitialized && layers.activeMode != PlayControlMode.NONE) ||
                isAnyBlockingChromeOpen()
        setUiAdpfFrameLoopEnabled(interactiveUiActive)
    }

    private fun setPadArranging(enabled: Boolean) = layers.setArranging(enabled)

    private fun openControlsStrip() {
        dispatchOverlayNav(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.ControlsQuickPill, PlayOverlayAction.CONTROLS))
    }

    private fun togglePlayKeyboard() {
        chromeController?.toggleSoftKeyboard()
    }

    private fun switchPlayLayer(layer: PlayLayer) = selectControlModeByUser(modeForLegacyLayer(layer))

    private fun onStickyModifierStateChanged(mods: SoftKeyboardModifierState) {
        chromeController?.updateModifierState(mods)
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

    private fun isAnyBlockingChromeOpen(): Boolean =
        overlayNav.isAnyOpen ||
            (::overlay.isInitialized && (overlay.isOverlayOpen || overlay.isDialogOpen)) ||
            (::quickSettings.isInitialized && quickSettings.isOpen) ||
            (::audioStream.isInitialized && audioStream.isOpen) ||
            (::multiStreamController.isInitialized && multiStreamController.isAnyOpen) ||
            chromeController?.isArranging == true ||
            chromeController?.isImeVisible == true

    private fun reconcilePointerCapture() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !::binding.isInitialized) return
        val transition =
            captureArbiter.reconcile(
                windowHasFocus = windowFocused,
                padTouchpadNeedsCapture = padTouchpadNeedsCapture(),
                hardwareMouseConnected = gamepadRegistry.hasHardwareMouse.value,
                chromeOrImeBlocking = isAnyBlockingChromeOpen(),
            )
        when (transition) {
            CaptureTransition.REQUEST -> binding.root.requestPointerCapture()
            CaptureTransition.RELEASE -> binding.root.releasePointerCapture()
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
        if (overlayNav.isAnyOpen || overlay.isOverlayOpen) {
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
        if (!isMoonlightSession && ::multiStreamController.isInitialized) {
            dispatchOverlayNav(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.MoveScreen, PlayOverlayAction.MOVE_SCREEN))
        }
    }

    private fun openViewersOverlay() {
        if (!isMoonlightSession && ::multiStreamController.isInitialized) {
            dispatchOverlayNav(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.ViewersRoster, PlayOverlayAction.VIEWERS))
        }
    }

    private fun pollFastSurfaceState() {
        if (media.surfaceClosed || !::inputBridge.isInitialized) return
        chromeController?.updateOverlayOpen(overlay.isOverlayOpen)
        inputBridge.pollFastState(overlayOrDialogOpen = isAnyBlockingChromeOpen())
    }

    private fun onVideoDimensionsUpdated(
        width: Int,
        height: Int,
    ) {
        if (::inputBridge.isInitialized) inputBridge.updateVideoDimensions(width, height)
    }

    private fun fitSurfaceToContainer() {
        if (!::media.isInitialized) return
        media.fitSurfaceToContainer()
        chromeController?.applyGestureExclusions()
    }

    private fun applyCurrentViewportZoom() {
        if (!::media.isInitialized) return
        media.applyCurrentViewportZoom()
        chromeController?.updateZoomState(viewportMapper.isZoomed)
    }

    private fun handlePipChange(inPictureInPicture: Boolean) {
        when (playSurfacePipActionFor(inPictureInPicture, media.surfaceClosed)) {
            PlaySurfacePipAction.STOP_PICTURE_KEEP_TILE -> stopPictureForPipTile()
            PlaySurfacePipAction.FINISH_AFTER_PIP -> if (!isFinishing) finish()
            PlaySurfacePipAction.NONE -> Unit
        }
    }

    private fun stopPictureForPipTile() {
        if (media.surfaceClosed) return
        teardownPlayDisplayAndColor()
        if (::quickSettings.isInitialized) quickSettings.close(binding.playQuickSettingsContainer)
        if (::audioStream.isInitialized) audioStream.close(binding.playAudioStreamContainer)
        if (::overlay.isInitialized) overlay.dismissPopups()
        overlayNav = PlayOverlayStackState()
        if (::layers.isInitialized) layers.onStop()
        if (::binding.isInitialized) hidePlayChromeForPipTile(binding)
        media.stopActiveStreamViewer()
    }

    private fun leaveAndStopPicture() = closePlaySurface(stopViewer = true)

    private fun closeWithoutLastPicture() = closePlaySurface(stopViewer = false)

    private fun closePlaySurface(stopViewer: Boolean) {
        if (!::media.isInitialized || media.surfaceClosed) return
        teardownPlayDisplayAndColor()
        if (::binding.isInitialized) binding.pictureSurfaceView.visibility = View.INVISIBLE
        if (stopViewer) media.stopActiveStreamViewer()
        if (!isFinishing) finish()
    }

    private fun teardownPlayDisplayAndColor() {
        media.surfaceClosed = true
        applyPlayDisplayLowLatency(window, false)
        clearPictureTargetMode()
        media.applyWindowColorMode(hdr10 = false)
        media.detachSurface()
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
