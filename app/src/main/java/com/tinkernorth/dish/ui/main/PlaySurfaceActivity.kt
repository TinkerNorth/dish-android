// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.View
import android.widget.FrameLayout
import androidx.activity.addCallback
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.STILL_PICTURE_SLEEP_MS
import com.tinkernorth.dish.composer.fitPictureSize
import com.tinkernorth.dish.composer.isTerminalPictureEnding
import com.tinkernorth.dish.composer.parsePlayLayer
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.connection.moonlight.MoonlightSessionState
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenResult
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.source.store.LastPadSkinStore
import com.tinkernorth.dish.source.store.MicMuteStore
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.PadArrangementStore
import com.tinkernorth.dish.source.store.PlayTelemetryPreferenceStore
import com.tinkernorth.dish.source.store.PointerRefusedStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.VirtualPadFeedbackStore
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.ui.tv.TvMenuKeyAction
import com.tinkernorth.dish.ui.tv.TvPlayKeyAction
import com.tinkernorth.dish.ui.tv.classifyTvMenuKey
import com.tinkernorth.dish.ui.tv.classifyTvPlayKey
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

    private lateinit var binding: ActivityPlaySurfaceBinding
    private lateinit var layers: PlaySurfaceInputLayers
    private lateinit var overlay: PlaySurfacePillController
    private lateinit var inputBridge: PlaySurfaceInputBridge

    private val surfaceCallback = PictureSurfaceCallback()
    private val pictureLayoutListener = PictureContainerLayoutListener()
    private val pipChangeListener = Consumer<PictureInPictureModeChangedInfo> { info -> handlePipChange(info.isInPictureInPictureMode) }

    private var currentVideo: StreamVideo? = null
    private var activeHdrColorMode: Boolean = false
    private var attachedSurface: Surface? = null
    private var hadPicture: Boolean = false
    private var hasShownFirstPicture: Boolean = false
    private var hadSoundWithPicture: Boolean = false
    private var checkedInitialSound: Boolean = false
    private var lastFramesShown: Long = 0L
    private var lastFrameChangeMs: Long = 0L
    private var surfaceClosed: Boolean = false
    private val isMoonlightSession: Boolean get() = connectionId.startsWith(MoonlightConnection.ID_PREFIX)

    override fun rootView(): View = binding.root

    override val resendIntervalNs: Long = RESEND_INTERVAL_NS_DEFAULT

    override val showsMicChip: Boolean get() = false

    override val showsStreamingPill: Boolean get() = false

    override val requiresBoundSlot: Boolean get() = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getStringExtra(EXTRA_CONNECTION_ID).isNullOrBlank()) {
            finish()
            return
        }
        binding = ActivityPlaySurfaceBinding.inflate(layoutInflater)
        setContentView(binding.root)
        installBaseScaffolding()

        lastFrameChangeMs = SystemClock.uptimeMillis()
        val initialLayer =
            if (tvFormFactor.isTelevision) {
                PlayLayer.NONE
            } else {
                val savedLayer = savedInstanceState?.getString(STATE_PLAY_LAYER)
                parsePlayLayer(savedLayer ?: intent.getStringExtra(EXTRA_PLAY_LAYER))
            }
        installOverlay(initialLayer)
        inputBridge =
            PlaySurfaceInputBridge(
                connectionId = connectionId,
                rootView = binding.root,
                cursorOverlay = binding.playCursorOverlay,
                satellite = satellite,
                moonlight = moonlight,
                screenController = screenController,
                onSummonOverlay = overlay::summonOverlay,
                onSessionModeChanged = overlay::updateSessionMode,
            )
        installLayers(initialLayer)
        installPictureGround()
        addOnPictureInPictureModeChangedListener(pipChangeListener)
        onBackPressedDispatcher.addCallback(this) { onPlaySurfaceBackPressed() }
        observeScreenAndViewer()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::layers.isInitialized) {
            outState.putString(STATE_PLAY_LAYER, layers.activeLayer.name)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::layers.isInitialized) return
        // Enable ALLM / minimal post-processing on ALL API 30+ displays (phones, handhelds, HDMI, TV).
        setDisplayLowLatencyMode(true)
        layers.onStart()
    }

    override fun onStop() {
        if (::overlay.isInitialized) overlay.dismissPopups()
        if (::layers.isInitialized) layers.onStop()
        val leaving = !isChangingConfigurations
        setDisplayLowLatencyMode(false)
        applyWindowColorMode(hdr10 = false)
        if (::inputBridge.isInitialized) inputBridge.reset()
        if (leaving) {
            leaveAndStopPicture()
        }
        super.onStop()
    }

    override fun onDestroy() {
        removeOnPictureInPictureModeChangedListener(pipChangeListener)
        setDisplayLowLatencyMode(false)
        if (::binding.isInitialized) {
            binding.pictureSurfaceView.holder.removeCallback(surfaceCallback)
            binding.pictureFrame.removeOnLayoutChangeListener(pictureLayoutListener)
        }
        detachSurface()
        if (::overlay.isInitialized) overlay.dispose()
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val gamepad = isGamepadButtonKeyCode(event.keyCode)
        return when {
            overlay.isDialogOpen -> super.dispatchKeyEvent(event)
            overlay.isOverlayOpen -> if (tvFormFactor.isTelevision) handleTvOverlayKeyEvent(event) else super.dispatchKeyEvent(event)
            gamepad && inputBridge.handleGamepadChord(event) -> true
            tvFormFactor.isTelevision && !isTvRemoteControlKey(event.keyCode) && inputBridge.tryForwardHardwareKeyboardKey(event) -> true
            tvFormFactor.isTelevision -> handleTvKeyEvent(event)
            gamepad && inputBridge.handleDesktopVirtualMouseKey(event) -> true
            inputBridge.tryForwardHardwareKeyboardKey(event) -> true
            else -> super.dispatchKeyEvent(event)
        }
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (::inputBridge.isInitialized && inputBridge.handleDesktopVirtualMouseMotion(event)) return true
        return super.dispatchGenericMotionEvent(event)
    }

    // D-96: Back never silently kills the stream. Precedence: close dialog -> dismiss overlay ->
    // summon overlay (focused on Leave stream on TV).
    private fun onPlaySurfaceBackPressed() {
        if (overlay.isDialogOpen) return
        if (overlay.isOverlayOpen) {
            overlay.dismissOverlay()
        } else {
            overlay.summonOverlay()
        }
    }

    private fun handleTvKeyEvent(event: KeyEvent): Boolean {
        val firstDown = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        return when (classifyTvPlayKey(event.keyCode, event.source)) {
            TvPlayKeyAction.PASS_THROUGH -> super.dispatchKeyEvent(event)
            TvPlayKeyAction.LEAVE -> consumeTvKey { if (firstDown) leaveAndStopPicture() }
            TvPlayKeyAction.SUMMON_OVERLAY -> consumeTvKey { if (firstDown) overlay.summonOverlay() }
            TvPlayKeyAction.FORWARD_GAMEPAD ->
                if (inputBridge.handleDesktopVirtualMouseKey(event)) true else super.dispatchKeyEvent(event)
        }
    }

    private fun handleTvOverlayKeyEvent(event: KeyEvent): Boolean {
        val firstDown = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0
        return when (classifyTvMenuKey(event.keyCode)) {
            TvMenuKeyAction.CLOSE_MENU -> consumeTvKey { if (firstDown) overlay.dismissOverlay() }
            TvMenuKeyAction.LEAVE_SURFACE ->
                consumeTvKey {
                    if (firstDown) {
                        overlay.dismissOverlay()
                        leaveAndStopPicture()
                    }
                }
            TvMenuKeyAction.ACTIVATE -> consumeTvKey { if (firstDown) overlay.activateFocusedTvAction() }
            TvMenuKeyAction.MOVE_FOCUS ->
                consumeTvKey {
                    if (event.action == KeyEvent.ACTION_DOWN) overlay.handleTvOverlayDpad(event.keyCode)
                }
            TvMenuKeyAction.PASS_THROUGH -> super.dispatchKeyEvent(event)
        }
    }

    private inline fun consumeTvKey(action: () -> Unit): Boolean {
        action()
        return true
    }

    private fun setDisplayLowLatencyMode(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setPreferMinimalPostProcessing(enabled)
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
                    ),
                isTelevision = tvFormFactor.isTelevision,
            )
        overlay.install(
            initialLayer = initialLayer,
            initialTelemetryMode = telemetryPreferenceStore.mode,
            pcName = hub.summary(connectionId)?.label.orEmpty(),
        )
        if (!tvFormFactor.isTelevision) {
            ViewCompat.setOnApplyWindowInsetsListener(binding.root, ::applyOverlayCutoutInsets)
        }
    }

    private fun applyOverlayCutoutInsets(
        view: View,
        insets: WindowInsetsCompat,
    ): WindowInsetsCompat {
        val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
        val startPx = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) cutout.right else cutout.left
        overlay.applyCutoutInsets(
            topPx = cutout.top,
            startPx = startPx,
            bottomPx = maxOf(cutout.bottom, nav.bottom),
        )
        return insets
    }

    private fun installLayers(initialLayer: PlayLayer) {
        val deps =
            PlaySurfaceLayerDeps(
                hub = hub,
                satellite = satellite,
                inputRateStore = inputRateStore,
                virtualFeedback = virtualFeedback,
                micMute = micMute,
                padArrangements = padArrangements,
                lastPadSkin = lastPadSkin,
                mouseSurfaceStore = mouseSurfaceStore,
                pointerRefusedStore = pointerRefusedStore,
            )
        layers = PlaySurfaceInputLayers(this, binding, connectionId, deps, onBackgroundTouch = overlay::toggleOverlay)
        layers.install(initialLayer)
    }

    private fun installPictureGround() {
        binding.pictureSurfaceView.holder.addCallback(surfaceCallback)
        binding.pictureFrame.addOnLayoutChangeListener(pictureLayoutListener)
        binding.pictureFrame.setOnClickListener { overlay.toggleOverlay() }
    }

    private fun observeScreenAndViewer() {
        if (isMoonlightSession) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    moonlight.connections.collect { map -> handleMoonlightConnectionUpdate(map[connectionId]) }
                }
            }
        } else {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    screenController.screens.state.collect { screens -> handleScreenSnapshot(screens[connectionId]) }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    pollViewerStatus()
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

    private fun handleMoonlightConnectionUpdate(conn: MoonlightConnection?) {
        if (surfaceClosed) return
        hub.summary(connectionId)?.label?.let(overlay::updatePcName)
        val video = conn?.activeVideo
        if (video != null) {
            hadPicture = true
            updateVideoGeometryAndRate(video)
        }
        val state = conn?.state?.value
        val ended = state == MoonlightSessionState.Ended || state == MoonlightSessionState.Dropped
        val vanished = hadPicture && (conn == null || state == MoonlightSessionState.Idle)
        if (ended || vanished) {
            closeWithoutLastPicture()
        }
    }

    private fun pollFastSurfaceState() {
        if (surfaceClosed || !::inputBridge.isInitialized) return
        inputBridge.pollFastState(overlayOrDialogOpen = overlay.isOverlayOpen || overlay.isDialogOpen)
    }

    private fun handleScreenSnapshot(screen: PcScreen?) {
        if (surfaceClosed) return
        hub.summary(connectionId)?.label?.let(overlay::updatePcName)
        val viewing = screen?.viewing
        val picture = viewing?.picture
        if (picture != null) {
            hadPicture = true
            updateVideoGeometryAndRate(picture)
            trackSoundNotices(screen)
        }
        val ended = screen?.ended
        val endedTerminally = isTerminalPictureEnding(ended)
        val vanishedAfterOpen = hadPicture && picture == null && ended?.reason != EndReason.RESTARTED
        if (endedTerminally || vanishedAfterOpen) {
            closeWithoutLastPicture()
            return
        }
        val status = screenController.viewerStatus(connectionId)
        updateOverlayFrom(screen, status)
    }

    private fun trackSoundNotices(screen: PcScreen) {
        val viewing = screen.viewing ?: return
        val state = screen.state
        val features = hostFeaturesStore.featuresFor(connectionId)
        if (!checkedInitialSound) {
            checkedInitialSound = true
            hadSoundWithPicture = viewing.sound
            when {
                !viewing.sound && state?.audio?.route == SoundRoute.OFF -> overlay.showSoundOff()
                !viewing.sound && features?.sound != false && state?.audio?.route == SoundRoute.WITH_THE_PICTURE ->
                    overlay.showSoundFailed()
            }
            return
        }
        if (hadSoundWithPicture && !viewing.sound && state?.audio?.route == SoundRoute.OFF) {
            overlay.showSoundOff()
        }
        hadSoundWithPicture = viewing.sound
    }

    private fun pollViewerStatus() {
        if (surfaceClosed) return
        if (isMoonlightSession) {
            val conn = moonlight.get(connectionId)
            conn?.activeVideo?.let { video ->
                hadPicture = true
                updateVideoGeometryAndRate(video)
            }
            val status = conn?.viewerStatus()
            val nowMs = SystemClock.uptimeMillis()
            if (status != null && status.numbers.framesShown > lastFramesShown) {
                lastFramesShown = status.numbers.framesShown
                lastFrameChangeMs = nowMs
                hasShownFirstPicture = true
            }
            setPictureStill(hasShownFirstPicture && (nowMs - lastFrameChangeMs) >= STILL_PICTURE_SLEEP_MS)
            updateOverlayFrom(screen = null, status = status, nowMs = nowMs)
            return
        }
        val screen = screenController.screens.screenOf(connectionId)
        val status = screenController.viewerStatus(connectionId)
        val nowMs = SystemClock.uptimeMillis()
        if (status != null && status.numbers.framesShown > lastFramesShown) {
            lastFramesShown = status.numbers.framesShown
            lastFrameChangeMs = nowMs
            hasShownFirstPicture = true
        }
        val stillLongEnough = hasShownFirstPicture && (nowMs - lastFrameChangeMs) >= STILL_PICTURE_SLEEP_MS
        setPictureStill(stillLongEnough)
        updateOverlayFrom(screen, status, nowMs)
    }

    private fun updateOverlayFrom(
        screen: PcScreen?,
        status: ViewerStatus?,
        nowMs: Long = SystemClock.uptimeMillis(),
    ) {
        val viewing = screen?.viewing
        val phase = status?.phase ?: viewing?.phase ?: ViewerPhase.OPENING
        val hostHides = status?.hostHidesItsScreen ?: viewing?.hostHidesItsScreen ?: false
        val hdr10 = status?.hdr10Active == true || viewing?.picture?.isHdr10 == true
        applyWindowColorMode(hdr10)
        overlay.updateState(
            screen = screen,
            features = hostFeaturesStore.featuresFor(connectionId),
            status = status,
            phase = phase,
            hasFirstPicture = hasShownFirstPicture || (status?.numbers?.framesShown ?: 0L) > 0L,
            hostHidesScreen = hostHides,
            nowMs = nowMs,
        )
    }

    private fun updateVideoGeometryAndRate(video: StreamVideo) {
        val changed = currentVideo != video
        currentVideo = video
        if (!changed) return
        fitSurfaceToContainer()
        setPictureTargetFps(video.fps)
        applySurfaceFrameRate(attachedSurface, video.fps)
        applyWindowColorMode(video.isHdr10)
    }

    private fun applyWindowColorMode(hdr10: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (hdr10 == activeHdrColorMode) return
        activeHdrColorMode = hdr10
        window.colorMode = if (hdr10) ActivityInfo.COLOR_MODE_HDR else ActivityInfo.COLOR_MODE_DEFAULT
    }

    private fun fitSurfaceToContainer() {
        val video = currentVideo ?: return
        binding.playCursorOverlay.setVideoSize(video.width, video.height)
        val fitted = fitPictureSize(binding.pictureFrame.width, binding.pictureFrame.height, video.width, video.height)
        if (fitted.width <= 0 || fitted.height <= 0) return
        syncFrameChildSize(binding.pictureSurfaceView, fitted.width, fitted.height)
        syncFrameChildSize(binding.playCursorOverlay, fitted.width, fitted.height)
    }

    private fun syncFrameChildSize(
        view: View,
        width: Int,
        height: Int,
    ) {
        val lp = view.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.width == width && lp.height == height) return
        lp.width = width
        lp.height = height
        view.layoutParams = lp
    }

    private fun applySurfaceFrameRate(
        surface: Surface?,
        fps: Int?,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || surface == null || !surface.isValid) return
        if (fps == null || fps <= 0) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            surface.setFrameRate(
                fps.toFloat(),
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                Surface.CHANGE_FRAME_RATE_ALWAYS,
            )
        } else {
            surface.setFrameRate(fps.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
        }
    }

    private fun switchLayer(layer: PlayLayer) {
        layers.setLayer(layer)
        overlay.onLayerChanged(layer)
    }

    private fun toggleSessionMode(): SessionMode = inputBridge.toggleSessionMode()

    private fun muteSoundHere() {
        if (isMoonlightSession) {
            moonlight.get(connectionId)?.setSound(false)
            return
        }
        lifecycleScope.launch {
            screenController.silenceTheSound(connectionId)
        }
    }

    private fun requestSoundHere() {
        if (isMoonlightSession) {
            moonlight.get(connectionId)?.setSound(true)
            return
        }
        lifecycleScope.launch {
            val result = screenController.giveTheSoundBack(connectionId)
            if (result == ScreenResult.NOTHING_PLAYABLE) {
                overlay.showSoundFailed()
            }
        }
    }

    private fun closeAppOnPc(
        app: ScreenApp,
        force: Boolean,
    ) {
        if (isMoonlightSession) {
            val host =
                moonlight
                    .get(connectionId)
                    ?.host
                    ?.value
            if (host != null) moonlight.quitHostApp(host)
            return
        }
        lifecycleScope.launch {
            screenController.closeApp(connectionId, app.id, force = force)
        }
    }

    private fun handlePipChange(inPictureInPicture: Boolean) {
        when (playSurfacePipActionFor(inPictureInPicture, surfaceClosed)) {
            PlaySurfacePipAction.STOP_PICTURE_KEEP_TILE -> stopPictureForPipTile()
            PlaySurfacePipAction.FINISH_AFTER_PIP -> if (!isFinishing) finish()
            PlaySurfacePipAction.NONE -> Unit
        }
    }

    // D-91: Leaving Dish (including auto-PiP for a Direct controller under LeaveBehavior.TILE)
    // always stops the PC picture and its attached sound immediately while leaving the PiP status
    // tile alive until the user returns.
    private fun stopPictureForPipTile() {
        if (surfaceClosed) return
        surfaceClosed = true
        setDisplayLowLatencyMode(false)
        if (::overlay.isInitialized) overlay.dismissPopups()
        if (::layers.isInitialized) layers.onStop()
        detachSurface()
        if (::binding.isInitialized) {
            binding.pictureSurfaceView.visibility = View.INVISIBLE
            binding.playCursorOverlay.clearCursor()
            binding.layerContainer.visibility = View.GONE
            binding.playStatusBanner.visibility = View.GONE
            binding.playTelemetryHud.visibility = View.GONE
            binding.playSummonHandle.visibility = View.GONE
            binding.playCommandOverlay.visibility = View.GONE
        }
        if (connectionId.isNotEmpty()) {
            if (isMoonlightSession) {
                moonlight.get(connectionId)?.stopMediaViewer()
            } else {
                screenController.stopThePictureAsync(connectionId)
            }
        }
    }

    private fun leaveAndStopPicture() {
        if (surfaceClosed) return
        surfaceClosed = true
        setDisplayLowLatencyMode(false)
        detachSurface()
        if (::binding.isInitialized) binding.pictureSurfaceView.visibility = View.INVISIBLE
        if (connectionId.isNotEmpty()) {
            if (isMoonlightSession) {
                moonlight.get(connectionId)?.stopMediaViewer()
            } else {
                screenController.stopThePictureAsync(connectionId)
            }
        }
        if (!isFinishing) finish()
    }

    private fun closeWithoutLastPicture() {
        if (surfaceClosed) return
        surfaceClosed = true
        setDisplayLowLatencyMode(false)
        detachSurface()
        if (::binding.isInitialized) binding.pictureSurfaceView.visibility = View.INVISIBLE
        if (!isFinishing) finish()
    }

    private fun detachSurface() {
        attachedSurface = null
        if (connectionId.isNotEmpty()) {
            attachViewerSurface(null)
        }
    }

    private fun attachViewerSurface(surface: Surface?) {
        if (isMoonlightSession) {
            moonlight.get(connectionId)?.setSurface(surface)
        } else {
            screenController.setSurface(connectionId, surface)
        }
    }

    private inner class PictureSurfaceCallback : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            if (surfaceClosed || connectionId.isEmpty()) return
            attachedSurface = holder.surface
            attachViewerSurface(holder.surface)
            applySurfaceFrameRate(holder.surface, currentVideo?.fps)
        }

        override fun surfaceChanged(
            holder: SurfaceHolder,
            format: Int,
            width: Int,
            height: Int,
        ) {
            if (surfaceClosed || connectionId.isEmpty()) return
            if (attachedSurface !== holder.surface) {
                attachedSurface = holder.surface
                attachViewerSurface(holder.surface)
            }
            applySurfaceFrameRate(holder.surface, currentVideo?.fps)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            detachSurface()
        }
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

    companion object {
        const val EXTRA_CONNECTION_ID = BaseInputOverlayActivity.EXTRA_CONNECTION_ID
        const val EXTRA_PLAY_LAYER = "extra_play_layer"

        private const val STATE_PLAY_LAYER = "state_play_layer"
        private const val VIEWER_POLL_MS = 500L
        private const val FAST_POLL_MS = 16L
    }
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
