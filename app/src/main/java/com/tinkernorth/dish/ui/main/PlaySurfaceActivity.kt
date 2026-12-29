// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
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
import com.tinkernorth.dish.core.jni.PlaySurfaceNativeGateway
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.hotpath.overlay.PointerCaptureArbiter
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
 * [PlaySurfaceCommandBarBinder], input/chrome effects to [PlaySurfaceControlSession], and modal
 * Compose panels to the single `playSurfaceOverlayHost`.
 */
@AndroidEntryPoint
class PlaySurfaceActivity : BaseInputOverlayActivity() {
    @Inject lateinit var playDeps: PlaySurfaceActivityDeps

    private val viewModel: PlaySurfaceViewModel by viewModels()
    private var runtime: PlaySurfaceRuntime? = null
    private var controls: PlaySurfaceControlSession? = null

    private val viewportMapper = ViewportCoordinateMapper()
    private val captureArbiter = PointerCaptureArbiter()
    private val lifecycleTracker = PlaySurfaceLifecycleTracker()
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
        val session = createControlSession()
        val hooks = session.createHostHooks()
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
        controls = session
        session.runtime = rt
        viewModel.attachSession(
            connectionId = connectionId,
            initialMode = initialMode,
            pcName = hub.summary(connectionId)?.label.orEmpty(),
            labels = rt.commandBar.hudLabels(),
            condensed = isPhonePortraitSurface(this, playDeps.tvFormFactor.isTelevision),
        )
        installBaseScaffolding()
        setPointerCaptureArbiter(session::reconcilePointerCapture)
        bindRuntime(rt, session, initialMode, hooks)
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
        controls?.reconcilePointerCapture()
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
            PlaySurfaceStopAction.STOP_VIEWER_AND_CLOSE -> controls?.closePlaySurface(stopViewer = true)
            PlaySurfaceStopAction.DETACH_SURFACE_TRANSIENT -> rt?.media?.detachSurface()
            PlaySurfaceStopAction.KEEP_ALIVE_CONFIG_CHANGE -> Unit
        }
        super.onStop()
    }

    override fun onDestroy() {
        removeOnPictureInPictureModeChangedListener(pipChangeListener)
        applyPlayDisplayLowLatency(window, false)
        val rt = runtime
        val session = controls
        runtime = null
        controls = null
        session?.runtime = null
        if (rt != null) {
            val binding = rt.binding
            session?.clearCallbacks(binding.root)
            binding.pictureSurfaceView.holder.removeCallback(rt.media)
            binding.pictureFrame.removeOnLayoutChangeListener(pictureLayoutListener)
            rt.media.detachSurface()
            rt.commandBar.dispose()
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val session = controls ?: return
        session.windowFocused = hasFocus
        val rt = runtime ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            captureArbiter.syncCaptureHeld(rt.binding.root.hasPointerCapture())
        }
        session.reconcilePointerCapture()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val rt = runtime ?: return super.dispatchKeyEvent(event)
        val session = controls ?: return super.dispatchKeyEvent(event)
        val childSheetOpen = viewModel.activePanel.value != PlaySurfaceOverlayPanel.None
        return routePlaySurfaceKeyEvent(
            event = event,
            isTelevision = playDeps.tvFormFactor.isTelevision,
            childSheetOpen = childSheetOpen,
            commandBar = rt.commandBar,
            inputBridge = rt.inputBridge,
            onSummonOverlay = session::summonCommandOverlay,
            onDismissOverlay = session::dismissCommandOverlay,
            onLeave = session::leaveAndStopPicture,
            superDispatch = { super.dispatchKeyEvent(event) },
        )
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val rt = runtime ?: return super.dispatchGenericMotionEvent(event)
        val session = controls ?: return super.dispatchGenericMotionEvent(event)
        if (!session.isAnyBlockingChromeOpen() && rt.inputBridge.tryHandleHardwareMouseMotion(event, isCaptured = false)) {
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun resendOneIfReady() {
        runtime?.layers?.resendIfReady(::resendDue)
    }

    private fun createControlSession(): PlaySurfaceControlSession =
        PlaySurfaceControlSession(
            deps =
                PlaySurfaceControlDeps(
                    context = this,
                    window = window,
                    connectionId = connectionId,
                    viewModel = viewModel,
                    playDeps = playDeps,
                    gamepadRegistry = gamepadRegistry,
                    viewportMapper = viewportMapper,
                    captureArbiter = captureArbiter,
                ),
            windowActions =
                PlaySurfaceWindowActions(
                    onSetPictureStill = ::setPictureStill,
                    onSetPictureTargetMode = ::setPictureTargetMode,
                    onClearPictureTargetMode = ::clearPictureTargetMode,
                    onSetUiAdpfFrameLoopEnabled = ::setUiAdpfFrameLoopEnabled,
                    padTouchpadNeedsCapture = ::padTouchpadNeedsCapture,
                    onFinish = ::finishIfNotFinishing,
                ),
            currentActiveAppId = ::currentActiveAppId,
        )

    private fun bindRuntime(
        rt: PlaySurfaceRuntime,
        session: PlaySurfaceControlSession,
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
        session.syncUiAdpfFrameLoop()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            binding.root.setOnCapturedPointerListener(PlayCapturedPointerListener(rt.inputBridge))
        }
        binding.pictureSurfaceView.holder.addCallback(rt.media)
        binding.pictureFrame.addOnLayoutChangeListener(pictureLayoutListener)
        binding.pictureFrame.setOnClickListener { session.toggleCommandOverlayFromSurface() }
        addOnPictureInPictureModeChangedListener(pipChangeListener)
        onBackPressedDispatcher.addCallback(this) { session.onBackPressed() }
        observeViewModel(rt, session)
        startPlayMediaObservers(
            owner = this,
            isMoonlightSession = isMoonlightSession,
            connectionId = connectionId,
            moonlight = moonlight,
            screenController = playDeps.screenController,
            media = rt.media,
            viewerPollMs = VIEWER_POLL_MS,
            fastPollMs = FAST_POLL_MS,
            onFastPoll = session::pollFastSurfaceState,
        )
        if (!isTv) {
            startPlayControlSurfaceObservers(
                owner = this,
                controlModeStore = playDeps.controlModeStore,
                foldAwareSession = rt.foldAwareSession,
                gamepadRegistry = gamepadRegistry,
                onPreferencesChanged = session::applyGestureExclusions,
                onPosture = session::applyFoldablePosture,
                onPeripheralChanged = session::handlePeripheralChanged,
                onHardwareMouseChanged = session::onHardwareMouseChanged,
            )
        }
    }

    private fun observeViewModel(
        rt: PlaySurfaceRuntime,
        session: PlaySurfaceControlSession,
    ) {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.overlayHostVisible.collect { visible -> rt.binding.playSurfaceOverlayHost.isVisible = visible }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.ui.collect(rt.commandBar::render) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.overlayNav.collect(session::syncCommandOverlayFromStack) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.events.collect(session::handleVmEvent) }
        }
    }

    private fun applyPlaySurfaceInsets(
        view: View,
        insets: WindowInsetsCompat,
    ): WindowInsetsCompat =
        applyPlaySurfaceWindowInsets(
            isTelevision = playDeps.tvFormFactor.isTelevision,
            commandBar = runtime?.commandBar,
            onChromeInsets = ::forwardChromeInsets,
            view = view,
            insets = insets,
        )

    private fun forwardChromeInsets(
        topPx: Int,
        imeVisible: Boolean,
        imeBottomPx: Int,
    ) {
        controls?.onChromeInsetsChanged(topPx, imeVisible, imeBottomPx)
    }

    private fun fitSurfaceToContainer() {
        controls?.fitSurfaceToContainer()
    }

    private fun handlePipChange(inPictureInPicture: Boolean) {
        controls?.handlePipChange(inPictureInPicture)
    }

    private fun finishIfNotFinishing() {
        if (!isFinishing) finish()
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

    companion object {
        const val EXTRA_CONNECTION_ID = BaseInputOverlayActivity.EXTRA_CONNECTION_ID
        const val EXTRA_PLAY_LAYER = "extra_play_layer"

        private const val STATE_PLAY_LAYER = "state_play_layer"
        private const val STATE_PLAY_MODE = "state_play_mode"
        private const val VIEWER_POLL_MS = 500L
        private const val FAST_POLL_MS = 16L
    }
}
