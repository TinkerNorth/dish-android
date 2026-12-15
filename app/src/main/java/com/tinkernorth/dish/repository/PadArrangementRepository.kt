// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.repository

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.tinkernorth.dish.core.model.ControlPlacement
import com.tinkernorth.dish.core.model.DEFAULT_SIZE_PERCENT
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadArrangementKey
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.PadPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class StoredPadArrangement(
    val controls: List<StoredControlPlacement> = emptyList(),
)

@Serializable
data class StoredControlPlacement(
    val control: String,
    val x: Float? = null,
    val y: Float? = null,
    val size: Int = DEFAULT_SIZE_PERCENT,
    val hidden: Boolean = false,
)

// How a person arranged the on-screen pad, one JSON document per skin.
@Singleton
class PadArrangementRepository
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val json: Json,
    ) {
        private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

        fun all(): Map<GamepadSkin, PadArrangement> = GamepadSkin.entries.mapNotNull(::storedPairFor).toMap()

        fun allByOrientation(): Map<PadArrangementKey, PadArrangement> = allKeys().mapNotNull(::storedKeyedPairFor).toMap()

        fun put(
            skin: GamepadSkin,
            arrangement: PadArrangement,
            orientation: PadOrientation = PadOrientation.LANDSCAPE,
        ) {
            val raw = json.encodeToString(StoredPadArrangement.serializer(), storedFrom(arrangement))
            prefs.edit { putString(arrangementKeyFor(skin, orientation), raw) }
        }

        fun remove(
            skin: GamepadSkin,
            orientation: PadOrientation = PadOrientation.LANDSCAPE,
        ) {
            prefs.edit { remove(arrangementKeyFor(skin, orientation)) }
        }

        private fun allKeys(): List<PadArrangementKey> =
            GamepadSkin.entries.flatMap { skin ->
                PadOrientation.entries.map { orientation -> PadArrangementKey(skin, orientation) }
            }

        private fun storedPairFor(skin: GamepadSkin): Pair<GamepadSkin, PadArrangement>? =
            read(skin, PadOrientation.LANDSCAPE)?.let { skin to it }

        private fun storedKeyedPairFor(key: PadArrangementKey): Pair<PadArrangementKey, PadArrangement>? =
            read(key.skin, key.orientation)?.let { key to it }

        private fun read(
            skin: GamepadSkin,
            orientation: PadOrientation,
        ): PadArrangement? {
            val key = arrangementKeyFor(skin, orientation)
            val raw = prefs.getString(key, null) ?: return null
            val stored = runCatching { json.decodeFromString(StoredPadArrangement.serializer(), raw) }
            stored.exceptionOrNull()?.let { err -> logUnreadable(key, err) }
            return stored.getOrNull()?.let(::arrangementFrom)
        }

        private fun logUnreadable(
            key: String,
            err: Throwable,
        ) {
            Log.w(
                TAG,
                "Failed to decode the pad arrangement under $key; treating it as untouched. " +
                    "User-facing impact: that skin's controls go back to where the skin puts them. " +
                    "Cause: ${err.javaClass.simpleName}: ${err.message}",
            )
        }

        companion object {
            const val PREFS_NAME = "pad_arrangements"
            private const val TAG = "PadArrangementRepo"
        }
    }

internal fun arrangementKeyFor(
    skin: GamepadSkin,
    orientation: PadOrientation = PadOrientation.LANDSCAPE,
): String =
    when (orientation) {
        PadOrientation.LANDSCAPE -> "$KEY_PREFIX${skin.toStorageValue()}"
        PadOrientation.UPRIGHT -> "$KEY_PREFIX${skin.toStorageValue()}$UPRIGHT_KEY_SUFFIX"
    }

internal fun storedFrom(arrangement: PadArrangement): StoredPadArrangement {
    val controls = arrangement.placements.map { (control, placement) -> storedPlacementOf(control, placement) }
    return StoredPadArrangement(controls)
}

