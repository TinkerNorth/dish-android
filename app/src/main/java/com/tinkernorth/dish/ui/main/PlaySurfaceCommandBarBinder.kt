// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.content.DialogInterface
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.appcompat.app.AlertDialog
import androidx.core.view.isVisible
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PLAY_OVERLAY_AUTO_HIDE_MS
import com.tinkernorth.dish.composer.PlayAppCloseState
import com.tinkernorth.dish.composer.PlayHudLabels
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlayOverlayMediaSnapshot
import com.tinkernorth.dish.composer.PlayOverlayMultiStreamFlags
import com.tinkernorth.dish.composer.PlayOverlaySpec
import com.tinkernorth.dish.composer.PlayPillInput
import com.tinkernorth.dish.composer.PlayPillMessageKind
import com.tinkernorth.dish.composer.PlayPillStatus
import com.tinkernorth.dish.composer.PlayPillTone
import com.tinkernorth.dish.composer.PlaySoundActionState
import com.tinkernorth.dish.composer.StreamingDiagnosticKind
import com.tinkernorth.dish.composer.effectiveActiveStreamCountFor
import com.tinkernorth.dish.composer.playOverlayAutoHidePaused
import com.tinkernorth.dish.composer.playOverlaySpecFor
import com.tinkernorth.dish.composer.playPillStatusFor
import com.tinkernorth.dish.composer.shouldShowPlaySummonHandle
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.ui.screens.inputPolicyLabelRes
import com.tinkernorth.dish.ui.tv.nextTvOverlayAction
import com.tinkernorth.dish.ui.tv.tvOverlayActionsFor

private const val DEFAULT_AUDIO_CHANNELS = 2

internal class PlayCommandBarNavCallbacks(
    val onSummonOverlay: () -> Unit,
    val onDismissOverlay: () -> Unit,
    val onLeaveStream: () -> Unit,
    val onCloseAppConfirmed: (ScreenApp, Boolean) -> Unit,
    val onCycleTelemetry: () -> Unit,
    val onMuteSound: () -> Unit,
    val onRestoreSound: () -> Unit,
    val onToggleSessionMode: () -> Unit,
)

internal class PlayCommandBarSheetCallbacks(
    val onOpenVideoStream: () -> Unit,
    val onOpenAudioStream: () -> Unit,
    val onOpenMoveScreen: () -> Unit,
    val onOpenViewers: () -> Unit,
    val onOpenControls: () -> Unit,
)

internal class PlayCommandBarCallbacks(
    val nav: PlayCommandBarNavCallbacks,
    val sheets: PlayCommandBarSheetCallbacks,
)

/**
 * Pure `Context` + ViewBinding binder for the passive XML views kept outside `playSurfaceOverlayHost`
 * (`playTelemetryHud`, `playSummonHandle`, `playStatusBanner`, `playCommandOverlay`) per ERR-R4-18.
 * Zero `PlaySurfaceActivity` coupling (passes Rule N4).
 */
