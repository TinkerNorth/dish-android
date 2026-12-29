// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/**
 * The 5 translucent control modes superimposed over live video on Phones & Tablets (D-106).
 * TV always stays in [NONE] (physical controllers & D-pad only).
 */
enum class PlayControlMode(
    val wireId: String,
) {
    NONE("none"),
    TRACKPAD("trackpad"),
    DIRECT_TOUCH("direct"),
    GAMEPAD("gamepad"),
    HYBRID("hybrid"),
}

enum class StickBehavior(
    val wireId: String,
) {
    FLOATING_TETHERED("floating"),
    FIXED_ANCHORED("fixed"),
}

enum class HybridPreset(
    val wireId: String,
) {
    FULL_PAD_PLUS_MOUSE("full_pad"),
    LEFT_STICK_PLUS_MOUSE("left_stick"),
}

enum class HybridMouseStyle(
    val wireId: String,
) {
    TRACKPAD("trackpad"),
    DIRECT_TOUCH("direct"),
}

enum class QuickPillVisibility(
    val wireId: String,
) {
    AUTO_FADE("auto_fade"),
    SUBTLE("subtle"),
    HIDDEN("hidden"),
}

data class PlayControlPreferences(
    val padOverlayOpacity: Float = DEFAULT_PAD_OVERLAY_OPACITY,
    val padOverlayScale: Float = DEFAULT_PAD_OVERLAY_SCALE,
    val stickBehavior: StickBehavior = StickBehavior.FLOATING_TETHERED,
    val padHapticsEnabled: Boolean = true,
    val hybridPreset: HybridPreset = HybridPreset.FULL_PAD_PLUS_MOUSE,
    val hybridMouseStyle: HybridMouseStyle = HybridMouseStyle.TRACKPAD,
    val mouseDockVisible: Boolean = false,
    val nativeMultiTouchEnabled: Boolean = false,
    val quickPillVisibility: QuickPillVisibility = QuickPillVisibility.AUTO_FADE,
    val quickPillAnchorX: Float = DEFAULT_QUICK_PILL_ANCHOR_X,
)

const val MIN_PAD_OVERLAY_OPACITY = 0.15f
const val MAX_PAD_OVERLAY_OPACITY = 0.90f
const val DEFAULT_PAD_OVERLAY_OPACITY = 0.40f
const val MIN_PAD_OVERLAY_SCALE = 0.70f
const val MAX_PAD_OVERLAY_SCALE = 1.30f
const val DEFAULT_PAD_OVERLAY_SCALE = 1.00f
const val DEFAULT_QUICK_PILL_ANCHOR_X = 0.50f

fun parsePlayControlMode(raw: String?): PlayControlMode? {
    if (raw.isNullOrBlank()) return null
    return PlayControlMode.entries.firstOrNull {
        it.wireId.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true)
    }
}

fun parseStickBehavior(raw: String?): StickBehavior =
    StickBehavior.entries.firstOrNull { it.wireId == raw || it.name == raw } ?: StickBehavior.FLOATING_TETHERED

fun parseHybridPreset(raw: String?): HybridPreset =
    HybridPreset.entries.firstOrNull { it.wireId == raw || it.name == raw } ?: HybridPreset.FULL_PAD_PLUS_MOUSE

fun parseHybridMouseStyle(raw: String?): HybridMouseStyle =
    HybridMouseStyle.entries.firstOrNull { it.wireId == raw || it.name == raw } ?: HybridMouseStyle.TRACKPAD

fun parseQuickPillVisibility(raw: String?): QuickPillVisibility =
    QuickPillVisibility.entries.firstOrNull { it.wireId == raw || it.name == raw } ?: QuickPillVisibility.AUTO_FADE
