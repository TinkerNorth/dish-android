// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.repository.RememberedScreenGrant
import java.util.Locale

const val PHONE_PLAY_TILE_LIMIT = 3
const val TV_PLAY_TILE_LIMIT = 4
const val ALL_APPS_TILE_ID = "__all_apps__"

/**
 * The PC's connection state as the play card reads it (mirrors `dish-design/model/play.py`).
 * Kept in `composer/` so the pure reducer has zero UI dependencies.
 */
enum class PlayCardLinkState {
    ONLINE,
    STOPPED_RESPONDING,
    NOT_CONNECTED,
    CONNECTING,
    OFFLINE,
    CONNECTION_LOST,
    PC_IS_BUSY,
    NEEDS_PAIRING,
    SECURITY_IDENTITY_CHANGED,
    SATELLITE_UPDATE_NEEDED,
    DISH_UPDATE_NEEDED,
}

data class PlayCardInput(
    val linkState: PlayCardLinkState,
    val hostFeatures: HostFeatureSet? = null,
    val grant: ScreenGrant = ScreenGrant.NotAsked,
    val state: ScreenState? = null,
    val holdsViewer: Boolean = true,
    val rememberedApps: List<ScreenApp> = emptyList(),
    val localPictureEnding: EndedViewing? = null,
    val pendingTilePlay: Boolean = false,
    val tileLimit: Int = PHONE_PLAY_TILE_LIMIT,
    val isTelevision: Boolean = false,
)

enum class PlayCardStatusTone {
    ON_SURFACE,
    MUTED,
    PRIMARY,
    WARNING,
    ERROR,
}

enum class PlayCardMark {
    DOT,
    RING,
    RING_PRIMARY,
    TRIANGLE,
    CROSS,
    DASH,
    SPINNER,
}

sealed interface PlayCardStatus {
    val mark: PlayCardMark
    val tone: PlayCardStatusTone
    val banded: Boolean get() = tone == PlayCardStatusTone.WARNING || tone == PlayCardStatusTone.ERROR

    data object StoppedResponding : PlayCardStatus {
        override val mark = PlayCardMark.TRIANGLE
        override val tone = PlayCardStatusTone.WARNING
    }

    data object NotConnected : PlayCardStatus {
        override val mark = PlayCardMark.RING
        override val tone = PlayCardStatusTone.MUTED
    }

    data object Connecting : PlayCardStatus {
        override val mark = PlayCardMark.SPINNER
        override val tone = PlayCardStatusTone.MUTED
    }

    data object Offline : PlayCardStatus {
        override val mark = PlayCardMark.RING
        override val tone = PlayCardStatusTone.MUTED
    }

    data object PcConnectionLost : PlayCardStatus {
        override val mark = PlayCardMark.CROSS
        override val tone = PlayCardStatusTone.ERROR
    }

    data object PcIsBusy : PlayCardStatus {
        override val mark = PlayCardMark.TRIANGLE
        override val tone = PlayCardStatusTone.WARNING
    }

    data object NeedsPairing : PlayCardStatus {
        override val mark = PlayCardMark.TRIANGLE
        override val tone = PlayCardStatusTone.WARNING
    }

    data object SecurityIdentityChanged : PlayCardStatus {
        override val mark = PlayCardMark.CROSS
        override val tone = PlayCardStatusTone.ERROR
    }

    data object UpdateNeeded : PlayCardStatus {
        override val mark = PlayCardMark.TRIANGLE
        override val tone = PlayCardStatusTone.WARNING
    }

    data object ScreenOffOnPc : PlayCardStatus {
        override val mark = PlayCardMark.TRIANGLE
        override val tone = PlayCardStatusTone.WARNING
    }

    data object ScreenNotSupported : PlayCardStatus {
        override val mark = PlayCardMark.RING
        override val tone = PlayCardStatusTone.MUTED
    }

    data object ScreenNotAvailable : PlayCardStatus {
        override val mark = PlayCardMark.TRIANGLE
        override val tone = PlayCardStatusTone.WARNING
    }

    data object NeedsSatellite : PlayCardStatus {
        override val mark = PlayCardMark.RING
        override val tone = PlayCardStatusTone.MUTED
    }

