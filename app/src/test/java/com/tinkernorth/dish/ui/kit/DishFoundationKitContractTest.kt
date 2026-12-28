// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.ui.geometry.Rect
import com.tinkernorth.dish.ui.theme.DishDarkColors
import com.tinkernorth.dish.ui.theme.DishLightColors
import com.tinkernorth.dish.ui.theme.DishShadows
import com.tinkernorth.dish.ui.theme.dishFloatingShadow
import com.tinkernorth.dish.ui.theme.dishOverlayShadow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DishFoundationKitContractTest {
    private val mainDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main"), File(it, "app/src/main")) }
            .first { File(it, "AndroidManifest.xml").exists() }

    private val kitDir = File(mainDir, "java/com/tinkernorth/dish/ui/kit")

    @Test
    fun `stable collection wrappers delegate cleanly and preserve equality`() =
        runTest {
            val list = dishListOf("a", "b")
            assertEquals(2, list.size)
            assertEquals("a", list[0])
            assertEquals(list, listOf("a", "b").toDishList())
            assertTrue(emptyDishList<String>().isEmpty())

            val map = dishMapOf("k" to 42)
            assertEquals(42, map["k"])
            assertEquals(map, mapOf("k" to 42).toDishMap())
            assertTrue(emptyDishMap<String, Int>().isEmpty())

            val opts = dishSegmentOptionsOf(DishSegmentOption(1, "One"), DishSegmentOption(2, "Two"))
            assertEquals(2, opts.size)
            assertEquals(opts, listOf(DishSegmentOption(1, "One"), DishSegmentOption(2, "Two")).toDishSegmentOptions())
            assertEquals(opts, opts.toDishSegmentOptions())

            val hinge = DishHingeBounds(listOf(Rect(0f, 0f, 10f, 100f)))
            assertEquals(1, hinge.rects.size)
            assertTrue(EmptyDishHingeBounds.rects.isEmpty())

            val cbA = DishSuspendCallback(::doubleAsync)
            val cbB = DishSuspendCallback(::doubleAsync)
            assertEquals(cbA, cbB)
            assertEquals(14, cbA(7))
        }

    @Test
    fun `DishTone non-composable resolvers and shadow helpers resolve dark and light tokens`() {
        assertEquals(DishDarkColors.primary, DishTone.PRIMARY.foreground(DishDarkColors))
        assertEquals(DishLightColors.errorFill, DishTone.ERROR.fill(DishLightColors))
        assertEquals(DishDarkColors.surfaceDim, DishTone.MUTED.fill(DishDarkColors))
        assertEquals(DishShadows.floatingDark, dishFloatingShadow(DishDarkColors))
        assertEquals(DishShadows.floatingLight, dishFloatingShadow(DishLightColors))
        assertEquals(DishShadows.overlayDark, dishOverlayShadow(DishDarkColors))
        assertEquals(DishShadows.overlayLight, dishOverlayShadow(DishLightColors))
    }

    @Test
    fun `ui kit has zero PointerEventPass Initial and lean foundation hot-list components`() {
        val kitFiles = kitDir.listFiles().orEmpty().filter { it.extension == "kt" }
        assertTrue(kitFiles.size >= 15)
        for (file in kitFiles) {
            val code = stripKotlinCommentsAndStrings(file.readText())
            assertFalse("${file.name} must not use PointerEventPass.Initial", code.contains("PointerEventPass.Initial"))
        }

        for (name in LEAN_KIT_FILES) {
            val code = stripKotlinCommentsAndStrings(File(kitDir, name).readText())
            for (symbol in FORBIDDEN_M3_IN_LEAN_KIT) {
                val pattern = Regex("""(?<![A-Za-z0-9_.])$symbol\s*\(""")
                assertFalse("$name must not call $symbol(", pattern.containsMatchIn(code))
            }
        }
    }

    @Test
    fun `comment and string stripper ignores KDocs and literals while preserving code calls`() {
        val sample =
            """
            /** Replaces Material 3 Button( and OutlinedCard( without PointerEventPass.Initial. */
            // Also ignores Surface( and LinearProgressIndicator( in line comments.
            val note = "Card( and ElevatedCard("
            val raw = ${"\"\"\""}LargeTopAppBar( and FilledTonalIconButton(${"\"\"\""}
            fun realCall() { DishPrimaryButton(text = "Go", onClick = {}) }
            """.trimIndent()
        val stripped = stripKotlinCommentsAndStrings(sample)
        assertFalse(Regex("""(?<![A-Za-z0-9_.])Button\s*\(""").containsMatchIn(stripped))
        assertFalse(stripped.contains("OutlinedCard("))
        assertFalse(stripped.contains("PointerEventPass.Initial"))
        assertFalse(stripped.contains("Surface("))
        assertFalse(stripped.contains("Card("))
        assertFalse(stripped.contains("LargeTopAppBar("))
        assertTrue(stripped.contains("DishPrimaryButton("))
    }

    @Test
    fun `controller vector drawables use 24dp intrinsic bounds with 64x64 viewport`() {
        val drawables =
            listOf(
                "ic_ctrl_ds4.xml",
                "ic_ctrl_dualsense.xml",
                "ic_ctrl_xbox.xml",
                "ic_ctrl_xbox360.xml",
                "ic_ctrl_switchpro.xml",
            )
        for (name in drawables) {
            val xml = File(mainDir, "res/drawable/$name").readText()
            assertTrue("$name width should be 24dp", xml.contains("""android:width="24dp""""))
            assertTrue("$name height should be 24dp", xml.contains("""android:height="24dp""""))
            assertTrue("$name viewportWidth should remain 64", xml.contains("""android:viewportWidth="64""""))
            assertTrue("$name viewportHeight should remain 64", xml.contains("""android:viewportHeight="64""""))
        }
    }

    private suspend fun doubleAsync(value: Int): Int = value * 2
}

internal fun stripKotlinCommentsAndStrings(source: String): String = KotlinCommentAndStringStripper(source).strip()

private class KotlinCommentAndStringStripper(
    private val source: String,
) {
    private val out = StringBuilder(source.length)
    private var i = 0

    fun strip(): String {
        while (i < source.length) {
            step()
        }
        return out.toString()
    }

    private fun step() {
        when {
            startsWith("//") -> skipLineComment()
            startsWith("/*") -> skipBlockComment()
            startsWith("\"\"\"") -> skipRawString()
            source[i] == '"' -> skipQuoted('"')
            source[i] == '\'' -> skipQuoted('\'')
            else -> {
                out.append(source[i])
                i++
            }
        }
    }

    private fun skipLineComment() {
        i += 2
        while (i < source.length && source[i] != '\n') i++
    }

    private fun skipBlockComment() {
        var depth = 1
        i += 2
        while (i < source.length && depth > 0) {
            if (source[i] == '\n') out.append('\n')
            when {
                startsWith("/*") -> {
                    depth++
                    i += 2
                }
                startsWith("*/") -> {
                    depth--
                    i += 2
                }
                else -> i++
            }
        }
    }

    private fun skipRawString() {
        i += TRIPLE_QUOTE_LEN
        while (i < source.length && !startsWith("\"\"\"")) {
            if (source[i] == '\n') out.append('\n')
            i++
        }
        while (i < source.length && source[i] == '"') i++
        out.append("\"\"")
    }

    private fun skipQuoted(quote: Char) {
        i++
        while (i < source.length && source[i] != quote) {
            if (source[i] == '\\') {
                i += 2
            } else {
                if (source[i] == '\n') out.append('\n')
                i++
            }
        }
        i = minOf(source.length, i + 1)
        out.append(quote).append(quote)
    }

    private fun startsWith(prefix: String): Boolean = source.regionMatches(i, prefix, 0, prefix.length)
}

private const val TRIPLE_QUOTE_LEN = 3

private val LEAN_KIT_FILES =
    listOf(
        "DishFoundationPrimitives.kt",
        "DishFoundationModifiers.kt",
        "DishStatusMarks.kt",
        "DishPrimitives.kt",
        "DishButtons.kt",
        "DishCards.kt",
        "DishPlayCard.kt",
        "DishPlayTile.kt",
        "DishSegmentedChoice.kt",
        "DishSessionChrome.kt",
        "DishUpdateChip.kt",
        "DishFeedbackKit.kt",
        "DishTopAppBar.kt",
        "DishListDetailScaffold.kt",
        "DishPinCells.kt",
        "DishSlotMeter.kt",
    )

private val FORBIDDEN_M3_IN_LEAN_KIT =
    listOf(
        "Button",
        "OutlinedButton",
        "FilledTonalButton",
        "TextButton",
        "FilledTonalIconButton",
        "FlowRow",
        "MediumTopAppBar",
        "LargeTopAppBar",
        "TopAppBar",
        "SingleChoiceSegmentedButtonRow",
        "FilterChip",
        "RadioButton",
        "CircularProgressIndicator",
        "LinearProgressIndicator",
        "Surface",
        "OutlinedCard",
        "Card",
        "ElevatedCard",
    )
