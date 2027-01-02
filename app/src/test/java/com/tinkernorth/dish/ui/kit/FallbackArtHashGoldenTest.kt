// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import com.tinkernorth.dish.ui.theme.DishFallbackPalette
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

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

    // The list all five clients carry, in its own order.
    private val monograms =
        listOf(
            "The Witcher 3" to "W3",
            "Half-Life 2" to "H2",
            "A Plague Tale" to "PT",
            "Cyberpunk" to "CY",
            "Hades" to "HA",
            "Portal" to "PO",
            "The Matrix" to "MA",
            "X" to "X",
            "Cyberpunk 2077" to "C2",
            "The" to "TH",
            "An Untitled Game" to "UG",
            "An Elder Scrolls Legend" to "ES",
            "Hades II" to "HI",
            "Balatro" to "BA",
            "NieR:Automata" to "NI",
            "Fate/stay night" to "FN",
            "Half_Life" to "HA",
            "Red Dead Redemption 2" to "RD",
            "portal 2" to "P2",
            "the witcher" to "WI",
            "  Hades  " to "HA",
            "a b" to "B",
            "" to "?",
            "   " to "?",
            "Über" to "ÜB",
            "日本語" to "日本",
            "Final\u00A0Fantasy" to "FF",
            "日本\u3000語" to "日語",
            "Half\tLife" to "HL",
            "e\u0301clair" to "E\u0301C",
            "😀 Game" to "😀G",
            "ßeta" to "SS",
            "inside" to "IN",
            "über" to "ÜB",
        )

    @Serializable
    private data class MonogramContract(
        val decision: String,
        val vectors: List<MonogramVector>,
    )

    @Serializable
    private data class MonogramVector(
        val id: Int,
        val title: String,
        val monogram: String,
    )

    private val contractJson = Json { ignoreUnknownKeys = true }

    // Turkish upper-cases an i to an İ, and a PC's game keeps its monogram whatever the phone speaks.
    @Test
    fun `fallbackMonogramFor matches all 34 canonical cross-fleet golden vectors in every phone language`() {
        val resourceStream = checkNotNull(javaClass.classLoader?.getResourceAsStream("contracts/fallback-art-monogram.json"))
        val rawJson = resourceStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        val contract = contractJson.decodeFromString(MonogramContract.serializer(), rawJson)
        assertEquals("D-115", contract.decision)
        assertEquals(34, contract.vectors.size)
        assertEquals(monograms, contract.vectors.map { it.title to it.monogram })

        val phoneLanguage = Locale.getDefault()
        try {
            for (language in listOf(phoneLanguage, Locale.forLanguageTag("tr-TR"))) {
                Locale.setDefault(language)
                val wrong = contract.vectors.filterNot { vec -> fallbackMonogramFor(vec.title) == vec.monogram }
                assertEquals("in $language", emptyList<String>(), wrong.map { vec -> "#${vec.id} ${vec.title}: ${vec.monogram}" })
            }
        } finally {
            Locale.setDefault(phoneLanguage)
        }
        assertNotNull(contract)
    }

    @Test
    fun `fallbackMonogramFor splits on all 25 Unicode White_Space code points and not on non-whitespace separators`() {
        val unicodeWhiteSpace =
            (0x0009..0x000D).toList() +
                listOf(0x0020, 0x0085, 0x00A0, 0x1680) +
                (0x2000..0x200A).toList() +
                listOf(0x2028, 0x2029, 0x202F, 0x205F, 0x3000)
        assertEquals(25, unicodeWhiteSpace.size)
        for (cp in unicodeWhiteSpace) {
            val sep = cp.toChar()
            assertEquals(
                "U+%04X must separate words".format(cp),
                "AB",
                fallbackMonogramFor("Alpha${sep}Beta"),
            )
        }

        val notWhiteSpace = listOf(0x001C, 0x001D, 0x001E, 0x001F, 0x200B)
        for (cp in notWhiteSpace) {
            val ch = cp.toChar()
            assertEquals(
                "U+%04X must not separate words".format(cp),
                "AL",
                fallbackMonogramFor("Alpha${ch}Beta"),
            )
        }
    }

    @Test
    fun `wordsOf handles a 1 MB title with linear work`() {
        val smallWordCount = 32_768
        val largeWordCount = 524_288 // 1 MB when repeated as "a "
        val small = CountingCharSequence("a ".repeat(smallWordCount))
        val large = CountingCharSequence("a ".repeat(largeWordCount))

        assertEquals(smallWordCount, wordsOf(small).size)
        assertEquals(largeWordCount, wordsOf(large).size)
        assertEquals("AA", fallbackMonogramFor("a ".repeat(largeWordCount)))

        val scale = large.unitsOfWork.toDouble() / small.unitsOfWork.toDouble()
        assertTrue(
            "1 MB work must stay linear in length (got ${large.unitsOfWork} for ${large.length})",
            large.unitsOfWork <= large.length.toLong() * 10L,
        )
        assertTrue("16x input must scale linearly (got ${"%.2f".format(scale)}x)", scale <= 20.0)
    }

    private class CountingCharSequence(
        private val backing: String,
        private val start: Int = 0,
        private val end: Int = backing.length,
        private val work: LongArray = longArrayOf(0L),
    ) : CharSequence {
        val unitsOfWork: Long
            get() = work[0]

        override val length: Int
            get() = end - start

        override fun get(index: Int): Char {
            work[0] += 1L
            return backing[start + index]
        }

        override fun subSequence(
            startIndex: Int,
            endIndex: Int,
        ): CharSequence {
            work[0] += (endIndex - startIndex).toLong()
            return CountingCharSequence(backing, start + startIndex, start + endIndex, work)
        }

        override fun toString(): String {
            work[0] += length.toLong()
            return backing.substring(start, end)
        }
    }
}
