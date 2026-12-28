// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.interfaces.KeyedRepository
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppArt
import com.tinkernorth.dish.core.model.ScreenAppArtSlot
import com.tinkernorth.dish.core.model.screenAppKindOf
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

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

/** Remembered screen grants and last-known app lists per PC, persisted across app restarts. */
@Singleton
class RememberedScreenMemory private constructor(
    val grants: RememberedScreenGrantRepository,
    val apps: RememberedScreenAppsRepository?,
    private val hasAppsRepo: Boolean,
) {
    @Inject
    constructor(
        grants: RememberedScreenGrantRepository,
        apps: RememberedScreenAppsRepository,
    ) : this(grants, apps, hasAppsRepo = true)

    internal constructor(
        grants: RememberedScreenGrantRepository,
    ) : this(grants, apps = null, hasAppsRepo = false)
}

@Singleton
class RememberedScreenAppsRepository
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) : KeyedRepository<String, RememberedScreenApps> {
        private val prefs by lazy {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        private val writeLock = Any()

        private val _entries = MutableStateFlow(readAllFromPrefs())

        val entries: StateFlow<Map<String, RememberedScreenApps>> = _entries.asStateFlow()

        override fun keyOf(value: RememberedScreenApps): String = value.id

        override fun get(key: String): RememberedScreenApps? = _entries.value[key]

        override fun all(): List<RememberedScreenApps> = _entries.value.values.toList()

        override fun put(
            key: String,
            value: RememberedScreenApps,
        ) = change { it + (key to value) }

        override fun remove(key: String) = change { it - key }

        override fun clear() = change { emptyMap() }

        fun move(
            fromId: String,
            toId: String,
        ) = change { known ->
            val moved = known[fromId]?.copy(id = toId)
            if (moved == null) known else mapOf(toId to moved) + (known - fromId)
        }

        private fun change(step: (Map<String, RememberedScreenApps>) -> Map<String, RememberedScreenApps>) {
            synchronized(writeLock) {
                val before = _entries.value
                val after = step(before)
                if (after == before) return
                val raw = json.encodeToString(ListSerializer(RememberedScreenApps.serializer()), after.values.toList())
                prefs.edit { putString(KEY_APPS, raw) }
                _entries.value = after
            }
        }

        private fun readAllFromPrefs(): Map<String, RememberedScreenApps> {
            val raw = prefs.getString(KEY_APPS, null) ?: return emptyMap()
            return runCatching { json.decodeFromString(ListSerializer(RememberedScreenApps.serializer()), raw) }
                .getOrElse { err ->
                    Log.w(
                        TAG,
                        "Failed to decode remembered screen apps; treating them as empty. " +
                            "User-facing impact: offline play cards show Desktop until the PC answers. " +
                            "Cause: ${err.javaClass.simpleName}",
                    )
                    emptyList()
                }.associateBy { it.id }
        }

        private companion object {
            const val TAG = "RememberedScreenApps"
            const val PREFS_NAME = "connection_store"
            const val KEY_APPS = "screen_apps"
        }
    }
