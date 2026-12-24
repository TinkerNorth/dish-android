// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenGrantTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val able = HostFeatureSet.SATELLITE_DEFAULT.copy(screen = true)

    @Test
    fun `the gate opens at Android 9`() {
        assertFalse(deviceShowsAScreen(24))
        assertFalse(deviceShowsAScreen(27))
        assertTrue(deviceShowsAScreen(28))
        assertTrue(deviceShowsAScreen(36))
    }

    @Test
    fun `the screen is asked for only when the PC, the version and the device all allow it`() {
        assertTrue(asksForTheScreen(able, protocolVersion = 6) { true })
        assertFalse(asksForTheScreen(able, protocolVersion = 6) { false })
        assertFalse(asksForTheScreen(able, protocolVersion = 5) { true })
        assertFalse(asksForTheScreen(HostFeatureSet.SATELLITE_DEFAULT, protocolVersion = 6) { true })
        assertFalse(asksForTheScreen(null, protocolVersion = 6) { true })
    }

    @Test
    fun `an answer counts only for a session that asked`() {
        assertEquals(ScreenGrant.NotAsked, screenGrantOf(asked = false, HostFeatureGrantDto(granted = true)))
        assertEquals(ScreenGrant(asked = true, granted = true), screenGrantOf(asked = true, HostFeatureGrantDto(granted = true)))
        assertEquals(
            ScreenGrant(asked = true, denyReason = "backendUnavailable"),
            screenGrantOf(asked = true, HostFeatureGrantDto(reason = "backendUnavailable")),
        )
        assertEquals(ScreenGrant(asked = true), screenGrantOf(asked = true, null))
    }

    @Test
    fun `both documents carry the screen and the sound, and silence means neither`() {
        val capabilities =
            json.decodeFromString(
                ServerCapabilitiesDto.serializer(),
                """{"host":{"catalog":{"supported":true},"screen":{"supported":true,"available":false},"sound":{"supported":true}}}""",
            )
        val probed = hostFeaturesFromServerCapabilities(capabilities)
        assertTrue(probed.screen && probed.sound)
        val catalog =
            json.decodeFromString(CatalogDto.serializer(), """{"hostFeatures":{"screen":{"supported":true},"sound":{"supported":false}}}""")
        val listed = hostFeaturesFromCatalog(catalog)
        assertTrue(listed.screen)
        assertFalse(listed.sound)
        val silent = hostFeaturesFromServerCapabilities(ServerCapabilitiesDto())
        assertFalse(silent.screen || silent.sound || HostFeatureSet.SATELLITE_DEFAULT.screen || HostFeatureSet.SATELLITE_DEFAULT.sound)
    }
}
