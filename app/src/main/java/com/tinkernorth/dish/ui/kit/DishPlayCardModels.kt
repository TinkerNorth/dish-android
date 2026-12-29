// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import kotlin.math.ceil

/** Immutable Compose wrapper for [ImageBitmap] so skippable composables keep stable parameters. */
@Immutable
data class DishArtBitmap(
    val bitmap: ImageBitmap,
)

/**
 * Optional local cached artwork provider for Home Play Card tiles (D-104), supplied by the main
 * shell so `ui/kit` stays strictly free of `repository/` and `source/` dependencies.
 */
val LocalDishTileArtProvider =
    compositionLocalOf<(@Composable (hostId: String, appId: String, variant: String, etag: String?) -> ImageBitmap?)?> { null }

@Immutable
data class DishPlayTileUi(
    val id: String,
    val label: String,
    @param:DrawableRes val iconRes: Int,
    val isOpenName: Boolean,
    val isAllApps: Boolean,
    val running: Boolean,
    val selected: Boolean,
    val enabled: Boolean,
    val spokenLabel: String,
    val spokenState: String? = null,
    val hostId: String? = null,
    val hasArt: Boolean = false,
    val artEtag: String? = null,
    val hasHeroArt: Boolean = false,
    val heroEtag: String? = null,
)

@Immutable
data class DishPlaySoundActionUi(
    val label: String,
    @param:DrawableRes val iconRes: Int,
    val on: Boolean,
    val enabled: Boolean,
    val spokenDescription: String,
)

@Immutable
data class DishPlayDestinationPillUi(
    val label: String,
    val isCasting: Boolean = false,
)

@Immutable
data class DishPlayLiveActionUi(
    val id: String,
    val label: String,
    val filled: Boolean = false,
    val enabled: Boolean = true,
)

@Immutable
data class DishPlayCardUi(
    val id: String,
    val name: String,
    val kindLabel: String,
    @param:DrawableRes val glyphRes: Int,
    val address: String? = null,
    val status: DishStatusUi,
    val statusPrefix: String? = null,
    val statusDeviceName: String? = null,
    val statusTailMuted: String? = null,
    val spokenCardLabel: String,
    val tiles: DishList<DishPlayTileUi>,
    val knownTileNames: DishList<String>,
    val soundAction: DishPlaySoundActionUi? = null,
    val stopAction: DishActionUi? = null,
    val stopSpokenDescription: String? = null,
    val fixAction: DishActionUi? = null,
    val fixSpokenDescription: String? = null,
    val liveActions: DishList<DishPlayLiveActionUi> = emptyDishList(),
    val noAppsLine: String? = null,
    val destinationPill: DishPlayDestinationPillUi? = null,
)

internal fun playRowHeightPxForLines(
    minTileHeightPx: Int,
    topPadPx: Int,
    glyphPx: Int,
    gapPx: Int,
    captionLineHeightPx: Float,
    lines: Int,
    bottomPadPx: Int,
): Int = maxOf(minTileHeightPx, ceil(topPadPx + glyphPx + gapPx + lines * captionLineHeightPx + bottomPadPx).toInt())