    data object Starting : PlayCardStatus {
        override val mark = PlayCardMark.SPINNER
        override val tone = PlayCardStatusTone.MUTED
    }

    data class OnTv(
        val tvName: String,
    ) : PlayCardStatus {
        override val mark = PlayCardMark.DOT
        override val tone = PlayCardStatusTone.ON_SURFACE
    }

    data object OnAnotherDevice : PlayCardStatus {
        override val mark = PlayCardMark.DOT
        override val tone = PlayCardStatusTone.ON_SURFACE
    }

    data object CouldntStart : PlayCardStatus {
        override val mark = PlayCardMark.CROSS
        override val tone = PlayCardStatusTone.ERROR
    }

    data object CouldntShow : PlayCardStatus {
        override val mark = PlayCardMark.CROSS
        override val tone = PlayCardStatusTone.ERROR
    }

    data object PictureConnectionLost : PlayCardStatus {
        override val mark = PlayCardMark.CROSS
        override val tone = PlayCardStatusTone.ERROR
    }

    data object Stopped : PlayCardStatus {
        override val mark = PlayCardMark.RING
        override val tone = PlayCardStatusTone.MUTED
    }

    data object AdminStopped : PlayCardStatus {
        override val mark = PlayCardMark.RING
        override val tone = PlayCardStatusTone.MUTED
    }

    data object AppClosed : PlayCardStatus {
        override val mark = PlayCardMark.RING
        override val tone = PlayCardStatusTone.MUTED
    }

    data object Ready : PlayCardStatus {
        override val mark = PlayCardMark.RING_PRIMARY
        override val tone = PlayCardStatusTone.MUTED
    }
}

enum class PlayCardFix(
    val filled: Boolean,
) {
    CONNECT(filled = true),
    TRY_AGAIN(filled = true),
    RECONNECT_NOW(filled = true),
    PAIR_AGAIN_FILLED(filled = true),
    PAIR_AGAIN_TONAL(filled = false),
    HOW_TO_UPDATE(filled = false),
    UPDATE_DISH(filled = false),
}

enum class PlayCardNoAppsLine {
    TURN_ON_SCREEN_IN_SATELLITE,
    OPEN_SATELLITE_SETTINGS,
    UPDATE_SATELLITE_TO_PLAY,
    PC_SESSION_DETAIL,
}

enum class PlaySoundSpeaker {
    PLAIN,
    WAVES,
    STRUCK,
}

sealed interface PlayTileDestination {
    data object Here : PlayTileDestination

    data class Tv(
        val name: String,
    ) : PlayTileDestination

    data object AnotherDevice : PlayTileDestination
}

data class PlayCardTileFact(
    val id: String,
    val kind: ScreenAppKind?,
    val openName: String?,
    val isAllApps: Boolean,
    val running: Boolean,
    val selected: Boolean,
    val closing: Boolean,
    val enabled: Boolean,
)

enum class PlayCardMenuAction {
    OPEN,
    FIX,
    SHOW_HERE,
    SOUND_HERE,
    SOUND_WITH_SCREEN,
    STOP,
}

data class PlayCardFacts(
    val status: PlayCardStatus,
    val picturePlace: ScreenPlace,
    val soundHere: Boolean,
    val silent: Boolean,
    val noSound: Boolean,
    val showSoundHere: Boolean,
    val soundOn: Boolean,
    val soundSpeaker: PlaySoundSpeaker,
    val soundEnabled: Boolean,
    val soundDisabledByNoSound: Boolean,
    val showStop: Boolean,
    val stopEnabled: Boolean,
    val fix: PlayCardFix?,
    val tiles: List<PlayCardTileFact>,
    val tilesEnabled: Boolean,
    val playsOn: PlayTileDestination,
    val tailSoundOff: Boolean,
    val menuActions: List<PlayCardMenuAction>,
    val totalAppCount: Int,
    val noAppsLine: PlayCardNoAppsLine? = null,
)

enum class SoundEndedMessage {
    ANOTHER_DEVICE_TOOK_THE_SOUND,
    COULDNT_PLAY_THE_SOUND,
    SOUND_CONNECTION_LOST,
    SOUND_STOPPED,
}

enum class LeavingPcAct {
    DISCONNECT,
    FORGET,
}

sealed interface LeavingTvNote {
    val tvName: String

