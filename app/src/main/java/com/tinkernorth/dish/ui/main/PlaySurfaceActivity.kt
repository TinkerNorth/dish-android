// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.addCallback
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
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenResult
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.source.store.LastPadSkinStore
import com.tinkernorth.dish.source.store.MicMuteStore
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.PadArrangementStore
import com.tinkernorth.dish.source.store.PointerRefusedStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.VirtualPadFeedbackStore
import com.tinkernorth.dish.ui.screens.resolvePictureFigures
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Full-screen play surface hosting a PC's picture on a [android.view.SurfaceView] centered on
 * true black (`dish_picture_ground`) with zero or one zero-latency View touch layer over it and
 * the floating Play pill (D-91).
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

    private lateinit var binding: ActivityPlaySurfaceBinding
    private lateinit var layers: PlaySurfaceInputLayers
    private lateinit var pill: PlaySurfacePillController

    private val surfaceCallback = PictureSurfaceCallback()
    private val pictureLayoutListener = PictureContainerLayoutListener()

    private var basePillTopMargin: Int = 0
    private var currentVideo: StreamVideo? = null
    private var attachedSurface: Surface? = null
    private var hadPicture: Boolean = false
    private var hasShownFirstPicture: Boolean = false
    private var hadSoundWithPicture: Boolean = false
    private var checkedInitialSound: Boolean = false
    private var lastFramesShown: Long = 0L
    private var lastFrameChangeMs: Long = 0L
    private var surfaceClosed: Boolean = false

    override fun rootView(): View = binding.root

    override val resendIntervalNs: Long = RESEND_INTERVAL_NS_DEFAULT

    override val showsMicChip: Boolean get() = false

    override val showsStreamingPill: Boolean get() = false

    override val requiresBoundSlot: Boolean get() = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlaySurfaceBinding.inflate(layoutInflater)
        setContentView(binding.root)
        installBaseScaffolding()

        lastFrameChangeMs = SystemClock.uptimeMillis()
        val initialLayer = parsePlayLayer(intent.getStringExtra(EXTRA_PLAY_LAYER))
        installPill(initialLayer)
        installLayers(initialLayer)
        installPictureGround()
        onBackPressedDispatcher.addCallback(this) { leaveAndStopPicture() }
        observeScreenAndViewer()
    }

    override fun onStart() {
        super.onStart()
        layers.onStart()
    }

    override fun onStop() {
        pill.dismissPopups()
        layers.onStop()
        val leaving = !isChangingConfigurations
        if (leaving) {
            leaveAndStopPicture()
        }
        super.onStop()
    }

    override fun onDestroy() {
        binding.pictureSurfaceView.holder.removeCallback(surfaceCallback)
        binding.pictureFrame.removeOnLayoutChangeListener(pictureLayoutListener)
        detachSurface()
        pill.dispose()
        super.onDestroy()
    }

    override fun resendOneIfReady() = layers.resendIfReady(::resendDue)

    private fun installPill(initialLayer: PlayLayer) {
        pill =
            PlaySurfacePillController(
                activity = this,
                binding = binding,
                actions =
                    PlayPillActions(
                        onBack = ::leaveAndStopPicture,
                        onSelectLayer = ::switchLayer,
                        onSoundHere = ::requestSoundHere,
                        onCloseAppConfirmed = ::closeAppOnPc,
                    ),
            )
        pill.install(initialLayer)
        basePillTopMargin = (binding.playPill.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
        ViewCompat.setOnApplyWindowInsetsListener(binding.playPill, ::applyPillCutoutInsets)
    }

    private fun applyPillCutoutInsets(
        view: View,
        insets: WindowInsetsCompat,
    ): WindowInsetsCompat {
        val topInset = insets.getInsets(WindowInsetsCompat.Type.displayCutout()).top
        val lp = view.layoutParams as? ViewGroup.MarginLayoutParams
        if (lp != null) {
            lp.topMargin = basePillTopMargin + topInset
            view.layoutParams = lp
        }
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
        layers = PlaySurfaceInputLayers(this, binding, connectionId, deps, onBackgroundTouch = pill::reveal)
        layers.install(initialLayer)
    }

    private fun installPictureGround() {
        binding.pictureSurfaceView.holder.addCallback(surfaceCallback)
        binding.pictureFrame.addOnLayoutChangeListener(pictureLayoutListener)
        binding.pictureFrame.setOnClickListener { pill.reveal() }
    }

    private fun observeScreenAndViewer() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                screenController.screens.state.collect { screens -> handleScreenSnapshot(screens[connectionId]) }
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
    }

    private fun handleScreenSnapshot(screen: PcScreen?) {
        if (surfaceClosed) return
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
        updatePillFrom(screen, status)
    }

    private fun trackSoundNotices(screen: PcScreen) {
        val viewing = screen.viewing ?: return
        val state = screen.state
        val features = hostFeaturesStore.featuresFor(connectionId)
        if (!checkedInitialSound) {
            checkedInitialSound = true
            hadSoundWithPicture = viewing.sound
            when {
                !viewing.sound && state?.audio?.route == SoundRoute.OFF -> pill.showSoundOff()
                !viewing.sound && features?.sound != false && state?.audio?.route == SoundRoute.WITH_THE_PICTURE ->
                    pill.showSoundFailed()
            }
            return
        }
        if (hadSoundWithPicture && !viewing.sound && state?.audio?.route == SoundRoute.OFF) {
            pill.showSoundOff()
        }
        hadSoundWithPicture = viewing.sound
    }

    private fun pollViewerStatus() {
        if (surfaceClosed) return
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
        updatePillFrom(screen, status)
    }

    private fun updatePillFrom(
        screen: PcScreen?,
        status: ViewerStatus?,
    ) {
        val viewing = screen?.viewing
        val phase = status?.phase ?: viewing?.phase ?: ViewerPhase.OPENING
        val hostHides = status?.hostHidesItsScreen ?: viewing?.hostHidesItsScreen ?: false
        val figures = viewing?.picture?.let { resolvePictureFigures(it, status) }
        pill.updateState(
            screen = screen,
            features = hostFeaturesStore.featuresFor(connectionId),
            phase = phase,
            hasFirstPicture = hasShownFirstPicture || (status?.numbers?.framesShown ?: 0L) > 0L,
            hostHidesScreen = hostHides,
            pictureFigures = figures,
        )
    }

    private fun updateVideoGeometryAndRate(video: StreamVideo) {
        val changed = currentVideo != video
        currentVideo = video
        if (!changed) return
        fitSurfaceToContainer()
        setPictureTargetFps(video.fps)
        applySurfaceFrameRate(attachedSurface, video.fps)
    }

    private fun fitSurfaceToContainer() {
        val video = currentVideo ?: return
        val fitted = fitPictureSize(binding.pictureFrame.width, binding.pictureFrame.height, video.width, video.height)
        if (fitted.width <= 0 || fitted.height <= 0) return
        val lp = binding.pictureSurfaceView.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.width == fitted.width && lp.height == fitted.height) return
        lp.width = fitted.width
        lp.height = fitted.height
        binding.pictureSurfaceView.layoutParams = lp
    }

    private fun applySurfaceFrameRate(
        surface: Surface?,
        fps: Int?,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || surface == null || !surface.isValid) return
        if (fps == null || fps <= 0) return
        surface.setFrameRate(fps.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
    }

    private fun switchLayer(layer: PlayLayer) {
        layers.setLayer(layer)
        pill.onLayerChanged(layer)
    }

    private fun requestSoundHere() {
        lifecycleScope.launch {
            val result = screenController.giveTheSoundBack(connectionId)
            if (result == ScreenResult.NOTHING_PLAYABLE) {
                pill.showSoundFailed()
            }
        }
    }

    private fun closeAppOnPc(app: ScreenApp) {
        lifecycleScope.launch {
            screenController.closeApp(connectionId, app.id)
        }
    }

    private fun leaveAndStopPicture() {
        if (surfaceClosed) return
        surfaceClosed = true
        detachSurface()
        binding.pictureSurfaceView.visibility = View.INVISIBLE
        if (connectionId.isNotEmpty()) {
            screenController.stopThePictureAsync(connectionId)
        }
        if (!isFinishing) finish()
    }

    private fun closeWithoutLastPicture() {
        if (surfaceClosed) return
        surfaceClosed = true
        detachSurface()
        binding.pictureSurfaceView.visibility = View.INVISIBLE
        if (!isFinishing) finish()
    }

    private fun detachSurface() {
        attachedSurface = null
        if (connectionId.isNotEmpty()) {
            screenController.setSurface(connectionId, null)
        }
    }

    private inner class PictureSurfaceCallback : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            if (surfaceClosed || connectionId.isEmpty()) return
            attachedSurface = holder.surface
            screenController.setSurface(connectionId, holder.surface)
            applySurfaceFrameRate(holder.surface, currentVideo?.fps)
        }

        override fun surfaceChanged(
            holder: SurfaceHolder,
            format: Int,
            width: Int,
            height: Int,
        ) {
            if (surfaceClosed || connectionId.isEmpty()) return
            attachedSurface = holder.surface
            screenController.setSurface(connectionId, holder.surface)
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

        private const val VIEWER_POLL_MS = 500L
    }
}
