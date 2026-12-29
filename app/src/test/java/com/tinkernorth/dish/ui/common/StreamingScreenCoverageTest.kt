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
            NATIVE_FALLBACK,
            MAIN_ACTIVITY,
            CONNECTIONS_TRAMPOLINE,
            SETTINGS_TRAMPOLINE,
            CONFIGURE_BINDINGS_TRAMPOLINE,
        )

    private val exemptLayouts = setOf("activity_native_unavailable.xml")

    private companion object {
        const val MAIN_ACTIVITY = "com.tinkernorth.dish.ui.main.MainActivity"
        const val NATIVE_FALLBACK = "com.tinkernorth.dish.ui.main.NativeUnavailableActivity"
        const val CONNECTIONS_TRAMPOLINE = "com.tinkernorth.dish.ui.connections.ConnectionsActivity"
        const val SETTINGS_TRAMPOLINE = "com.tinkernorth.dish.ui.settings.SettingsActivity"
        const val CONFIGURE_BINDINGS_TRAMPOLINE = "com.tinkernorth.dish.ui.main.ConfigureBindingsActivity"
        const val GAMEPAD_OVERLAY = "com.tinkernorth.dish.ui.main.GamepadOverlayActivity"
        const val TOUCHPAD_OVERLAY = "com.tinkernorth.dish.ui.main.TouchpadOverlayActivity"
        const val MOUSE_OVERLAY = "com.tinkernorth.dish.ui.main.MouseOverlayActivity"
        const val PLAY_SURFACE = "com.tinkernorth.dish.ui.main.PlaySurfaceActivity"
        val DIM_INCLUDE = Regex("@layout/overlay_low_power\"")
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
    fun `every full-screen activity layout includes the streaming overlays`() {
        val missing =
            fullScreenLayouts()
                .filterNot { (_, layout) -> hasOverlayIncludes(layout) }
                .map { (dirName, layout) -> "$dirName/${layout.name}" }
        assertTrue("full-screen activity layouts without the streaming overlays: $missing", missing.isEmpty())
    }

    @Test
    fun `the screen scaffold carries the streaming overlays`() {
        assertTrue(hasOverlayIncludes(File(mainDir, "res/layout/screen_scaffold.xml")))
    }

    // The dim is laid over the whole window from above every screen, the strips under the
    // system bars included, so a screen's own layout never carries it.
    @Test
    fun `no screen's layout carries the dim`() {
        val carrying =
            (fullScreenLayouts() + ("layout" to File(mainDir, "res/layout/screen_scaffold.xml")))
                .filter { (_, layout) -> DIM_INCLUDE.containsMatchIn(layout.readText()) }
                .map { (dirName, layout) -> "$dirName/${layout.name}" }
        assertTrue("layouts that carry the dim themselves: $carrying", carrying.isEmpty())
    }

    @Test
    fun `the dim's include is told apart from the chip's, whose name starts the same`() {
        assertTrue(DIM_INCLUDE.containsMatchIn("""layout="@layout/overlay_low_power" />"""))
        assertFalse(DIM_INCLUDE.containsMatchIn("""layout="@layout/overlay_low_power_chip" />"""))
    }

    private fun fullScreenLayouts(): List<Pair<String, File>> =
        File(mainDir, "res")
            .listFiles { dir -> dir.name.startsWith("layout") }
            .orEmpty()
            .flatMap { dir -> dir.listFiles { f -> f.name.startsWith("activity_") }.orEmpty().map { dir.name to it } }
            .filterNot { (_, layout) -> layout.name in exemptLayouts }
            .filter { (_, layout) -> layout.readText().contains("CoordinatorLayout") }

    // The streaming pill floats over the bottom of every screen while a pad streams. A screen's
    // scrolling content leaves room for it at its end, drawn under the pill rather than clipped, so
    // nothing can be left behind it.
    @Test
    fun `every scrolling screen leaves room at its end for the streaming pill`() {
        val crowded =
            File(mainDir, "res")
                .listFiles { dir -> dir.name.startsWith("layout") }
                .orEmpty()
                .flatMap { dir -> dir.listFiles { f -> f.name.startsWith("activity_") }.orEmpty().map { dir.name to it } }
                .flatMap { (dirName, layout) -> scrollContainersIn(layout.readText()).map { "$dirName/${layout.name}" to it } }
                .filterNot { (_, container) -> leavesRoomForThePill(container) }
                .map { (where, _) -> where }
        assertTrue("scrolling screens that let the streaming pill cover their end: $crowded", crowded.isEmpty())
    }

    private fun scrollContainersIn(xml: String): List<String> =
        Regex("""<(?:androidx\.core\.widget\.NestedScrollView|ScrollView|androidx\.recyclerview\.widget\.RecyclerView)\b[^>]*>""")
            .findAll(xml.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), ""))
            .map { it.value }
            .toList()

    private fun leavesRoomForThePill(container: String): Boolean {
        val paddsItsEnd = container.contains("android:paddingBottom=\"@dimen/low_power_chip_scroll_clearance\"")
        val drawsUnderThePill = container.contains("android:clipToPadding=\"false\"")
        return paddsItsEnd && drawsUnderThePill
    }

    // Every screen a Direct pad can play behind carries the tile, the input overlays included:
    // their touch controls stop in a tile, the Direct pad does not.
    @Test
    fun `every screen that hosts gamepad streaming may shrink to the tile`() {
        val cannotFloat =
            manifestActivityTags()
                .filter { (name, _) -> streams(name) }
                .filterNot { (_, tag) -> declaresPictureInPicture(tag) }
                .map { (name, _) -> name }
        assertTrue("screens Android may not shrink to the tile: $cannotFloat", cannotFloat.isEmpty())
    }

    @Test
    fun `the input overlays may shrink to the tile like any other screen`() {
        val overlays = setOf(GAMEPAD_OVERLAY, TOUCHPAD_OVERLAY, MOUSE_OVERLAY, PLAY_SURFACE)
        val tags = manifestActivityTags().toMap()

        for (overlay in overlays) {
            assertTrue("$overlay may not float", declaresPictureInPicture(checkNotNull(tags[overlay])))
        }
    }

    // Android would shrink the whole fallback screen, with no tile to show in its place.
    @Test
    fun `the native fallback never floats`() {
        val tags = manifestActivityTags().toMap()

        assertFalse(declaresPictureInPicture(checkNotNull(tags[NATIVE_FALLBACK])))
    }

    private fun streams(activityName: String): Boolean =
        activityName == MAIN_ACTIVITY || hostsGamepad(Class.forName(activityName, false, javaClass.classLoader))

    private fun declaresPictureInPicture(activityTag: String): Boolean = activityTag.contains("android:supportsPictureInPicture=\"true\"")

    // MainActivity renders the live microphone indicator in Compose chrome (DishSessionBar inside
    // composeMainShell) and suppresses the legacy floating XML mic chip, so activity_main.xml omits
    // the dead overlay_mic_chip include while still carrying the low-power chip and stream tile.
    private fun hasOverlayIncludes(file: File): Boolean {
        val xml = file.readText()
        val hasMicIndicator =
            if (file.name == "activity_main.xml") {
                xml.contains("composeMainShell")
            } else {
                xml.contains("@layout/overlay_mic_chip")
            }
        return xml.contains("@layout/overlay_low_power_chip") &&
            hasMicIndicator &&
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
