// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.hotpath.overlay

/**
 * Mutable per-frame touchpad finger state shared between overlay touch views and the zero-allocation
 * [TouchpadReportBuffer] wire encoder.
 */
data class TouchpadState(
    var finger0Active: Boolean = false,
    var finger1Active: Boolean = false,
    var buttonPressed: Boolean = false,
    var finger0TrackingId: Int = 0,
    var finger0X: Short = 0,
    var finger0Y: Short = 0,
    var finger1TrackingId: Int = 0,
    var finger1X: Short = 0,
    var finger1Y: Short = 0,
    // Sensor sample timestamp; resends reuse the last value so the receiver can
    // detect duplicates by equality and time-scale relative deltas.
    var eventTimeMs: Long = 0L,
) {
    fun anyFingerDown(): Boolean = finger0Active || finger1Active

    // Takes every field of [other] in place, for a holder that must not allocate per frame.
    fun copyFrom(other: TouchpadState) {
        finger0Active = other.finger0Active
        finger1Active = other.finger1Active
        buttonPressed = other.buttonPressed
        finger0TrackingId = other.finger0TrackingId
        finger0X = other.finger0X
        finger0Y = other.finger0Y
        finger1TrackingId = other.finger1TrackingId
        finger1X = other.finger1X
        finger1Y = other.finger1Y
        eventTimeMs = other.eventTimeMs
    }
}
