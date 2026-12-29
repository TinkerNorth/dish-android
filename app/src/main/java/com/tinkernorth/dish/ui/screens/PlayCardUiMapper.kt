// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PHONE_PLAY_TILE_LIMIT
import com.tinkernorth.dish.composer.PlayCardFacts
import com.tinkernorth.dish.composer.PlayCardInput
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.PlayCardMenuAction
import com.tinkernorth.dish.composer.PlayCardNoAppsLine
import com.tinkernorth.dish.composer.PlayCardStatus
import com.tinkernorth.dish.composer.PlayCardTileFact
import com.tinkernorth.dish.composer.PlayTileDestination
import com.tinkernorth.dish.composer.TV_PLAY_TILE_LIMIT
import com.tinkernorth.dish.composer.playCardFactsFor
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.source.connection.SatelliteConnection
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.mapSatelliteKnownCard
import com.tinkernorth.dish.ui.kit.DishActionUi
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishPlayCardUi
import com.tinkernorth.dish.ui.kit.DishPlayDestinationPillUi
import com.tinkernorth.dish.ui.kit.DishPlaySoundActionUi
import com.tinkernorth.dish.ui.kit.DishPlayTileUi
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.resolveCardText

const val MENU_PLAY_OPEN = "play_open"
const val MENU_PLAY_FIX = "play_fix"
const val MENU_PLAY_SHOW_HERE = "play_show_here"
const val MENU_PLAY_SOUND_HERE = "play_sound_here"
const val MENU_PLAY_SOUND_WITH_SCREEN = "play_sound_with_screen"
const val MENU_PLAY_STOP = "play_stop"

private const val MENU_GROUP_PLAY_OPEN = 0
private const val MENU_GROUP_PLAY_ACTIONS = 1

private data class PlayCardBarUi(
    val soundAction: DishPlaySoundActionUi?,
    val stopAction: DishActionUi?,
    val stopDescription: String?,
    val fixAction: DishActionUi?,
    val fixDescription: String?,
)

internal fun playCardLinkStateFor(row: SatelliteRow.Known): PlayCardLinkState =
    when {
        row.identityChanged -> PlayCardLinkState.SECURITY_IDENTITY_CHANGED
        row.compat == DishProtocolCompat.SATELLITE_UPDATE_REQUIRED -> PlayCardLinkState.SATELLITE_UPDATE_NEEDED
        row.compat == DishProtocolCompat.APP_UPDATE_REQUIRED -> PlayCardLinkState.DISH_UPDATE_NEEDED
        row.busy503 -> PlayCardLinkState.PC_IS_BUSY
        row.summary.live == LinkState.Stale -> PlayCardLinkState.NEEDS_PAIRING
        row.summary.live == LinkState.Connected -> PlayCardLinkState.ONLINE
        row.summary.live == LinkState.Unstable -> PlayCardLinkState.STOPPED_RESPONDING
        row.summary.live == LinkState.Connecting || row.awaitingApproval -> PlayCardLinkState.CONNECTING
        row.closeReason == SatelliteConnection.CLOSE_REASON_REPLACED -> PlayCardLinkState.NOT_CONNECTED
        row.retryRemainingSec != null ||
            row.closeReason == SatelliteConnection.CLOSE_REASON_SHUTDOWN ||
            row.closeReason == SatelliteConnection.CLOSE_REASON_KICKED ->
            PlayCardLinkState.CONNECTION_LOST
        row.summary.live == LinkState.Ready || (row.summary.live == LinkState.Saved && row.summary.closedByThePerson) ->
            PlayCardLinkState.NOT_CONNECTED
        else -> PlayCardLinkState.OFFLINE
    }

