// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.content.DialogInterface
import android.os.SystemClock
import android.util.TypedValue
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CongestionWindowTracker
import com.tinkernorth.dish.composer.PLAY_CLOSE_GRACE_MS
import com.tinkernorth.dish.composer.PLAY_OVERLAY_AUTO_HIDE_MS
import com.tinkernorth.dish.composer.PLAY_PILL_TRANSIENT_STATUS_MS
import com.tinkernorth.dish.composer.PlayAppCloseState
import com.tinkernorth.dish.composer.PlayHudLabels
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlayOverlaySpec
import com.tinkernorth.dish.composer.PlayPillInput
import com.tinkernorth.dish.composer.PlayPillMessageKind
import com.tinkernorth.dish.composer.PlayPillStatus
import com.tinkernorth.dish.composer.PlayPillTone
import com.tinkernorth.dish.composer.PlaySoundActionState
import com.tinkernorth.dish.composer.StreamingDiagnosticKind
import com.tinkernorth.dish.composer.TelemetryLossWindow
import com.tinkernorth.dish.composer.diagnoseStreamingIssue
import com.tinkernorth.dish.composer.formatPlayTelemetryHud
import com.tinkernorth.dish.composer.playOverlayAutoHidePaused
import com.tinkernorth.dish.composer.playOverlaySpecFor
import com.tinkernorth.dish.composer.playPillStatusFor
import com.tinkernorth.dish.composer.resolvePlayHudAudioState
import com.tinkernorth.dish.composer.resolvePlayHudCaptureStrategy
import com.tinkernorth.dish.composer.shouldShowPlaySummonHandle
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.source.store.PlayTelemetryHudMode
import com.tinkernorth.dish.ui.tv.nextTvOverlayAction
import com.tinkernorth.dish.ui.tv.tvOverlayActionsFor

internal class PlayPillActions(
    val onLeaveStream: () -> Unit,
    val onSelectLayer: (PlayLayer) -> Unit,
    val onMuteSound: () -> Unit,
    val onRestoreSound: () -> Unit,
    val onCycleTelemetry: () -> PlayTelemetryHudMode,
    val onCloseAppConfirmed: (ScreenApp, Boolean) -> Unit,
    val onToggleSessionMode: () -> SessionMode,
    val onOpenStreamQuality: () -> Unit = {},
    val onOpenAudioStream: () -> Unit = {},
)

/**
 * Drives the D-96 zero-chrome-at-rest video-player Play surface:
 * - Priority-ordered non-blocking transient status banners (`Starting…`, `Stopped responding`,
 *   `Screen not available`, `Closing…`, `{App} is still running.` + inline `Force close`,
 *   `Couldn't play the sound`, `Sound off`, and TV one-shot gamepad hint).
 * - Translucent Command Overlay (`Resume`, `Leave stream`, `Close app` non-Desktop only,
 *   `Telemetry`, `Sound`, `Controls` non-TV only) with 4.0 s idle auto-hide paused on hover,
 *   dialog, screen reader, or non-TV focus, and safe initial TV D-pad focus on `Leave stream`.
 * - Opt-in 2 Hz pointer-passthrough Live Telemetry HUD anchored top-left.
 */
