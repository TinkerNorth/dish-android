// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CastOverlayMode
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.SeparateScreenReason

const val LOCAL_ENDING_TTL_MS = 10 * 60 * 1_000L

/** Pure navigation scope passed into [PlayLaunchCoordinator] without UI-layer `DishPlace` coupling. */
enum class PlayOriginScope {
    HOME,
    PC_DETAIL,
    OTHER,
}

sealed interface PendingPlayOrigin {
    data object Home : PendingPlayOrigin

    data class PcDetail(
        val connectionId: String,
    ) : PendingPlayOrigin
}

data class PendingTilePlay(
    val connectionId: String,
    val appId: String,
    val origin: PendingPlayOrigin,
    val pcName: String,
)

data class LocalPictureEnding(
    val ending: EndedViewing,
    val recordedAtMs: Long,
)

data class PlayAutoBindContext(
    val pcName: String,
    val candidates: List<AutoBindCandidate>,
    val usedSlots: Int,
    val maxSlots: Int,
)

/** Typed domain notices emitted by Layer-3 play coordinators and translated to copy in `ui/`. */
sealed interface PlayDomainNotice {
    data object WakingPc : PlayDomainNotice

    data class CastTargetGone(
        val targetName: String,
    ) : PlayDomainNotice

    data object CastCouldNotShowOnTv : PlayDomainNotice

    data object EncoderCapacityExhausted : PlayDomainNotice
}

sealed interface PlayDomainEvent {
    data class OpenPlaySurface(
        val connectionId: String,
    ) : PlayDomainEvent

    data class AutoBoundControllers(
        val token: PlayAutoBindUndoToken,
    ) : PlayDomainEvent

    data object ShowSoundFailed : PlayDomainEvent

    data class ShowSoundEnded(
        val message: SoundEndedMessage,
    ) : PlayDomainEvent

    data class ShowNotice(
        val notice: PlayDomainNotice,
    ) : PlayDomainEvent
}

data class MultiStreamJoinPrompt(
    val connectionId: String,
    val pcName: String,
    val appId: String,
    val appName: String,
    val activeDisplayId: String,
    val activeViewerCount: Int,
    val canCreateVirtual: Boolean,
    val isAdmin: Boolean,
    val virtualLimitReached: Boolean = false,
    val fallbackDisplayId: String? = null,
    val separateScreenReason: SeparateScreenReason? = null,
    val isBusy: Boolean = false,
    val bindContext: PlayAutoBindContext = PlayAutoBindContext(pcName, emptyList(), 0, 0),
)

data class TvTakeoverPrompt(
    val connectionId: String,
    val pcName: String,
    val appId: String,
    val currentPlaceLabel: String,
    val bindContext: PlayAutoBindContext = PlayAutoBindContext(pcName, emptyList(), 0, 0),
)

data class PlayLaunchState(
    val shownInRun: Set<String> = emptySet(),
    val pendingPlays: Map<String, PendingTilePlay> = emptyMap(),
    val removedCastTargets: Map<String, Set<String>> = emptyMap(),
    val tvOverlayModes: Map<String, CastOverlayMode> = emptyMap(),
)

fun activeLocalEndingFor(
    localEndings: Map<String, LocalPictureEnding>,
    connectionId: String,
    nowMs: Long = System.currentTimeMillis(),
): EndedViewing? {
    val entry = localEndings[connectionId] ?: return null
    return if (nowMs - entry.recordedAtMs > LOCAL_ENDING_TTL_MS) null else entry.ending
}
