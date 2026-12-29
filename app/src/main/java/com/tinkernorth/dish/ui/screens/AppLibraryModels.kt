// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.source.store.PerGameSettingsKey
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import java.util.Locale

@Immutable
enum class AppLibrarySortOrder {
    SMART,
    RECENTLY_PLAYED,
    MOST_PLAYED,
    ALPHABETICAL,
}

@Immutable
enum class AppLibraryQuickFilter {
    ALL,
    INSTALLED,
    RUNNING,
    CUSTOM_SETTINGS,
}

@Immutable
data class AppLibraryItemUi(
    val id: String,
    val name: String,
    val sortTitle: String,
    val kind: ScreenAppKind,
    val running: Boolean,
    val closing: Boolean,
    val installed: Boolean,
    val source: String?,
    val sourceLabel: String?,
    val category: String?,
    val lastPlayed: Long?,
    val playtimeMinutes: Int?,
    val sizeOnDiskBytes: Long?,
    val releaseYear: Int?,
    val genres: DishList<String> = emptyDishList(),
    val favorite: Boolean = false,
    val hdrSupported: Boolean = false,
    val hasCoverArt: Boolean = false,
    val coverEtag: String? = null,
    val hasHeroArt: Boolean = false,
    val heroEtag: String? = null,
    val hasLogoArt: Boolean = false,
    val logoEtag: String? = null,
    val hasIconArt: Boolean = false,
    val iconEtag: String? = null,
    val customOverrideCount: Int = 0,
    val isPinnedLauncher: Boolean = false,
) {
    val hasAnyPosterArt: Boolean get() = hasCoverArt || hasHeroArt || hasIconArt

    val preferredPosterVariant: String
        get() =
            when {
                hasCoverArt -> com.tinkernorth.dish.core.net.ScreenRoute.ART_VARIANT_COVER
                hasHeroArt -> com.tinkernorth.dish.core.net.ScreenRoute.ART_VARIANT_HERO
                else -> com.tinkernorth.dish.core.net.ScreenRoute.ART_VARIANT_ICON
            }

    val preferredPosterEtag: String?
        get() =
            when {
                hasCoverArt -> coverEtag
                hasHeroArt -> heroEtag
                else -> iconEtag
            }

    val preferredHeroVariant: String
        get() =
            when {
                hasHeroArt -> com.tinkernorth.dish.core.net.ScreenRoute.ART_VARIANT_HERO
                hasCoverArt -> com.tinkernorth.dish.core.net.ScreenRoute.ART_VARIANT_COVER
                else -> com.tinkernorth.dish.core.net.ScreenRoute.ART_VARIANT_ICON
            }

    val preferredHeroEtag: String?
        get() =
            when {
                hasHeroArt -> heroEtag
                hasCoverArt -> coverEtag
                else -> iconEtag
            }
}

fun buildAppLibraryItems(
    apps: List<ScreenApp>,
    perGameOverrides: Map<PerGameSettingsKey, StreamSettingsOverride>,
    hostId: String,
): List<AppLibraryItemUi> =
    apps
        .filterNot(ScreenApp::hidden)
        .map { app ->
            val override = perGameOverrides[PerGameSettingsKey(hostId, app.id)]
            val coverSlot = app.art?.cover
            val heroSlot = app.art?.hero
            val logoSlot = app.art?.logo
            val iconSlot = app.art?.icon
            val hasStructuredArt = app.art != null
            val hasCover = if (hasStructuredArt) coverSlot?.available == true else app.hasArt
            val coverEtag = if (hasStructuredArt) coverSlot?.etag else app.artEtag
            val isLauncher = isPinnedLauncherApp(app)
            AppLibraryItemUi(
                id = app.id,
                name = app.name,
                sortTitle = app.sortTitle?.takeIf(String::isNotBlank) ?: app.name,
                kind = app.kind,
                running = app.running,
                closing = app.closing,
                installed = app.installed,
                source = app.source?.lowercase(Locale.ROOT),
                sourceLabel = formatAppSourceLabel(app.source),
                category = app.category,
                lastPlayed = app.lastPlayed,
                playtimeMinutes = app.playtimeMinutes,
                sizeOnDiskBytes = app.sizeOnDiskBytes,
                releaseYear = app.releaseYear,
                genres = app.genres.toDishList(),
                favorite = app.favorite,
                hdrSupported = app.hdrSupported,
                hasCoverArt = hasCover,
                coverEtag = coverEtag,
                hasHeroArt = heroSlot?.available == true,
                heroEtag = heroSlot?.etag,
                hasLogoArt = logoSlot?.available == true,
                logoEtag = logoSlot?.etag,
                hasIconArt = iconSlot?.available == true,
                iconEtag = iconSlot?.etag,
                customOverrideCount = override?.overrideCount ?: 0,
                isPinnedLauncher = isLauncher,
            )
        }