internal class PlaySurfaceCommandBarBinder(
    private val context: Context,
    private val binding: ActivityPlaySurfaceBinding,
    private val isTelevision: Boolean,
    private val isLocalSoundMuted: () -> Boolean,
    private val callbacks: PlayCommandBarCallbacks,
) {
    private var snapshot = PlaySurfaceUiSnapshot()
    private var currentLayer = PlayLayer.NONE
    private var useComposeQuickPill = false
    private var overlayOpen = false
    private var pointerHovered = false
    private var nonTvFocusInside = false
    private var baseTopInsetPx = 0
    private var baseStartInsetPx = 0
    private var baseBottomInsetPx = 0
    private var activeOverlayActions: List<PlayOverlayAction> = emptyList()
    private var focusedOverlayAction: PlayOverlayAction? = null
    private var lastTelemetryHudText: String? = null
    private var closeDialog: AlertDialog? = null

    private val autoHideRunnable = Runnable(::hideOverlayIfAllowed)
    private val hoverListener = CommandBarHoverListener(::onOverlayHoverChanged)
    private val dialogDismissListener = CloseAppDialogDismissListener(::onCloseDialogDismissed)

    val isOverlayOpen: Boolean get() = overlayOpen
    val isDialogOpen: Boolean get() = closeDialog?.isShowing == true

    fun hudLabels(): PlayHudLabels =
        PlayHudLabels(
            virtualStrategy = context.getString(R.string.play_hud_virtual),
            mirrorStrategy = context.getString(R.string.play_hud_mirror),
            soundOn = context.getString(R.string.play_hud_sound_on),
            soundOff = context.getString(R.string.dish_sound_off),
            soundElsewhere = context.getString(R.string.play_hud_sound_elsewhere),
            noSound = context.getString(R.string.play_hud_no_sound),
        )

    fun install(
        initialLayer: PlayLayer,
        useComposeQuickPill: Boolean,
    ) {
        currentLayer = initialLayer
        this.useComposeQuickPill = useComposeQuickPill
        val hudSizePx = context.resources.getDimension(if (isTelevision) R.dimen.text_body_lg else R.dimen.text_label)
        binding.tvPlayTelemetryHud.setTextSize(TypedValue.COMPLEX_UNIT_PX, hudSizePx)
        binding.btnPlayActionControls.isVisible = !isTelevision
        applyDynamicMargins()
        wireActionListeners()
        renderAll()
    }

    fun render(next: PlaySurfaceUiSnapshot) {
        snapshot = next
        renderAll()
    }

    fun onLayerChanged(layer: PlayLayer) {
        currentLayer = layer
        renderSummonHandle()
        if (overlayOpen) refreshOverlayActions(resetFocus = false)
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

    fun setCommandOverlayVisible(
        visible: Boolean,
        restoreFocus: PlayOverlayAction? = null,
    ) {
        if (visible) {
            overlayOpen = true
            binding.playCommandOverlay.isVisible = true
            renderOverlayHeader()
            if (restoreFocus != null) {
                focusedOverlayAction = restoreFocus
                refreshOverlayActions(resetFocus = false)
            } else {
                refreshOverlayActions(resetFocus = true)
            }
            renderSummonHandle()
            applyDynamicMargins()
            scheduleOverlayAutoHide()
        } else if (overlayOpen) {
            overlayOpen = false
            pointerHovered = false
            nonTvFocusInside = false
            focusedOverlayAction = null
            binding.playCommandOverlay.isVisible = false
            binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
            renderSummonHandle()
            applyDynamicMargins()
        }
    }

    fun cancelAutoHide() {
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
    }

    fun resetAutoHide() {
        if (overlayOpen) scheduleOverlayAutoHide()
    }

    fun activateFocusedTvAction(): Boolean {
        val focused = focusedOverlayAction ?: return false
        playActionViewFor(binding, focused).performClick()
        return true
    }

    fun handleTvOverlayDpad(keyCode: Int): Boolean {
        val next = nextTvOverlayAction(activeOverlayActions, focusedOverlayAction, keyCode) ?: return false
        focusedOverlayAction = next
        playActionViewFor(binding, next).requestFocus()
        scheduleOverlayAutoHide()
        return true
    }

    fun dismissPopups() {
        closeDialog?.dismiss()
        closeDialog = null
        setCommandOverlayVisible(false)
    }

    fun dispose() {
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
        dismissPopups()
    }

    private fun renderAll() {
        binding.btnPlayActionMode.setText(
            if (snapshot.sessionMode == SessionMode.DESKTOP) R.string.dish_mode_desktop else R.string.dish_mode_game,
        )
        renderBanner()
        renderSummonHandle()
        renderTelemetryHud()
        if (overlayOpen) {
            renderOverlayHeader()
            refreshOverlayActions(resetFocus = false)
        }
    }

    private fun wireActionListeners() {
        binding.playSummonHandle.setOnClickListener { callbacks.nav.onSummonOverlay() }
        binding.playOverlayScrim.setOnClickListener { callbacks.nav.onDismissOverlay() }
        binding.playTelemetryHud.contentDescription = context.getString(R.string.dish_telemetry)
        binding.btnPlayBannerForceClose.setOnClickListener { onForceCloseClicked() }
        binding.btnPlayActionResume.setOnClickListener { callbacks.nav.onDismissOverlay() }
        binding.btnPlayActionLeave.setOnClickListener { callbacks.nav.onLeaveStream() }
        binding.btnPlayActionCloseApp.setOnClickListener { onCloseAppClicked() }
        binding.btnPlayActionMoveScreen.setOnClickListener { callbacks.sheets.onOpenMoveScreen() }
        binding.btnPlayActionViewers.setOnClickListener { callbacks.sheets.onOpenViewers() }
        binding.btnPlayActionTelemetry.setOnClickListener { onTelemetryClicked() }
        binding.btnPlayActionSound.setOnClickListener { onSoundClicked() }
        binding.btnPlayActionQuality.setOnClickListener { callbacks.sheets.onOpenVideoStream() }
        binding.btnPlayActionMode.setOnClickListener { onModeClicked() }
        binding.btnPlayActionControls.setOnClickListener { onControlsClicked() }
        binding.playOverlayActionBar.setOnHoverListener(hoverListener)
        binding.playOverlayTopBar.setOnHoverListener(hoverListener)
        for (action in PlayOverlayAction.entries) {
            playActionViewFor(binding, action).setOnFocusChangeListener(CommandBarFocusListener(::onActionFocusChanged, action))
        }
    }

    private fun onActionFocusChanged(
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

    private fun onOverlayHoverChanged(hovered: Boolean) {
        pointerHovered = hovered
        scheduleOverlayAutoHide()
    }

    private fun onCloseDialogDismissed(dialog: DialogInterface) {
        if (closeDialog === dialog) {
            closeDialog = null
            if (isTelevision && overlayOpen) binding.btnPlayActionCloseApp.requestFocus()
            scheduleOverlayAutoHide()
        }
    }

    private fun onCloseAppClicked() {
        val app = currentOverlaySpec().closeableApp ?: snapshot.closingApp ?: return
        confirmCloseApp(app, force = snapshot.closeState == PlayAppCloseState.STILL_RUNNING)
    }

    private fun onForceCloseClicked() {
        val app = snapshot.closingApp ?: currentOverlaySpec().closeableApp ?: return
        confirmCloseApp(app, force = true)
    }

    private fun onTelemetryClicked() {
        callbacks.nav.onCycleTelemetry()
        scheduleOverlayAutoHide()
    }

    private fun onModeClicked() {
        callbacks.nav.onToggleSessionMode()
        scheduleOverlayAutoHide()
    }

    private fun onControlsClicked() {
        if (!isTelevision) callbacks.sheets.onOpenControls()
    }

    private fun onSoundClicked() {
        when (currentOverlaySpec().soundState) {
            PlaySoundActionState.AUDIO_STREAM -> {
                callbacks.sheets.onOpenAudioStream()
                return
            }
            PlaySoundActionState.MUTE -> callbacks.nav.onMuteSound()
            PlaySoundActionState.UNMUTE, PlaySoundActionState.SOUND_HERE -> callbacks.nav.onRestoreSound()
            PlaySoundActionState.UNAVAILABLE -> return
        }
        scheduleOverlayAutoHide()
    }

    private fun confirmCloseApp(
        app: ScreenApp,
        force: Boolean,
    ) {
        closeDialog?.dismiss()
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
        val viewerCount = effectiveActiveStreamCountFor(snapshot.screen?.state, viewingHere = true)
        closeDialog =
            showPlayCloseAppDialog(
                context = context,
                app = app,
                force = force,
                viewerCount = viewerCount,
                onConfirm = CloseAppConfirmClickListener(callbacks.nav.onCloseAppConfirmed, app, force),
                onDismiss = dialogDismissListener,
            )
    }

    private fun currentOverlaySpec(): PlayOverlaySpec =
        playOverlaySpecFor(
            layer = currentLayer,
            screen = snapshot.screen,
            hostFeatures = snapshot.features,
            telemetryEnabled = snapshot.telemetryMode != com.tinkernorth.dish.source.store.PlayTelemetryHudMode.OFF,
            isTelevision = isTelevision,
            telemetryMode = snapshot.telemetryMode,
            useAudioStreamPopup = true,
            mediaSnapshot = snapshot.mediaSnapshot,
            multiStream = PlayOverlayMultiStreamFlags(snapshot.canMoveScreen, snapshot.showViewersAction),
        )

    private fun renderOverlayHeader() {
        renderPlayOverlayHeader(binding, resolveOverlayAppName(snapshot.screen, snapshot.mediaSnapshot), snapshot.pcName)
        val policyBadge = resolvePlayPolicyBadge(context, snapshot.screen)
        binding.tvPlayOverlayPolicyBadge.isVisible = !policyBadge.isNullOrBlank()
        if (!policyBadge.isNullOrBlank()) binding.tvPlayOverlayPolicyBadge.text = policyBadge
        val soundWarning =
            resolveSoundWarningBadge(
                context = context,
                isSatellite = !snapshot.isMoonlight,
                localMuted = isLocalSoundMuted(),
                screen = snapshot.screen,
                mediaSnapshot = snapshot.mediaSnapshot,
            )
        binding.tvPlayOverlaySoundBadge.isVisible = soundWarning != null
        if (soundWarning != null) binding.tvPlayOverlaySoundBadge.text = soundWarning
    }

    private fun refreshOverlayActions(resetFocus: Boolean) {
        val spec = currentOverlaySpec()
        val visibleActions = if (isTelevision) tvOverlayActionsFor(spec) else spec.actions
        activeOverlayActions = visibleActions
        renderPlayOverlayActions(context, binding, spec, visibleActions, snapshot.closeState, isTelevision)
        if (!isTelevision) return
        val target = resolveTvOverlayFocusTarget(visibleActions, spec.defaultFocusAction, focusedOverlayAction, resetFocus)
        if (target != null) {
            focusedOverlayAction = target
            playActionViewFor(binding, target).requestFocus()
        }
    }

    private fun renderSummonHandle() {
        val showHandle = !useComposeQuickPill && shouldShowPlaySummonHandle(isTelevision, currentLayer, overlayOpen)
        binding.playSummonHandle.isVisible = showHandle
    }

    private fun renderBanner() {
        val appName =
            snapshot.closingApp?.name?.takeIf(String::isNotBlank)
                ?: resolveOverlayAppName(snapshot.screen, snapshot.mediaSnapshot)
        val qualityText =
            when (snapshot.liveQualityBanner) {
                LiveReconfigureBanner.NONE -> null
                LiveReconfigureBanner.APPLYING -> context.getString(R.string.dish_applying)
                LiveReconfigureBanner.SWITCHING -> context.getString(R.string.dish_switching)
            }
        val modeText =
            snapshot.modeNoticeSessionMode?.let { mode ->
                context.getString(
                    if (mode == SessionMode.DESKTOP) R.string.dish_mode_desktop_active else R.string.dish_mode_game_active,
                )
            }
        val baseStatus =
            playPillStatusFor(
                PlayPillInput(
                    hasShownFirstPicture = snapshot.hasShownFirstPicture,
                    viewerPhase = snapshot.viewerPhase,
                    hostHidesItsScreen = snapshot.hostHidesItsScreen,
                    closingActive = snapshot.closeState == PlayAppCloseState.CLOSING,
                    stillRunningVisible = snapshot.closeState == PlayAppCloseState.STILL_RUNNING,
                    soundFailedVisible = snapshot.soundFailedVisible,
                    soundOffVisible = snapshot.soundOffVisible,
                    gamepadNoticeVisible = snapshot.gamepadNoticeVisible,
                ),
            )
        val (status, text) = resolveBannerPresentation(context, baseStatus, snapshot.activeDiagnostic, qualityText, modeText, appName)
        renderPlayStatusBanner(context, binding, status, text)
    }

    private fun renderTelemetryHud() {
        val text = snapshot.telemetryHud.formattedText
        if (text == null) {
            binding.playTelemetryHud.isVisible = false
            return
        }
        if (text != lastTelemetryHudText) {
            lastTelemetryHudText = text
            binding.tvPlayTelemetryHud.text = text
        }
        binding.playTelemetryHud.isVisible = true
    }

    private fun applyDynamicMargins() {
        applyPlayOverlayMargins(
            context = context,
            binding = binding,
            isTelevision = isTelevision,
            overlayOpen = overlayOpen,
            baseTopInsetPx = baseTopInsetPx,
            baseStartInsetPx = baseStartInsetPx,
            baseBottomInsetPx = baseBottomInsetPx,
        )
    }

    private fun scheduleOverlayAutoHide() {
        binding.playCommandOverlay.removeCallbacks(autoHideRunnable)
        if (!overlayOpen) return
        val paused =
            playOverlayAutoHidePaused(
                pointerHovered = pointerHovered,
                focusPinned = !isTelevision && nonTvFocusInside,
                dialogOpen = isDialogOpen,
                screenReaderOn = isTouchExplorationActive(context),
            )
        if (!paused) binding.playCommandOverlay.postDelayed(autoHideRunnable, PLAY_OVERLAY_AUTO_HIDE_MS)
    }

    private fun hideOverlayIfAllowed() {
        if (!overlayOpen) return
        val paused =
            playOverlayAutoHidePaused(
                pointerHovered = pointerHovered,
                focusPinned = !isTelevision && nonTvFocusInside,
                dialogOpen = isDialogOpen,
                screenReaderOn = isTouchExplorationActive(context),
            )
        if (!paused) callbacks.nav.onDismissOverlay()
    }
}

private class CommandBarHoverListener(
    private val onHoverChanged: (Boolean) -> Unit,
) : View.OnHoverListener {
    override fun onHover(
        v: View,
        event: MotionEvent,
    ): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER -> onHoverChanged(true)
            MotionEvent.ACTION_HOVER_EXIT -> onHoverChanged(false)
        }
        return false
    }
}

