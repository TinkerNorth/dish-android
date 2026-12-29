// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.addCallback
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.SoftKeyboardModifierState
import com.tinkernorth.dish.composer.parsePlayLayer
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.core.model.parsePlayControlMode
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
import com.tinkernorth.dish.source.system.HandheldFormFactor
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.ui.common.FoldAwareSession
import com.tinkernorth.dish.ui.common.Posture
import com.tinkernorth.dish.ui.common.installImmersiveFrame
import com.tinkernorth.dish.ui.tv.isGamepadButtonKeyCode
import com.tinkernorth.dish.ui.tv.isTvRemoteControlKey
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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

    @Inject lateinit var handheldFormFactor: HandheldFormFactor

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
    private var preAutoHideMode: PlayControlMode? = null
    private var userExplicitNone: Boolean = false
    private var windowFocused: Boolean = false

    private val pictureLayoutListener = PictureContainerLayoutListener()
    private val mouseCanvasCallback = SurfaceMouseCanvasCallback()
    private val pipChangeListener = Consumer<PictureInPictureModeChangedInfo> { info -> handlePipChange(info.isInPictureInPictureMode) }
    private val isMoonlightSession: Boolean get() = connectionId.startsWith(MoonlightConnection.ID_PREFIX)

    override fun rootView(): View = binding.root

    override val resendIntervalNs: Long = RESEND_INTERVAL_NS_DEFAULT

    override val showsMicChip: Boolean get() = false

    override val showsStreamingPill: Boolean get() = false

    override val requiresBoundSlot: Boolean get() = false

    override fun installImmersiveInsets(root: View) {
        installImmersiveFrame(root, ::applyPlaySurfaceInsets)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getStringExtra(EXTRA_CONNECTION_ID).isNullOrBlank()) {
            finish()
            return
        }
        binding = ActivityPlaySurfaceBinding.inflate(layoutInflater)
        setContentView(binding.root)
        installBaseScaffolding()
        setPointerCaptureArbiter(::reconcilePointerCapture)

        val initialMode = resolveInitialPlayMode(savedInstanceState)
        installOverlay(legacyLayerForMode(initialMode))
        installMediaAndSessionControllers()
        installInputAndChromeStack(initialMode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            binding.root.setOnCapturedPointerListener(PlayCapturedPointerListener(inputBridge))
        }
        foldAwareSession = FoldAwareSession(this, this)
        installPictureGround()
        addOnPictureInPictureModeChangedListener(pipChangeListener)
        onBackPressedDispatcher.addCallback(this) { onPlaySurfaceBackPressed() }
        observeScreenAndViewer()
        observeControlSurfaceSignals()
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
            )
        audioStream =
            createPlayAudioStreamController(
                activity = this,
                connectionId = connectionId,
                quickSettings = quickSettings,
                overlay = overlay,
            )
        multiStreamController =
            PlaySurfaceMultiStreamController(
                activity = this,
                connectionId = connectionId,
                screenController = screenController,
                themePreferenceStore = themePreferenceStore,
                onMovedToCast = ::closeWithoutLastPicture,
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
                        onSummonOverlay = overlay::summonOverlay,
                        onSessionModeChanged = overlay::updateSessionMode,
                        onRequestToggleKeyboard = ::togglePlayKeyboard,
                        onModifierStateChanged = ::onStickyModifierStateChanged,
                    ),
                chromeCallbacks =
                    PlayChromeCallbacks(
                        onSelectMode = ::selectControlModeByUser,
                        onSetArranging = ::setPadArranging,
                        onSummonOverlay = overlay::summonOverlay,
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

    private fun resolveInitialPlayMode(savedInstanceState: Bundle?): PlayControlMode {
        if (tvFormFactor.isTelevision) return PlayControlMode.NONE
        val savedMode = parsePlayControlMode(savedInstanceState?.getString(STATE_PLAY_MODE))
        if (savedMode != null) return savedMode
        val extraLayer = parsePlayLayer(intent.getStringExtra(EXTRA_PLAY_LAYER))
        if (extraLayer != PlayLayer.NONE) return modeForLegacyLayer(extraLayer)
        return controlModeStore.modeFor(connectionId, currentActiveAppId()) ?: PlayControlMode.NONE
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
        if (!::layers.isInitialized) return
        viewerDeviceSource.observeDisplay(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else null)
        applyPlayDisplayLowLatency(window, true)
        inputBridge.setSurfaceActive(active = true, overlayOpen = overlay.isOverlayOpen)
        layers.onStart()
        reconcilePointerCapture()
    }

    override fun onStop() {
        if (::quickSettings.isInitialized) quickSettings.close(binding.playQuickSettingsContainer)
        if (::audioStream.isInitialized) audioStream.close(binding.playAudioStreamContainer)
        if (::multiStreamController.isInitialized) {
            multiStreamController.closeAll(binding.playDestinationContainer, binding.playRosterContainer)
        }
        if (::overlay.isInitialized) overlay.dismissPopups()
        if (::layers.isInitialized) layers.onStop()
        val leaving = !isChangingConfigurations
        applyPlayDisplayLowLatency(window, false)
        clearPictureTargetMode()
        if (::media.isInitialized) media.applyWindowColorMode(hdr10 = false)
        if (::inputBridge.isInitialized) inputBridge.reset()
        if (leaving) closePlaySurface(stopViewer = true)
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
        val gamepad = isGamepadButtonKeyCode(event.keyCode)
        val tvHwKeyboard = tvFormFactor.isTelevision && !isTvRemoteControlKey(event.keyCode) && !gamepad
        return when {
            ::audioStream.isInitialized && audioStream.isOpen -> super.dispatchKeyEvent(event)
            ::quickSettings.isInitialized && quickSettings.isOpen -> super.dispatchKeyEvent(event)
            overlay.isDialogOpen -> super.dispatchKeyEvent(event)
            overlay.isOverlayOpen ->
                if (tvFormFactor.isTelevision) {
                    handlePlayTvOverlayKey(event, overlay, ::leaveAndStopPicture) { super.dispatchKeyEvent(event) }
                } else {
                    super.dispatchKeyEvent(event)
                }
            tvHwKeyboard && inputBridge.tryForwardHardwareKeyboardKey(event) -> true
            tvFormFactor.isTelevision ->
                handlePlayTvKey(event, overlay, ::leaveAndStopPicture) { super.dispatchKeyEvent(event) }
            !gamepad && inputBridge.tryForwardHardwareKeyboardKey(event) -> true
            else -> super.dispatchKeyEvent(event)
        }
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val blocking = isAnyBlockingChromeOpen()
        if (!blocking && ::inputBridge.isInitialized && inputBridge.tryHandleHardwareMouseMotion(event, isCaptured = false)) {
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private fun onPlaySurfaceBackPressed() {
        when {
            chromeController?.closeTransientChrome() == true -> Unit
            ::multiStreamController.isInitialized &&
                multiStreamController.closeAll(binding.playDestinationContainer, binding.playRosterContainer) -> Unit
            ::audioStream.isInitialized && audioStream.isOpen -> audioStream.close(binding.playAudioStreamContainer)
            ::quickSettings.isInitialized && quickSettings.isOpen -> quickSettings.close(binding.playQuickSettingsContainer)
            overlay.isDialogOpen -> Unit
            overlay.isOverlayOpen -> overlay.dismissOverlay()
            else -> overlay.summonOverlay()
        }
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
                        onSelectLayer = ::switchLayer,
                        onMuteSound = ::muteSoundHere,
                        onRestoreSound = ::requestSoundHere,
                        onCycleTelemetry = telemetryPreferenceStore::cycleMode,
                        onCloseAppConfirmed = ::closeAppOnPc,
                        onToggleSessionMode = ::toggleSessionMode,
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
    ): WindowInsetsCompat {
        if (!tvFormFactor.isTelevision && ::overlay.isInitialized) {
            applyPlayCutoutInsets(view, insets, overlay)
            val cutoutTop = insets.getInsets(WindowInsetsCompat.Type.displayCutout()).top
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            chromeController?.updateInsets(cutoutTop, imeVisible, imeBottom)
        }
        return insets
    }

    private fun observeControlSurfaceSignals() {
        if (tvFormFactor.isTelevision) return
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                controlModeStore.state.collect { prefs -> chromeController?.updatePreferences(prefs) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                foldAwareSession.posture.collect(::applyFoldablePosture)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                gamepadRegistry.devices.collect { handlePeripheralAttachmentChanged() }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                gamepadRegistry.hasHardwareMouse.collect(::onHardwareMouseChanged)
            }
        }
    }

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
        val hasPeripheral = gamepadRegistry.hasRealPhysicalGamepadNow() || gamepadRegistry.hasHardwareMouse.value
        val active = layers.activeMode
        val shouldRestore = !hasPeripheral && active == PlayControlMode.NONE && !userExplicitNone
        if (hasPeripheral && active != PlayControlMode.NONE) {
            preAutoHideMode = active
            applyControlMode(PlayControlMode.NONE, persist = false)
        } else if (shouldRestore) {
            val restore = preAutoHideMode
            if (restore != null) {
                preAutoHideMode = null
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
        chromeController?.openControlsStrip()
    }

    private fun togglePlayKeyboard() {
        chromeController?.toggleSoftKeyboard()
    }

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

    private fun installPictureGround() {
        binding.pictureSurfaceView.holder.addCallback(media)
        binding.pictureFrame.addOnLayoutChangeListener(pictureLayoutListener)
        binding.pictureFrame.setOnClickListener { overlay.toggleOverlay() }
    }

    private fun observeScreenAndViewer() {
        if (isMoonlightSession) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    moonlight.connections.collect { map -> media.handleMoonlightConnectionUpdate(map[connectionId]) }
                }
            }
        } else {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    screenController.screens.state.collect { screens -> media.handleScreenSnapshot(screens[connectionId]) }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    media.pollViewerStatus()
                    delay(VIEWER_POLL_MS)
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    pollFastSurfaceState()
                    delay(FAST_POLL_MS)
                }
            }
        }
    }

    private fun openStreamQualityOverlay() {
        if (::multiStreamController.isInitialized &&
            multiStreamController.closeAll(binding.playDestinationContainer, binding.playRosterContainer)
        ) {
            return
        }
        if (::audioStream.isInitialized && audioStream.isOpen) {
            audioStream.close(binding.playAudioStreamContainer)
        }
        if (::quickSettings.isInitialized) quickSettings.open(binding.playQuickSettingsContainer)
    }

    private fun openAudioStreamOverlay() {
        if (isMoonlightSession) return
        if (::quickSettings.isInitialized && quickSettings.isOpen) {
            quickSettings.close(binding.playQuickSettingsContainer)
        }
        if (::audioStream.isInitialized) audioStream.open(binding.playAudioStreamContainer)
    }

    private fun openMoveScreenOverlay() {
        if (isMoonlightSession || !::multiStreamController.isInitialized) return
        overlay.dismissOverlay()
        multiStreamController.openDestination(binding.playDestinationContainer)
    }

    private fun openViewersOverlay() {
        if (isMoonlightSession || !::multiStreamController.isInitialized) return
        overlay.dismissOverlay()
        multiStreamController.openRoster(binding.playRosterContainer)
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

    private fun switchLayer(layer: PlayLayer) = selectControlModeByUser(modeForLegacyLayer(layer))

    private fun muteSoundHere() = media.muteSoundHere()

    private fun requestSoundHere() = media.requestSoundHere()

    private fun closeAppOnPc(
        app: com.tinkernorth.dish.core.model.ScreenApp,
        force: Boolean,
    ) = media.closeAppOnPc(app, force)

    private fun toggleSessionMode(): SessionMode = inputBridge.toggleSessionMode()

    private fun handlePipChange(inPictureInPicture: Boolean) {
        when (playSurfacePipActionFor(inPictureInPicture, media.surfaceClosed)) {
            PlaySurfacePipAction.STOP_PICTURE_KEEP_TILE -> stopPictureForPipTile()
            PlaySurfacePipAction.FINISH_AFTER_PIP -> if (!isFinishing) finish()
            PlaySurfacePipAction.NONE -> Unit
        }
    }

    private fun stopPictureForPipTile() {
        if (media.surfaceClosed) return
        media.surfaceClosed = true
        applyPlayDisplayLowLatency(window, false)
        clearPictureTargetMode()
        media.applyWindowColorMode(hdr10 = false)
        if (::quickSettings.isInitialized) quickSettings.close(binding.playQuickSettingsContainer)
        if (::audioStream.isInitialized) audioStream.close(binding.playAudioStreamContainer)
        if (::overlay.isInitialized) overlay.dismissPopups()
        if (::layers.isInitialized) layers.onStop()
        media.detachSurface()
        if (::binding.isInitialized) hidePlayChromeForPipTile(binding)
        media.stopActiveStreamViewer()
    }

    private fun leaveAndStopPicture() = closePlaySurface(stopViewer = true)

    private fun closeWithoutLastPicture() = closePlaySurface(stopViewer = false)

    private fun closePlaySurface(stopViewer: Boolean) {
        if (!::media.isInitialized || media.surfaceClosed) return
        media.surfaceClosed = true
        applyPlayDisplayLowLatency(window, false)
        clearPictureTargetMode()
        media.applyWindowColorMode(hdr10 = false)
        media.detachSurface()
        if (::binding.isInitialized) binding.pictureSurfaceView.visibility = View.INVISIBLE
        if (stopViewer) media.stopActiveStreamViewer()
        if (!isFinishing) finish()
    }

    private inner class PictureContainerLayoutListener : View.OnLayoutChangeListener {
        override fun onLayoutChange(
            v: View,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            oldLeft: Int,
            oldTop: Int,
            oldRight: Int,
            oldBottom: Int,
        ) {
            val sizeChanged = (right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)
            if (sizeChanged) fitSurfaceToContainer()
        }
    }

    private inner class SurfaceMouseCanvasCallback : PlayMouseCanvasCallback {
        override fun onToggleKeyboardGesture() = togglePlayKeyboard()

        override fun onSummonOverlayGesture() = overlay.summonOverlay()

        override fun onViewportTransformChanged() = applyCurrentViewportZoom()
    }

    companion object {
        const val EXTRA_CONNECTION_ID = BaseInputOverlayActivity.EXTRA_CONNECTION_ID
        const val EXTRA_PLAY_LAYER = "extra_play_layer"

        private const val STATE_PLAY_LAYER = "state_play_layer"
        private const val STATE_PLAY_MODE = "state_play_mode"
        private const val VIEWER_POLL_MS = 500L
        private const val FAST_POLL_MS = 16L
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
