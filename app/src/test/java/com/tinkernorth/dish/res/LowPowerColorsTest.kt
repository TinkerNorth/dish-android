// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.res

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/**
 * The dim's two colours, read from the resources the app ships, by day and by night. On an OLED
 * panel a black pixel is switched off, and the pixels that are lit wear by how bright they are
 * and by their colour: blue the fastest.
 */
class LowPowerColorsTest {
    private val values = File("src/main/res/values")
    private val night = File("src/main/res/values-night")

    @Test
    fun `the dim is black by day, so every pixel around its words is off`() {
        assertEquals(BLACK, resolved(BACKGROUND, Theme.DAY))
    }

    @Test
    fun `the dim is black by night, so every pixel around its words is off`() {
        assertEquals(BLACK, resolved(BACKGROUND, Theme.NIGHT))
    }

    @Test
    fun `the dim's words are opaque, so the contrast counted is the contrast shown`() {
        for (theme in Theme.entries) {
            val alpha = channel(resolved(TEXT, theme), ALPHA_SHIFT)

            assertEquals("alpha in $theme", OPAQUE, alpha)
        }
    }

    @Test
    fun `the dim's words light no more blue than red or green, since a blue pixel wears fastest`() {
        for (theme in Theme.entries) {
            val text = resolved(TEXT, theme)
            val blue = channel(text, BLUE_SHIFT)
            val isNoBluerThanRed = blue <= channel(text, RED_SHIFT)
            val isNoBluerThanGreen = blue <= channel(text, GREEN_SHIFT)

            assertTrue("red in $theme", isNoBluerThanRed)
            assertTrue("green in $theme", isNoBluerThanGreen)
        }
    }

    @Test
    fun `the dim's words read on its black at the contrast body text needs`() {
        for (theme in Theme.entries) {
            val ratio = contrastRatio(resolved(TEXT, theme), resolved(BACKGROUND, theme))

            assertTrue("contrast $ratio in $theme", ratio >= BODY_TEXT_CONTRAST)
        }
    }

    @Test
    fun `a colour named by another resolves through it to its value`() {
        val colours = mapOf("role" to "@color/primitive", "primitive" to "#FF8F8A80")

        assertEquals(0xFF8F8A80.toInt(), resolve("role", colours))
    }

    @Test
    fun `a colour written without alpha is opaque`() {
        assertEquals(0xFF8F8A80.toInt(), resolve("plain", mapOf("plain" to "#8F8A80")))
    }

    private enum class Theme { DAY, NIGHT }

    private fun resolved(
        name: String,
        theme: Theme,
    ): Int = resolve(name, coloursFor(theme))

    // Night names only what it changes; the rest falls back to the day's values, as Android's does.
    private fun coloursFor(theme: Theme): Map<String, String> {
        val day = coloursIn(values)
        val nightOnly = if (theme == Theme.NIGHT) coloursIn(night) else emptyMap()
        return day + nightOnly
    }

    private fun coloursIn(folder: File): Map<String, String> =
        folder
            .listFiles { file -> file.extension == "xml" }
            .orEmpty()
            .flatMap { COLOUR.findAll(it.readText()).toList() }
            .associate { it.groupValues[1] to it.groupValues[2].trim() }

    private fun resolve(
        name: String,
        colours: Map<String, String>,
    ): Int {
        val value = checkNotNull(colours[name]) { "no colour named $name" }
        val named = value.removePrefix(REFERENCE)
        val isAReference = named != value
        return if (isAReference) resolve(named, colours) else parse(value)
    }

    private fun parse(hex: String): Int {
        val digits = hex.removePrefix("#")
        val withAlpha = if (digits.length == RGB_DIGITS) "FF$digits" else digits
        return withAlpha.toLong(HEX).toInt()
    }

    private fun channel(
        colour: Int,
        shift: Int,
    ): Int = (colour shr shift) and CHANNEL_MASK

    private fun contrastRatio(
        foreground: Int,
        background: Int,
    ): Double {
        val lighter = maxOf(luminance(foreground), luminance(background))
        val darker = minOf(luminance(foreground), luminance(background))
        return (lighter + FLARE) / (darker + FLARE)
    }

    // WCAG 2.1's relative luminance.
    private fun luminance(colour: Int): Double {
        val red = linear(channel(colour, RED_SHIFT))
        val green = linear(channel(colour, GREEN_SHIFT))
        val blue = linear(channel(colour, BLUE_SHIFT))
        return RED_WEIGHT * red + GREEN_WEIGHT * green + BLUE_WEIGHT * blue
    }

    private fun linear(channel: Int): Double {
        val encoded = channel / CHANNEL_MAX
        val isInTheLinearToe = encoded <= SRGB_TOE
        return if (isInTheLinearToe) encoded / SRGB_TOE_SLOPE else ((encoded + SRGB_OFFSET) / (1 + SRGB_OFFSET)).pow(SRGB_GAMMA)
    }

    private companion object {
        const val BACKGROUND = "colorLowPowerBackground"
        const val TEXT = "colorLowPowerText"
        const val BLACK = 0xFF000000.toInt()
        const val OPAQUE = 0xFF
        const val REFERENCE = "@color/"
        const val RGB_DIGITS = 6
        const val HEX = 16
        const val CHANNEL_MASK = 0xFF
        const val CHANNEL_MAX = 255.0
        const val ALPHA_SHIFT = 24
        const val RED_SHIFT = 16
        const val GREEN_SHIFT = 8
        const val BLUE_SHIFT = 0
        const val BODY_TEXT_CONTRAST = 4.5
        const val FLARE = 0.05
        const val RED_WEIGHT = 0.2126
        const val GREEN_WEIGHT = 0.7152
        const val BLUE_WEIGHT = 0.0722
        const val SRGB_TOE = 0.04045
        const val SRGB_TOE_SLOPE = 12.92
        const val SRGB_OFFSET = 0.055
        const val SRGB_GAMMA = 2.4
        val COLOUR = Regex("""<color name="([^"]+)">([^<]+)</color>""")
    }
}
