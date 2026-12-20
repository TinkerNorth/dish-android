// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.graphics.Path
import android.view.ViewGroup
import android.widget.TextView
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.diagnostics.BoundedTrailBuffer
import com.tinkernorth.dish.ui.diagnostics.setTextIfChanged
import com.tinkernorth.dish.ui.diagnostics.syncLinePrefix
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShadows
import com.tinkernorth.dish.ui.theme.DishShape
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract tests for D-82 Pillar 2 (true floating bottom chrome outside Scaffold bottomBar)
 * and Pillar 3 (scroll smoothness: sustained-performance gating, bounded trails, stable keys,
 * and in-place diagnostics updates).
 */
class D82ScrollAndChromeContractTest {
    private val mainDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main"), File(it, "app/src/main")) }
            .first { File(it, "AndroidManifest.xml").exists() }

    private val sourceRoot = File(mainDir, "java/com/tinkernorth/dish")

    @Test
    fun `homeTwoColumnRowKey derives stable unique keys from item IDs`() {
        val keyA =
            homeTwoColumnRowKey(
                index = 0,
                controllersEmpty = false,
                controllerId = "12",
                connectionsEmpty = false,
                connectionId = "pc:a",
            )
        val keyB =
            homeTwoColumnRowKey(
                index = 0,
                controllersEmpty = false,
                controllerId = "14",
                connectionsEmpty = false,
                connectionId = "pc:a",
            )
        val emptyKey =
            homeTwoColumnRowKey(
                index = 0,
                controllersEmpty = true,
                controllerId = null,
                connectionsEmpty = true,
                connectionId = null,
            )

        assertEquals("row:ctrl:12:conn:pc:a", keyA)
        assertNotEquals(keyA, keyB)
        assertEquals("row:empty_ctrl:empty_conn", emptyKey)
    }

    @Test
    fun `BoundedTrailBuffer caps trail size and drops micro-delta noise`() {
        val buffer = BoundedTrailBuffer(capacity = 4, minDeltaPx = 2.0f)
        buffer.append(10f, 10f)
        buffer.append(10.5f, 10.5f)
        assertEquals(1, buffer.size)

        buffer.append(20f, 10f)
        buffer.append(30f, 10f)
        buffer.append(40f, 10f)
        buffer.append(50f, 10f)
        assertEquals(4, buffer.size)

        val path = mockk<Path>(relaxed = true)
        buffer.populatePath(path)
        verify(exactly = 1) { path.rewind() }
        verify(exactly = 1) { path.moveTo(20f, 10f) }
        verify(exactly = 1) { path.lineTo(30f, 10f) }
        verify(exactly = 1) { path.lineTo(40f, 10f) }
        verify(exactly = 1) { path.lineTo(50f, 10f) }

        buffer.clear()
        assertEquals(0, buffer.size)
    }

    @Test
    fun `syncLinePrefix updates existing diagnostic TextViews in place without redundant writes`() {
        val tv0 = mockk<TextView>(relaxed = true) { every { text } returns "Link: Connected" }
        val tv1 = mockk<TextView>(relaxed = true) { every { text } returns "RTT: 4 ms" }
        val tv2 = mockk<TextView>(relaxed = true) { every { text } returns "Stale extra row" }
        val group =
            mockk<ViewGroup>(relaxed = true) {
                every { childCount } returns 3
                every { getChildAt(0) } returns tv0
                every { getChildAt(1) } returns tv1
                every { getChildAt(2) } returns tv2
            }

        group.syncLinePrefix(lines = listOf("Link: Connected", "RTT: 6 ms"), existingLineCount = 3, hasTrailing = false)

        verify(exactly = 1) { group.removeViews(2, 1) }
        verify(exactly = 0) { tv0.text = any() }
        verify(exactly = 1) { tv1.text = "RTT: 6 ms" }

        tv0.setTextIfChanged("Link: Connected")
        verify(exactly = 0) { tv0.text = any() }
    }

    @Test
    fun `floating chrome uses D-82 pill shape, elevation, and landscape max width tokens`() {
        assertEquals(RoundedCornerShape(24.dp), DishShape.floating)
        assertEquals(520.dp, DishLayout.floatingBarMaxWidth)
        assertEquals(6.dp, DishShadows.floatingDark.offsetY)
        assertEquals(6.dp, DishShadows.floatingLight.offsetY)
    }