fun isPinnedLauncherApp(app: ScreenApp): Boolean =
    app.kind == ScreenAppKind.DESKTOP ||
        app.kind == ScreenAppKind.STEAM_BIG_PICTURE ||
        app.kind == ScreenAppKind.PLAYNITE ||
        app.category.equals("launcher", ignoreCase = true)

fun availableLibrarySources(items: List<AppLibraryItemUi>): List<String> =
    items
        .mapNotNull(AppLibraryItemUi::source)
        .distinct()
        .sorted()

fun filterAndSortAppLibrary(
    items: List<AppLibraryItemUi>,
    query: String,
    quickFilter: AppLibraryQuickFilter,
    sourceFilter: String?,
    sortOrder: AppLibrarySortOrder,
): List<AppLibraryItemUi> {
    val trimmed = query.trim()
    val filtered =
        items.filter { item ->
            matchesQuery(item, trimmed) &&
                matchesQuickFilter(item, quickFilter) &&
                (sourceFilter == null || item.source == sourceFilter)
        }
    return sortLibraryItems(filtered, sortOrder)
}

fun partitionPinnedLaunchersAndGames(items: List<AppLibraryItemUi>): Pair<List<AppLibraryItemUi>, List<AppLibraryItemUi>> {
    val launchers = items.filter(AppLibraryItemUi::isPinnedLauncher)
    val games = items.filterNot(AppLibraryItemUi::isPinnedLauncher)
    return launchers to games
}

private fun matchesQuery(
    item: AppLibraryItemUi,
    query: String,
): Boolean {
    if (query.isEmpty()) return true
    return item.name.contains(query, ignoreCase = true) ||
        item.sortTitle.contains(query, ignoreCase = true) ||
        item.sourceLabel?.contains(query, ignoreCase = true) == true ||
        item.genres.any { it.contains(query, ignoreCase = true) }
}

private fun matchesQuickFilter(
    item: AppLibraryItemUi,
    filter: AppLibraryQuickFilter,
): Boolean =
    when (filter) {
        AppLibraryQuickFilter.ALL -> true
        AppLibraryQuickFilter.INSTALLED -> item.installed
        AppLibraryQuickFilter.RUNNING -> item.running
        AppLibraryQuickFilter.CUSTOM_SETTINGS -> item.customOverrideCount > 0
    }

private fun sortLibraryItems(
    items: List<AppLibraryItemUi>,
    order: AppLibrarySortOrder,
): List<AppLibraryItemUi> =
    when (order) {
        AppLibrarySortOrder.SMART ->
            items.sortedWith(
                compareByDescending<AppLibraryItemUi> { it.running }
                    .thenByDescending { it.lastPlayed ?: Long.MIN_VALUE }
                    .thenByDescending { it.playtimeMinutes ?: Int.MIN_VALUE }
                    .thenBy { it.sortTitle.lowercase(Locale.ROOT) },
            )
        AppLibrarySortOrder.RECENTLY_PLAYED ->
            items.sortedWith(
                compareByDescending<AppLibraryItemUi> { it.lastPlayed ?: Long.MIN_VALUE }
                    .thenByDescending { it.running }
                    .thenBy { it.sortTitle.lowercase(Locale.ROOT) },
            )
        AppLibrarySortOrder.MOST_PLAYED ->
            items.sortedWith(
                compareByDescending<AppLibraryItemUi> { it.playtimeMinutes ?: Int.MIN_VALUE }
                    .thenByDescending { it.lastPlayed ?: Long.MIN_VALUE }
                    .thenBy { it.sortTitle.lowercase(Locale.ROOT) },
            )
        AppLibrarySortOrder.ALPHABETICAL ->
            items.sortedWith(
                compareBy<AppLibraryItemUi> { it.sortTitle.lowercase(Locale.ROOT) }
                    .thenBy { it.name.lowercase(Locale.ROOT) },
            )
    }
