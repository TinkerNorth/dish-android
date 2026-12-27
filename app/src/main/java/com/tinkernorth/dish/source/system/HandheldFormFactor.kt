// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.system

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.os.Build
import androidx.core.content.edit
import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Settings layout override (D-100): `Auto | Phone / Tablet | Handheld`. */
enum class LayoutModePreference(
    val wire: String,
) {
    AUTO("auto"),
    PHONE_TABLET("phone_tablet"),
    HANDHELD("handheld"),
}

fun layoutModePreferenceOf(wire: String?): LayoutModePreference =
    LayoutModePreference.entries.firstOrNull { it.wire == wire } ?: LayoutModePreference.AUTO

/** Dynamic glyph family for the 36 dp Android Handheld Button Prompt Bar (D-100). */
enum class GamepadGlyphBrand {
    XBOX,
    PLAYSTATION,
    NINTENDO,
}

fun glyphBrandForControllerName(name: String?): GamepadGlyphBrand {
    val lower = name.orEmpty().lowercase(Locale.ROOT)
    return when {
        "xbox" in lower -> GamepadGlyphBrand.XBOX
        "dualsense" in lower || "dualshock" in lower || "playstation" in lower || "wireless controller" in lower ->
            GamepadGlyphBrand.PLAYSTATION
        "nintendo" in lower || "switch" in lower || "joy-con" in lower || "pro controller" in lower ->
            GamepadGlyphBrand.NINTENDO
        else -> GamepadGlyphBrand.XBOX
    }
}

/** Pure auto-detection of Android gaming handhelds (Odin, Retroid, Razer Edge, Logitech G Cloud, AYANEO, GPD, Abxylute). */
fun isKnownAndroidHandheldHardware(
    manufacturer: String?,
    model: String?,
    device: String?,
): Boolean {
    val combined = listOfNotNull(manufacturer, model, device).joinToString(" ").lowercase(Locale.ROOT)
    return KNOWN_HANDHELD_TOKENS.any { token -> token in combined }
}

/** Resolves whether Handheld Mode chrome should be active for the current device and preference. */
fun resolveHandheldMode(
    preference: LayoutModePreference,
    isTelevision: Boolean,
    isKnownHandheld: Boolean,
    isLandscapePhoneWithController: Boolean,
): Boolean {
    if (isTelevision) return false
    return when (preference) {
        LayoutModePreference.HANDHELD -> true
        LayoutModePreference.PHONE_TABLET -> false
        LayoutModePreference.AUTO -> isKnownHandheld || isLandscapePhoneWithController
    }
}

/** Persists the D-100 Layout override (`Auto | Phone / Tablet | Handheld`) and computes live handheld form factor. */
@Singleton
class HandheldFormFactor
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val tvFormFactor: TvFormFactor,
    ) : AbstractStateSource<LayoutModePreference>(
            initialState = readLayoutModePreference(context),
        ) {
        private val prefs: SharedPreferences =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        val isKnownHandheld: Boolean =
            isKnownAndroidHandheldHardware(Build.MANUFACTURER, Build.MODEL, Build.DEVICE)

        fun setPreference(mode: LayoutModePreference) {
            prefs.edit { putString(KEY_LAYOUT_MODE, mode.wire) }
            setState(mode)
        }

        fun isHandheldActive(hasAttachedPhysicalController: Boolean): Boolean {
            val cfg = context.resources.configuration
            val isLandscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
            val isCompactWidth = cfg.smallestScreenWidthDp < TABLET_MIN_SW_DP
            return resolveHandheldMode(
                preference = state.value,
                isTelevision = tvFormFactor.isTelevision,
                isKnownHandheld = isKnownHandheld,
                isLandscapePhoneWithController = isLandscape && isCompactWidth && hasAttachedPhysicalController,
            )
        }

        companion object {
            const val PREFS_NAME = "dish_layout_prefs"
            const val KEY_LAYOUT_MODE = "layout_mode"
        }
    }

private fun readLayoutModePreference(context: Context): LayoutModePreference {
    val prefs = context.getSharedPreferences(HandheldFormFactor.PREFS_NAME, Context.MODE_PRIVATE)
    return layoutModePreferenceOf(prefs.getString(HandheldFormFactor.KEY_LAYOUT_MODE, null))
}

private const val TABLET_MIN_SW_DP = 600

private val KNOWN_HANDHELD_TOKENS =
    listOf(
        "odin",
        "retroid",
        "razer edge",
        "g cloud",
        "gr0006",
        "ayaneo",
        "gpd",
        "abxylute",
        "ayn",
        "anbernic",
        "powkiddy",
        "portal",
        "pocket s",
    )
