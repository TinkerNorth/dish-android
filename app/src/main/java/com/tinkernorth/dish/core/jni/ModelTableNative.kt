// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.jni

/**
 * The native model tables: what a known vendor/product pair can do, keyed the way
 * usb_parsers.cpp classifies it.
 */
object ModelTableNative {
    init {
        System.loadLibrary("satellite")
    }

    // 15-bit bitmask mirrored by usbparsers::modelCapabilities in usb_parsers.{h,cpp}:
    // bits 0..12 = boolean flags, bits 13..14 = SteamTrackpads (0..2).
    external fun lookupModelCapabilities(
        vendorId: Int,
        productId: Int,
    ): Int

    fun isKnownFastLaneModel(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_FAST_LANE) != 0

    fun modelHasImu(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_IMU) != 0

    fun modelExpectsFrameworkGamepad(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_EXPECTS_FRAMEWORK_GAMEPAD) != 0

    fun modelHasExtendedButtons(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_EXTENDED_BUTTONS) != 0

    fun modelHasRumble(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_RUMBLE) != 0

    fun modelHasLightbar(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_LIGHTBAR) != 0

    fun modelHasPlayerLeds(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_PLAYER_LEDS) != 0

    fun modelHasTriggerEffects(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_TRIGGER_EFFECTS) != 0

    fun modelHasMicMuteLed(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_MIC_MUTE_LED) != 0

    fun modelHasHapticLanes(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_HAPTIC_LANES) != 0

    fun modelHasTriggerRumble(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_TRIGGER_RUMBLE) != 0

    fun modelHasTouchpad(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_TOUCHPAD) != 0

    fun modelFrameworkRumbleUnreliable(
        vendorId: Int,
        productId: Int,
    ): Boolean = (lookupModelCapabilities(vendorId, productId) and CAP_FRAMEWORK_RUMBLE_UNRELIABLE) != 0

    // 0 none, 1 the 2015 Steam Controller, 2 the 2026 one (composer/TouchpadRouting.SteamTrackpads).
    fun modelSteamTrackpads(
        vendorId: Int,
        productId: Int,
    ): Int = (lookupModelCapabilities(vendorId, productId) ushr CAP_STEAM_TRACKPADS_SHIFT) and 0x3

    // The active controller database's usb rows as parallel arrays (usb_parsers.h ServedDevice):
    // vendor and product ids, then Parser, InitKind and ButtonOrder values, and whether each record
    // is verified. Replaces the whole served set; arrays of unequal length set nothing.
    external fun setServedModels(
        vendorIds: IntArray,
        productIds: IntArray,
        parsers: IntArray,
        inits: IntArray,
        orders: IntArray,
        verified: BooleanArray,
    )

    external fun lookupKnownModelName(
        vendorId: Int,
        productId: Int,
    ): String

    private const val CAP_FAST_LANE = 1 shl 0
    private const val CAP_IMU = 1 shl 1
    private const val CAP_EXPECTS_FRAMEWORK_GAMEPAD = 1 shl 2
    private const val CAP_EXTENDED_BUTTONS = 1 shl 3
    private const val CAP_RUMBLE = 1 shl 4
    private const val CAP_LIGHTBAR = 1 shl 5
    private const val CAP_PLAYER_LEDS = 1 shl 6
    private const val CAP_TRIGGER_EFFECTS = 1 shl 7
    private const val CAP_MIC_MUTE_LED = 1 shl 8
    private const val CAP_HAPTIC_LANES = 1 shl 9
    private const val CAP_TRIGGER_RUMBLE = 1 shl 10
    private const val CAP_TOUCHPAD = 1 shl 11
    private const val CAP_FRAMEWORK_RUMBLE_UNRELIABLE = 1 shl 12
    private const val CAP_STEAM_TRACKPADS_SHIFT = 13
}
