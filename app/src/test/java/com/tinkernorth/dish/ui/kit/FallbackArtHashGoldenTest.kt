// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import com.tinkernorth.dish.ui.theme.DishFallbackPalette
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Mandatory cross-repo golden vector test pinning 64-bit unsigned ASCII-lowercase FNV-1a
 * fallback palette hashing across all 5 Dish clients and `dish-design` (Errata §1.3).
 */
class FallbackArtHashGoldenTest {
    private data class GoldenVector(
        val appId: String,
        val expectedHash: ULong,
        val expectedBucket: Int,
    )

    @Test
    fun `fnv1a64AppId and fallbackPaletteIndex match all 12 canonical golden vectors`() {
        val vectors =
            listOf(
                GoldenVector("", 0xCBF29CE484222325UL, 5),
                GoldenVector("gog:1207658924", 0x2A6EE0DF6C7A2C00UL, 0),
                GoldenVector("steam:1245620", 0xDA4A749B03C56EC1UL, 1),
                GoldenVector("STEAM:1245620", 0xDA4A749B03C56EC1UL, 1),
                GoldenVector("ubisoft:5059", 0xC0DB1C8A839462B2UL, 2),
                GoldenVector("desktop", 0xE177654E8AEB6B13UL, 3),
                GoldenVector("steam:367520", 0x3616057905AEDAE4UL, 4),
                GoldenVector("steam:1145360", 0xF17B41CA03D5C1A5UL, 5),
                GoldenVector("playnite:00000000-0000-0000-0000-000000000001", 0x96826A60CBF7B43EUL, 6),
                GoldenVector("steam:1091500", 0xCC2076BA6F0BF68FUL, 7),
                GoldenVector("app:Über-Spiel", 0xE53344991DC47318UL, 0),
                GoldenVector("app:日本語ゲーム", 0x526490D0A52B1D5FUL, 7),
            )

        assertEquals(8, DishFallbackPalette.stops.size)
        for (v in vectors) {
            assertEquals("FNV-1a 64-bit hash mismatch for '${v.appId}'", v.expectedHash, fnv1a64AppId(v.appId))
            assertEquals("Palette bucket mismatch for '${v.appId}'", v.expectedBucket, fallbackPaletteIndex(v.appId))
        }
    }

    @Test
    fun `fallbackMonogramFor matches all canonical cross-fleet golden vectors`() {
        val vectors =
            listOf(
                "The Witcher 3" to "W3",
                "Half-Life 2" to "H2",
                "A Plague Tale" to "PT",
                "Cyberpunk" to "CY",
                "Hades" to "HA",
                "Portal" to "PO",
                "The Matrix" to "MA",
                "X" to "X",
                "   " to "?",
            )
        for ((title, expected) in vectors) {
            assertEquals("Monogram mismatch for '$title'", expected, fallbackMonogramFor(title))
        }
    }
}