internal fun playCardInputFor(
    row: SatelliteRow.Known,
    screen: PcScreen?,
    hostFeatures: HostFeatureSet?,
    rememberedApps: List<ScreenApp>,
    localPictureEnding: EndedViewing?,
    pendingTilePlay: Boolean,
    isTelevision: Boolean = false,
): PlayCardInput =
    PlayCardInput(
        linkState = playCardLinkStateFor(row),
        hostFeatures = hostFeatures,
        grant = screen?.grant ?: ScreenGrant.NotAsked,
        state = screen?.state,
        holdsViewer = screen?.viewing != null,
        rememberedApps = rememberedApps,
        localPictureEnding = localPictureEnding,
        pendingTilePlay = pendingTilePlay,
        tileLimit = if (isTelevision) TV_PLAY_TILE_LIMIT else PHONE_PLAY_TILE_LIMIT,
        isTelevision = isTelevision,
    )

internal fun playCardUiFor(
    context: Context,
    row: SatelliteRow.Known,
    screen: PcScreen?,
    hostFeatures: HostFeatureSet?,
    rememberedApps: List<ScreenApp>,
    localPictureEnding: EndedViewing?,
    pendingTilePlay: Boolean,
    isTelevision: Boolean = false,
): DishPlayCardUi {
    val input = playCardInputFor(row, screen, hostFeatures, rememberedApps, localPictureEnding, pendingTilePlay, isTelevision)
    val facts = playCardFactsFor(input)
    val offlineGlyph = input.linkState == PlayCardLinkState.OFFLINE || input.linkState == PlayCardLinkState.CONNECTION_LOST
    val pcName = row.summary.label
    val kindLabel = context.getString(R.string.dish_satellite)
    val address = row.summary.detail.takeIf { it.isNotBlank() }
    val statusUi = playStatusUiFor(context, facts.status)
    val tailMuted = if (facts.tailSoundOff) context.getString(R.string.dish_sound_off) else null
    val spokenStatus = if (tailMuted != null) "${statusUi.label}, $tailMuted" else statusUi.label
    val where = if (address != null) "$kindLabel, $address" else kindLabel
    val disabledStatusWords = if (facts.tilesEnabled) null else statusUi.label
    val bar = buildPlayCardBarUi(context, pcName, facts, disabledStatusWords)
    val noAppsLine = facts.noAppsLine?.let { resolveNoAppsLineText(context, it, row) }
    val appsById =
        buildMap {
            for (app in rememberedApps) put(app.id, app)
            screen?.state?.apps?.forEach { put(it.id, it) }
        }

    val destinationPill =
        if (!isTelevision && screen?.grant?.granted == true && input.linkState == PlayCardLinkState.ONLINE) {
            playDestinationPillFor(context, screen.state?.video)
        } else {
            null
        }

    return DishPlayCardUi(
        id = row.summary.id,
        name = pcName,
        kindLabel = kindLabel,
        glyphRes = if (offlineGlyph) R.drawable.ic_satellite_off else R.drawable.ic_satellite,
        address = address,
        status = statusUi,
        statusPrefix = if (facts.status is PlayCardStatus.OnTv) onTvPrefixFor(context) else null,
        statusDeviceName = (facts.status as? PlayCardStatus.OnTv)?.tvName,
        statusTailMuted = tailMuted,
        spokenCardLabel = "${context.getString(R.string.dish_play)}, $pcName, $where, $spokenStatus",
        tiles =
            facts.tiles
                .map {
                    playTileUiFor(
                        context = context,
                        tile = it,
                        hostId = row.summary.id,
                        app = appsById[it.id],
                        pcName = pcName,
                        playsOn = facts.playsOn,
                        disabledReason = disabledStatusWords,
                    )
                }.toDishList(),
        knownTileNames = knownTileNamesFor(context),
        soundAction = bar.soundAction,
        stopAction = bar.stopAction,
        stopSpokenDescription = bar.stopDescription,
        fixAction = bar.fixAction,
        fixSpokenDescription = bar.fixDescription,
        noAppsLine = noAppsLine,
        destinationPill = destinationPill,
    )
}

