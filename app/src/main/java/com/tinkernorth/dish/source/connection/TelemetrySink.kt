// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.TouchpadReport

/**
 * Where a slot's outbound telemetry (motion / battery / pad-touch) lands.
 * [SatelliteConnection] streams it over the encrypted UDP session;
 * [com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection]
 * translates it onto the control stream (CONTROLLER_MOTION / _BATTERY /
 * _TOUCH). Sources resolve a sink per slot through the reachability composer
 * and stay ignorant of the transport.
 */
interface TelemetrySink {
    /**
     * Whether the destination currently consumes motion for this slot. A
     * satellite always does (the descriptor advertised CAP_MOTION); a Moonlight
     * host must have asked via MOTION_EVENT first, so a source can keep the
     * phone/pad IMU asleep until then.
     */
    fun motionWanted(slotId: String): Boolean = true

    fun sendMotion(
        slotId: String,
        gyroX: Short,
        gyroY: Short,
        gyroZ: Short,
        accelX: Short,
        accelY: Short,
        accelZ: Short,
        timestampDeltaUs: Int,
    )

    fun sendBattery(
        slotId: String,
        level: Int,
        status: Int,
    )

    /**
     * [report] is the caller's, and a per-frame caller refills the same one for its next frame:
     * read it during the call and keep nothing of it.
     */
    fun sendTouchpad(
        slotId: String,
        report: TouchpadReport,
    )
}
