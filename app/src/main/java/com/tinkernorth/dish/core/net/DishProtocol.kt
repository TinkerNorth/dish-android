// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.net

// The dish<->satellite protocol versions this client speaks. A satellite accepts its own
// version range and 409s anything outside it with a `supported` echo (docs/contract.md
// §Versioning; released 1.x satellites accept exactly version 1), so the client offers the
// best it can, downgrades once on the echo inside [MIN, CURRENT], and beyond that range
// tells the user which side to update. An in-range but older pairing still works fully;
// both ends surface a soft "update for the newest features" hint.
const val DISH_PROTOCOL_MIN = 1

// 3 added the satellite's HAPTIC_AUDIO return path (0x0015, cap `hapticAudio`): the
// DualSense's two actuator lanes as a stereo Opus stream, for a client that can play
// the waveform into the pad's own audio function. This client advertises the cap for
// a USB DualSense whose endpoint the platform opens at four channels (a second quad
// AudioTrack on the same endpoint, see source/audio/SpeakerPlayoutPlan.kt); every
// other slot (a phone-only virtual pad, a Bluetooth pad, a stereo-only endpoint) leaves
// it off and the satellite reduces the lanes to RUMBLE 0x0009, which the rumble paths
// already render. No frame shape changed between 2 and 3.
//
// 4 added the extended-buttons word behind the INPUT report (17 bytes instead of 13, framed by
// the native send path from the session's settled version) and the descriptor cap
// `extendedButtons`, the client's claim that a slot's pad sources that word. Nothing the
// satellite sends changed shape.
//
// 5 added session-scoped MSG_POINTER (0x0016, 18-byte TouchpadReportV2 payload without ctrlIdx,
// usable with 0 bound controllers) and server-to-client MSG_POINTER_REFUSED (0x0017, 1-byte UIPI
// state: 1 = refused active, 0 = cleared).
//
// 6 added the PC's screen, sound and apps: the session grant `screen`, the routes under
// /api/screen, the media lane on UDP 9880, and on this lane the screen epoch in a granted
// session's HEARTBEAT (4 bytes) and the server-to-client MSG_SCREEN_STATE (0x0018, u32 epoch).
// A session without the grant sends and receives exactly what it did at 5.
// 7 extended MSG_POINTER (0x0016) to 24 bytes (scrollH + eventTimeUs) and added
// desktop/game mode messages 0x0019..0x0020 (keyboard, UTF-8 text, absolute/relative
// pointer, multi-touch, pen, clipboard, session mode), AV1 + YUV 4:4:4 + 5.1/7.1 surround
// Opus, hardware cursor standard shapes, and app artwork/library + host sleep endpoints.
//
// 8 adds multi-stream sessions (/api/screen/streams, /api/screen/displays,
// /api/screen/streams/:id/input-policy, /api/screen/roster/panic-mute, /api/screen/overlay),
// Cast capabilityTier & nativeDish deduplication, and clientFormFactor/clientPlatform identity
// on PUT /api/connections.
const val DISH_PROTOCOL_CURRENT = 8

// v2 replaced the appended touchpad fields with the pointer frame that carries the
// mouse buttons and the wheel, so extended mouse is exactly "the satellite is v2+".
const val DISH_PROTOCOL_EXTENDED_MOUSE = 2

// v5 adds session-scoped pointer (MSG_POINTER 0x0016), so Open mouse works with 0 bound pads.
const val DISH_PROTOCOL_SESSION_POINTER = 5

// v6 adds the `screen` grant and everything behind it.
const val DISH_PROTOCOL_SCREEN = 6

// v7 adds desktop/game mode input messages (0x0019..0x0020), AV1, surround Opus and library art.
const val DISH_PROTOCOL_V7 = 7

// v8 adds multi-stream sessions, per-stream PATCH/DELETE, host roster, and Cast overlay control.
const val DISH_PROTOCOL_V8 = 8

// The Satellite release version that ships protocol 6 (screen, sound and apps), read by every
// place that shows "Needs Satellite {v} or later". Set at release.
const val SATELLITE_VERSION_FOR_SCREEN = "2.6"

enum class DishProtocolCompat {
    UNKNOWN,
    CURRENT,
    SATELLITE_UPDATE_AVAILABLE,
    SATELLITE_UPDATE_REQUIRED,
    APP_UPDATE_REQUIRED,
}

// [min] and [current] are the constants above; they are parameters so a test can pin the
// below-the-floor verdict, which is unreachable while the floor is 1 and every non-positive
// advertisement reads as unknown first.
fun dishProtocolCompatFor(
    advertised: Int?,
    min: Int = DISH_PROTOCOL_MIN,
    current: Int = DISH_PROTOCOL_CURRENT,
): DishProtocolCompat =
    when {
        advertised == null || advertised <= 0 -> DishProtocolCompat.UNKNOWN
        advertised < min -> DishProtocolCompat.SATELLITE_UPDATE_REQUIRED
        advertised > current -> DishProtocolCompat.APP_UPDATE_REQUIRED
        advertised < current -> DishProtocolCompat.SATELLITE_UPDATE_AVAILABLE
        else -> DishProtocolCompat.CURRENT
    }

// The version to offer a satellite whose advertisement is [advertised]; null when no
// shared version exists. An unknown satellite gets the current version optimistically, and the
// 409's `supported` echo settles the real answer in one round trip.
fun dishProtocolSpeakFor(
    advertised: Int?,
    min: Int = DISH_PROTOCOL_MIN,
    current: Int = DISH_PROTOCOL_CURRENT,
): Int? =
    when {
        advertised == null || advertised <= 0 -> current
        advertised < min -> null
        else -> minOf(advertised, current)
    }
