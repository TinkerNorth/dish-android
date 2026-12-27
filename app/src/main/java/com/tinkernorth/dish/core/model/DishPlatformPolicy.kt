// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/**
 * Single authoritative policy describing form-factor adaptation between phone/tablet,
 * Android gaming handhelds (D-100), and television (Google TV, Android TV, NVIDIA Shield,
 * Fire TV — D-97 amending D-92).
 *
 * D-97 ends D-92's temporary TV controller exception: TV-attached Bluetooth and USB-Direct
 * controllers now forward natively alongside phone-as-controller co-op, all four places
 * (`Home`, `Controllers`, `Connections`, `Settings`) are available on TV, and universal
 * multi-protocol hosts (Satellite, Sunshine, Apollo, Vibepollo, Wolf, Punktfunk) work
 * natively on every form factor.
 */
data class DishPlatformPolicy(
    val isTelevision: Boolean,
    val isHandheld: Boolean = false,
) {
    /** Navigation: all 4 places (Home, Controllers, Connections, Settings) on every form factor (D-97). */
    val showsControllersPlace: Boolean get() = true

    /** First run: Welcome/Setup is omitted on TV (TV opens straight on Home). */
    val runsFirstRunSetup: Boolean get() = !isTelevision

    /** Home: Active bindings and Available controllers appear on TV below Play lanes when non-empty (D-97). */
    val showsHomeBindingsAndInventory: Boolean get() = true

    /** Home: Sound here on the play card is omitted; a TV never takes sound alone. */
    val showsPlaySoundHereOnCard: Boolean get() = !isTelevision

    /** Everywhere: long-press / right-click card context menus are omitted on a TV. */
    val showsCardContextMenu: Boolean get() = !isTelevision

    /** Everywhere: pull-to-refresh gesture is omitted on a TV. */
    val supportsPullToRefresh: Boolean get() = !isTelevision

    /** Everywhere: Dish draws no Back button on a TV (the remote/controller B button handles Back). */
    val showsBackButton: Boolean get() = !isTelevision

    /** Everywhere: live session bar is omitted on a TV. */
    val showsSessionBar: Boolean get() = !isTelevision

    /** Everywhere: notifications, promoted live updates, and notifications offer are omitted on a TV. */
    val postsNotifications: Boolean get() = !isTelevision

    /** Everywhere: background foreground service (sound-alone) never starts on a TV. */
    val startsBackgroundService: Boolean get() = !isTelevision

    /** Everywhere: sound taken alone without picture is never offered or held in background on a TV. */
    val supportsSoundAlone: Boolean get() = !isTelevision

    /** Everywhere: QS tiles, app shortcuts, widget, and picture-in-picture are omitted on a TV. */
    val supportsSystemEcosystem: Boolean get() = !isTelevision

    /** Everywhere: OLED Low-Power Dim is omitted on a TV. */
    val supportsOledDim: Boolean get() = !isTelevision

    /** Everywhere: native BT and USB-Direct controllers forward on every form factor including TV/Shield (D-97). */
    val forwardsControllers: Boolean get() = true

    /** Connections: universal Moonlight/Sunshine/Apollo/Vibepollo/Wolf/Punktfunk hosts work on TV too (D-97, D-98). */
    val supportsMoonlight: Boolean get() = true

    /** Connections: Bluetooth HID host emulation (phone acting as BT pad) stays phone/handheld-only. */
    val supportsBluetoothHosts: Boolean get() = !isTelevision

    /** Connections: upfront segmented protocol picker is retired on all platforms (D-98); Advanced holds override. */
    val showsCustomConnectionProtocolPicker: Boolean get() = false

    /** PC card: slot meter is visible on every form factor (D-97). */
    val showsPcCardSlotsAndPointer: Boolean get() = true

    /** PC detail: slot meter, active bindings, and + Bind a controller are shown on TV too (D-97). */
    val showsPcDetailControllerSections: Boolean get() = true

    /** PC detail: Copy address is omitted on TV (a TV has nowhere to paste it). */
    val showsCopyAddress: Boolean get() = !isTelevision

    /** PC detail: Pin to home screen shortcut is omitted on a TV. */
    val showsPinShortcut: Boolean get() = !isTelevision

    /** PC detail Sound picker: This TV row is omitted (a TV never takes sound alone). */
    val showsSoundHereOptionInPcDetail: Boolean get() = !isTelevision

    /** Play surface: on-screen touch gamepad/touchpad layers are omitted on TV (and suppressed on handhelds with bound pad). */
    val showsPlaySurfaceTouchControls: Boolean get() = !isTelevision

    /** Settings: Forwarded features (rumble, motion, lightbar, mic, speaker) are shown on TV too (D-97). */
    val showsForwardedFeaturesSettings: Boolean get() = true

    /** Settings: Power and screen (OLED Dim) is omitted on a TV. */
    val showsPowerAndScreenSettings: Boolean get() = !isTelevision

    /** Settings: Platform and input section (USB-Direct default path) is shown on TV/Shield too (D-97). */
    val showsPlatformAndInputSettings: Boolean get() = true

    /** Settings: Controller database is shown on TV too (D-97). */
    val showsControllerDatabase: Boolean get() = true

    /** Settings: Set up Dish, QS tile, and Notifications are omitted on TV (Help and FAQ stays). */
    val showsSetupAndSystemSettings: Boolean get() = !isTelevision

    /** Diagnostics: controller records, controller database card, and test bench are shown on TV too (D-97). */
    val showsDiagnosticsControllersAndBench: Boolean get() = true

    /** Web links: a TV never opens a browser; every external URL shows a QR code and address page. */
    val supportsExternalBrowser: Boolean get() = !isTelevision

    /** Play card app tile limit: 4 tiles per lane on TV/handheld vs 3 tiles on phone/tablet. */
    val playTileLimit: Int get() = if (isTelevision || isHandheld) TV_PLAY_TILE_LIMIT else PHONE_PLAY_TILE_LIMIT

    companion object {
        const val TV_PLAY_TILE_LIMIT = 4
        const val PHONE_PLAY_TILE_LIMIT = 3

        val Phone = DishPlatformPolicy(isTelevision = false, isHandheld = false)
        val Handheld = DishPlatformPolicy(isTelevision = false, isHandheld = true)
        val Television = DishPlatformPolicy(isTelevision = true, isHandheld = false)
    }
}
