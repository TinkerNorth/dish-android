// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class DesignTokenAndCopyHygieneTest {
    private val projectRoot: File =
        listOf(File("app"), File("."))
            .first { File(it, "src/main").isDirectory }

    @Test
    fun `WebAddressScreen uses DishTheme tokens and DishTheme rippleAlpha is wired`() {
        val webAddr = File(projectRoot, "src/main/java/com/tinkernorth/dish/ui/web/WebAddressScreen.kt").readText()
        assertFalse("WebAddressScreen must not hardcode Color(0xFF060818)", webAddr.contains("Color(0xFF060818)"))

        val dishTheme = File(projectRoot, "src/main/java/com/tinkernorth/dish/ui/theme/DishTheme.kt").readText()
        assertTrue("DishTheme must wire DishRippleAlpha via LocalIndication", dishTheme.contains("rippleAlpha = ::dishRippleAlpha"))
        assertTrue("DishTheme must provide DishSurfaceRipple", dishTheme.contains("LocalIndication provides DishSurfaceRipple"))
    }

    @Test
    fun `dish_strings xml maintains 100 percent parity across all 6 locales with zero em dashes or exclamation marks`() {
        val locales = listOf("values", "values-bs", "values-de", "values-es", "values-fr", "values-pt-rBR")
        val baseKeys = parseStringKeys(File(projectRoot, "src/main/res/values/dish_strings.xml"))
        assertTrue(baseKeys.isNotEmpty())
        for (locale in locales) {
            val file = File(projectRoot, "src/main/res/$locale/dish_strings.xml")
            val entries = parseStringKeys(file)
            assertEquals("Locale $locale dish_strings.xml key parity mismatch", baseKeys.keys, entries.keys)
            for ((name, value) in entries) {
                assertFalse("$locale/$name must not contain em dash", value.contains('\u2014'))
                assertFalse("$locale/$name must not contain exclamation mark", value.contains('!'))
            }
        }
    }

    private fun parseStringKeys(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val elem = nodes.item(i)
            val name = elem.attributes.getNamedItem("name")?.nodeValue ?: continue
            out[name] = elem.textContent.orEmpty()
        }
        return out
    }
}
