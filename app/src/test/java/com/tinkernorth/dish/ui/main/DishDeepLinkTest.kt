// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Intent
import android.net.Uri
import com.tinkernorth.dish.ui.screens.AddHostTargetKind
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DishDeepLinkTest {
    @Test
    fun `parses every allowlisted dish deep link route including D-86_1 canonical paths accurately`() {
        assertEquals(DishDeepLink.Home, parseDishDeepLinkParts("dish", "home"))
        assertEquals(DishDeepLink.Controllers, parseDishDeepLinkParts("dish", "controllers"))
        assertEquals(DishDeepLink.ControllerDetail("42"), parseDishDeepLinkParts("dish", "controllers", listOf("42")))
        assertEquals(DishDeepLink.ControllerDetail("42"), parseDishDeepLinkParts("dish", "controller", listOf("42")))
        assertEquals(DishDeepLink.Connections, parseDishDeepLinkParts("dish", "connections"))
        assertEquals(DishDeepLink.PcDetail("sat-desk"), parseDishDeepLinkParts("dish", "connections", listOf("sat-desk")))
        assertEquals(DishDeepLink.PcDetail("sat-desk"), parseDishDeepLinkParts("dish", "pc", listOf("sat-desk")))
        assertEquals(DishDeepLink.Settings, parseDishDeepLinkParts("dish", "settings"))
        assertEquals(DishDeepLink.Diagnostics, parseDishDeepLinkParts("dish", "diagnostics"))
        assertEquals(DishDeepLink.Setup, parseDishDeepLinkParts("dish", "setup"))
        assertEquals(DishDeepLink.Scan, parseDishDeepLinkParts("dish", "scan"))
        assertEquals(DishDeepLink.Dim, parseDishDeepLinkParts("dish", "dim"))
        assertEquals(
            DishDeepLink.PlayGamepad(connectionId = "pc-1"),
            parseDishDeepLinkParts("dish", "play", listOf("gamepad"), mapOf("pc" to "pc-1")),
        )
        assertEquals(
            DishDeepLink.PlayTouchpad(slotId = "7"),
            parseDishDeepLinkParts("dish", "play", listOf("touchpad"), mapOf("slot" to "7")),
        )
        assertEquals(
            DishDeepLink.PlayMouse(connectionId = "pc-1"),
            parseDishDeepLinkParts("dish", "play", listOf("mouse"), mapOf("pc" to "pc-1")),
        )
    }

    @Test
    fun `custom-connection supports canonical protocol and alias kind prefill without auto-mutating`() {
        assertEquals(
            DishDeepLink.CustomConnection(
                kind = AddHostTargetKind.SATELLITE,
                host = "192.168.1.25:47989",
                udpPort = "47990",
            ),
            parseDishDeepLinkParts(
                scheme = "dish",
                host = "custom-connection",
                queryParams = mapOf("protocol" to "satellite", "host" to "192.168.1.25:47989", "udp" to "47990"),
            ),
        )
        assertEquals(
            DishDeepLink.CustomConnection(kind = AddHostTargetKind.MOONLIGHT, host = "desk.local", udpPort = null),
            parseDishDeepLinkParts(
                scheme = "dish",
                host = "custom-connection",
                queryParams = mapOf("protocol" to "MOONLIGHT", "host" to "desk.local", "udp" to "not-a-port"),
            ),
        )
        assertEquals(
            DishDeepLink.CustomConnection(kind = AddHostTargetKind.MOONLIGHT, host = "tv.local", udpPort = null),
            parseDishDeepLinkParts(
                scheme = "dish",
                host = "custom-connection",
                queryParams = mapOf("kind" to "moonlight", "host" to "tv.local"),
            ),
        )
    }

    @Test
    fun `rejects non-dish schemes, unknown routes, traversal segments, and auto-mutation verbs`() {
        assertNull(parseDishDeepLinkParts("https", "home"))
        assertNull(parseDishDeepLinkParts("dish", "forget", listOf("pc-1")))
        assertNull(parseDishDeepLinkParts("dish", "unbind", listOf("1")))
        assertNull(parseDishDeepLinkParts("dish", "pair", listOf("pc-1")))
        assertNull(parseDishDeepLinkParts("dish", "bind", listOf("1")))
        assertNull(parseDishDeepLinkParts("dish", "pc", listOf("..")))
        assertNull(parseDishDeepLinkParts("dish", "pc", listOf("a", "b")))
        assertNull(parseDishDeepLinkParts("dish", "controller", emptyList()))
        assertNull(parseDishDeepLinkParts("dish", "play", listOf("unknown")))
        assertNull(parseDishDeepLinkParts("dish", "home", listOf("extra")))
        assertNull(parseDishDeepLinkParts("dish", "pc", listOf("bad\nchar")))
    }

    @Test
    fun `pair-relay parses canonical v1 and legacy pc-code aliases while rejecting malformed pins or unsupported versions`() {
        assertEquals(
            DishDeepLink.PairRelay(
                pin = "482913",
                host = "192.168.1.40:47989",
                pcName = "Living Room PC",
                protocol = "satellite",
            ),
            parseDishDeepLinkParts(
                scheme = "dish",
                host = "pair-relay",
                queryParams =
                    mapOf(
                        "v" to "1",
                        "host" to "192.168.1.40:47989",
                        "name" to "Living Room PC",
                        "pin" to "482913",
                        "protocol" to "satellite",
                    ),
            ),
        )
        assertEquals(
            DishDeepLink.PairRelay(
                pin = "1234",
                host = null,
                pcName = "Desk",
                protocol = "moonlight",
            ),
            parseDishDeepLinkParts(
                scheme = "dish",
                host = "pair-relay",
                queryParams = mapOf("pc" to "Desk", "code" to "1234", "protocol" to "MOONLIGHT"),
            ),
        )
        assertNull(parseDishDeepLinkParts("dish", "pair-relay", queryParams = mapOf("v" to "2", "pin" to "1234", "name" to "Desk")))
        assertNull(parseDishDeepLinkParts("dish", "pair-relay", queryParams = mapOf("pin" to "12", "name" to "Desk")))
        assertNull(parseDishDeepLinkParts("dish", "pair-relay", queryParams = mapOf("pin" to "1234abcd", "name" to "Desk")))
        assertNull(parseDishDeepLinkParts("dish", "pair-relay", queryParams = mapOf("pin" to "1234")))
    }

    @Test
    fun `takeDishDeepLink blocks Recents and recreation replays and marks consumed without clearing URI`() {
        val uri =
            mockk<Uri> {
                every { isHierarchical } returns true
                every { scheme } returns "dish"
                every { host } returns "connections"
                every { pathSegments } returns emptyList()
                every { queryParameterNames } returns emptySet()
            }

        var freshConsumed = false
        val freshIntent =
            mockk<Intent>(relaxed = true) {
                every { data } returns uri
                every { flags } returns 0
                every { getBooleanExtra(EXTRA_DEEP_LINK_CONSUMED, false) } answers { freshConsumed }
                every { putExtra(EXTRA_DEEP_LINK_CONSUMED, true) } answers {
                    freshConsumed = true
                    this@mockk
                }
            }
        assertEquals(DishDeepLink.Connections, takeDishDeepLink(freshIntent, isRecreated = false))
        verify(exactly = 1) { freshIntent.putExtra(EXTRA_DEEP_LINK_CONSUMED, true) }
        verify(exactly = 0) { freshIntent.data = null }
        assertNull(takeDishDeepLink(freshIntent, isRecreated = false))

        val recreatedIntent =
            mockk<Intent>(relaxed = true) {
                every { data } returns uri
                every { flags } returns 0
                every { getBooleanExtra(EXTRA_DEEP_LINK_CONSUMED, false) } returns false
            }
        assertNull(takeDishDeepLink(recreatedIntent, isRecreated = true))
        verify(exactly = 1) { recreatedIntent.putExtra(EXTRA_DEEP_LINK_CONSUMED, true) }
        verify(exactly = 0) { recreatedIntent.data = null }

        val recentsIntent =
            mockk<Intent>(relaxed = true) {
                every { data } returns uri
                every { flags } returns Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
                every { getBooleanExtra(EXTRA_DEEP_LINK_CONSUMED, false) } returns false
            }
        assertNull(takeDishDeepLink(recentsIntent, isRecreated = false))
        verify(exactly = 1) { recentsIntent.putExtra(EXTRA_DEEP_LINK_CONSUMED, true) }
        verify(exactly = 0) { recentsIntent.data = null }
    }
}