internal class PlaySurfacePillController(
    private val activity: PlaySurfaceActivity,
    private val binding: ActivityPlaySurfaceBinding,
    private val actions: PlayPillActions,
    private val isTelevision: Boolean = false,
    private val isSatellite: Boolean = true,
    private val isLocalSoundMuted: () -> Boolean = { false },
) {
    private var hasShownFirstPicture = false
    private var viewerPhase = ViewerPhase.OPENING
    private var hostHidesItsScreen = false
    private var closeState = PlayAppCloseState.IDLE
    private var closingApp: ScreenApp? = null
    private var soundFailedVisible = false
    private var soundOffVisible = false
    private var gamepadNoticeVisible = false
    private var modeNoticeText: String? = null
    private var liveQualityBannerText: String? = null
    private var activeDiagnostic: StreamingDiagnosticKind? = null
    private var openingStartedAtMs: Long = 0L
    private var overlayOpen = false
    private var telemetryMode = PlayTelemetryHudMode.OFF
    private var sessionMode = SessionMode.GAME
    private var pointerHovered = false
    private var nonTvFocusInside = false
    private var currentLayer = PlayLayer.NONE
    private var currentPcName = ""
    private var currentScreen: PcScreen? = null
    private var currentFeatures: HostFeatureSet? = null
    private var currentStatus: ViewerStatus? = null
    private var activeOverlayActions: List<PlayOverlayAction> = emptyList()
    private var focusedOverlayAction: PlayOverlayAction? = null

    private var baseTopInsetPx = 0
    private var baseStartInsetPx = 0
    private var baseBottomInsetPx = 0

    private var controlsPopup: PopupMenu? = null
    private var closeDialog: AlertDialog? = null

    private val lossWindow = TelemetryLossWindow()
    private val congestionTracker = CongestionWindowTracker()
    private val hudLabels =
        PlayHudLabels(
            virtualStrategy = activity.getString(R.string.play_hud_virtual),
            mirrorStrategy = activity.getString(R.string.play_hud_mirror),
            soundOn = activity.getString(R.string.play_hud_sound_on),
            soundOff = activity.getString(R.string.dish_sound_off),
            soundElsewhere = activity.getString(R.string.play_hud_sound_elsewhere),
            noSound = activity.getString(R.string.play_hud_no_sound),
        )

    val isOverlayOpen: Boolean get() = overlayOpen
    val isDialogOpen: Boolean get() = closeDialog?.isShowing == true

    private val autoHideRunnable = Runnable(::hideOverlayIfAllowed)
    private val closingGraceRunnable = Runnable(::onClosingGraceExpired)
    private val clearSoundFailedRunnable =
        Runnable {
            soundFailedVisible = false
            renderBanner()
        }
    private val clearSoundOffRunnable =
        Runnable {
            soundOffVisible = false
            renderBanner()
        }
    private val clearGamepadNoticeRunnable =
        Runnable {
            gamepadNoticeVisible = false
            renderBanner()
        }
    private val clearModeNoticeRunnable =
        Runnable {
            modeNoticeText = null
            renderBanner()
        }

    private val overlayHoverListener = PlayOverlayHoverListener(this)
    private val closeDialogDismissListener = PlayCloseDialogDismissListener(this)
    private val controlsDismissListener = PlayControlsPopupDismissListener(this)

    fun install(
        initialLayer: PlayLayer,
        initialTelemetryMode: PlayTelemetryHudMode,
        pcName: String,
    ) {
        currentLayer = initialLayer
        telemetryMode = initialTelemetryMode
        currentPcName = pcName
        openingStartedAtMs = SystemClock.uptimeMillis()
        configurePlatformGeometry()
        wireActionListeners()
        renderModeAction()
        renderBanner()
        renderSummonHandle()
        renderTelemetryHud(nowMs = openingStartedAtMs)
    }

    fun applyCutoutInsets(
        topPx: Int,
        startPx: Int,
        bottomPx: Int,
    ) {
        if (isTelevision) return
        baseTopInsetPx = topPx
        baseStartInsetPx = startPx
        baseBottomInsetPx = bottomPx
        applyDynamicMargins()
    }

    fun onLayerChanged(layer: PlayLayer) {
        currentLayer = layer
        renderSummonHandle()
        if (overlayOpen) refreshOverlayActions(resetFocus = false)
    }

    fun updatePcName(pcName: String) {
        if (pcName.isNotBlank() && pcName != currentPcName) {
            currentPcName = pcName
            if (overlayOpen) renderOverlayHeader()
        }
    }

    fun updateState(
        screen: PcScreen?,
        features: HostFeatureSet?,
        status: ViewerStatus?,
        phase: ViewerPhase,
        hasFirstPicture: Boolean,
        hostHidesScreen: Boolean,
        nowMs: Long = SystemClock.uptimeMillis(),
    ) {
        currentScreen = screen
        currentFeatures = features
        currentStatus = status
        viewerPhase = phase
        hasShownFirstPicture = hasFirstPicture
        hostHidesItsScreen = hostHidesScreen
        val numbers = status?.numbers
        val lossPct =
            if (numbers != null) {
                lossWindow.recordAndPercent(nowMs, numbers.framesShown, numbers.framesLost)
            } else {
                0.0
            }
        val sustainedCongestion = congestionTracker.update(nowMs, lossPct)
        activeDiagnostic =
            diagnoseStreamingIssue(
                status = status,
                activeCodec = screen?.viewing?.picture?.codec,
                openingElapsedMs = (nowMs - openingStartedAtMs).coerceAtLeast(0L),
                sustainedCongestion = sustainedCongestion,
            )
        reconcileCloseLifecycle(screen)
        renderBanner()
        renderSummonHandle()
        renderTelemetryHud(nowMs, precomputedLossPct = lossPct)
        if (overlayOpen) {
            renderOverlayHeader()
            refreshOverlayActions(resetFocus = false)
        }
    }

    fun updateSessionMode(
        mode: SessionMode,
        announce: Boolean = false,
    ) {
        sessionMode = mode
        renderModeAction()
        if (announce) {
            modeNoticeText =
                activity.getString(
                    if (mode == SessionMode.DESKTOP) R.string.dish_mode_desktop_active else R.string.dish_mode_game_active,
                )
            binding.playStatusBanner.removeCallbacks(clearModeNoticeRunnable)
            binding.playStatusBanner.postDelayed(clearModeNoticeRunnable, PLAY_PILL_TRANSIENT_STATUS_MS)
            renderBanner()
        }
    }

    fun activateFocusedTvAction(): Boolean {
        val focused = focusedOverlayAction ?: return false
        actionViewFor(focused).performClick()
        return true
    }

    fun showGamepadNotice() {
        gamepadNoticeVisible = true
        binding.playStatusBanner.removeCallbacks(clearGamepadNoticeRunnable)
        binding.playStatusBanner.postDelayed(clearGamepadNoticeRunnable, PLAY_PILL_TRANSIENT_STATUS_MS)
        renderBanner()
    }

    fun showSoundFailed() {
        soundFailedVisible = true
        binding.playStatusBanner.removeCallbacks(clearSoundFailedRunnable)
        binding.playStatusBanner.postDelayed(clearSoundFailedRunnable, PLAY_PILL_TRANSIENT_STATUS_MS)
        renderBanner()
    }

    fun showSoundOff() {
        soundOffVisible = true
        binding.playStatusBanner.removeCallbacks(clearSoundOffRunnable)
        binding.playStatusBanner.postDelayed(clearSoundOffRunnable, PLAY_PILL_TRANSIENT_STATUS_MS)
        renderBanner()
    }

    fun setLiveQualityBanner(text: String?) {
        liveQualityBannerText = text?.takeIf(String::isNotBlank)
        renderBanner()
    }

    fun toggleOverlay() {
        if (overlayOpen) dismissOverlay() else summonOverlay()
    }

    fun summonOverlay() {
        overlayOpen = true
        binding.playCommandOverlay.isVisible = true
        renderOverlayHeader()
        refreshOverlayActions(resetFocus = true)
        renderSummonHandle()
        applyDynamicMargins()
        scheduleOverlayAutoHide()
    }

    fun dismissOverlay() {
        if (!overlayOpen) return
        controlsPopup?.dismiss()
        controlsPopup = null
        overlayOpen = false
        pointerHovered = false
        nonTvFocusInside = false
        focusedOverlayAction = null
        binding.playCommandOverlay.isVisible = false
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
        renderSummonHandle()
        applyDynamicMargins()
    }

    fun handleTvOverlayDpad(keyCode: Int): Boolean {
        val next = nextTvOverlayAction(activeOverlayActions, focusedOverlayAction, keyCode) ?: return false
        focusedOverlayAction = next
        actionViewFor(next).requestFocus()
        scheduleOverlayAutoHide()
        return true
    }

    fun dismissPopups() {
        controlsPopup?.dismiss()
        controlsPopup = null
        closeDialog?.dismiss()
        closeDialog = null
        dismissOverlay()
    }

    fun dispose() {
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
        binding.playStatusBanner.removeCallbacks(closingGraceRunnable)
        binding.playStatusBanner.removeCallbacks(clearSoundFailedRunnable)
        binding.playStatusBanner.removeCallbacks(clearSoundOffRunnable)
        binding.playStatusBanner.removeCallbacks(clearGamepadNoticeRunnable)
        binding.playStatusBanner.removeCallbacks(clearModeNoticeRunnable)
        dismissPopups()
    }

    private fun configurePlatformGeometry() {
        val hudSizePx =
            activity.resources.getDimension(if (isTelevision) R.dimen.text_body_lg else R.dimen.text_label)
        binding.tvPlayTelemetryHud.setTextSize(TypedValue.COMPLEX_UNIT_PX, hudSizePx)
        binding.btnPlayActionControls.isVisible = !isTelevision
        applyDynamicMargins()
    }

    private fun applyDynamicMargins() {
        applyPlayOverlayMargins(
            activity = activity,
            binding = binding,
            isTelevision = isTelevision,
            overlayOpen = overlayOpen,
            baseTopInsetPx = baseTopInsetPx,
            baseStartInsetPx = baseStartInsetPx,
            baseBottomInsetPx = baseBottomInsetPx,
        )
    }

    private fun wireActionListeners() {
        binding.playSummonHandle.setOnClickListener { summonOverlay() }
        if (!isTelevision) {
            binding.playOverlayScrim.setOnClickListener { dismissOverlay() }
        }
        binding.playTelemetryHud.contentDescription = activity.getString(R.string.dish_telemetry)
        binding.btnPlayBannerForceClose.setOnClickListener { onBannerForceCloseClicked() }
        binding.btnPlayActionResume.setOnClickListener { dismissOverlay() }
        binding.btnPlayActionLeave.setOnClickListener { onLeaveStreamClicked() }
        binding.btnPlayActionCloseApp.setOnClickListener { onCloseAppActionClicked() }
        binding.btnPlayActionTelemetry.setOnClickListener { onTelemetryActionClicked() }
        binding.btnPlayActionSound.setOnClickListener { onSoundActionClicked() }
        binding.btnPlayActionQuality.setOnClickListener { onQualityActionClicked() }
        binding.btnPlayActionMode.setOnClickListener { onModeActionClicked() }
        binding.btnPlayActionControls.setOnClickListener { onControlsActionClicked() }
        binding.playOverlayActionBar.setOnHoverListener(overlayHoverListener)
        binding.playOverlayTopBar.setOnHoverListener(overlayHoverListener)
        wireActionFocus(binding.btnPlayActionResume, PlayOverlayAction.RESUME)
        wireActionFocus(binding.btnPlayActionLeave, PlayOverlayAction.LEAVE_STREAM)
        wireActionFocus(binding.btnPlayActionCloseApp, PlayOverlayAction.CLOSE_APP)
        wireActionFocus(binding.btnPlayActionTelemetry, PlayOverlayAction.TELEMETRY)
        wireActionFocus(binding.btnPlayActionSound, PlayOverlayAction.SOUND)
        wireActionFocus(binding.btnPlayActionQuality, PlayOverlayAction.QUALITY)
        wireActionFocus(binding.btnPlayActionMode, PlayOverlayAction.MODE)
        wireActionFocus(binding.btnPlayActionControls, PlayOverlayAction.CONTROLS)
    }

    private fun wireActionFocus(
        view: View,
        action: PlayOverlayAction,
    ) {
        view.setOnFocusChangeListener(PlayActionFocusListener(this, action))
    }

    internal fun onActionFocusChanged(
        action: PlayOverlayAction,
        hasFocus: Boolean,
    ) {
        if (hasFocus) {
            focusedOverlayAction = action
            if (!isTelevision) nonTvFocusInside = true
        } else if (!isTelevision && focusedOverlayAction == action) {
            nonTvFocusInside = false
        }
        if (overlayOpen) scheduleOverlayAutoHide()
    }

    internal fun onOverlayHoverChanged(hovered: Boolean) {
        pointerHovered = hovered
        scheduleOverlayAutoHide()
    }

    internal fun onCloseDialogDismissed(dialog: DialogInterface) {
        if (closeDialog === dialog) {
            closeDialog = null
            scheduleOverlayAutoHide()
        }
    }

    internal fun onControlsPopupDismissed(menu: PopupMenu) {
        if (controlsPopup === menu) {
            controlsPopup = null
            scheduleOverlayAutoHide()
        }
    }

    private fun onLeaveStreamClicked() {
        dismissOverlay()
        actions.onLeaveStream()
    }

    private fun onCloseAppActionClicked() {
        val spec = currentOverlaySpec()
        val app = spec.closeableApp ?: closingApp ?: return
        confirmCloseApp(app, force = closeState == PlayAppCloseState.STILL_RUNNING)
    }

    private fun onBannerForceCloseClicked() {
        val app = closingApp ?: currentOverlaySpec().closeableApp ?: return
        confirmCloseApp(app, force = true)
    }

    private fun onTelemetryActionClicked() {
        telemetryMode = actions.onCycleTelemetry()
        renderTelemetryHud(SystemClock.uptimeMillis())
        refreshOverlayActions(resetFocus = false)
        scheduleOverlayAutoHide()
    }

    private fun onQualityActionClicked() {
        dismissOverlay()
        actions.onOpenStreamQuality()
    }

    private fun onModeActionClicked() {
        val next = actions.onToggleSessionMode()
        updateSessionMode(next, announce = true)
        scheduleOverlayAutoHide()
    }

    private fun renderModeAction() {
        binding.btnPlayActionMode.setText(
            if (sessionMode == SessionMode.DESKTOP) R.string.dish_mode_desktop else R.string.dish_mode_game,
        )
    }

    private fun onSoundActionClicked() {
        val spec = currentOverlaySpec()
        when (spec.soundState) {
            PlaySoundActionState.AUDIO_STREAM -> {
                dismissOverlay()
                actions.onOpenAudioStream()
                return
            }
            PlaySoundActionState.MUTE -> actions.onMuteSound()
            PlaySoundActionState.UNMUTE, PlaySoundActionState.SOUND_HERE -> actions.onRestoreSound()
            PlaySoundActionState.UNAVAILABLE -> return
        }
        scheduleOverlayAutoHide()
    }

    private fun onControlsActionClicked() {
        if (isTelevision) return
        controlsPopup?.dismiss()
        val popup =
            buildPlayControlsPopup(
                activity = activity,
                anchor = binding.btnPlayActionControls,
                currentLayer = currentLayer,
                onMenuClick = ::handleControlsMenuClick,
                onDismiss = controlsDismissListener,
            )
        controlsPopup = popup
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
        popup.show()
    }

    private fun handleControlsMenuClick(item: MenuItem): Boolean = playLayerForMenuItem(item.itemId)?.let(::selectLayer) ?: false

    private fun selectLayer(layer: PlayLayer): Boolean {
        currentLayer = layer
        actions.onSelectLayer(layer)
        renderSummonHandle()
        scheduleOverlayAutoHide()
        return true
    }

    private fun currentOverlaySpec(): PlayOverlaySpec =
        playOverlaySpecFor(
            layer = currentLayer,
            screen = currentScreen,
            hostFeatures = currentFeatures,
            telemetryEnabled = telemetryMode != PlayTelemetryHudMode.OFF,
            isTelevision = isTelevision,
            telemetryMode = telemetryMode,
            useAudioStreamPopup = isSatellite,
        )

    private fun renderOverlayHeader() {
        renderPlayOverlayHeader(binding, appName = currentAppDisplayName(), pcName = currentPcName)
    }

    private fun currentAppDisplayName(): String {
        val currentId = currentScreen?.state?.app?.id ?: return ""
        return currentScreen
            ?.state
            ?.apps
            ?.firstOrNull { it.id == currentId }
            ?.name
            .orEmpty()
    }

    private fun refreshOverlayActions(resetFocus: Boolean) {
        val spec = currentOverlaySpec()
        val visibleActions = if (isTelevision) tvOverlayActionsFor(spec) else spec.actions
        activeOverlayActions = visibleActions
        renderPlayOverlayActions(activity, binding, spec, visibleActions, closeState, isTelevision)
        if (!isTelevision) return
        val target = resolveTvOverlayFocusTarget(visibleActions, spec.defaultFocusAction, focusedOverlayAction, resetFocus)
        if (target != null) {
            focusedOverlayAction = target
            actionViewFor(target).requestFocus()
        }
    }

    private fun actionViewFor(action: PlayOverlayAction): View =
        when (action) {
            PlayOverlayAction.RESUME -> binding.btnPlayActionResume
            PlayOverlayAction.LEAVE_STREAM -> binding.btnPlayActionLeave
            PlayOverlayAction.CLOSE_APP -> binding.btnPlayActionCloseApp
            PlayOverlayAction.TELEMETRY -> binding.btnPlayActionTelemetry
            PlayOverlayAction.SOUND -> binding.btnPlayActionSound
            PlayOverlayAction.QUALITY -> binding.btnPlayActionQuality
            PlayOverlayAction.MODE -> binding.btnPlayActionMode
            PlayOverlayAction.CONTROLS -> binding.btnPlayActionControls
        }

    private fun renderSummonHandle() {
        binding.playSummonHandle.isVisible = shouldShowPlaySummonHandle(isTelevision, currentLayer, overlayOpen)
    }

    private fun renderBanner() {
        val status = currentBannerStatus()
        val diagnostic = activeDiagnostic
        val qualityText = liveQualityBannerText
        val modeText = modeNoticeText
        val (resolvedStatus, resolvedText) =
            when {
                qualityText != null ->
                    PlayPillStatus(PlayPillMessageKind.STARTING, PlayPillTone.MUTED) to qualityText
                status != null -> {
                    val appName = closingApp?.name?.takeIf { it.isNotBlank() } ?: currentAppDisplayName()
                    status to playBannerTextFor(activity, status.kind, appName)
                }
                diagnostic != null ->
                    PlayPillStatus(PlayPillMessageKind.STOPPED_RESPONDING, PlayPillTone.WARNING) to
                        streamingDiagnosticTextFor(activity, diagnostic)
                modeText != null ->
                    PlayPillStatus(PlayPillMessageKind.SOUND_OFF, PlayPillTone.MUTED) to modeText
                else -> null to ""
            }
        renderPlayStatusBanner(activity, binding, resolvedStatus, resolvedText)
    }

    private fun currentBannerStatus(): PlayPillStatus? =
        playPillStatusFor(
            PlayPillInput(
                hasShownFirstPicture = hasShownFirstPicture,
                viewerPhase = viewerPhase,
                hostHidesItsScreen = hostHidesItsScreen,
                closingActive = closeState == PlayAppCloseState.CLOSING,
                stillRunningVisible = closeState == PlayAppCloseState.STILL_RUNNING,
                soundFailedVisible = soundFailedVisible,
                soundOffVisible = soundOffVisible,
                gamepadNoticeVisible = gamepadNoticeVisible,
            ),
        )

    private fun renderTelemetryHud(
        nowMs: Long,
        precomputedLossPct: Double? = null,
    ) {
        val video = currentScreen?.viewing?.picture
        if (telemetryMode == PlayTelemetryHudMode.OFF || video == null) {
            binding.playTelemetryHud.isVisible = false
            return
        }
        val numbers = currentStatus?.numbers
        val lossPct =
            precomputedLossPct
                ?: if (numbers != null) {
                    lossWindow.recordAndPercent(nowMs, numbers.framesShown, numbers.framesLost)
                } else {
                    0.0
                }
        val audioState = resolvePlayHudAudioState(currentScreen, currentFeatures, localMuted = isLocalSoundMuted())
        val condensed = isPhonePortraitSurface(activity, isTelevision)
        val strategy = resolvePlayHudCaptureStrategy(currentScreen?.state?.stream, currentFeatures)
        val audioChannels =
            currentScreen
                ?.state
                ?.stream
                ?.audioChannels ?: DEFAULT_AUDIO_CHANNELS
        binding.tvPlayTelemetryHud.text =
            formatPlayTelemetryHud(
                video = video,
                captureStrategy = strategy,
                status = currentStatus,
                lossPercent = lossPct,
                audioState = audioState,
                labels = hudLabels,
                condensed = condensed,
                mode = telemetryMode,
                audioChannels = audioChannels,
            )
        binding.playTelemetryHud.isVisible = true
    }

    private fun scheduleOverlayAutoHide() {
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
        if (!overlayOpen) return
        val paused =
            playOverlayAutoHidePaused(
                pointerHovered = pointerHovered,
                focusPinned = !isTelevision && nonTvFocusInside,
                dialogOpen = isDialogOpen || controlsPopup != null,
                screenReaderOn = isTouchExplorationActive(activity),
            )
        if (!paused) {
            binding.playCommandOverlay.postDelayed(autoHideRunnable, PLAY_OVERLAY_AUTO_HIDE_MS)
        }
    }

    private fun hideOverlayIfAllowed() {
        if (!overlayOpen) return
        val paused =
            playOverlayAutoHidePaused(
                pointerHovered = pointerHovered,
                focusPinned = !isTelevision && nonTvFocusInside,
                dialogOpen = isDialogOpen || controlsPopup != null,
                screenReaderOn = isTouchExplorationActive(activity),
            )
        if (!paused) dismissOverlay()
    }

    private fun reconcileCloseLifecycle(screen: PcScreen?) {
        val activeAppId = screen?.state?.app?.id
        val tracked = closingApp
        val trackedRow = tracked?.let { t -> screen?.state?.apps?.firstOrNull { it.id == t.id } }
        val currentRow = activeAppId?.let { id -> screen.state.apps.firstOrNull { it.id == id } }
        when {
            closeState != PlayAppCloseState.IDLE && (activeAppId == null || (trackedRow != null && !trackedRow.running)) -> {
                closeState = PlayAppCloseState.IDLE
                closingApp = null
                binding.playStatusBanner.removeCallbacks(closingGraceRunnable)
            }
            trackedRow?.isStillRunning == true || currentRow?.isStillRunning == true -> {
                closingApp = trackedRow ?: currentRow
                closeState = PlayAppCloseState.STILL_RUNNING
                binding.playStatusBanner.removeCallbacks(closingGraceRunnable)
            }
        }
    }

    private fun confirmCloseApp(
        app: ScreenApp,
        force: Boolean,
    ) {
        closeDialog?.dismiss()
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
        closeDialog =
            showPlayCloseAppDialog(
                activity = activity,
                app = app,
                force = force,
                onConfirm = PlayConfirmCloseClickListener(this, app, force),
                onDismiss = closeDialogDismissListener,
            )
    }

    internal fun startClosingApp(
        app: ScreenApp,
        force: Boolean,
    ) {
        closingApp = app
        closeState = PlayAppCloseState.CLOSING
        dismissOverlay()
        binding.playStatusBanner.removeCallbacks(closingGraceRunnable)
        binding.playStatusBanner.postDelayed(closingGraceRunnable, PLAY_CLOSE_GRACE_MS)
        actions.onCloseAppConfirmed(app, force)
        renderBanner()
    }

    private fun onClosingGraceExpired() {
        if (closeState != PlayAppCloseState.CLOSING) return
        closeState = PlayAppCloseState.STILL_RUNNING
        renderBanner()
        if (overlayOpen) refreshOverlayActions(resetFocus = false)
    }

    private companion object {
        const val DEFAULT_AUDIO_CHANNELS = 2
    }
}

