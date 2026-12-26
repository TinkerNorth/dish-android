// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import android.os.Build

// The type sets to declare, in order: the first the OS grants is the one held. A denied microphone
// type falls back to the type this service can always hold rather than taking the session down.
internal enum class ForegroundDeclaration(
    val micArmed: Boolean,
) {
    CONNECTED_DEVICE_AND_MICROPHONE(true),
    CONNECTED_DEVICE_ONLY(false),
}

// Which foreground service duties are active at once: controllers (connectedDevice, optionally with
// microphone) and/or a PC's sound taken alone (mediaPlayback).
internal data class ForegroundMode(
    val controllers: Boolean = false,
    val micArmed: Boolean = false,
    val sound: Boolean = false,
) {
    val hasAny: Boolean get() = controllers || sound

    companion object {
        val None = ForegroundMode()
    }
}

internal fun foregroundDeclarationsFor(micArmed: Boolean): List<ForegroundDeclaration> =
    if (micArmed) {
        listOf(ForegroundDeclaration.CONNECTED_DEVICE_AND_MICROPHONE, ForegroundDeclaration.CONNECTED_DEVICE_ONLY)
    } else {
        listOf(ForegroundDeclaration.CONNECTED_DEVICE_ONLY)
    }

internal fun foregroundModesFor(desired: ForegroundMode): List<ForegroundMode> =
    if (desired.controllers && desired.micArmed) {
        listOf(desired, desired.copy(micArmed = false))
    } else {
        listOf(desired.copy(micArmed = false))
    }

// The values of ServiceInfo.FOREGROUND_SERVICE_TYPE_NONE, _MEDIA_PLAYBACK (API 29),
// _CONNECTED_DEVICE (API 29) and _MICROPHONE (API 30): javac inlines either spelling, and lint
// cannot see an sdkInt parameter as their API gate.
internal const val FOREGROUND_TYPE_NONE = 0
internal const val FOREGROUND_TYPE_MEDIA_PLAYBACK = 2
internal const val FOREGROUND_TYPE_CONNECTED_DEVICE = 16
internal const val FOREGROUND_TYPE_MICROPHONE = 128

// CONNECTED_DEVICE is what a controller session IS; MICROPHONE rides only while a mic-enabled
// binding is armed, not delivering, since a while-in-use type re-taken after a mute may not be
// granted again.
internal fun foregroundServiceTypes(micArmed: Boolean): Int = foregroundServiceTypes(controllers = true, micArmed = micArmed, sound = false)

internal fun foregroundServiceTypes(
    controllers: Boolean,
    micArmed: Boolean,
    sound: Boolean,
): Int {
    val deviceType = if (controllers) FOREGROUND_TYPE_CONNECTED_DEVICE else FOREGROUND_TYPE_NONE
    val micType = if (controllers && micArmed) FOREGROUND_TYPE_MICROPHONE else FOREGROUND_TYPE_NONE
    val soundType = if (sound) FOREGROUND_TYPE_MEDIA_PLAYBACK else FOREGROUND_TYPE_NONE
    return deviceType or micType or soundType
}

// Typed foreground services arrived in 29 with connectedDevice and mediaPlayback and gained
// microphone in 30; below 29 ServiceCompat ignores the value.
internal fun foregroundServiceTypesForThisApi(
    sdkInt: Int,
    micArmed: Boolean,
): Int = foregroundServiceTypesForThisApi(sdkInt, ForegroundMode(controllers = true, micArmed = micArmed, sound = false))

internal fun foregroundServiceTypesForThisApi(
    sdkInt: Int,
    mode: ForegroundMode,
): Int =
    when {
        sdkInt >= Build.VERSION_CODES.R -> foregroundServiceTypes(mode.controllers, mode.micArmed, mode.sound)
        sdkInt >= Build.VERSION_CODES.Q -> foregroundServiceTypes(mode.controllers, micArmed = false, sound = mode.sound)
        else -> FOREGROUND_TYPE_NONE
    }