private fun playDestinationPillFor(
    context: Context,
    video: com.tinkernorth.dish.core.model.ScreenPlace?,
): DishPlayDestinationPillUi =
    when (video) {
        is com.tinkernorth.dish.core.model.ScreenPlace.Cast ->
            DishPlayDestinationPillUi(
                label = context.getString(R.string.cast_play_on_value, video.name),
                isCasting = true,
            )
        com.tinkernorth.dish.core.model.ScreenPlace.AnotherDevice ->
            DishPlayDestinationPillUi(
                label = context.getString(R.string.cast_play_on_value, context.getString(R.string.dish_on_another_device)),
                isCasting = false,
            )
        else ->
            DishPlayDestinationPillUi(
                label = context.getString(R.string.cast_play_on_value, context.getString(R.string.dish_this_phone)),
                isCasting = false,
            )
    }

private fun resolveNoAppsLineText(
    context: Context,
    line: PlayCardNoAppsLine,
    row: SatelliteRow.Known,
): String? =
    when (line) {
        PlayCardNoAppsLine.TURN_ON_SCREEN_IN_SATELLITE ->
            context.getString(R.string.dish_turn_on_allow_screen_and_sound_in_satellite_on_the_pc)
        PlayCardNoAppsLine.OPEN_SATELLITE_SETTINGS ->
            context.getString(R.string.dish_open_settings_in_satellite_on_the_pc_to_see_why)
        PlayCardNoAppsLine.UPDATE_SATELLITE_TO_PLAY ->
            context.getString(R.string.dish_update_satellite_on_the_pc_to_play_it)
        PlayCardNoAppsLine.PC_SESSION_DETAIL -> {
            val fact = mapSatelliteKnownCard(row).session
            fact.rawText ?: fact.text?.let { resolveCardText(context, it) }
        }
    }

internal fun resolvePlayCardMenuItems(
    context: Context,
    facts: PlayCardFacts,
): DishList<DishCardMenuItem> =
    facts.menuActions
        .mapNotNull { action ->
            when (action) {
                PlayCardMenuAction.OPEN ->
                    DishCardMenuItem(MENU_PLAY_OPEN, context.getString(R.string.dish_open), group = MENU_GROUP_PLAY_OPEN)
                PlayCardMenuAction.FIX ->
                    facts.fix?.let { fix ->
                        DishCardMenuItem(MENU_PLAY_FIX, context.getString(playFixLabelRes(fix)), group = MENU_GROUP_PLAY_ACTIONS)
                    }
                PlayCardMenuAction.SHOW_HERE ->
                    DishCardMenuItem(MENU_PLAY_SHOW_HERE, context.getString(R.string.dish_show_here), group = MENU_GROUP_PLAY_ACTIONS)
                PlayCardMenuAction.SOUND_HERE ->
                    DishCardMenuItem(MENU_PLAY_SOUND_HERE, context.getString(R.string.dish_sound_here), group = MENU_GROUP_PLAY_ACTIONS)
                PlayCardMenuAction.SOUND_WITH_SCREEN ->
                    DishCardMenuItem(
                        MENU_PLAY_SOUND_WITH_SCREEN,
                        context.getString(R.string.dish_sound_with_the_screen),
                        group = MENU_GROUP_PLAY_ACTIONS,
                    )
                PlayCardMenuAction.STOP ->
                    DishCardMenuItem(MENU_PLAY_STOP, context.getString(R.string.dish_stop), group = MENU_GROUP_PLAY_ACTIONS)
            }
        }.toDishList()

internal fun knownTileNamesFor(context: Context): DishList<String> =
    listOf(
        context.getString(R.string.dish_desktop),
        APP_NAME_STEAM_BIG_PICTURE,
        APP_NAME_PLAYNITE,
        context.getString(R.string.dish_all_apps),
    ).toDishList()

