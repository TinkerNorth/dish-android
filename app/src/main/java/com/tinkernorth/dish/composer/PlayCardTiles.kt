// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenState

internal fun resolveAppsForTiles(
    liveApps: List<ScreenApp>?,
    rememberedApps: List<ScreenApp>,
    allowEmpty: Boolean = false,
): List<ScreenApp> =
    when {
        !liveApps.isNullOrEmpty() -> liveApps
        rememberedApps.isNotEmpty() -> rememberedApps
        allowEmpty -> emptyList()
        else -> listOf(DEFAULT_DESKTOP_APP)
    }

internal fun buildPlayTiles(
    apps: List<ScreenApp>,
    state: ScreenState?,
    pictureShowing: Boolean,
    enabled: Boolean,
    limit: Int,
): List<PlayCardTileFact> {
    val currentId = if (pictureShowing) state?.app?.id else null
    val hasOverflow = apps.size > limit
    val shown = if (hasOverflow) apps.take(limit - 1) else apps
    val out =
        shown
            .map { app -> mapAppToPlayTile(app, hasState = state != null, currentId = currentId, enabled = enabled) }
            .toMutableList()
    if (hasOverflow) {
        out += buildAllAppsOverflowTile(apps.drop(limit - 1), hasState = state != null, currentId = currentId, enabled = enabled)
    }
    return out
}

private fun mapAppToPlayTile(
    app: ScreenApp,
    hasState: Boolean,
    currentId: String?,
    enabled: Boolean,
): PlayCardTileFact {
    val notDesktop = app.kind != ScreenAppKind.DESKTOP
    val running = hasState && notDesktop && app.running
    val closing = hasState && notDesktop && app.closing
    return PlayCardTileFact(
        id = app.id,
        kind = app.kind,
        openName = if (app.kind == ScreenAppKind.OTHER) app.name else null,
        isAllApps = false,
        running = running || closing,
        selected = currentId != null && app.id == currentId,
        closing = closing,
        enabled = enabled,
    )
}

private fun buildAllAppsOverflowTile(
    behind: List<ScreenApp>,
    hasState: Boolean,
    currentId: String?,
    enabled: Boolean,
): PlayCardTileFact {
    val behindNonDesktop = behind.filter { it.kind != ScreenAppKind.DESKTOP }
    return PlayCardTileFact(
        id = ALL_APPS_TILE_ID,
        kind = null,
        openName = null,
        isAllApps = true,
        running = hasState && behindNonDesktop.any { it.running || it.closing },
        selected = currentId != null && behind.any { it.id == currentId },
        closing = hasState && behindNonDesktop.any { it.closing },
        enabled = enabled,
    )
}

private val DEFAULT_DESKTOP_APP =
    ScreenApp(
        id = "desktop",
        kind = ScreenAppKind.DESKTOP,
        name = "Desktop",
        running = false,
        closing = false,
    )
