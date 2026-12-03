// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.ui.main.BaseInputOverlayActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// NativeUnavailableActivity is exempt (no native library to stream through);
// MainActivity wires GamepadActivityHost itself on top of GameActivity.
class StreamingScreenCoverageTest {
    private val mainDir: File =
        generateSequence(File(checkNotNull(System.getProperty("user.dir"))).absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main"), File(it, "app/src/main")) }
            .first { File(it, "AndroidManifest.xml").exists() }

    private val exemptActivities =
        setOf(
            "com.tinkernorth.dish.ui.main.NativeUnavailableActivity",
            "com.tinkernorth.dish.ui.main.MainActivity",
        )

    private val exemptLayouts = setOf("activity_native_unavailable.xml")

    private companion object {
        const val MAIN_ACTIVITY = "com.tinkernorth.dish.ui.main.MainActivity"
    }

    @Test
    fun `every manifest activity hosts gamepad streaming`() {
        val missing =
            manifestActivities()
                .filterNot { it in exemptActivities }
                .filterNot { hostsGamepad(Class.forName(it, false, javaClass.classLoader)) }
        assertTrue("screens without a gamepad host: $missing", missing.isEmpty())
    }

    @Test
    fun `main activity forwards gamepad events itself`() {
        val main = Class.forName("com.tinkernorth.dish.ui.main.MainActivity", false, javaClass.classLoader)
        val declared = main.declaredMethods.map { it.name }
        assertTrue("dispatchKeyEvent" in declared)
        assertTrue("dispatchGenericMotionEvent" in declared)
        assertTrue("onWindowFocusChanged" in declared)
    }

    // Scaffolded screens inherit the overlays from screen_scaffold; a bespoke screen keeps
    // its own CoordinatorLayout root and must carry the includes itself. The mic chip include
    // is gated the same way: mic state must be visible on EVERY screen, so a new screen that
    // forgets the include is a screen where a hot microphone hides (the gamepad overlay
    // carries the include for uniformity and suppresses the binding, since its pad already
    // renders the mute pill).
    @Test
    fun `every full-screen activity layout includes the low power overlays`() {
        val missing =
            File(mainDir, "res")
                .listFiles { dir -> dir.name.startsWith("layout") }
                .orEmpty()
                .flatMap { dir -> dir.listFiles { f -> f.name.startsWith("activity_") }.orEmpty().map { dir.name to it } }
                .filterNot { (_, layout) -> layout.name in exemptLayouts }
                .filter { (_, layout) -> layout.readText().contains("CoordinatorLayout") }
                .filterNot { (_, layout) -> hasOverlayIncludes(layout) }
                .map { (dirName, layout) -> "$dirName/${layout.name}" }
        assertTrue("full-screen activity layouts without the low-power overlays: $missing", missing.isEmpty())
    }

    @Test
    fun `the screen scaffold carries the low power overlays`() {
        assertTrue(hasOverlayIncludes(File(mainDir, "res/layout/screen_scaffold.xml")))
    }

    // A screen floats as a tile through the same shared scaffolding, so the manifest's answer and
    // the class's must be one: an activity Android may shrink without a tile to show would shrink
    // its whole screen, and one with a tile Android may not shrink would promise what it cannot do.
    @Test
    fun `a screen supports picture-in-picture exactly when it can float as a tile`() {
        val mismatched =
            manifestActivityTags()
                .filterNot { (name, tag) -> declaresPictureInPicture(tag) == floatsAsTile(name) }
                .map { (name, _) -> name }
        assertTrue("manifest and screen disagree about the tile: $mismatched", mismatched.isEmpty())
    }

    @Test
    fun `the input overlays and the native fallback never float`() {
        assertFalse(floatsAsTile("com.tinkernorth.dish.ui.main.GamepadOverlayActivity"))
        assertFalse(floatsAsTile("com.tinkernorth.dish.ui.main.TouchpadOverlayActivity"))
        assertFalse(floatsAsTile("com.tinkernorth.dish.ui.main.MouseOverlayActivity"))
        assertFalse(floatsAsTile("com.tinkernorth.dish.ui.main.NativeUnavailableActivity"))
        assertTrue(floatsAsTile("com.tinkernorth.dish.ui.main.MainActivity"))
        assertTrue(floatsAsTile("com.tinkernorth.dish.ui.settings.SettingsActivity"))
    }

    private fun floatsAsTile(activityName: String): Boolean {
        if (activityName == MAIN_ACTIVITY) return true
        val cls = Class.forName(activityName, false, javaClass.classLoader)
        val isAnInputOverlay = BaseInputOverlayActivity::class.java.isAssignableFrom(cls)
        return BaseGamepadHostActivity::class.java.isAssignableFrom(cls) && !isAnInputOverlay
    }

    private fun declaresPictureInPicture(activityTag: String): Boolean = activityTag.contains("android:supportsPictureInPicture=\"true\"")

    private fun hasOverlayIncludes(file: File): Boolean {
        val xml = file.readText()
        return xml.contains("@layout/overlay_low_power") &&
            xml.contains("@layout/overlay_low_power_chip") &&
            xml.contains("@layout/overlay_mic_chip") &&
            xml.contains("@layout/overlay_stream_tile")
    }

    private fun manifestActivityTags(): List<Pair<String, String>> =
        Regex("""<activity[^>]*android:name="([^"]+)"[^>]*>""")
            .findAll(File(mainDir, "AndroidManifest.xml").readText())
            .map { m -> qualified(m.groupValues[1]) to m.value }
            .toList()

    private fun qualified(name: String): String = if (name.startsWith(".")) "com.tinkernorth.dish$name" else name

    private fun manifestActivities(): List<String> =
        Regex("""<activity[^>]*android:name="([^"]+)"""")
            .findAll(File(mainDir, "AndroidManifest.xml").readText())
            .map { m -> m.groupValues[1].let { if (it.startsWith(".")) "com.tinkernorth.dish$it" else it } }
            .toList()

    private fun hostsGamepad(cls: Class<*>): Boolean =
        BaseGamepadHostActivity::class.java.isAssignableFrom(cls) ||
            BaseInputOverlayActivity::class.java.isAssignableFrom(cls)
}
