// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/**
 * Single authoritative policy describing what Dish omits when running on a television
 * (Google TV, Android TV, Fire TV) per D-92.
 *
 * Every place, card, detail screen, settings section, startup initializer, and system surface
 * reads this policy rather than scattering form-factor checks across the codebase.
 */
data class DishPlatformPolicy(
    val isTelevision: Boolean,
) {
    /** Navigation: Controllers place is omitted on a TV (3 places: Home, Connections, Settings). */
    val showsControllersPlace: Boolean get() = !isTelevision

    /** First run: Welcome and the three stages of Setup are omitted; TV opens straight on Home. */
    val runsFirstRunSetup: Boolean get() = !isTelevision

    /** Home: Active bindings, Available controllers, Available connections, and Add a binding are omitted. */
    val showsHomeBindingsAndInventory: Boolean get() = !isTelevision

    /** Home: Sound here on the play card is omitted; a TV never takes sound alone. */
    val showsPlaySoundHereOnCard: Boolean get() = !isTelevision

    /** Everywhere: long-press / right-click card context menus are omitted on a TV. */
    val showsCardContextMenu: Boolean get() = !isTelevision

    /** Everywhere: pull-to-refresh gesture is omitted on a TV. */
    val supportsPullToRefresh: Boolean get() = !isTelevision

    /** Everywhere: Dish draws no Back button on a TV (the remote has Back). */
    val showsBackButton: Boolean get() = !isTelevision

    /** Everywhere: live session bar is omitted on a TV. */
    val showsSessionBar: Boolean get() = !isTelevision

    /** Everywhere: notifications, promoted live updates, and notifications offer are omitted on a TV. */
    val postsNotifications: Boolean get() = !isTelevision

    /** Everywhere: background foreground service (controllers or sound-alone) never starts on a TV. */
    val startsBackgroundService: Boolean get() = !isTelevision

    /** Everywhere: sound taken alone without picture is never offered or held in background on a TV. */
    val supportsSoundAlone: Boolean get() = !isTelevision

    /** Everywhere: QS tiles, app shortcuts, widget, and picture-in-picture are omitted on a TV. */
    val supportsSystemEcosystem: Boolean get() = !isTelevision

    /** Everywhere: OLED Low-Power Dim is omitted on a TV. */
    val supportsOledDim: Boolean get() = !isTelevision

    /** Everywhere: controllers connected to the TV itself are not forwarded in this version. */
    val forwardsControllers: Boolean get() = !isTelevision

    /** Connections: Moonlight hosts are neither discovered, paired, nor listed on a TV. */
    val supportsMoonlight: Boolean get() = !isTelevision

    /** Connections: Bluetooth hosts and Pair Bluetooth are omitted on a TV. */
    val supportsBluetoothHosts: Boolean get() = !isTelevision

    /** Connections: Custom connection locks to Satellite on a TV (no protocol switcher). */
    val showsCustomConnectionProtocolPicker: Boolean get() = !isTelevision

    /** PC card: Slots, Pointer, and Open mouse are omitted on a TV. */
    val showsPcCardSlotsAndPointer: Boolean get() = !isTelevision

    /** PC detail: slot meter, active bindings, + Bind a controller, Pointer/mouse, Copy address, Pin shortcut omitted. */
    val showsPcDetailControllerSections: Boolean get() = !isTelevision

    /** PC detail: Copy address is omitted (a TV has nowhere to paste it). */
    val showsCopyAddress: Boolean get() = !isTelevision

    /** PC detail: Pin to home screen shortcut is omitted on a TV. */
    val showsPinShortcut: Boolean get() = !isTelevision

    /** PC detail Sound picker: This TV row is omitted (a TV never takes sound alone). */
    val showsSoundHereOptionInPcDetail: Boolean get() = !isTelevision

    /** Play surface: Controls menu, three touch layers, and Dim are omitted on a TV. */
    val showsPlaySurfaceTouchControls: Boolean get() = !isTelevision

    /** Settings: Forwarded features section is omitted on a TV. */
    val showsForwardedFeaturesSettings: Boolean get() = !isTelevision

    /** Settings: Power and screen section is omitted on a TV. */
    val showsPowerAndScreenSettings: Boolean get() = !isTelevision

    /** Settings: Platform and input section is omitted on a TV. */
    val showsPlatformAndInputSettings: Boolean get() = !isTelevision

    /** Settings: Controller database is omitted on a TV (App updates stays where supported). */
    val showsControllerDatabase: Boolean get() = !isTelevision

    /** Settings: Set up Dish, QS tile, and Notifications are omitted (Help and FAQ stays). */
    val showsSetupAndSystemSettings: Boolean get() = !isTelevision

    /** Diagnostics: controller records, controller database card, and test bench are omitted on a TV. */
    val showsDiagnosticsControllersAndBench: Boolean get() = !isTelevision

    /** Web links: a TV never opens a browser; every external URL shows a QR code and address page. */
    val supportsExternalBrowser: Boolean get() = !isTelevision

    /** Play card app tile limit: 4 tiles per lane on TV vs 3 tiles on phone/tablet. */
    val playTileLimit: Int get() = if (isTelevision) TV_PLAY_TILE_LIMIT else PHONE_PLAY_TILE_LIMIT

    companion object {
        const val TV_PLAY_TILE_LIMIT = 4
        const val PHONE_PLAY_TILE_LIMIT = 3

        val Phone = DishPlatformPolicy(isTelevision = false)
        val Television = DishPlatformPolicy(isTelevision = true)
    }
}
