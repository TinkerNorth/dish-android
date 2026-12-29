// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.activity.addCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.composer.PlayControlsChromeEffect
import com.tinkernorth.dish.composer.PlayControlsChromeEvent
import com.tinkernorth.dish.composer.PlayOverlayEffect
import com.tinkernorth.dish.composer.PlayOverlayEvent
import com.tinkernorth.dish.composer.PlayOverlayFrame
import com.tinkernorth.dish.composer.PlayOverlayStackState
import com.tinkernorth.dish.core.jni.PlaySurfaceNativeGateway
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.overlay.CaptureTransition
import com.tinkernorth.dish.hotpath.overlay.PointerCaptureArbiter
import com.tinkernorth.dish.hotpath.overlay.ROUTER_MOUSE_BTN_LEFT
import com.tinkernorth.dish.hotpath.overlay.ViewportCoordinateMapper
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.store.LastPadSkinStore
import com.tinkernorth.dish.source.store.MicMuteStore
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.PadArrangementStore
import com.tinkernorth.dish.source.store.PlayControlModeStore
import com.tinkernorth.dish.source.store.PointerRefusedStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.VirtualPadFeedbackStore
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.ui.common.FoldAwareSession
import com.tinkernorth.dish.ui.common.Posture
import com.tinkernorth.dish.ui.common.installImmersiveFrame
import com.tinkernorth.dish.ui.main.overlay.PlaySurfaceOverlayHost
import com.tinkernorth.dish.ui.main.overlay.PlaySurfaceOverlayPanel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Unscoped Hilt bundle for on-screen pad stores used by [PlaySurfaceActivity]. */
class PlaySurfacePadStoreDeps
    @Inject
    constructor(
        val virtualFeedback: VirtualPadFeedbackStore,
        val micMute: MicMuteStore,
        val padArrangements: PadArrangementStore,
        val lastPadSkin: LastPadSkinStore,
        val mouseSurfaceStore: MouseSurfaceStore,
        val pointerRefusedStore: PointerRefusedStore,
    )

/** Unscoped Hilt bundle keeping [PlaySurfaceActivity] free of sprawling `@Inject` fields. */
class PlaySurfaceActivityDeps
    @Inject
    constructor(
        val screenController: ScreenController,
        val hostFeaturesStore: SatelliteHostFeaturesStore,
        val padStores: PlaySurfacePadStoreDeps,
        val tvFormFactor: TvFormFactor,
        val viewerDeviceSource: ViewerDeviceSource,
        val controlModeStore: PlayControlModeStore,
        val nativeGateway: PlaySurfaceNativeGateway,
    )

/**
 * Thin full-screen Play surface Activity (D-91, D-96, ERR-R4-18) delegating all overlay, settings,
 * telemetry, and chrome state to [PlaySurfaceViewModel], passive XML HUD/command-bar rendering to
 * [PlaySurfaceCommandBarBinder], and modal Compose panels to the single `playSurfaceOverlayHost`.
 */
@AndroidEntryPoint
class PlaySurfaceActivity : BaseInputOverlayActivity() {
    @Inject lateinit var playDeps: PlaySurfaceActivityDeps

    private val viewModel: PlaySurfaceViewModel by viewModels()
    private var runtime: PlaySurfaceRuntime? = null

