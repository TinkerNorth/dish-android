// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OverlayCutoutThemeTest {
    private val mainDir: File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main"), File(it, "app/src/main")) }
            .first { File(it, "AndroidManifest.xml").exists() }

    private val manifest = File(mainDir, "AndroidManifest.xml").readText()

    @Test
    fun `every input overlay activity uses the overlay theme`() {
        val wrongTheme =
            manifestActivities()
                .filter { (name, _) -> isInputOverlay(name) }
                .filterNot { (_, theme) -> isOverlayTheme(theme) }
                .map { (name, theme) -> "$name -> $theme" }
        assertTrue("input overlays not on Theme.Dish.Overlay: $wrongTheme", wrongTheme.isEmpty())
    }

    // The pad's arranger draws the pad full-screen as the gamepad overlay does, so it shares the
    // overlay's window and cutout; no other screen does.
    @Test
    fun `only the input overlays and the pad's arranger use the overlay theme`() {
        val leaked =
            manifestActivities()
                .filter { (_, theme) -> isOverlayTheme(theme) }
                .filterNot { (name, _) -> isInputOverlay(name) || name == PAD_ARRANGER }
                .map { (name, _) -> name }
        assertTrue("non-overlay screens on Theme.Dish.Overlay: $leaked", leaked.isEmpty())
    }

    // A control sits in the arranger where it sits while playing only if both windows are framed
    // alike, cutout and all.
    @Test
    fun `the pad's arranger is framed in the gamepad overlay's own theme`() {
        val themes = manifestActivities().toMap()

        assertEquals(themes[GAMEPAD_OVERLAY], themes[PAD_ARRANGER])
    }

    @Test
    fun `every overlay theme variant extends the overlay theme`() {
        val strays =
            Regex("""<style name="(Theme\.Dish\.Overlay\.[^"]+)" parent="([^"]+)"""")
                .findAll(File(mainDir, "res/values/themes.xml").readText())
                .filterNot { it.groupValues[2] == "Theme.Dish.Overlay" }
                .map { "${it.groupValues[1]} -> ${it.groupValues[2]}" }
                .toList()
        assertTrue("overlay theme variants must extend Theme.Dish.Overlay: $strays", strays.isEmpty())
    }

    @Test
    fun `overlay theme inherits the app theme on every api level`() {
        val parents =
            listOf("values", "values-v28", "values-v30")
                .map { qualifier -> qualifier to overlayStyle(qualifier) }
        parents.forEach { (qualifier, style) ->
            assertTrue("$qualifier is missing Theme.Dish.Overlay", style != null)
            assertTrue("$qualifier overlay theme must extend Theme.Dish", style!!.contains("parent=\"Theme.Dish\""))
        }
    }

    @Test
    fun `overlay theme leaves the cutout mode alone below api 28`() {
        assertEquals(null, cutoutMode("values"))
    }

    @Test
    fun `overlay theme requests short edges on api 28 and 29`() {
        assertEquals("shortEdges", cutoutMode("values-v28"))
    }

    @Test
    fun `overlay theme requests always on api 30 and up`() {
        assertEquals("always", cutoutMode("values-v30"))
    }

    @Test
    fun `overlays no longer set the cutout mode at runtime`() {
        val sources =
            File(mainDir, "java/com/tinkernorth/dish/ui/main")
                .listFiles { f -> f.name.endsWith("OverlayActivity.kt") }
                .orEmpty()
                .filter { it.readText().contains("LAYOUT_IN_DISPLAY_CUTOUT_MODE") }
                .map { it.name }
        assertTrue("runtime cutout mode in: $sources", sources.isEmpty())
    }

    // Theme.Dish.Overlay, or a variant of it: a variant extends it by name, which the
    // variant test above holds to, so it carries the same cutout handling.
    private fun isOverlayTheme(theme: String?): Boolean = theme == OVERLAY_THEME || theme?.startsWith("$OVERLAY_THEME.") == true

    private fun isInputOverlay(name: String): Boolean =
        BaseInputOverlayActivity::class.java.isAssignableFrom(Class.forName(name, false, javaClass.classLoader))

    private fun manifestActivities(): List<Pair<String, String?>> =
        Regex("""<activity((?:(?!</activity>).)*?)/?>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(manifest)
            .map { m ->
                val attrs = m.groupValues[1]
                val name =
                    Regex("""android:name="([^"]+)"""")
                        .find(attrs)!!
                        .groupValues[1]
                        .let { if (it.startsWith(".")) "com.tinkernorth.dish$it" else it }
                name to Regex("""android:theme="([^"]+)"""").find(attrs)?.groupValues?.get(1)
            }.toList()

    private fun overlayStyle(qualifier: String): String? =
        Regex("""<style name="Theme\.Dish\.Overlay"[^>]*(?:/>|>.*?</style>)""", RegexOption.DOT_MATCHES_ALL)
            .find(File(mainDir, "res/$qualifier/themes.xml").readText())
            ?.value

    private fun cutoutMode(qualifier: String): String? =
        Regex("""<item name="android:windowLayoutInDisplayCutoutMode">([^<]+)</item>""")
            .find(overlayStyle(qualifier).orEmpty())
            ?.groupValues
            ?.get(1)

    private companion object {
        const val OVERLAY_THEME = "@style/Theme.Dish.Overlay"
        const val GAMEPAD_OVERLAY = "com.tinkernorth.dish.ui.main.GamepadOverlayActivity"
        const val PAD_ARRANGER = "com.tinkernorth.dish.ui.main.PadArrangeActivity"
    }
}