private fun isTouchExplorationActive(context: Context): Boolean {
    val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    return manager?.isTouchExplorationEnabled == true
}

private class PlayOverlayHoverListener(
    private val controller: PlaySurfacePillController,
) : View.OnHoverListener {
    override fun onHover(
        v: View,
        event: MotionEvent,
    ): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> controller.onOverlayHoverChanged(true)
            MotionEvent.ACTION_HOVER_EXIT -> controller.onOverlayHoverChanged(false)
        }
        return false
    }
}

private class PlayActionFocusListener(
    private val controller: PlaySurfacePillController,
    private val action: PlayOverlayAction,
) : View.OnFocusChangeListener {
    override fun onFocusChange(
        v: View,
        hasFocus: Boolean,
    ) = controller.onActionFocusChanged(action, hasFocus)
}

private class PlayConfirmCloseClickListener(
    private val controller: PlaySurfacePillController,
    private val app: ScreenApp,
    private val force: Boolean,
) : DialogInterface.OnClickListener {
    override fun onClick(
        dialog: DialogInterface,
        which: Int,
    ) = controller.startClosingApp(app, force)
}

private class PlayCloseDialogDismissListener(
    private val controller: PlaySurfacePillController,
) : DialogInterface.OnDismissListener {
    override fun onDismiss(dialog: DialogInterface) = controller.onCloseDialogDismissed(dialog)
}

private class PlayControlsPopupDismissListener(
    private val controller: PlaySurfacePillController,
) : PopupMenu.OnDismissListener {
    override fun onDismiss(menu: PopupMenu) = controller.onControlsPopupDismissed(menu)
}
