// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.res

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies the Dish 1.0 Settings screen invariants (D-63, D-72):
 * - All 9 sections appear in canonical order.
 * - Support Dish appears strictly LAST inside Settings › About and Support Dish (never above
 *   Privacy policy / Licenses / Version, and never as a toolbar heart or floating donate pill).
 */
class SettingsLayoutTest {
    private val mainDir: File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main"), File(it, "app/src/main")) }
            .first { File(it, "AndroidManifest.xml").exists() }

    private val settingsScreen: String =
        File(mainDir, "java/com/tinkernorth/dish/ui/screens/SettingsScreen.kt").readText()

    private val settingsSections: String =
        File(mainDir, "java/com/tinkernorth/dish/ui/screens/SettingsSections.kt").readText()

    @Test
    fun `Settings renders all 9 sections in exact D-72 order`() {
        val expectedKeys =
            listOf(
                "s1_device",
                "s2_appearance",
                "s3_forwarded",
                "s4_power",
                "s5_platform",
                "s6_updates",
                "s7_setup",
                "s8_diagnostics",
                "s9_about",
            )
        val foundKeys =
            Regex("""item\(key = "(s\d+_[a-z]+)"[^)]*\)""")
                .findAll(settingsScreen)
                .map { it.groupValues[1] }
                .toList()
        assertEquals(expectedKeys, foundKeys)
    }

    @Test
    fun `Support Dish sits strictly last inside About and Support Dish`() {
        val aboutSection = settingsSections.substringAfter("fun SettingsAboutAndSupportSection(")
        val privacyIdx = aboutSection.indexOf("menu_privacy_policy")
        val licensesIdx = aboutSection.indexOf("settings_open_source_licenses_title")
        val versionIdx = aboutSection.indexOf("settings_version_label")
        val supportIdx = aboutSection.indexOf("settings_support_title")
        assertTrue("privacy before licenses", privacyIdx in 0 until licensesIdx)
        assertTrue("licenses before version", licensesIdx < versionIdx)
        assertTrue("version before support", versionIdx < supportIdx)
    }

    @Test
    fun `no chrome layout embeds a floating donate pill or toolbar heart`() {
        val layouts =
            File(mainDir, "res")
                .walkTopDown()
                .filter { it.isFile && it.extension == "xml" && it.parentFile?.name?.startsWith("layout") == true }
                .toList()
        for (layout in layouts) {
            val content = layout.readText()
            assertFalse("prohibited donate pill in ${layout.name}", content.contains("view_donate_pill"))
            assertFalse("prohibited toolbar heart in ${layout.name}", content.contains("view_donate_heart_button"))
        }
    }
}
