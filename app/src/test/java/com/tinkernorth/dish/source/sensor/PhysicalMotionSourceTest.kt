// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.sensor

import com.tinkernorth.dish.core.model.CapabilitySet
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.capabilitySetOf
import com.tinkernorth.dish.source.connection.SatelliteConnection
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhysicalMotionSourceTest {
    // filterByCapability reads only the controller layer (the input gyro, live OR static-DB) and
    // userEnabled. gyro -> controller MOTION, userMotion -> userEnabled MOTION; the rest are irrelevant.
    private fun caps(
        gyro: Boolean,
        userMotion: Boolean,
    ): SlotCapabilities {
        fun motionSet(present: Boolean) = if (present) capabilitySetOf(Feature.MOTION) else CapabilitySet.EMPTY
        val all = CapabilitySet(Feature.entries.toSet())
        return SlotCapabilities(
            controller = motionSet(gyro),
            transport = all,
            type = all,
            host = all,
            userEnabled = motionSet(userMotion),
            runtimeDown = CapabilitySet.EMPTY,
        )
    }

    @Test
    fun `zero gyro maps to zero`() {
        assertEquals(0, gyroRadToWire(0f).toInt())
    }

    @Test
    fun `gyro full scale maps to int16 max`() {
        val fullScaleRad = Math.toRadians(2000.0).toFloat()
        assertEquals(true, gyroRadToWire(fullScaleRad).toInt() in 32766..32767)
    }

    @Test
    fun `gyro sign is preserved across positive and negative angular velocities`() {
        val gx = Math.toRadians(200.0).toFloat()
        val gy = Math.toRadians(-600.0).toFloat()
        val gz = Math.toRadians(1000.0).toFloat()
        assertEquals(true, gyroRadToWire(gx) > 0)
        assertEquals(true, gyroRadToWire(gy) < 0)
        assertEquals(true, gyroRadToWire(gz) > 0)
    }

    private fun fakeConn(): SatelliteConnection = mockk(relaxed = true)

    @Test
    fun `filterByCapability keeps a reachable slot that has gyro AND is user-enabled`() {
        val conn = fakeConn()
        val reachable = mapOf("9" to conn)
        val caps = mapOf("9" to caps(gyro = true, userMotion = true))
        assertEquals(reachable, filterByCapability(reachable, caps))
    }

    @Test
    fun `filterByCapability drops a reachable slot whose pad has NO gyro`() {
        val reachable = mapOf("9" to fakeConn())
        val caps = mapOf("9" to caps(gyro = false, userMotion = true))
        assertTrue(filterByCapability(reachable, caps).isEmpty())
    }

    @Test
    fun `filterByCapability drops a slot the user has toggled motion off for`() {
        val reachable = mapOf("9" to fakeConn())
        val caps = mapOf("9" to caps(gyro = true, userMotion = false))
        assertTrue(filterByCapability(reachable, caps).isEmpty())
    }

    @Test
    fun `filterByCapability drops a reachable slot that is missing from caps`() {
        // Startup race: reachability emits before the capability composer. Treat unknown as no-motion (safe).
        val reachable = mapOf("9" to fakeConn())
        val caps = emptyMap<String, SlotCapabilities>()
        assertTrue(filterByCapability(reachable, caps).isEmpty())
    }

    @Test
    fun `filterByCapability keeps a static-IMU-DB pad even with no live gyro probe (R3)`() {
        // device.hasGyro=false but native.modelHasImu=true lands MOTION in the controller layer the
        // same way a live probe would, so the IMU starts for a known pad once motion is enabled.
        val conn = fakeConn()
        val reachable = mapOf("9" to conn)
        val caps = mapOf("9" to caps(gyro = true, userMotion = true))
        assertEquals(reachable, filterByCapability(reachable, caps))
    }

    @Test
    fun `shouldEmitGyro returns true when the pad has no accelerometer`() {
        // Short-circuit: alternative is an indefinitely silent gyro stream when accel cache stays zero forever.
        assertTrue(shouldEmitGyro(hasAccelSensor = false, accelSeen = false))
    }

    @Test
    fun `shouldEmitGyro returns false on the first gyro before accel has reported`() {
        assertFalse(shouldEmitGyro(hasAccelSensor = true, accelSeen = false))
    }

    @Test
    fun `shouldEmitGyro returns true once accel has reported`() {
        assertTrue(shouldEmitGyro(hasAccelSensor = true, accelSeen = true))
    }

    @Test
    fun `shouldEmitGyro accel-sensor-absent path ignores accelSeen for safety`() {
        assertTrue(shouldEmitGyro(hasAccelSensor = false, accelSeen = true))
    }

    @Test
    fun `filterByCapability per-slot - keeps the enabled one, drops the disabled one`() {
        val connA = fakeConn()
        val connB = fakeConn()
        val reachable = mapOf("A" to connA, "B" to connB)
        val caps =
            mapOf(
                "A" to caps(gyro = true, userMotion = true),
                "B" to caps(gyro = true, userMotion = false),
            )
        val result = filterByCapability(reachable, caps)
        assertEquals(mapOf("A" to connA), result)
    }

    @Test
    fun `gyro beyond full scale clamps to the int16 range`() {
        val overRad = Math.toRadians(9000.0).toFloat()
        assertEquals(32767, gyroRadToWire(overRad).toInt())
        assertEquals(-32768, gyroRadToWire(-overRad).toInt())
    }
}
