// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ALL_APPS_TILE_ID
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PHONE_PLAY_TILE_LIMIT
import com.tinkernorth.dish.composer.TV_PLAY_TILE_LIMIT
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishPlayCardUi
import com.tinkernorth.dish.ui.kit.DishPlayTileUi
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.toDishList

/**
 * Builds a Home Play Card (Phone/Tablet) or TV Play Lane for a paired Moonlight / Sunshine /
 * Apollo / Wolf PC so Moonlight games and artwork have first-class Home & TV parity (G-2 / RC-1).
 */
internal fun moonlightPlayCardUiFor(
    context: Context,
    row: MoonlightRow.Known,
    rememberedApps: List<ScreenApp>,
    isTelevision: Boolean = false,
): DishPlayCardUi {
    val hostId = row.summary.id
    val pcName = row.summary.label
    val kindLabel = context.getString(R.string.dish_moonlight_host)
    val address = row.summary.detail.takeIf(String::isNotBlank)
    val isLive = row.summary.live == LinkState.Connected || row.summary.live == LinkState.Ready
    val tiles = moonlightPlayTilesFor(context, hostId, pcName, rememberedApps, isTelevision)
    val statusUi = moonlightStatusUiFor(context, row.summary.live)
    return DishPlayCardUi(
        id = hostId,
        name = pcName,
        kindLabel = kindLabel,
        glyphRes = if (isLive) R.drawable.ic_satellite else R.drawable.ic_satellite_off,
        address = address,
        status = statusUi,
        spokenCardLabel = "${context.getString(R.string.dish_play)}, $pcName, $kindLabel, ${statusUi.label}",
        tiles = tiles,
        knownTileNames = knownTileNamesFor(context),
    )
}

private fun moonlightPlayTilesFor(
    context: Context,
    hostId: String,
    pcName: String,
    rememberedApps: List<ScreenApp>,
    isTelevision: Boolean,
): DishList<DishPlayTileUi> {
    val tileLimit = if (isTelevision) TV_PLAY_TILE_LIMIT else PHONE_PLAY_TILE_LIMIT
    val visibleApps = rememberedApps.filterNot(ScreenApp::hidden).take((tileLimit - 1).coerceAtLeast(0))
    return buildList {
        for (app in visibleApps) {
            add(
                DishPlayTileUi(
                    id = app.id,
                    label = app.name,
                    iconRes = appIconResFor(app.kind),
                    isOpenName = true,
                    isAllApps = false,
                    running = app.running,
                    selected = app.running,
                    enabled = true,
                    spokenLabel = context.getString(R.string.dish_play_s_on_s, app.name, pcName),
                    spokenState = if (app.running) context.getString(R.string.dish_running) else null,
                    hostId = hostId,
                    hasArt = true,
                    artEtag = app.art?.cover?.etag ?: app.artEtag,
                    hasHeroArt = true,
                    heroEtag = app.art?.hero?.etag ?: app.artEtag,
                ),
            )
        }
        add(
            DishPlayTileUi(
                id = ALL_APPS_TILE_ID,
                label = context.getString(R.string.dish_all_apps),
                iconRes = R.drawable.ic_apps,
                isOpenName = false,
                isAllApps = true,
                running = false,
                selected = false,
                enabled = true,
                spokenLabel = context.getString(R.string.dish_all_apps),
                hostId = hostId,
                hasArt = false,
            ),
        )
    }.toDishList()
}

private fun moonlightStatusUiFor(
    context: Context,
    live: LinkState,
): DishStatusUi =
    when (live) {
        LinkState.Connected ->
            DishStatusUi(label = context.getString(R.string.dish_streaming), tone = DishTone.SUCCESS, mark = DishMarkKind.DOT)
        LinkState.Ready ->
            DishStatusUi(label = context.getString(R.string.dish_ready), tone = DishTone.SUCCESS, mark = DishMarkKind.DOT)
        LinkState.Connecting ->
            DishStatusUi(label = context.getString(R.string.dish_connecting), tone = DishTone.PRIMARY, mark = DishMarkKind.SPINNER)
        else ->
            DishStatusUi(label = context.getString(R.string.dish_paired), tone = DishTone.MUTED, mark = DishMarkKind.RING)
    }
