// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.res

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Resource invariants the CONTRIBUTING states as rules. They are tests rather than review notes
 * because a layout is the one place a magic number can land without a compiler or a linter
 * objecting.
 */
class LayoutResourceRulesTest {
    private val resRoots =
        File("src")
            .listFiles()
            .orEmpty()
            .map { File(it, "res") }

    @Test
    fun `the flavor and shared resource directories are in the sweep`() {
        val swept = resRoots.filter { it.isDirectory }.map { it.invariantSeparatorsPath }.toSet()

        assertTrue("res directories swept: $swept", swept.containsAll(SWEPT_RES_DIRS))
    }

    private fun layouts(): List<File> =
        resRoots
            .filter { it.isDirectory }
            .flatMap { root -> root.listFiles().orEmpty().filter { it.name.startsWith("layout") } }
            .flatMap { it.listFiles().orEmpty().toList() }
            .filter { it.extension == "xml" }

    // Every values folder, not just dimens.xml: elevations.xml declares dimens too.
    private fun declaredDimens(): Set<String> =
        resRoots
            .filter { it.isDirectory }
            .flatMap { root -> root.listFiles().orEmpty().filter { it.name.startsWith("values") } }
            .flatMap { it.listFiles().orEmpty().filter { f -> f.extension == "xml" } }
            .flatMap { DIMEN_DECL.findAll(it.readText()).map { m -> m.groupValues[1] }.toList() }
            .toSet()

    @Test
    fun `the layouts are found, so an empty sweep cannot pass by accident`() {
        assertTrue("no layout files were read", layouts().size > 20)
        assertTrue("no dimens were read", declaredDimens().size > 20)
    }

    @Test
    fun `the raw size rule catches every unit and sign a literal can take`() {
        for (literal in RAW_LITERALS) {
            assertEquals(literal, listOf("=\"$literal\""), rawSizes("android:layout_width=\"$literal\""))
        }
    }

    @Test
    fun `the raw size rule lets 0dp and a named dimen through`() {
        assertEquals(emptyList<String>(), rawSizes("""android:layout_width="0dp" android:padding="@dimen/space_2""""))
    }

    @Test
    fun `no layout carries a raw size, because every dimension is a named dimen`() {
        val offenders =
            layouts().flatMap { file ->
                rawSizes(file.readText()).map { "${file.name}: $it" }
            }
        assertEquals("a size in a layout must be a @dimen, not a literal", emptyList<String>(), offenders)
    }

    @Test
    fun `every dimen a layout references is declared`() {
        val declared = declaredDimens()
        val missing =
            layouts().flatMap { file ->
                DIMEN_REF
                    .findAll(file.readText())
                    .map { it.groupValues[1] }
                    .filterNot { it in declared }
                    .map { "${file.name}: @dimen/$it" }
            }
        assertEquals(emptyList<String>(), missing.distinct())
    }

    private fun nonVectorDrawables(): List<File> =
        resRoots
            .filter { it.isDirectory }
            .flatMap { root -> root.listFiles().orEmpty().filter { it.name.startsWith("drawable") } }
            .flatMap { it.listFiles().orEmpty().toList() }
            .filter {
                it.extension == "xml" &&
                    !it.readText().trimStart().startsWith("<vector") &&
                    !XML_VECTOR_TAG.containsMatchIn(it.readText())
            }

    @Test
    fun `the raw hex colour rule catches short, 6-digit, and 8-digit hex literals while letting colour tokens through`() {
        for (hex in RAW_HEX_LITERALS) {
            assertEquals(hex, listOf("=\"$hex\""), rawHexColours("android:color=\"$hex\""))
        }
        assertEquals(emptyList<String>(), rawHexColours("""android:color="@color/colorSurface" android:tint="?attr/colorPrimary""""))
    }

    @Test
    fun `no layout or non-vector drawable carries a raw hex colour, because every colour is a named token`() {
        val checked = layouts() + nonVectorDrawables()
        assertTrue("expected non-vector drawables in sweep", nonVectorDrawables().isNotEmpty())
        val offenders =
            checked.flatMap { file ->
                val dirName = file.parentFile?.name.orEmpty()
                rawHexColours(file.readText()).map { "$dirName/${file.name}: $it" }
            }
        assertEquals(
            "a colour in a layout or drawable must be a @color or ?attr token, not a raw hex literal",
            emptyList<String>(),
            offenders,
        )
    }

    private fun rawSizes(xml: String): List<String> =
        RAW_SIZE
            .findAll(xml)
            .map { it.value }
            .toList()

    private fun rawHexColours(xml: String): List<String> =
        RAW_HEX_COLOUR
            .findAll(XML_COMMENT.replace(xml, ""))
            .map { it.value }
            .toList()

    private companion object {
        val SWEPT_RES_DIRS = setOf("src/main/res", "src/github/res", "src/play/res", "src/donate/res")

        val RAW_LITERALS = listOf("16dp", "-4dp", "0.5dp", ".5dp", "3dip", "14sp", "12px", "1pt", "2mm", "1in", "0px", "0sp")
        val RAW_HEX_LITERALS = listOf("#FFF", "#0000", "#123456", "#80FFFFFF")

        // 0dp is how a constrained or weighted child asks its parent for the size, not a magic
        // number, so it is the one literal allowed.
        val RAW_SIZE = Regex("""="(?!0dp")-?(?:\d+(?:\.\d+)?|\.\d+)(?:dp|dip|sp|px|pt|mm|in)"""")
        val RAW_HEX_COLOUR = Regex("""="#[0-9a-fA-F]{3,8}"""")
        val XML_COMMENT = Regex("""<!--[\s\S]*?-->""")
        val XML_VECTOR_TAG = Regex("""<vector\b""")
        val DIMEN_REF = Regex("""@dimen/([a-zA-Z0-9_]+)""")
        val DIMEN_DECL = Regex("""<dimen name="([a-zA-Z0-9_]+)"""")
    }
}
