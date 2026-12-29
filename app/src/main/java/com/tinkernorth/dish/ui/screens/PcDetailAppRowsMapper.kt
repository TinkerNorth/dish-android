// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.toDishList

internal fun buildPcDetailAppRows(
    context: Context,
    hostId: String,
    state: ScreenState?,
    rememberedApps: List<ScreenApp>,
    allowed: Boolean,
    showRememberedOfflineApps: Boolean,
    pictureShowing: Boolean,
    linkState: PlayCardLinkState,
): DishList<PcDetailAppRowUi> {
    val rawApps =
        when {
            allowed && !state?.apps.isNullOrEmpty() -> state.apps
            allowed || showRememberedOfflineApps -> rememberedApps
            else -> emptyList()
        }
    val currentAppId = if (allowed && pictureShowing) state?.app?.id else null
    val enabled = linkState != PlayCardLinkState.STOPPED_RESPONDING
    return rawApps.map { app -> mapPcDetailAppRow(context, hostId, app, allowed, currentAppId, enabled) }.toDishList()
}

private fun mapPcDetailAppRow(
    context: Context,
    hostId: String,
    app: ScreenApp,
    allowed: Boolean,
    currentAppId: String?,
    enabled: Boolean,
): PcDetailAppRowUi {
    val isDesktop = app.kind == ScreenAppKind.DESKTOP
    val running = allowed && !isDesktop && app.running
    val closing = allowed && !isDesktop && app.closing
    val selected = currentAppId != null && app.id == currentAppId
    val isLauncher = isPinnedLauncherApp(app)
    return PcDetailAppRowUi(
        id = app.id,
        name = appDisplayNameFor(context, app.kind, app.name),
        iconRes = appIconResFor(app.kind),
        running = running,
        closing = closing,
        selected = selected,
        canClose = allowed && !isDesktop && (running || closing),
        isCurrentPictureApp = selected,
        enabled = enabled,
        hostId = hostId,
        hasArt = hasPcDetailAppArt(app),
        artEtag = resolvePcDetailAppArtEtag(app, isLauncher),
        isLauncher = isLauncher,
    )
}

private fun hasPcDetailAppArt(app: ScreenApp): Boolean {
    val art = app.art
    return app.hasArt || art?.cover?.available == true || art?.hero?.available == true
}

private fun resolvePcDetailAppArtEtag(
    app: ScreenApp,
    isLauncher: Boolean,
): String? {
    val art = app.art
    return if (isLauncher) {
        art?.hero?.etag ?: art?.cover?.etag ?: app.artEtag
    } else {
        art?.cover?.etag ?: art?.hero?.etag ?: app.artEtag
    }
}
