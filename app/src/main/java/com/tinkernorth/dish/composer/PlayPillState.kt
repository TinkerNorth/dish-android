// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ViewerPhase
import kotlin.math.roundToInt

/** Touch control layer shown over a PC's picture on phones and tablets (D-91). */
enum class PlayLayer {
    NONE,
    GAMEPAD,
    TOUCHPAD,
    MOUSE,
}

enum class PlayPillTone {
    PROGRESS,
    WARNING,
    MUTED,
}

enum class PlayPillMessageKind {
    STARTING,
    STOPPED_RESPONDING,
    SCREEN_NOT_AVAILABLE,
    CLOSING,
    STILL_RUNNING,
    SOUND_FAILED,
    SOUND_OFF,
    GAMEPAD_NOTICE,
}

data class PlayPillStatus(
    val kind: PlayPillMessageKind,
    val tone: PlayPillTone,
)

data class PlayPillInput(
    val hasShownFirstPicture: Boolean,
    val viewerPhase: ViewerPhase,
    val hostHidesItsScreen: Boolean,
    val closingActive: Boolean,
    val stillRunningVisible: Boolean,
    val soundFailedVisible: Boolean,
    val soundOffVisible: Boolean,
    val gamepadNoticeVisible: Boolean = false,
)

data class PlayPillMenuSpec(
    val activeLayer: PlayLayer,
    val showSoundHere: Boolean,
    val soundHereEnabled: Boolean,
    val soundHereNotSupported: Boolean,
    val pictureFigures: String?,
    val closeableApp: ScreenApp?,
)

data class FittedPictureSize(
    val width: Int,
    val height: Int,
)

const val PLAY_PILL_AUTO_HIDE_MS = 3_000L
const val PLAY_PILL_TRANSIENT_STATUS_MS = 3_000L
const val PLAY_PILL_CLOSING_TIMEOUT_MS = 10_000L
const val STILL_PICTURE_SLEEP_MS = 10 * 60 * 1_000L

/**
 * Resolves the single status line shown in the Play pill over a picture, in the exact priority
 * order defined by `docs/patterns/play-surfaces.md` (D-91). Returns null when all is well.
 */
fun playPillStatusFor(input: PlayPillInput): PlayPillStatus? =
    when {
        input.viewerPhase == ViewerPhase.STALLED || input.viewerPhase == ViewerPhase.SILENT ->
            PlayPillStatus(PlayPillMessageKind.STOPPED_RESPONDING, PlayPillTone.WARNING)
        !input.hasShownFirstPicture && input.viewerPhase == ViewerPhase.OPENING ->
            PlayPillStatus(PlayPillMessageKind.STARTING, PlayPillTone.PROGRESS)
        input.hostHidesItsScreen ->
            PlayPillStatus(PlayPillMessageKind.SCREEN_NOT_AVAILABLE, PlayPillTone.WARNING)
        input.closingActive ->
            PlayPillStatus(PlayPillMessageKind.CLOSING, PlayPillTone.PROGRESS)
        input.stillRunningVisible ->
            PlayPillStatus(PlayPillMessageKind.STILL_RUNNING, PlayPillTone.MUTED)
        input.soundFailedVisible ->
            PlayPillStatus(PlayPillMessageKind.SOUND_FAILED, PlayPillTone.MUTED)
        input.soundOffVisible ->
            PlayPillStatus(PlayPillMessageKind.SOUND_OFF, PlayPillTone.MUTED)
        input.gamepadNoticeVisible ->
            PlayPillStatus(PlayPillMessageKind.GAMEPAD_NOTICE, PlayPillTone.MUTED)
        else -> null
    }

/**
 * Over a picture, the pill stays visible while it has something to say, while its menu is open,
 * or while a screen reader is active; otherwise it hides after [PLAY_PILL_AUTO_HIDE_MS].
 */
fun playPillStaysVisible(
    hasStatus: Boolean,
    menuOpen: Boolean,
    screenReaderOn: Boolean,
): Boolean = hasStatus || menuOpen || screenReaderOn

fun playPillMenuFor(
    layer: PlayLayer,
    screen: PcScreen?,
    hostFeatures: HostFeatureSet?,
    pictureFigures: String?,
): PlayPillMenuSpec {
    val viewingSoundHere = screen?.viewing?.sound == true
    val soundSupported = hostFeatures?.sound != false
    val currentAppId = screen?.state?.app?.id
    val currentApp =
        currentAppId?.let { id ->
            screen.state.apps
                .firstOrNull { it.id == id }
                ?.takeIf { it.kind != ScreenAppKind.DESKTOP }
        }
    return PlayPillMenuSpec(
        activeLayer = layer,
        showSoundHere = !viewingSoundHere,
        soundHereEnabled = soundSupported,
        soundHereNotSupported = !soundSupported,
        pictureFigures = pictureFigures,
        closeableApp = currentApp,
    )
}

/**
 * Fits a video frame of [videoWidth] x [videoHeight] inside [containerWidth] x [containerHeight]
 * preserving aspect ratio with black bars around it (never stretching or cropping).
 */
fun fitPictureSize(
    containerWidth: Int,
    containerHeight: Int,
    videoWidth: Int,
    videoHeight: Int,
): FittedPictureSize {
    if (containerWidth <= 0 || containerHeight <= 0) return FittedPictureSize(0, 0)
    if (videoWidth <= 0 || videoHeight <= 0) return FittedPictureSize(containerWidth, containerHeight)
    val scaleW = containerWidth.toDouble() / videoWidth.toDouble()
    val scaleH = containerHeight.toDouble() / videoHeight.toDouble()
    val scale = minOf(scaleW, scaleH)
    return FittedPictureSize(
        width = (videoWidth * scale).roundToInt().coerceIn(1, containerWidth),
        height = (videoHeight * scale).roundToInt().coerceIn(1, containerHeight),
    )
}

/**
 * Playing an app whose picture lands on this device opens the gamepad layer when this device's
 * on-screen controller is bound to that PC; otherwise there is no layer (D-91).
 */
fun initialPlayLayerFor(
    connectionId: String,
    bindings: Map<String, String>,
): PlayLayer = if (bindings[VIRTUAL_SLOT_ID] == connectionId) PlayLayer.GAMEPAD else PlayLayer.NONE

/**
 * Only a picture ending whose reason is not [EndReason.RESTARTED] closes the play surface;
 * `restarted` keeps the surface open for the replacement stream.
 */
fun isTerminalPictureEnding(ended: EndedViewing?): Boolean =
    ended != null && ended.what == EndedPart.PICTURE && ended.reason != EndReason.RESTARTED

fun parsePlayLayer(raw: String?): PlayLayer = PlayLayer.entries.firstOrNull { it.name == raw } ?: PlayLayer.NONE