// A stored control this version does not know is skipped, so a newer build's arrangement still
// reads; a value out of range is held to the range, as a person could not have set it.
internal fun arrangementFrom(stored: StoredPadArrangement): PadArrangement = stored.controls.fold(PadArrangement(), ::withStored)

private fun storedPlacementOf(
    control: PadControl,
    placement: ControlPlacement,
): StoredControlPlacement =
    StoredControlPlacement(
        control = control.toStorageValue(),
        x = placement.centre?.x,
        y = placement.centre?.y,
        size = placement.sizePercent,
        hidden = placement.hidden,
    )

private fun withStored(
    arrangement: PadArrangement,
    stored: StoredControlPlacement,
): PadArrangement {
    val control = padControlFromStorage(stored.control) ?: return arrangement
    val centre = storedCentreOf(stored)
    val moved = centre?.let { arrangement.withCentre(control, it) } ?: arrangement
    return moved.withSize(control, stored.size).withHidden(control, stored.hidden)
}

private fun storedCentreOf(stored: StoredControlPlacement): PadPoint? {
    val x = stored.x ?: return null
    val y = stored.y ?: return null
    return PadPoint(x, y)
}

// Storage values are user-facing through cloud backup of pad_arrangements.xml; renaming one is a
// schema migration. Add new values, do not rename existing ones.
private const val KEY_PREFIX = "arrangement_"
private const val UPRIGHT_KEY_SUFFIX = "_upright"

private const val STORAGE_XBOX = "xbox"
private const val STORAGE_XBOX_360 = "xbox_360"
private const val STORAGE_PLAYSTATION = "playstation"
private const val STORAGE_DUALSENSE = "dualsense"
private const val STORAGE_SWITCH = "switch"

private const val STORAGE_LEFT_STICK = "left_stick"
private const val STORAGE_RIGHT_STICK = "right_stick"
private const val STORAGE_L3 = "l3"
private const val STORAGE_R3 = "r3"
private const val STORAGE_DPAD = "dpad"
private const val STORAGE_FACE_BUTTONS = "face_buttons"
private const val STORAGE_LB = "lb"
private const val STORAGE_RB = "rb"
private const val STORAGE_LT = "lt"
private const val STORAGE_RT = "rt"
private const val STORAGE_SELECT = "select"
private const val STORAGE_START = "start"
private const val STORAGE_HOME = "home"
private const val STORAGE_TRACKPAD = "trackpad"
private const val STORAGE_MIC_MUTE = "mic_mute"

internal fun GamepadSkin.toStorageValue(): String =
    when (this) {
        GamepadSkin.Xbox -> STORAGE_XBOX
        GamepadSkin.Xbox360 -> STORAGE_XBOX_360
        GamepadSkin.PlayStation -> STORAGE_PLAYSTATION
        GamepadSkin.DualSense -> STORAGE_DUALSENSE
        GamepadSkin.Switch -> STORAGE_SWITCH
    }

internal fun PadControl.toStorageValue(): String =
    when (this) {
        PadControl.LEFT_STICK -> STORAGE_LEFT_STICK
        PadControl.RIGHT_STICK -> STORAGE_RIGHT_STICK
        PadControl.L3 -> STORAGE_L3
        PadControl.R3 -> STORAGE_R3
        PadControl.DPAD -> STORAGE_DPAD
        PadControl.FACE_BUTTONS -> STORAGE_FACE_BUTTONS
        PadControl.LB -> STORAGE_LB
        PadControl.RB -> STORAGE_RB
        PadControl.LT -> STORAGE_LT
        PadControl.RT -> STORAGE_RT
        PadControl.SELECT -> STORAGE_SELECT
        PadControl.START -> STORAGE_START
        PadControl.HOME -> STORAGE_HOME
        PadControl.TRACKPAD -> STORAGE_TRACKPAD
        PadControl.MIC_MUTE -> STORAGE_MIC_MUTE
    }

internal fun padControlFromStorage(value: String): PadControl? = PadControl.entries.firstOrNull { it.toStorageValue() == value }

internal fun gamepadSkinFromStorage(value: String): GamepadSkin? = GamepadSkin.entries.firstOrNull { it.toStorageValue() == value }
