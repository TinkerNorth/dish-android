// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/** Default hero artwork decode dimensions for TV ambient backdrop and Game Detail headers. */
const val DEFAULT_HERO_WIDTH_PX = 1280
const val DEFAULT_HERO_HEIGHT_PX = 720

private const val THEME_STORAGE_SYSTEM = "system"
private const val THEME_STORAGE_LIGHT = "light"
private const val THEME_STORAGE_DARK = "dark"

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
    ;

    fun toStorageValue(): String =
        when (this) {
            LIGHT -> THEME_STORAGE_LIGHT
            DARK -> THEME_STORAGE_DARK
            SYSTEM -> THEME_STORAGE_SYSTEM
        }
}

/**
 * Configurable OLED low-power dim inactivity timeout (D-72).
 * `NEVER` disables automatic dimming while preserving manual `Dim` from the session bar.
 */
enum class DimTimeout(
    val wireKey: String,
    val delayMs: Long?,
) {
    SEC_15("15s", 15_000L),
    SEC_30("30s", 30_000L),
    MIN_1("1m", 60_000L),
    MIN_2("2m", 120_000L),
    NEVER("never", null),
}

/** What happens to the controllers when Dish stops being the screen in front. */
enum class LeaveBehavior { PAUSE, TILE, BACKGROUND }

enum class UsbDefaultPath(
    val wireKey: String,
) {
    DIRECT("direct"),
    STANDARD("standard"),
}

data class UsbInputPreferences(
    val defaultPath: UsbDefaultPath = UsbDefaultPath.DIRECT,
    val autoClaim: Boolean = true,
)

enum class GlobalLightBarMode(
    val wireKey: String,
) {
    FOLLOW_GAME("follow_game"),
    OFF("off"),
}

data class GlobalFeatureSettings(
    val motionEnabled: Boolean = true,
    val rumbleEnabled: Boolean = true,
    val touchpadEnabled: Boolean = true,
    val lightBarMode: GlobalLightBarMode = GlobalLightBarMode.FOLLOW_GAME,
) {
    fun effectiveMotion(perController: Boolean): Boolean = motionEnabled && perController

    fun effectiveRumble(perController: Boolean): Boolean = rumbleEnabled && perController

    fun effectiveTouchpad(perController: Boolean): Boolean = touchpadEnabled && perController

    fun effectiveLightBar(perController: Boolean): Boolean = lightBarFollowsGame && perController

    val lightBarFollowsGame: Boolean get() = lightBarMode == GlobalLightBarMode.FOLLOW_GAME
}

enum class RemapButton(
    val wireKey: String,
    val label: String,
) {
    SOUTH("south", "A / Cross"),
    EAST("east", "B / Circle"),
    WEST("west", "X / Square"),
    NORTH("north", "Y / Triangle"),
    L1("l1", "LB / L1"),
    R1("r1", "RB / R1"),
    L3("l3", "LS / L3"),
    R3("r3", "RS / R3"),
    SELECT("select", "View / Share"),
    START("start", "Menu / Options"),
}

data class StickDeadzones(
    val left: Float = DEFAULT_DEADZONE,
    val right: Float = DEFAULT_DEADZONE,
) {
    companion object {
        const val MIN_DEADZONE = 0.0f
        const val MAX_DEADZONE = 0.40f
        const val DEFAULT_DEADZONE = 0.10f
    }
}

/**
 * D-101 Live Telemetry HUD modes over the Play surface.
 * Defaults to [OFF] so the video player shows zero chrome at rest; cycles `Off -> Compact -> Full -> Off`.
 */
enum class PlayTelemetryHudMode(
    val wire: String,
) {
    OFF("off"),
    COMPACT("compact"),
    FULL("full"),
}

fun playTelemetryHudModeOf(wire: String?): PlayTelemetryHudMode =
    PlayTelemetryHudMode.entries.firstOrNull { it.wire == wire } ?: PlayTelemetryHudMode.OFF

fun nextPlayTelemetryHudMode(current: PlayTelemetryHudMode): PlayTelemetryHudMode =
    when (current) {
        PlayTelemetryHudMode.OFF -> PlayTelemetryHudMode.COMPACT
        PlayTelemetryHudMode.COMPACT -> PlayTelemetryHudMode.FULL
        PlayTelemetryHudMode.FULL -> PlayTelemetryHudMode.OFF
    }

data class PerGameSettingsKey(
    val hostId: String,
    val appId: String,
)

data class MoonlightHostFacts(
    val hostname: String,
    val state: String,
    val appVersion: String?,
    val gfeVersion: String?,
    val currentGame: Int,
    val probedAtMs: Long,
    val supportsVirtualDisplay: Boolean = false,
    val supportsDoubleRefresh: Boolean = false,
    val supportsAv1: Boolean = false,
    val supportsHevc: Boolean = true,
    val supportsAv1Hdr10: Boolean = false,
    val supportsHevcHdr10: Boolean = false,
    val supportsYuv444: Boolean = false,
)
