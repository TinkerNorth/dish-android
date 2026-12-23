// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.runtime.Immutable

@Immutable
enum class DishTone {
    PRIMARY,
    SUCCESS,
    WARNING,
    ERROR,
    MUTED,
    ON_SURFACE,
}

@Immutable
enum class DishMarkKind {
    DOT,
    RING,
    TRIANGLE,
    CROSS,
    DASH,
    SPINNER,
}

@Immutable
data class DishStatusUi(
    val mark: DishMarkKind,
    val tone: DishTone,
    val label: String,
    val secondaryText: String? = null,
    val latencyText: String? = null,
    val showUpdateReady: Boolean = false,
    val updateReadyLabel: String? = null,
    val banded: Boolean = false,
)

@Immutable
data class DishFactRowUi(
    val label: String,
    val value: String,
    val tone: DishTone = DishTone.ON_SURFACE,
    val mark: DishMarkKind? = null,
    val markTone: DishTone = tone,
    val actionLabel: String? = null,
)

@Immutable
data class DishCapabilityGlyphUi(
    @param:DrawableRes val iconRes: Int,
    val label: String,
)

@Immutable
data class DishActionUi(
    val label: String,
    @param:DrawableRes val iconRes: Int? = null,
    val filled: Boolean = false,
    val enabled: Boolean = true,
    val disabledReason: String? = null,
    val destructive: Boolean = false,
)

@Immutable
data class DishDirectionUi(
    val label: String,
    val glyphs: DishList<DishCapabilityGlyphUi>,
    val description: String,
)

@Immutable
data class DishBindingCardUi(
    val id: String,
    val name: String,
    @param:DrawableRes val glyphRes: Int,
    val destinationName: String,
    val batteryText: String? = null,
    val batteryTone: DishTone = DishTone.MUTED,
    val status: DishStatusUi,
    val emulateAs: DishFactRowUi,
    val slot: DishFactRowUi,
    val rates: DishFactRowUi,
    val toDestination: DishDirectionUi,
    val fromDestination: DishDirectionUi,
    val paused: Boolean = false,
    val editActionLabel: String,
    @param:DrawableRes val editIconRes: Int,
    val selected: Boolean = false,
)

@Immutable
data class DishControllerCardUi(
    val id: String,
    val name: String,
    @param:DrawableRes val glyphRes: Int,
    val transportLabel: String,
    val batteryText: String? = null,
    val batteryTone: DishTone = DishTone.MUTED,
    val status: DishStatusUi,
    val supportsLabel: String,
    val capabilityGlyphs: DishList<DishCapabilityGlyphUi> = emptyDishList(),
    val supportsFallbackText: String,
    val bindingFact: DishFactRowUi,
    val primaryAction: DishActionUi? = null,
    val fixActionLabel: String? = null,
    val selected: Boolean = false,
)

@Immutable
data class DishPcCardUi(
    val id: String,
    val name: String,
    val kindLabel: String,
    @DrawableRes val glyphRes: Int,
    val address: String? = null,
    val status: DishStatusUi,
    val sessionFact: DishFactRowUi,
    val pointerFact: DishFactRowUi,
    val ownSlots: Int = 0,
    val otherSlots: Int = 0,
    val maxSlots: Int = 0,
    val showSlotMeter: Boolean = false,
    val primaryAction: DishActionUi? = null,
    val secondaryAction: DishActionUi? = null,
    val selected: Boolean = false,
)

@Immutable
data class DishSessionEntryUi(
    val connectionId: String,
    val pcName: String,
    val padCount: Int,
    val detail: String,
    val canOpenMouse: Boolean,
)

@Immutable
data class DishSessionBarUi(
    val visible: Boolean = false,
    val summaryText: String = "",
    val detailText: String = "",
    val micLive: Boolean = false,
    val micMuted: Boolean = false,
    val canOpenMouse: Boolean = false,
    val canDim: Boolean = false,
    val canFloatTile: Boolean = false,
    val canKeepInBackground: Boolean = false,
    val entries: DishList<DishSessionEntryUi> = emptyDishList(),
)

@Immutable
data class DishUpdateChipUi(
    val visible: Boolean = false,
    val headline: String = "",
    val detail: String = "",
    val dismissible: Boolean = true,
    val downloadUrl: String = "",
)
