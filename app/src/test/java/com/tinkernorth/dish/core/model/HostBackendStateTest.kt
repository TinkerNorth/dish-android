// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostBackendStateTest {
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
}
