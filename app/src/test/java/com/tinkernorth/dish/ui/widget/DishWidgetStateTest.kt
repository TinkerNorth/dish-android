// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.widget

import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.net.DISH_PROTOCOL_SESSION_POINTER
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class DishWidgetStateTest {
    private val mainDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main"), File(it, "app/src/main")) }
            .first { File(it, "AndroidManifest.xml").exists() }

    @Test
    fun `widgetSizeClassFor splits 2x1 compact and 4x1 wide thresholds cleanly`() {
        assertEquals(DishWidgetSizeClass.COMPACT, widgetSizeClassFor(110))
        assertEquals(DishWidgetSizeClass.COMPACT, widgetSizeClassFor(WIDGET_WIDE_MIN_WIDTH_DP - 1))
        assertEquals(DishWidgetSizeClass.WIDE, widgetSizeClassFor(WIDGET_WIDE_MIN_WIDTH_DP))
        assertEquals(DishWidgetSizeClass.WIDE, widgetSizeClassFor(320))
    }

    @Test
    fun `dishWidgetStateFor maps streaming with mouse, ready, and idle cleanly`() {
        val sat = ConnectionSummary("sat-1", ConnectionKind.SATELLITE, "Desk PC", "", LinkState.Connected, listOf("1"))
        val moon = ConnectionSummary("moon-1", ConnectionKind.MOONLIGHT, "TV PC", "", LinkState.Connected, listOf("2"))
        val satFeatures =
            mapOf(
                "sat-1" to
                    HostFeatureSet.SATELLITE_DEFAULT.copy(
                        mouseControl = true,
                        protocolVersion = DISH_PROTOCOL_SESSION_POINTER,
                    ),
            )

        val streamingSat =
            dishWidgetStateFor(
                playState = PlayState(playing = setOf("1")),
                bindings = mapOf("1" to "sat-1"),
                connections = listOf(sat),
                features = satFeatures,
            )
        assertEquals(DishWidgetMode.STREAMING, streamingSat.mode)
        assertEquals("Desk PC", streamingSat.hostName)
        assertEquals(1, streamingSat.padCount)
        assertTrue(streamingSat.canOpenMouse)
        assertEquals("sat-1", streamingSat.primaryConnectionId)

        val streamingMoon =
            dishWidgetStateFor(
                playState = PlayState(playing = setOf("2")),
                bindings = mapOf("2" to "moon-1"),
                connections = listOf(moon),
                features = emptyMap(),
            )
        assertEquals(DishWidgetMode.STREAMING, streamingMoon.mode)
        assertFalse(streamingMoon.canOpenMouse)
        assertEquals(null, streamingMoon.mouseConnectionId)

        val ready =
            dishWidgetStateFor(
                playState = PlayState(playing = emptySet()),
                bindings = emptyMap(),
                connections = listOf(sat),
                features = satFeatures,
            )
        assertEquals(DishWidgetMode.READY, ready.mode)
        assertTrue(ready.canOpenMouse)

        val idle =
            dishWidgetStateFor(
                playState = PlayState(playing = emptySet()),
                bindings = emptyMap(),
                connections = emptyList(),
                features = emptyMap(),
            )
        assertEquals(DishWidgetMode.IDLE, idle.mode)
        assertFalse(idle.canOpenMouse)
    }

    @Test
    fun `dishWidgetStateFor targets Satellite mouseConnectionId even while streaming to Moonlight`() {
        val sat = ConnectionSummary("sat-1", ConnectionKind.SATELLITE, "Desk PC", "", LinkState.Connected, listOf("1"))
        val moon = ConnectionSummary("moon-1", ConnectionKind.MOONLIGHT, "TV PC", "", LinkState.Connected, listOf("2"))
        val satFeatures =
            mapOf(
                "sat-1" to
                    HostFeatureSet.SATELLITE_DEFAULT.copy(
                        mouseControl = true,
                        protocolVersion = DISH_PROTOCOL_SESSION_POINTER,
                    ),
            )
        val state =
            dishWidgetStateFor(
                playState = PlayState(playing = setOf("2")),
                bindings = mapOf("2" to "moon-1"),
                connections = listOf(moon, sat),
                features = satFeatures,
            )
        assertEquals(DishWidgetMode.STREAMING, state.mode)
        assertEquals("moon-1", state.primaryConnectionId)
        assertTrue(state.canOpenMouse)
        assertEquals("sat-1", state.mouseConnectionId)
    }

    @Test
    fun `all 6 locales ship complete Best-in-Class OS strings and plurals with zero em dashes or exclamation marks`() {
        val locales = listOf("values", "values-bs", "values-de", "values-es", "values-fr", "values-pt-rBR")
        for (locale in locales) {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(mainDir, "res/$locale/strings_dish10.xml"))
            assertLocaleStringsClean(locale, parseStringEntries(doc))
            assertLocalePluralClean(locale, parseStreamingPluralQuantities(doc))
        }
    }

    private fun parseStringEntries(doc: org.w3c.dom.Document): Map<String, String> =
        buildMap {
            val nodes = doc.getElementsByTagName("string")
            for (i in 0 until nodes.length) {
                val node = nodes.item(i)
                put(node.attributes.getNamedItem("name").nodeValue, node.textContent)
            }
        }

    private fun parseStreamingPluralQuantities(doc: org.w3c.dom.Document): Map<String, String> {
        val plurals = doc.getElementsByTagName("plurals")
        for (i in 0 until plurals.length) {
            val node = plurals.item(i)
            if (node.attributes.getNamedItem("name").nodeValue == "qs_tile_streaming_subtitle") {
                return extractPluralItems(node.childNodes)
            }
        }
        return emptyMap()
    }

    private fun extractPluralItems(children: org.w3c.dom.NodeList): Map<String, String> =
        buildMap {
            for (j in 0 until children.length) {
                val child = children.item(j)
                if (child.nodeName == "item") {
                    put(child.attributes.getNamedItem("quantity").nodeValue, child.textContent)
                }
            }
        }

    private fun assertLocaleStringsClean(
        locale: String,
        strings: Map<String, String>,
    ) {
        for (key in REQUIRED_BEST_IN_CLASS_STRINGS) {
            val value = strings[key]
            assertTrue("Missing $key in $locale", !value.isNullOrBlank())
            assertFalse("Em dash in $locale/$key", value.orEmpty().contains("—"))
            assertFalse("Exclamation in $locale/$key", value.orEmpty().contains("!"))
        }
    }

    private fun assertLocalePluralClean(
        locale: String,
        quantities: Map<String, String>,
    ) {
        assertTrue("Missing qs_tile_streaming_subtitle in $locale", quantities.isNotEmpty())
        for (text in quantities.values) {
            assertFalse(text.contains("—"))
            assertFalse(text.contains("!"))
        }
        if (locale == "values-bs") {
            assertTrue("Bosnian plural must declare one/few/other", quantities.keys.containsAll(listOf("one", "few", "other")))
        }
    }

    private companion object {
        val REQUIRED_BEST_IN_CLASS_STRINGS =
            listOf(
                "card_menu_more_actions",
                "deep_link_controller_missing",
                "deep_link_pc_missing",
                "pc_detail_pin_shortcut",
                "qs_tile_idle_subtitle",
                "qs_tile_mic_label",
                "qs_tile_mic_muted",
                "qs_tile_mic_unavailable",
                "qs_tile_stream_label",
                "settings_qs_tile_body",
                "settings_qs_tile_title",
                "shortcut_add_controller_long",
                "shortcut_add_controller_short",
                "shortcut_connections_long",
                "shortcut_connections_short",
                "shortcut_disabled_forgotten",
                "shortcut_settings_long",
                "shortcut_settings_short",
                "shortcuts_group_actions",
                "shortcuts_group_navigation",
                "tooltip_resize_panes",
                "widget_dish_description",
                "widget_dish_idle_subtitle",
                "widget_dish_label",
            )
    }
}
