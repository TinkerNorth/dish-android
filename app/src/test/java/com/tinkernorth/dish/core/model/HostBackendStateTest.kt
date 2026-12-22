// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostBackendStateTest {
    @Test
    fun `a capabilities list alone distinguishes a missing driver from an available fallback`() {
        val missing = ServerBackendDto(id = "vigem", available = false)
        val available = ServerBackendDto(id = "hidmaestro", available = true)
        val caps = ServerCapabilitiesDto(backends = listOf(missing))
        assertTrue(hostFeaturesFromServerCapabilities(caps).backendUnavailable)
        assertFalse(hostFeaturesFromServerCapabilities(caps.copy(backends = listOf(missing, available))).backendUnavailable)
        assertFalse(hostFeaturesFromServerCapabilities(ServerCapabilitiesDto()).backendUnavailable)
        assertFalse(hostFeaturesFromServerCapabilities(caps.copy(backend = available)).backendUnavailable)
    }

    @Test
    fun `healthy idle host reports IDLE and not backend unavailable`() {
        assertEquals(
            HostBackendState.IDLE,
            satelliteBackendState(
                capabilitiesBackendUnavailable = false,
                ackBackendAvailable = false,
                ackActiveControllers = 0,
            ),
        )
        assertFalse(
            isSatelliteBackendUnavailable(
                capabilitiesBackendUnavailable = false,
                ackBackendAvailable = false,
                ackActiveControllers = 0,
            ),
        )
    }

    @Test
    fun `healthy active host reports AVAILABLE and not backend unavailable`() {
        assertEquals(
            HostBackendState.AVAILABLE,
            satelliteBackendState(
                capabilitiesBackendUnavailable = false,
                ackBackendAvailable = true,
                ackActiveControllers = 1,
            ),
        )
        assertFalse(
            isSatelliteBackendUnavailable(
                capabilitiesBackendUnavailable = false,
                ackBackendAvailable = true,
                ackActiveControllers = 1,
            ),
        )
    }

    @Test
    fun `missing driver reports UNAVAILABLE even with zero active controllers`() {
        assertEquals(
            HostBackendState.UNAVAILABLE,
            satelliteBackendState(
                capabilitiesBackendUnavailable = true,
                ackBackendAvailable = false,
                ackActiveControllers = 0,
            ),
        )
        assertTrue(
            isSatelliteBackendUnavailable(
                capabilitiesBackendUnavailable = true,
                ackBackendAvailable = false,
                ackActiveControllers = 0,
            ),
        )
    }

    @Test
    fun `unentitled macOS stub capabilities map to UNAVAILABLE`() {
        val features =
            hostFeaturesFromServerCapabilities(
                ServerCapabilitiesDto(
                    backend = ServerBackendDto(id = "none", supported = false, available = false),
                ),
            )
        assertTrue(features.backendUnavailable)
        assertEquals(
            HostBackendState.UNAVAILABLE,
            satelliteBackendState(
                capabilitiesBackendUnavailable = features.backendUnavailable,
                ackBackendAvailable = false,
                ackActiveControllers = 0,
            ),
        )
        assertTrue(
            isSatelliteBackendUnavailable(
                capabilitiesBackendUnavailable = features.backendUnavailable,
                ackBackendAvailable = false,
                ackActiveControllers = 0,
            ),
        )
    }

    @Test
    fun `live bus crash while controllers are active reports UNAVAILABLE`() {
        assertEquals(
            HostBackendState.UNAVAILABLE,
            satelliteBackendState(
                capabilitiesBackendUnavailable = false,
                ackBackendAvailable = false,
                ackActiveControllers = 1,
            ),
        )
        assertTrue(
            isSatelliteBackendUnavailable(
                capabilitiesBackendUnavailable = false,
                ackBackendAvailable = false,
                ackActiveControllers = 1,
            ),
        )
    }

    @Test
    fun `legacy or unprobed satellite with closed idle bus reports IDLE and not unavailable`() {
        val features: HostFeatureSet? = null
        assertEquals(
            HostBackendState.IDLE,
            satelliteBackendState(
                capabilitiesBackendUnavailable = features?.backendUnavailable == true,
                ackBackendAvailable = false,
                ackActiveControllers = 0,
            ),
        )
        assertFalse(
            isSatelliteBackendUnavailable(
                capabilitiesBackendUnavailable = features?.backendUnavailable == true,
                ackBackendAvailable = false,
                ackActiveControllers = 0,
            ),
        )
    }

    @Test
    fun `pre-ack healthy host reports UNKNOWN and not unavailable`() {
        assertEquals(
            HostBackendState.UNKNOWN,
            satelliteBackendState(
                capabilitiesBackendUnavailable = false,
                ackBackendAvailable = null,
                ackActiveControllers = 0,
            ),
        )
        assertFalse(
            isSatelliteBackendUnavailable(
                capabilitiesBackendUnavailable = false,
                ackBackendAvailable = null,
                ackActiveControllers = 0,
            ),
        )
    }

    @Test
    fun `pre-ack host with known missing driver reports UNAVAILABLE`() {
        assertEquals(
            HostBackendState.UNAVAILABLE,
            satelliteBackendState(
                capabilitiesBackendUnavailable = true,
                ackBackendAvailable = null,
                ackActiveControllers = 0,
            ),
        )
        assertTrue(
            isSatelliteBackendUnavailable(
                capabilitiesBackendUnavailable = true,
                ackBackendAvailable = null,
                ackActiveControllers = 0,
            ),
        )
    }

    @Test
    fun `negative active controller sentinel with closed bus reports UNKNOWN and not unavailable`() {
        assertEquals(
            HostBackendState.UNKNOWN,
            satelliteBackendState(
                capabilitiesBackendUnavailable = false,
                ackBackendAvailable = false,
                ackActiveControllers = -1,
            ),
        )
        assertFalse(
            isSatelliteBackendUnavailable(
                capabilitiesBackendUnavailable = false,
                ackBackendAvailable = false,
                ackActiveControllers = -1,
            ),
        )
    }

    @Test
    fun `unpackHeartbeatAck returns null for pre-ack zero and round-trips every packed field`() {
        assertNull(unpackHeartbeatAck(0L))
        assertNull(unpackHeartbeatAck(0x00FF_FFFF_FFFF_FFFFL))

        val active =
            packHeartbeatAck(
                backendAvailable = true,
                activeControllers = 3,
                epoch = 0x0102,
                activeBitmap = 0x0005,
            )
        assertEquals(0x8000_0103_0102_0005UL.toLong(), active)
        assertEquals(
            HeartbeatAckSnapshot(
                backendAvailable = true,
                activeControllers = 3,
                epoch = 0x0102,
                activeBitmap = 0x0005,
            ),
            unpackHeartbeatAck(active),
        )

        val idle =
            packHeartbeatAck(
                backendAvailable = false,
                activeControllers = 0,
                epoch = 0,
                activeBitmap = 0,
            )
        assertTrue(idle < 0L)
        assertEquals(
            HeartbeatAckSnapshot(
                backendAvailable = false,
                activeControllers = 0,
                epoch = 0,
                activeBitmap = 0,
            ),
            unpackHeartbeatAck(idle),
        )

        val maxBounds =
            packHeartbeatAck(
                backendAvailable = true,
                activeControllers = 0xFF,
                epoch = 0xFFFF,
                activeBitmap = 0xFFFF,
            )
        assertEquals(
            HeartbeatAckSnapshot(
                backendAvailable = true,
                activeControllers = 0xFF,
                epoch = 0xFFFF,
                activeBitmap = 0xFFFF,
            ),
            unpackHeartbeatAck(maxBounds),
        )
    }

    @Test
    fun `HostBackendStatus unavailable is the union of probed and apply verdicts`() {
        assertFalse(HostBackendStatus.HEALTHY.unavailable)
        assertTrue(HostBackendStatus(probedUnavailable = true, applyUnavailable = false).unavailable)
        assertTrue(HostBackendStatus(probedUnavailable = false, applyUnavailable = true).unavailable)
        assertTrue(HostBackendStatus(probedUnavailable = true, applyUnavailable = true).unavailable)
    }
}

// Mirrors the local JNI bridge encoding for tests that stub the native boundary.
internal fun packHeartbeatAck(
    backendAvailable: Boolean,
    activeControllers: Int,
    epoch: Int,
    activeBitmap: Int,
): Long =
    Long.MIN_VALUE or
        ((if (backendAvailable) 1L else 0L) shl 40) or
        ((activeControllers.toLong() and 0xFFL) shl 32) or
        ((epoch.toLong() and 0xFFFFL) shl 16) or
        (activeBitmap.toLong() and 0xFFFFL)