private class CommandBarFocusListener(
    private val onFocusChanged: (PlayOverlayAction, Boolean) -> Unit,
    private val action: PlayOverlayAction,
) : View.OnFocusChangeListener {
    override fun onFocusChange(
        v: View,
        hasFocus: Boolean,
    ) = onFocusChanged(action, hasFocus)
}

private class CloseAppConfirmClickListener(
    private val onConfirm: (ScreenApp, Boolean) -> Unit,
    private val app: ScreenApp,
    private val force: Boolean,
) : DialogInterface.OnClickListener {
    override fun onClick(
        dialog: DialogInterface,
        which: Int,
    ) = onConfirm(app, force)
}

private class CloseAppDialogDismissListener(
    private val onDismissed: (DialogInterface) -> Unit,
) : DialogInterface.OnDismissListener {
    override fun onDismiss(dialog: DialogInterface) = onDismissed(dialog)
}

private fun playActionViewFor(
    binding: ActivityPlaySurfaceBinding,
    action: PlayOverlayAction,
): View =
    when (action) {
        PlayOverlayAction.RESUME -> binding.btnPlayActionResume
        PlayOverlayAction.LEAVE_STREAM -> binding.btnPlayActionLeave
        PlayOverlayAction.CLOSE_APP -> binding.btnPlayActionCloseApp
        PlayOverlayAction.MOVE_SCREEN -> binding.btnPlayActionMoveScreen
        PlayOverlayAction.VIEWERS -> binding.btnPlayActionViewers
        PlayOverlayAction.TELEMETRY -> binding.btnPlayActionTelemetry
        PlayOverlayAction.SOUND -> binding.btnPlayActionSound
        PlayOverlayAction.QUALITY -> binding.btnPlayActionQuality
        PlayOverlayAction.MODE -> binding.btnPlayActionMode
        PlayOverlayAction.CONTROLS -> binding.btnPlayActionControls
    }

