// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import kotlinx.serialization.Serializable

/** One remembered app a PC last offered, including offline D-104 metadata and art ETags. */
@Serializable
data class RememberedScreenApp(
    val id: String,
    val kindWire: String,
    val name: String,
    val hasArt: Boolean = false,
    val artEtag: String? = null,
    val heroArt: Boolean = false,
    val heroEtag: String? = null,
    val logoArt: Boolean = false,
    val logoEtag: String? = null,
    val iconArt: Boolean = false,
    val iconEtag: String? = null,
    val source: String? = null,
    val category: String? = null,
    val closable: Boolean = true,
    val sortTitle: String? = null,
    val installed: Boolean = true,
    val lastPlayed: Long? = null,
    val playtimeMinutes: Int? = null,
    val sizeOnDiskBytes: Long? = null,
    val releaseYear: Int? = null,
    val genres: List<String> = emptyList(),
    val favorite: Boolean = false,
    val hidden: Boolean = false,
    val hdrSupported: Boolean = false,
)

/** The app list a PC last offered to this device, stored in the non-backed-up pairing file. */
@Serializable
data class RememberedScreenApps(
    val id: String,
    val apps: List<RememberedScreenApp>,
)

fun RememberedScreenApp.toScreenApp(): ScreenApp {
    val hasPrimaryArt = hasArt || heroArt
    val hasSecondaryArt = logoArt || iconArt
    val art =
        if (hasPrimaryArt || hasSecondaryArt) {
            ScreenAppArt(
                cover = if (hasArt) ScreenAppArtSlot(available = true, etag = artEtag, aspect = "2:3") else null,
                hero = if (heroArt) ScreenAppArtSlot(available = true, etag = heroEtag, aspect = "16:9") else null,
                logo = if (logoArt) ScreenAppArtSlot(available = true, etag = logoEtag) else null,
                icon = if (iconArt) ScreenAppArtSlot(available = true, etag = iconEtag) else null,
            )
        } else {
            null
        }
    return ScreenApp(
        id = id,
        kind = screenAppKindOf(kindWire),
        name = name,
        running = false,
        closing = false,
        hasArt = hasArt,
        artEtag = artEtag,
        source = source,
        category = category,
        closable = closable,
        sortTitle = sortTitle,
        installed = installed,
        lastPlayed = lastPlayed,
        playtimeMinutes = playtimeMinutes,
        sizeOnDiskBytes = sizeOnDiskBytes,
        releaseYear = releaseYear,
        genres = genres,
        favorite = favorite,
        hidden = hidden,
        hdrSupported = hdrSupported,
        art = art,
    )
}

fun ScreenApp.toRememberedScreenApp(): RememberedScreenApp =
    RememberedScreenApp(
        id = id,
        kindWire = kind.wire,
        name = name,
        hasArt = hasCoverArt,
        artEtag = art?.cover?.etag ?: artEtag,
        heroArt = hasHeroArt,
        heroEtag = art?.hero?.etag,
        logoArt = hasLogoArt,
        logoEtag = art?.logo?.etag,
        iconArt = art?.icon?.available == true,
        iconEtag = art?.icon?.etag,
        source = source,
        category = category,
        closable = closable,
        sortTitle = sortTitle,
        installed = installed,
        lastPlayed = lastPlayed,
        playtimeMinutes = playtimeMinutes,
        sizeOnDiskBytes = sizeOnDiskBytes,
        releaseYear = releaseYear,
        genres = genres,
        favorite = favorite,
        hidden = hidden,
        hdrSupported = hdrSupported,
    )