private fun buildPlayCardBarUi(
    context: Context,
    pcName: String,
    facts: PlayCardFacts,
    disabledStatusWords: String?,
): PlayCardBarUi {
    val soundAction =
        if (facts.showSoundHere) {
            DishPlaySoundActionUi(
                label = context.getString(R.string.dish_sound_here),
                iconRes = soundSpeakerIconRes(facts.soundSpeaker),
                on = facts.soundOn,
                enabled = facts.soundEnabled,
                spokenDescription = soundActionSpokenDescription(context, pcName, facts, disabledStatusWords),
            )
        } else {
            null
        }
    val stopAction =
        if (facts.showStop) {
            DishActionUi(label = context.getString(R.string.dish_stop), filled = false, enabled = facts.stopEnabled)
        } else {
            null
        }
    val stopDescription =
        if (facts.showStop) {
            listOfNotNull(pcName, disabledStatusWords.takeIf { !facts.stopEnabled }).joinToString(separator = ", ")
        } else {
            null
        }
    val fixAction =
        facts.fix?.let { fix ->
            DishActionUi(label = context.getString(playFixLabelRes(fix)), filled = fix.filled, enabled = true)
        }
    return PlayCardBarUi(soundAction, stopAction, stopDescription, fixAction, if (fixAction != null) pcName else null)
}

private fun playTileUiFor(
    context: Context,
    tile: PlayCardTileFact,
    hostId: String,
    app: ScreenApp?,
    pcName: String,
    playsOn: PlayTileDestination,
    disabledReason: String?,
): DishPlayTileUi {
    val label =
        if (tile.isAllApps) {
            context.getString(R.string.dish_all_apps)
        } else {
            appDisplayNameFor(context, tile.kind ?: ScreenAppKind.OTHER, tile.openName.orEmpty())
        }
    val iconRes = if (tile.isAllApps) R.drawable.ic_apps else appIconResFor(tile.kind ?: ScreenAppKind.OTHER)
    val spokenLabel =
        if (tile.isAllApps) {
            label
        } else {
            when (playsOn) {
                PlayTileDestination.Here -> context.getString(R.string.dish_play_s_on_s, label, pcName)
                is PlayTileDestination.Tv -> context.getString(R.string.dish_play_s_on_s_shown_on_s, label, pcName, playsOn.name)
                PlayTileDestination.AnotherDevice ->
                    context.getString(R.string.dish_play_s_on_s_shown_on_another_device, label, pcName)
            }
        }
    val runWords =
        when {
            tile.closing -> context.getString(R.string.dish_closing)
            tile.running -> context.getString(R.string.dish_running)
            else -> null
        }
    val spokenState = listOfNotNull(runWords, disabledReason).joinToString(separator = ", ").ifEmpty { null }
    val hasArt = !tile.isAllApps && (app?.hasArt == true || app?.art?.cover?.available == true || app?.art?.hero?.available == true)
    val artEtag = app?.art?.cover?.etag ?: app?.artEtag
    val hasHeroArt = !tile.isAllApps && app?.art?.hero?.available == true
    val heroEtag = app?.art?.hero?.etag
    return DishPlayTileUi(
        id = tile.id,
        label = label,
        iconRes = iconRes,
        isOpenName = !tile.isAllApps && tile.kind == ScreenAppKind.OTHER,
        isAllApps = tile.isAllApps,
        running = tile.running,
        selected = tile.selected,
        enabled = tile.enabled,
        spokenLabel = spokenLabel,
        spokenState = spokenState,
        hostId = hostId,
        hasArt = hasArt,
        artEtag = artEtag,
        hasHeroArt = hasHeroArt,
        heroEtag = heroEtag,
    )
}

private fun soundActionSpokenDescription(
    context: Context,
    pcName: String,
    facts: PlayCardFacts,
    disabledStatusWords: String?,
): String {
    val ownNote =
        when {
            facts.silent -> context.getString(R.string.dish_sound_off)
            facts.soundDisabledByNoSound -> context.getString(R.string.dish_sound_not_supported)
            else -> null
        }
    return listOfNotNull(pcName, ownNote, disabledStatusWords).joinToString(separator = ", ")
}