    private val viewportMapper = ViewportCoordinateMapper()
    private val captureArbiter = PointerCaptureArbiter()
    private val lifecycleTracker = PlaySurfaceLifecycleTracker()
    private val surfaceClipRect = Rect()
    private val surfaceClipInts = IntArray(4)
    private var windowFocused: Boolean = false
    private var dockPulseBit: Int = 0
    private val releaseDockPulseRunnable = Runnable(::releaseDockPulse)
    private val pictureLayoutListener = PlayPictureLayoutListener(::fitSurfaceToContainer)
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
                isTelevision = playDeps.tvFormFactor.isTelevision,
                savedInstanceState = savedInstanceState,
                stateModeKey = STATE_PLAY_MODE,
                intent = intent,
                extraLayerKey = EXTRA_PLAY_LAYER,
                storedMode = playDeps.controlModeStore.modeFor(connectionId, currentActiveAppId()),
            )
        val hooks = createHostHooks(binding)
        val rt =
            buildPlaySurfaceRuntime(
                PlaySurfaceRuntimeRequest(
                    context = this,
                    owner = this,
                    binding = binding,
                    connectionId = connectionId,
                    isMoonlight = isMoonlightSession,
                    viewModel = viewModel,
                    playDeps = playDeps,
                    baseServices =
                        PlaySurfaceBaseServices(
                            hub = hub,
                            satellite = satellite,
                            moonlight = moonlight,
                            capabilityComposer = capabilityComposer,
                            inputRateStore = inputRateStore,
                            viewportMapper = viewportMapper,
                            foldAwareSession = FoldAwareSession(this, this),
                        ),
                    hostHooks = hooks,
                ),
            )
        runtime = rt
        viewModel.attachSession(
            connectionId = connectionId,
            initialMode = initialMode,
            pcName = hub.summary(connectionId)?.label.orEmpty(),
            labels = rt.commandBar.hudLabels(),
            condensed = isPhonePortraitSurface(this, playDeps.tvFormFactor.isTelevision),
        )
        installBaseScaffolding()
        setPointerCaptureArbiter(::reconcilePointerCapture)
        bindRuntime(rt, initialMode, hooks)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val rt = runtime ?: return
        outState.putString(STATE_PLAY_LAYER, rt.layers.activeLayer.name)
        outState.putString(STATE_PLAY_MODE, rt.layers.activeMode.wireId)
    }

    override fun onStart() {
        super.onStart()
        val shouldRestore = lifecycleTracker.onStart()
        val rt = runtime ?: return
        playDeps.viewerDeviceSource.observeDisplay(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else null)
        applyPlayDisplayLowLatency(window, true)
        if (shouldRestore) rt.media.restoreAfterTransientStop(rt.binding.pictureSurfaceView.holder.surface)
        rt.inputBridge.setSurfaceActive(active = true, overlayOpen = rt.commandBar.isOverlayOpen)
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
            rt.commandBar.dismissPopups()
            viewModel.clearOverlayStackOnStop()
            rt.layers.onStop()
        }
        val stopAction = lifecycleTracker.onStop(isFinishing = isFinishing, isChangingConfigurations = isChangingConfigurations)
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
            binding.root.removeCallbacks(releaseDockPulseRunnable)
            binding.pictureSurfaceView.holder.removeCallback(rt.media)
            binding.pictureFrame.removeOnLayoutChangeListener(pictureLayoutListener)
            rt.media.detachSurface()
            rt.commandBar.dispose()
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
        val childSheetOpen = viewModel.activePanel.value != PlaySurfaceOverlayPanel.None
        return routePlaySurfaceKeyEvent(
            event = event,
            isTelevision = playDeps.tvFormFactor.isTelevision,
            childSheetOpen = childSheetOpen,
            commandBar = rt.commandBar,
            inputBridge = rt.inputBridge,
            onSummonOverlay = ::summonCommandOverlay,
            onDismissOverlay = ::dismissCommandOverlay,
            onLeave = ::leaveAndStopPicture,
            superDispatch = { super.dispatchKeyEvent(event) },
        )
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val rt = runtime ?: return super.dispatchGenericMotionEvent(event)
        if (!isAnyBlockingChromeOpen() && rt.inputBridge.tryHandleHardwareMouseMotion(event, isCaptured = false)) {
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun resendOneIfReady() {
        runtime?.layers?.resendIfReady(::resendDue)
    }

    private fun summonCommandOverlay() = viewModel.dispatchOverlay(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))

    private fun dismissCommandOverlay() = viewModel.dispatchOverlay(PlayOverlayEvent.DismissAll)

    private fun leaveAndStopPicture() = closePlaySurface(stopViewer = true)

    private fun onVideoDimensionsUpdated(
        width: Int,
        height: Int,
    ) {
        runtime?.inputBridge?.updateVideoDimensions(width, height)
    }

    private fun fitPictureVideo(video: com.tinkernorth.dish.core.model.StreamVideo) {
        val rt = runtime ?: return
        fitPlayPictureSurface(rt.binding, video, viewportMapper, surfaceClipRect, surfaceClipInts)
    }

    private fun applyHdrColorMode(hdr10: Boolean) = applyPlayWindowHdrColorMode(window, hdr10)

    private fun pollFastSurfaceState() {
        val rt = runtime ?: return
        if (!rt.media.surfaceClosed) rt.inputBridge.pollFastState(isAnyBlockingChromeOpen())
    }

    private fun onHardwareMouseChanged(connected: Boolean) {
        if (connected) Unit
        handlePeripheralChanged()
        reconcilePointerCapture()
    }

    private fun onChromeInsetsChanged(
        topPx: Int,
        imeVisible: Boolean,
        imeBottomPx: Int,
    ) {
        viewModel.dispatchChrome(PlayControlsChromeEvent.InsetsChanged(topPx, imeVisible, imeBottomPx))
    }

    private fun createHostHooks(binding: ActivityPlaySurfaceBinding): PlaySurfaceHostHooks {
        if (binding.root.id != 0) Unit
        return PlaySurfaceHostHooks(
            mediaHost =
                PlaySurfaceWindowMediaHost(
                    onSetPictureStill = ::setPictureStill,
                    onSetPictureTargetMode = ::setPictureTargetMode,
                    onClearPictureTargetMode = ::clearPictureTargetMode,
                    onVideoDims = ::onVideoDimensionsUpdated,
                    onFit = ::fitPictureVideo,
                    onSurfaceRate = ::applyPlaySurfaceFrameRate,
                    onHdrColorMode = ::applyHdrColorMode,
                    onClose = ::closePlaySurface,
                ),
            mouseCanvasCallback =
                PlaySurfaceMouseCallback(
                    onToggleKeyboard = ::toggleSoftKeyboard,
                    onSummonOverlay = ::summonCommandOverlay,
                    onViewportChanged = ::applyCurrentViewportZoom,
                ),
            onLeaveStream = ::leaveAndStopPicture,
            onToggleSoftKeyboard = ::toggleSoftKeyboard,
            onToggleArranging = ::toggleArranging,
            onResetZoom = ::resetZoom,
            onPulseMouseDock = ::pulseMouseDockButton,
            onScrollMouseDock = ::scrollMouseDock,
        )
    }

    private fun bindRuntime(
        rt: PlaySurfaceRuntime,
        initialMode: PlayControlMode,
        hooks: PlaySurfaceHostHooks,
    ) {
        val isTv = playDeps.tvFormFactor.isTelevision
        rt.commandBar.install(initialLayer = legacyLayerForMode(initialMode), useComposeQuickPill = !isTv)
        rt.layers.install(initialMode)
        val binding = rt.binding
        val callbacks = createPlayOverlayHostCallbacks(viewModel, playDeps, rt, hooks)
        binding.playSurfaceOverlayHost.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.playSurfaceOverlayHost.setContent { PlaySurfaceOverlayHost(viewModel = viewModel, callbacks = callbacks) }
        syncUiAdpfFrameLoop()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            binding.root.setOnCapturedPointerListener(PlayCapturedPointerListener(rt.inputBridge))
        }
        binding.pictureSurfaceView.holder.addCallback(rt.media)
        binding.pictureFrame.addOnLayoutChangeListener(pictureLayoutListener)
        binding.pictureFrame.setOnClickListener { toggleCommandOverlayFromSurface() }
        addOnPictureInPictureModeChangedListener(pipChangeListener)
        onBackPressedDispatcher.addCallback(this) { onPlaySurfaceBackPressed() }
        observeViewModel(rt)
        startPlayMediaObservers(
            owner = this,
            isMoonlightSession = isMoonlightSession,
            connectionId = connectionId,
            moonlight = moonlight,
            screenController = playDeps.screenController,
            media = rt.media,
            viewerPollMs = VIEWER_POLL_MS,
            fastPollMs = FAST_POLL_MS,
            onFastPoll = ::pollFastSurfaceState,
        )
        if (!isTv) {
            startPlayControlSurfaceObservers(
                owner = this,
                controlModeStore = playDeps.controlModeStore,
                foldAwareSession = rt.foldAwareSession,
                gamepadRegistry = gamepadRegistry,
                onPreferencesChanged = ::applyGestureExclusions,
                onPosture = ::applyFoldablePosture,
                onPeripheralChanged = ::handlePeripheralChanged,
                onHardwareMouseChanged = ::onHardwareMouseChanged,
            )
        }
    }

    private fun observeViewModel(rt: PlaySurfaceRuntime) {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.overlayHostVisible.collect { visible -> rt.binding.playSurfaceOverlayHost.isVisible = visible }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.ui.collect(rt.commandBar::render) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.overlayNav.collect { syncCommandOverlayFromStack(rt, it) } }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.events.collect { handleVmEvent(rt, it) } }
        }
    }

    private fun syncCommandOverlayFromStack(
        rt: PlaySurfaceRuntime,
        stack: PlayOverlayStackState,
    ) {
        val top = stack.top
        if (top is PlayOverlayFrame.CommandOverlay) {
            rt.commandBar.setCommandOverlayVisible(true, restoreFocus = top.focusedAction)
        } else {
            rt.commandBar.setCommandOverlayVisible(false)
        }
        syncUiAdpfFrameLoop()
    }

    private fun handleVmEvent(
        rt: PlaySurfaceRuntime,
        event: PlaySurfaceVmEvent,
    ) {
        when (event) {
            PlaySurfaceVmEvent.MovedToCast -> closePlaySurface(stopViewer = false)
            is PlaySurfaceVmEvent.LiveFormatReconfigure -> rt.media.onLiveFormatReconfigureStarted(event.resolved)
            is PlaySurfaceVmEvent.OverlayEffects -> applyOverlayEffects(rt, event.effects)
            is PlaySurfaceVmEvent.ChromeEffects -> applyChromeEffects(rt, event.effects)
        }
    }

    private fun applyOverlayEffects(
        rt: PlaySurfaceRuntime,
        effects: List<PlayOverlayEffect>,
    ) {
        for (effect in effects) {
            when (effect) {
                PlayOverlayEffect.CancelAutoHideTimer -> rt.commandBar.cancelAutoHide()
                PlayOverlayEffect.ResetAutoHideTimer -> rt.commandBar.resetAutoHide()
                PlayOverlayEffect.ReconcilePointerCaptureAndIntercept -> reconcilePointerCapture()
                is PlayOverlayEffect.RestoreCommandFocus -> rt.commandBar.setCommandOverlayVisible(true, effect.action)
            }
        }
    }

    private fun applyChromeEffects(
        rt: PlaySurfaceRuntime,
        effects: List<PlayControlsChromeEffect>,
    ) {
        for (effect in effects) {
            when (effect) {
                is PlayControlsChromeEffect.PersistMode -> applyControlMode(effect.mode, persist = true)
                is PlayControlsChromeEffect.AnimateAutoHideForPeripheral ->
                    animateAutoHideTouchControlsForPeripheral(
                        context = this,
                        binding = rt.binding,
                        gamepadRegistry = gamepadRegistry,
                        hasPad = effect.hasPhysicalGamepad,
                        fadeMs = PAD_AUTO_HIDE_FADE_MS,
                    ) {
                        viewModel.dispatchChrome(PlayControlsChromeEvent.ApplyModeTransient(PlayControlMode.NONE))
                        applyControlMode(PlayControlMode.NONE, persist = false)
                    }
                is PlayControlsChromeEffect.RestoreAutoHiddenMode -> {
                    val padLayer = rt.binding.playGamepadLayer
                    padLayer.animate().cancel()
                    padLayer.alpha = 1f
                    applyControlMode(effect.mode, persist = false)
                }
                PlayControlsChromeEffect.ReleaseAllStickyModifiers -> rt.inputBridge.releaseAllStickyModifiers()
                PlayControlsChromeEffect.HideSoftKeyboard -> hideSoftKeyboard(rt)
                PlayControlsChromeEffect.ReconcilePointerCapture -> reconcilePointerCapture()
                is PlayControlsChromeEffect.SyncDragLock ->
                    rt.mouseEngine.setDragLocked(effect.locked, SystemClock.elapsedRealtimeNanos() / NS_PER_US)
            }
        }
    }

    private fun onPlaySurfaceBackPressed() {
        val rt = runtime ?: return
        when {
            rt.commandBar.isDialogOpen -> Unit
            viewModel.overlayNav.value.isAnyOpen -> viewModel.dispatchOverlay(PlayOverlayEvent.BackPressed)
            viewModel.dispatchChrome(PlayControlsChromeEvent.CloseTransientChrome) -> Unit
            else -> viewModel.dispatchOverlay(PlayOverlayEvent.BackPressed)
        }
    }

    private fun applyPlaySurfaceInsets(
        view: View,
        insets: WindowInsetsCompat,
    ): WindowInsetsCompat =
        applyPlaySurfaceWindowInsets(
            isTelevision = playDeps.tvFormFactor.isTelevision,
            commandBar = runtime?.commandBar,
            onChromeInsets = ::onChromeInsetsChanged,
            view = view,
            insets = insets,
        )

    private fun applyFoldablePosture(posture: Posture) {
        val rt = runtime ?: return
        applyPlayFoldablePosture(rt.binding, posture)
        fitSurfaceToContainer()
    }

    private fun handlePeripheralChanged() {
        if (playDeps.tvFormFactor.isTelevision) return
        viewModel.dispatchChrome(
            PlayControlsChromeEvent.PeripheralPresenceChanged(
                hasPhysicalGamepad = gamepadRegistry.hasRealPhysicalGamepadNow(),
                hasHardwareMouse = gamepadRegistry.hasHardwareMouse.value,
            ),
        )
    }

    private fun applyControlMode(
        mode: PlayControlMode,
        persist: Boolean,
    ) {
        val rt = runtime ?: return
        rt.layers.setMode(mode)
        rt.commandBar.onLayerChanged(rt.layers.activeLayer)
        applyGestureExclusions()
        syncUiAdpfFrameLoop()
        if (persist) playDeps.controlModeStore.setModeFor(connectionId, currentActiveAppId(), mode)
    }

    private fun toggleArranging(enabled: Boolean) {
        runtime?.layers?.setArranging(enabled)
        viewModel.dispatchChrome(PlayControlsChromeEvent.SetArranging(enabled))
    }

    private fun resetZoom() {
        viewportMapper.resetZoom()
        viewModel.dispatchChrome(PlayControlsChromeEvent.SetZoomed(false))
        applyCurrentViewportZoom()
    }

    private fun toggleSoftKeyboard() {
        val rt = runtime ?: return
        if (viewModel.controlsChrome.value.imeVisible) {
            hideSoftKeyboard(rt)
        } else {
            val proxy = rt.binding.playImeProxy
            proxy.requestFocus()
            val shown = getSystemService(InputMethodManager::class.java)?.showSoftInput(proxy, 0) ?: false
            if (shown) Unit
        }
    }

    private fun hideSoftKeyboard(rt: PlaySurfaceRuntime) {
        rt.inputBridge.releaseAllStickyModifiers()
        val imm = getSystemService(InputMethodManager::class.java)
        val hidden = imm?.hideSoftInputFromWindow(rt.binding.playImeProxy.windowToken, 0) ?: false
        if (hidden) Unit
        reconcilePointerCapture()
    }

    private fun pulseMouseDockButton(buttonBit: Int) {
        val rt = runtime ?: return
        dockPulseBit = buttonBit
        rt.mouseEngine.setDockButtons(buttonBit, SystemClock.elapsedRealtimeNanos() / NS_PER_US)
        rt.binding.root.removeCallbacks(releaseDockPulseRunnable)
        rt.binding.root.postDelayed(releaseDockPulseRunnable, DOCK_PULSE_MS)
    }

    private fun releaseDockPulse() {
        if (dockPulseBit == 0) return
        dockPulseBit = 0
        runtime?.mouseEngine?.setDockButtons(0, SystemClock.elapsedRealtimeNanos() / NS_PER_US)
    }

    private fun scrollMouseDock(delta120: Int) {
        val buttons = if (viewModel.controlsChrome.value.dragLocked) ROUTER_MOUSE_BTN_LEFT else 0
        val sent =
            runtime?.inputBridge?.router?.sendPointerRel(
                dx = 0,
                dy = 0,
                buttons = buttons,
                wheelV = delta120,
                wheelH = 0,
                rawGame = false,
                eventTimeUs = SystemClock.elapsedRealtimeNanos() / NS_PER_US,
            ) == true
        if (sent) Unit
    }

    private fun toggleCommandOverlayFromSurface() {
        val event =
            if (viewModel.overlayNav.value.isAnyOpen) {
                PlayOverlayEvent.DismissAll
            } else {
                PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay())
            }
        viewModel.dispatchOverlay(event)
    }

    private fun isAnyBlockingChromeOpen(): Boolean {
        val rt = runtime ?: return viewModel.overlayNav.value.isAnyOpen
        val chrome = viewModel.controlsChrome.value
        return viewModel.overlayNav.value.isAnyOpen ||
            rt.commandBar.isOverlayOpen ||
            rt.commandBar.isDialogOpen ||
            chrome.arranging ||
            chrome.imeVisible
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

    private fun syncUiAdpfFrameLoop() {
        val rt = runtime
        setUiAdpfFrameLoopEnabled((rt != null && rt.layers.activeMode != PlayControlMode.NONE) || isAnyBlockingChromeOpen())
    }

    private fun fitSurfaceToContainer() {
        val rt = runtime ?: return
        viewModel.updateCondensedHud(isPhonePortraitSurface(this, playDeps.tvFormFactor.isTelevision))
        rt.media.fitSurfaceToContainer()
        applyGestureExclusions()
    }

    private fun applyCurrentViewportZoom() {
        val rt = runtime ?: return
        applyPlayViewportZoom(
            binding = rt.binding,
            mapper = viewportMapper,
            surfaceW = rt.binding.pictureSurfaceView.width,
            surfaceH = rt.binding.pictureSurfaceView.height,
            clipScratch = surfaceClipRect,
            clipIntScratch = surfaceClipInts,
        )
        viewModel.dispatchChrome(PlayControlsChromeEvent.SetZoomed(viewportMapper.isZoomed))
        applyGestureExclusions()
    }

    private fun applyGestureExclusions() {
        val rt = runtime ?: return
        val chrome = viewModel.controlsChrome.value
        rt.exclusions?.apply(
            mode = chrome.activeMode,
            mouseDockVisible = playDeps.controlModeStore.state.value.mouseDockVisible,
            isZoomed = chrome.isZoomed,
        )
    }

    private fun currentActiveAppId(): String? =
        if (isMoonlightSession) {
            moonlight.get(connectionId)?.sessionAppId
        } else {
            playDeps.screenController.screens
                .screenOf(connectionId)
                ?.state
                ?.app
                ?.id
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
        rt.commandBar.dismissPopups()
        viewModel.clearOverlayStackOnStop()
        rt.layers.onStop()
        hidePlayChromeForPipTile(rt.binding)
        rt.media.stopActiveStreamViewer()
    }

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
        private const val DOCK_PULSE_MS = 45L
        private const val NS_PER_US = 1_000L
    }
}
