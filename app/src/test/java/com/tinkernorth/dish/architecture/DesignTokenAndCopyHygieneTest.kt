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
    fun `dish_strings and strings xml maintain 100 percent string and plurals parity across all 6 locales`() {
        val locales = listOf("values", "values-bs", "values-de", "values-es", "values-fr", "values-pt-rBR")
        for (fileName in listOf("dish_strings.xml", "strings.xml")) {
            val baseFile = File(projectRoot, "src/main/res/values/$fileName")
            val baseStrings = parseTranslatableStringKeys(baseFile)
            val basePlurals = parsePlurals(baseFile)
            assertTrue("$fileName must contain strings", baseStrings.isNotEmpty())
            for (locale in locales) {
                verifyLocaleFileParity(locale, fileName, baseStrings.keys, basePlurals.keys)
            }
        }
    }

    private fun verifyLocaleFileParity(
        locale: String,
        fileName: String,
        baseStringKeys: Set<String>,
        basePluralKeys: Set<String>,
    ) {
        val file = File(projectRoot, "src/main/res/$locale/$fileName")
        val entries = parseTranslatableStringKeys(file)
        val plurals = parsePlurals(file)
        assertEquals("Locale $locale $fileName string key parity mismatch", baseStringKeys, entries.keys)
        assertEquals("Locale $locale $fileName plurals key parity mismatch", basePluralKeys, plurals.keys)
        entries.forEach { (name, value) -> assertCopyHygiene("$locale/$fileName/$name", value) }
        plurals.forEach { (name, items) -> verifyPluralEntry(locale, fileName, name, items) }
    }

    private fun verifyPluralEntry(
        locale: String,
        fileName: String,
        name: String,
        items: Map<String, String>,
    ) {
        assertTrue("$locale/$fileName/$name must define 'other'", items.containsKey("other"))
        if (locale == "values-bs") {
            assertTrue("$locale/$fileName/$name must define Bosnian 'few'", items.containsKey("few"))
        }
        items.forEach { (qty, value) -> assertCopyHygiene("$locale/$fileName/$name[$qty]", value) }
    }

    private fun assertCopyHygiene(
        location: String,
        value: String,
    ) {
        assertFalse("$location must not contain em dash", value.contains('\u2014'))
        assertFalse("$location must not contain exclamation mark", value.contains('!'))
        assertFalse("$location must not reference retired 'Pair a device' copy", value.contains("Pair a device"))
    }

    private fun parseTranslatableStringKeys(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val out = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val elem = nodes.item(i)
            val translatable = elem.attributes.getNamedItem("translatable")?.nodeValue
            if (translatable == "false") continue
            val name = elem.attributes.getNamedItem("name")?.nodeValue ?: continue
            out[name] = elem.textContent.orEmpty()
        }
        return out
    }

    private fun parsePlurals(file: File): Map<String, Map<String, String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("plurals")
        val out = LinkedHashMap<String, Map<String, String>>()
        for (i in 0 until nodes.length) {
            val elem = nodes.item(i)
            val name = elem.attributes.getNamedItem("name")?.nodeValue ?: continue
            val items = LinkedHashMap<String, String>()
            val children = elem.childNodes
            for (j in 0 until children.length) {
                val child = children.item(j)
                if (child.nodeName == "item") {
                    val qty = child.attributes.getNamedItem("quantity")?.nodeValue ?: continue
                    items[qty] = child.textContent.orEmpty()
                }
            }
            out[name] = items
        }
        return out
    }
}