    data class StaysOn(
        override val tvName: String,
    ) : LeavingTvNote

    data class AlsoStopsOn(
        override val tvName: String,
    ) : LeavingTvNote
}

/**
 * Pure status for the PC Detail Screen row (`detail-screens.md`).
 * When Allowed, `cardStatus` carries the play card's status whenever it says more than `Ready`.
 */
sealed interface PcDetailScreenRowStatus {
    data class Allowed(
        val cardStatus: PlayCardStatus?,
    ) : PcDetailScreenRowStatus

    data object ScreenOffOnPc : PcDetailScreenRowStatus

    data object ScreenNotSupported : PcDetailScreenRowStatus

    data object ScreenNotAvailable : PcDetailScreenRowStatus

    data object NeedsSatellite : PcDetailScreenRowStatus

    data class NotAvailable(
        val starting: Boolean = false,
    ) : PcDetailScreenRowStatus
}

/**
 * Visibility rule (D-91): on phones/tablets a PC has a play card when its last remembered answer
 * granted its screen, or it granted its screen in this run, OR it already showed a card during
 * this run and later refused its screen (staying with the refusal reason until next launch).
 */
fun shouldShowPlayCardFor(
    liveGrant: ScreenGrant?,
    rememberedGrant: RememberedScreenGrant?,
    shownInThisRun: Boolean,
): Boolean {
    if (liveGrant != null && liveGrant.asked) {
        return liveGrant.granted || shownInThisRun
    }
    return rememberedGrant?.granted == true || shownInThisRun
}

/**
 * Maps a sound-alone ending to its one-shot tier-4 message, or null for picture endings / restarts.
 */
fun soundEndedMessageFor(ended: EndedViewing?): SoundEndedMessage? {
    if (ended == null || ended.what != EndedPart.SOUND || ended.reason == EndReason.RESTARTED) return null
    return when (ended.reason) {
        EndReason.TAKEN_OVER -> SoundEndedMessage.ANOTHER_DEVICE_TOOK_THE_SOUND
        EndReason.CAPTURE_FAILED,
        EndReason.ENCODER_FAILED,
        EndReason.VIEWER_FAILED,
        -> SoundEndedMessage.COULDNT_PLAY_THE_SOUND
        EndReason.VIEWER_LOST,
        EndReason.SESSION_CLOSED,
        -> SoundEndedMessage.SOUND_CONNECTION_LOST
        else -> SoundEndedMessage.SOUND_STOPPED
    }
}

/**
 * What the PC's page says of a TV showing the PC's picture when leaving the PC (D-91 / Amendment M).
 * Disconnect always notes the screen stays on the TV; Forget notes it also stops ONLY when this
 * device sent it there (`sentBySelf == true`).
 */
fun leavingTvNoteFor(
    act: LeavingPcAct,
    video: ScreenPlace,
): LeavingTvNote? {
    if (video !is ScreenPlace.Cast) return null
    return when (act) {
        LeavingPcAct.DISCONNECT -> LeavingTvNote.StaysOn(video.name)
        LeavingPcAct.FORGET -> if (video.sentBySelf) LeavingTvNote.AlsoStopsOn(video.name) else null
    }
}

/** Formats mono tabular Picture row / Pill figures: `1920 × 1080 · 60 fps · 14 ms`. */
fun formatPictureFigures(
    width: Int,
    height: Int,
    fps: Int,
    delayMs: Long,
): String = String.format(Locale.ROOT, "%d × %d · %d fps · %d ms", width, height, fps, delayMs)

internal data class PlayCardDerivedContext(
    val unreachable: Boolean,
    val falters: Boolean,
    val refusal: PlayCardStatus?,
    val knowsLiveState: Boolean,
    val effectiveState: ScreenState?,
    val picturePlace: ScreenPlace,
    val pictureElsewhere: Boolean,
    val noSound: Boolean,
    val soundHere: Boolean,
    val silent: Boolean,
)

internal data class PlayCardActionFacts(
    val showSoundHere: Boolean,
    val soundOn: Boolean,
    val soundSpeaker: PlaySoundSpeaker,
    val soundEnabled: Boolean,
    val soundDisabledByNoSound: Boolean,
    val showStop: Boolean,
    val stopEnabled: Boolean,
    val fix: PlayCardFix?,
)
