// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.content.DialogInterface
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.core.view.isVisible
import com.tinkernorth.dish.R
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
import com.tinkernorth.dish.composer.StreamingDiagnosticKind
import com.tinkernorth.dish.composer.playOverlaySpecFor
import com.tinkernorth.dish.composer.playPillStatusFor
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.PlayTelemetryHudMode
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.SessionMode
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.databinding.ActivityPlaySurfaceBinding
import com.tinkernorth.dish.ui.screens.inputPolicyLabelRes

private const val DEFAULT_AUDIO_CHANNELS = 2

internal class CommandBarHoverListener(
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

internal class CommandBarFocusListener(
    private val onFocusChanged: (PlayOverlayAction, Boolean) -> Unit,
    private val action: PlayOverlayAction,
) : View.OnFocusChangeListener {
    override fun onFocusChange(
        v: View,
        hasFocus: Boolean,
    ) = onFocusChanged(action, hasFocus)
}

internal class CloseAppConfirmClickListener(
    private val onConfirm: (ScreenApp, Boolean) -> Unit,
    private val app: ScreenApp,
    private val force: Boolean,
) : DialogInterface.OnClickListener {
    override fun onClick(
        dialog: DialogInterface,
        which: Int,
    ) = onConfirm(app, force)
}

internal class CloseAppDialogDismissListener(
    private val onDismissed: (DialogInterface) -> Unit,
) : DialogInterface.OnDismissListener {
    override fun onDismiss(dialog: DialogInterface) = onDismissed(dialog)
}

internal class PlayCommandBarPresenter(
    private val context: Context,
    private val binding: ActivityPlaySurfaceBinding,
    private val isTelevision: Boolean,
) {
    fun hudLabels(): PlayHudLabels =
        PlayHudLabels(
            virtualStrategy = context.getString(R.string.play_hud_virtual),
            mirrorStrategy = context.getString(R.string.play_hud_mirror),
            soundOn = context.getString(R.string.play_hud_sound_on),
            soundOff = context.getString(R.string.dish_sound_off),
            soundElsewhere = context.getString(R.string.play_hud_sound_elsewhere),
            noSound = context.getString(R.string.play_hud_no_sound),
        )

    fun overlaySpecFor(
        currentLayer: PlayLayer,
        snapshot: PlaySurfaceUiSnapshot,
    ): PlayOverlaySpec =
        playOverlaySpecFor(
            layer = currentLayer,
            screen = snapshot.screen,
            hostFeatures = snapshot.features,
            telemetryEnabled = snapshot.telemetryMode != PlayTelemetryHudMode.OFF,
            isTelevision = isTelevision,
            telemetryMode = snapshot.telemetryMode,
            useAudioStreamPopup = true,
            mediaSnapshot = snapshot.mediaSnapshot,
            multiStream = PlayOverlayMultiStreamFlags(snapshot.canMoveScreen, snapshot.showViewersAction),
        )

    fun renderHeader(
        snapshot: PlaySurfaceUiSnapshot,
        localSoundMuted: Boolean,
    ) {
        renderPlayOverlayHeader(binding, resolveOverlayAppName(snapshot.screen, snapshot.mediaSnapshot), snapshot.pcName)
        val policyBadge = resolvePlayPolicyBadge(snapshot.screen)
        binding.tvPlayOverlayPolicyBadge.isVisible = !policyBadge.isNullOrBlank()
        if (!policyBadge.isNullOrBlank()) binding.tvPlayOverlayPolicyBadge.text = policyBadge
        val soundWarning =
            resolveSoundWarningBadge(
                isSatellite = !snapshot.isMoonlight,
                localMuted = localSoundMuted,
                screen = snapshot.screen,
                mediaSnapshot = snapshot.mediaSnapshot,
            )
        binding.tvPlayOverlaySoundBadge.isVisible = soundWarning != null
        if (soundWarning != null) binding.tvPlayOverlaySoundBadge.text = soundWarning
    }

    fun renderBanner(snapshot: PlaySurfaceUiSnapshot) {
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
        val (status, text) = resolveBannerPresentation(baseStatus, snapshot.activeDiagnostic, qualityText, modeText, appName)
        renderPlayStatusBanner(context, binding, status, text)
    }

    fun isTouchExplorationActive(): Boolean = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true

    fun actionViewFor(action: PlayOverlayAction): View =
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

    private fun resolvePlayPolicyBadge(screen: PcScreen?): String? {
        val self = screen?.state?.roster?.firstOrNull { it.isSelf } ?: return null
        return context.getString(inputPolicyLabelRes(self.inputMode))
    }

    private fun resolveSoundWarningBadge(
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
}