private fun resolveOverlayAppName(
    screen: PcScreen?,
    mediaSnapshot: PlayOverlayMediaSnapshot?,
): String {
    val currentId = screen?.state?.app?.id
    if (currentId != null) {
        return screen.state.apps
            .firstOrNull { it.id == currentId }
            ?.name
            .orEmpty()
    }
    return mediaSnapshot?.runningApp?.name.orEmpty()
}

private fun resolvePlayPolicyBadge(
    context: Context,
    screen: PcScreen?,
): String? {
    val self = screen?.state?.roster?.firstOrNull { it.isSelf } ?: return null
    return context.getString(inputPolicyLabelRes(self.inputMode))
}

private fun resolveSoundWarningBadge(
    context: Context,
    isSatellite: Boolean,
    localMuted: Boolean,
    screen: PcScreen?,
    mediaSnapshot: PlayOverlayMediaSnapshot?,
): String? {
    val muted = localMuted || (!isSatellite && mediaSnapshot?.soundActive == false)
    if (muted) return context.getString(R.string.play_audio_local_muted)
    val stream = screen?.state?.stream
    val captured = stream?.capturedChannels
    val active = stream?.audioChannels ?: DEFAULT_AUDIO_CHANNELS
    if (isSatellite && captured != null && captured in 1 until active) {
        return "${channelLayoutLabel(captured)} -> ${channelLayoutLabel(active)}"
    }
    if (isSatellite && screen?.state?.audio?.route == SoundRoute.OFF) {
        return context.getString(R.string.dish_sound_off)
    }
    return null
}

private fun resolveBannerPresentation(
    context: Context,
    status: PlayPillStatus?,
    diagnostic: StreamingDiagnosticKind?,
    qualityText: String?,
    modeText: String?,
    appName: String,
): Pair<PlayPillStatus?, String> =
    when {
        status != null -> status to playBannerTextFor(context, status.kind, appName)
        qualityText != null -> PlayPillStatus(PlayPillMessageKind.STARTING, PlayPillTone.PROGRESS) to qualityText
        modeText != null -> PlayPillStatus(PlayPillMessageKind.GAMEPAD_NOTICE, PlayPillTone.MUTED) to modeText
        diagnostic != null -> {
            val diagStatus = PlayPillStatus(PlayPillMessageKind.STOPPED_RESPONDING, PlayPillTone.WARNING)
            diagStatus to streamingDiagnosticTextFor(context, diagnostic)
        }
        else -> null to ""
    }

private fun isTouchExplorationActive(context: Context): Boolean =
    context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
