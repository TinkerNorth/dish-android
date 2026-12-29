// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.core.model.CastCapabilityTier
import com.tinkernorth.dish.core.model.CastTarget
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.NativeDishTvMatch
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.emptyDishList

@Immutable
internal data class PcScreenAndSoundInput(
    val row: SatelliteRow.Known,
    val screen: PcScreen?,
    val hostFeatures: HostFeatureSet?,
    val rememberedApps: List<ScreenApp>,
    val localPictureEnding: EndedViewing?,
    val pendingTilePlay: Boolean,
    val showOnPickerOpen: Boolean,
    val searchingTvs: Boolean,
    val castTargets: List<CastTarget>,
    val removedCastTargetIds: Set<String>,
    val viewerStatus: ViewerStatus?,
    val scrollToScreenAndSoundToken: Int = 0,
    val isTelevision: Boolean = false,
)

@Immutable
data class PcDetailAppRowUi(
    val id: String,
    val name: String,
    @param:DrawableRes val iconRes: Int,
    val running: Boolean,
    val closing: Boolean,
    val selected: Boolean,
    val canClose: Boolean,
    val isCurrentPictureApp: Boolean,
    val enabled: Boolean = true,
    val hostId: String = "",
    val hasArt: Boolean = false,
    val artEtag: String? = null,
    val isLauncher: Boolean = false,
)

@Immutable
enum class PcDetailShowOnChoice {
    OFF,
    THIS_PHONE,
    CAST_TV,
    ANOTHER_DEVICE,
}

@Immutable
data class PcCastTargetUi(
    val id: String,
    val name: String,
    val model: String = "",
    val capabilityTier: CastCapabilityTier = CastCapabilityTier.UNKNOWN,
    val nativeDish: NativeDishTvMatch? = null,
)

@Immutable
enum class PcDetailSoundChoice {
    WITH_THE_SCREEN,
    THIS_PHONE,
    OFF,
    ANOTHER_DEVICE,
}

@Immutable
data class PcScreenAndSoundUi(
    val screenLabel: String,
    val screenHint: String? = null,
    val screenStarting: Boolean = false,
    val allowed: Boolean = false,
    val allowedSubStatus: DishStatusUi? = null,
    val allowedSubStatusTailMuted: String? = null,
    val apps: DishList<PcDetailAppRowUi> = emptyDishList(),
    val showAppsWhenNotAllowed: Boolean = false,
    val showOnChoice: PcDetailShowOnChoice = PcDetailShowOnChoice.OFF,
    val showOnSummary: String = "",
    val showOnCurrentCastId: String? = null,
    val showOnPickerOpen: Boolean = false,
    val searchingTvs: Boolean = false,
    val castTargets: DishList<PcCastTargetUi> = emptyDishList(),
    val pcName: String = "",
    val soundSupported: Boolean = true,
    val soundChoice: PcDetailSoundChoice = PcDetailSoundChoice.WITH_THE_SCREEN,
    val offerSoundThisPhone: Boolean = true,
    val offerSoundOff: Boolean = false,
    val actionsEnabled: Boolean = true,
    val hostPipelineSummary: String? = null,
    val hostPipelineSoftwareEncodingNote: String? = null,
    val pictureFigures: String? = null,
    val activeRosterCount: Int = 0,
    val isRosterAdmin: Boolean = false,
    val selfInputMode: InputControlMode? = null,
    val streamQualitySummary: String? = null,
)

internal data class HostPipelineDisplay(
    val summary: String,
    val softwareEncodingNote: String?,
)