    @Test
    fun `Direct chrome layout removes BoxWithConstraints and Scaffold while keeping FloatingDockOverlay and compositionLocalOf`() {
        val chrome = File(sourceRoot, "ui/screens/DishNavChrome.kt").readText()
        val adaptive = File(sourceRoot, "ui/kit/DishAdaptiveLayout.kt").readText()
        val dock = File(sourceRoot, "ui/screens/DishFloatingDock.kt").readText()
        assertTrue(chrome.contains("FloatingDockOverlay("))
        assertFalse(chrome.contains("BoxWithConstraints("))
        val configureBindings = File(sourceRoot, "ui/main/ConfigureBindingsActivity.kt").readText()
        val bindingEditor = File(sourceRoot, "ui/screens/BindingEditorScreen.kt").readText()
        assertFalse(chrome.contains("Scaffold("))
        assertFalse(chrome.contains("bottomBar = { ChromeBottomDock"))
        assertTrue(chrome.contains("remember(updateChip, metrics.isCompactHeight, onOpenUpdate, onDismissUpdate)"))
        assertEquals(0, Regex("""\.background\(DishTheme\.colors\.background\)""").findAll(chrome).count())
        assertEquals(0, Regex("""\.background\(DishTheme\.colors\.background\)""").findAll(configureBindings).count())
        assertEquals(0, Regex("""\.background\(DishTheme\.colors\.background\)""").findAll(bindingEditor).count())
        assertTrue(adaptive.contains("compositionLocalOf"))
        assertFalse(adaptive.contains("staticCompositionLocalOf"))
        assertTrue(dock.contains("remember(backgroundColor)"))
    }

    @Test
    fun `Settings and Home LazyColumns emit fine-grained contentTypes and slice card state cleanly`() {
        val settings = File(sourceRoot, "ui/screens/SettingsScreen.kt").readText()
        val settingsSections = File(sourceRoot, "ui/screens/SettingsSections.kt").readText()
        val homeTwoCol = File(sourceRoot, "ui/screens/HomeTwoColumnLayout.kt").readText()
        val pairing = File(sourceRoot, "ui/screens/PairingSheet.kt").readText()
        val licenses = File(sourceRoot, "ui/settings/LicensesActivity.kt").readText()

        assertTrue(settingsSections.contains("contentType = \"settings_action_card\""))
        assertTrue(settingsSections.contains("contentType = \"settings_kv_card\""))
        assertTrue(settingsSections.contains("contentType = \"settings_notifications_card\""))
        assertTrue(settingsSections.contains("contentType = \"settings_single_switch_card\""))
        assertTrue(settings.contains("contentType = \"settings_device_card\""))
        assertTrue(settings.contains("contentType = \"settings_chip_card\""))
        assertTrue(settings.contains("contentType = \"settings_forwarded_card\""))
        assertTrue(settings.contains("contentType = \"settings_filter_chips_card\""))
        assertTrue(settings.contains("contentType = \"settings_platform_card\""))
        assertTrue(settings.contains("contentType = \"settings_switch_card\""))
        assertFalse(settingsSections.contains("ui: SettingsScreenUi"))

        assertTrue(homeTwoCol.contains("\"\${left}_\$right\""))
        assertFalse(pairing.contains("IntrinsicSize.Min"))
        assertTrue(licenses.contains("@IoDispatcher"))
        assertTrue(licenses.contains("withContext(io)"))
    }

    @Test
    fun `sustainedPerformanceMode is gated strictly to full-screen play surfaces`() {
        val baseHost = File(sourceRoot, "ui/common/BaseGamepadHostActivity.kt").readText()
        val baseOverlay = File(sourceRoot, "ui/main/BaseInputOverlayActivity.kt").readText()
        val mainActivity = File(sourceRoot, "ui/main/MainActivity.kt").readText()

        assertTrue(baseHost.contains("open val useSustainedPerformance: Boolean get() = false"))
        assertTrue(baseOverlay.contains("override val useSustainedPerformance: Boolean get() = true"))
        assertFalse(mainActivity.contains("useSustainedPerformance"))
        assertFalse(mainActivity.contains("setSustainedPerformanceMode"))
    }

    @Test
    fun `empty idle floating dock collapses to zero height without reserving phantom clearance or scrim`() {
        val dock = File(sourceRoot, "ui/screens/DishFloatingDock.kt").readText()
        assertTrue(dock.contains("FloatingDockPaddingLayout("))
        assertTrue(dock.contains("if (visible.isEmpty())"))
        assertTrue(dock.contains("layout(0, 0) {}"))
    }

    @Test
    fun `Settings eyebrows declare section_header contentType and DishCards matches Android updateReady and secondary emphasis`() {
        val settings = File(sourceRoot, "ui/screens/SettingsScreen.kt").readText()
        val cards = File(sourceRoot, "ui/kit/DishCards.kt").readText()
        val headerMatches = Regex("""contentType = "section_header"""").findAll(settings).count()
        assertEquals(9, headerMatches)
        assertFalse(cards.contains("DishCapabilityChip(\n                label = status.updateReadyLabel"))
        assertTrue(cards.contains("color = DishTheme.colors.muted"))
        assertFalse(cards.contains("outlined = true"))
    }
}
