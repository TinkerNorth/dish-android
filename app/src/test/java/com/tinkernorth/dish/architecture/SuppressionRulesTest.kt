// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Enforces CONTRIBUTING.md's "warnings are fixed, never silenced" rule against the legacy ledger in
 * `app/src/test/PARITY.md` (Section 3). Any new suppression anywhere in the tree fails, and removing
 * a legacy suppression requires removing its ledger entry and PARITY.md row in the same change.
 */
class SuppressionRulesTest {
    private val layout = discoverRepoLayout()

    @Test
    fun `repo suppressions match the PARITY ledger exactly with no new or stale entries`() {
        val found = collectRepoSuppressions()
        assertEquals(
            "Suppressions must match the PARITY.md Section 3 legacy ledger 1:1 (fix warnings instead of silencing them).",
            LEGACY_SUPPRESSIONS,
            found,
        )
    }

    @Test
    fun `every file in the legacy suppression ledger is documented in PARITY section 3`() {
        val paritySection3 =
            layout.appDir
                .resolve("src/test/PARITY.md")
                .readText()
                .substringAfter("## 3. Suppressions")
                .substringBefore("## 4.")
        val undocumented =
            LEGACY_SUPPRESSIONS.keys.filterNot { path ->
                val basename = path.substringAfterLast('/')
                paritySection3.contains(basename)
            }
        assertEquals("Every legacy suppression file must have a row in PARITY.md Section 3", emptyList<String>(), undocumented)
    }

    @Test
    fun `no lint xml or lint or detekt baseline files exist`() {
        val forbidden =
            listOf(
                layout.repoDir.resolve("lint.xml"),
                layout.appDir.resolve("lint.xml"),
                layout.appDir.resolve("lint-baseline.xml"),
                layout.appDir.resolve("detekt-baseline.xml"),
                layout.repoDir.resolve("detekt-baseline.xml"),
            ).filter(File::exists).map(layout::relativePath)
        assertEquals(emptyList<String>(), forbidden)
    }

    @Test
    fun `kotlin scanner catches Suppress, SuppressLint, and noinspection comments while ignoring strings`() {
        val source =
            """
            val text = "@Suppress(\"DEPRECATION\") //noinspection Foo"
            @Suppress("DEPRECATION")
            @SuppressLint("NewApi")
            // noinspection UnusedSymbol
            fun legacy() = Unit
            """.trimIndent()
        assertEquals(listOf("@Suppress", "@SuppressLint", "noinspection"), scanKotlinSuppressions(source))
    }

    @Test
    fun `xml scanner catches tools ignore attributes while ignoring xml comments`() {
        val xml =
            """
            <!-- tools:ignore reason: documented -->
            <LinearLayout tools:ignore="UseCompoundDrawables" />
            """.trimIndent()
        assertEquals(listOf("tools:ignore"), scanXmlSuppressions(xml))
    }

    @Test
    fun `native and cmake scanners catch NOLINT and -Wno flags`() {
        assertEquals(listOf("NOLINT", "NOLINTNEXTLINE"), scanNativeSuppressions("// NOLINT\n// NOLINTNEXTLINE(foo)\n"))
        assertEquals(listOf("-Wno-unused-function"), scanCmakeSuppressions("target_compile_options(a PRIVATE -Wno-unused-function)"))
    }

    @Test
    fun `production Kotlin sources contain no quiet if-Unit result suppressions`() {
        val violations = mutableListOf<String>()
        for (file in layout.productionKotlinFiles()) {
            for (line in scanQuietUnitSuppressions(file.readText())) {
                violations.add("${layout.relativePath(file)}:$line")
            }
        }
        assertEquals(
            "Do not silence return-value or unused-parameter warnings with `if (x) Unit`; " +
                "make ignorable results explicit or handle the value.",
            emptyList<String>(),
            violations,
        )
    }

    @Test
    fun `quiet if-Unit scanner catches dummy suppressions while allowing if-else expressions and comments`() {
        val sample =
            """
            // if (commented) Unit
            val literal = "if (inString) Unit"
            fun check(ok: Boolean, flag: Boolean): Unit? {
                if (ok) Unit
                if (ok || flag) {
                    Unit
                }
                if (ok) Unit else Unit
                if (ok) { Unit } else { Unit }
                if (ok) Unit else flag.hashCode()
                return if (ok) Unit else null
            }
            """.trimIndent()
        assertEquals(listOf(4, 5, 8, 9), scanQuietUnitSuppressions(sample))
    }

    private fun collectRepoSuppressions(): Map<String, List<String>> {
        val results = sortedMapOf<String, List<String>>()
        val roots = layout.kotlinSourceDirs()
        for (dir in roots) {
            for (file in dir.walkTopDown().filter(File::isFile)) {
                val hits = scanFileForSuppressions(file)
                if (hits.isNotEmpty()) {
                    results[layout.relativePath(file)] = hits
                }
            }
        }
        assertTrue("expected to scan repo source dirs", roots.isNotEmpty())
        return results
    }

    private fun scanFileForSuppressions(file: File): List<String> =
        when {
            file.name == "CMakeLists.txt" -> scanCmakeSuppressions(file.readText())
            file.extension == "kt" -> scanKotlinSuppressions(file.readText())
            file.extension == "xml" -> scanXmlSuppressions(file.readText())
            file.extension == "cpp" || file.extension == "h" -> scanNativeSuppressions(file.readText())
            else -> emptyList()
        }
}

internal fun scanKotlinSuppressions(source: String): List<String> {
    val hits = mutableListOf<String>()
    val tokens = tokenizeKotlin(source)
    for (i in tokens.indices) {
        if (tokens[i].text == "@") {
            val next = nextSignificant(tokens, i + 1)
            val name = next?.let { tokens[it].text }
            if (name == "Suppress" || name == "SuppressLint") {
                hits.add("@$name")
            }
        }
    }
    hits.addAll(scanKotlinCommentNoInspections(source))
    return hits
}

private fun scanKotlinCommentNoInspections(source: String): List<String> = KotlinCommentScanner(source).findNoInspections()

private class KotlinCommentScanner(
    private val source: String,
) {
    private val hits = mutableListOf<String>()
    private var i = 0

    fun findNoInspections(): List<String> {
        while (i < source.length) {
            step()
        }
        return hits
    }

    private fun step() {
        when {
            startsWith("//") -> readLineComment()
            startsWith("/*") -> readBlockComment()
            startsWith("\"\"\"") -> skipRawString()
            source[i] == '"' -> skipQuoted('"')
            source[i] == '\'' -> skipQuoted('\'')
            else -> i++
        }
    }

    private fun readLineComment() {
        val start = i
        while (i < source.length && source[i] != '\n') i++
        if (NOINSPECTION_COMMENT.containsMatchIn(source.substring(start, i))) {
            hits.add("noinspection")
        }
    }

    private fun readBlockComment() {
        val start = i
        var depth = 1
        i += 2
        while (i < source.length && depth > 0) {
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
        if (NOINSPECTION_COMMENT.containsMatchIn(source.substring(start, i))) {
            hits.add("noinspection")
        }
    }

    private fun skipRawString() {
        i += TRIPLE_QUOTE_LEN
        while (i < source.length && !startsWith("\"\"\"")) i++
        while (i < source.length && source[i] == '"') i++
    }

    private fun skipQuoted(quote: Char) {
        i++
        while (i < source.length && source[i] != quote) {
            i += if (source[i] == '\\') 2 else 1
        }
        i = minOf(source.length, i + 1)
    }

    private fun startsWith(prefix: String): Boolean = source.regionMatches(i, prefix, 0, prefix.length)
}

internal fun scanXmlSuppressions(xml: String): List<String> {
    val hits = mutableListOf<String>()
    val withoutComments = XML_COMMENT.replace(xml, "")
    XML_TOOLS_IGNORE.findAll(withoutComments).forEach { hits.add("tools:ignore") }
    XML_COMMENT.findAll(xml).forEach { match ->
        if (XML_NOINSPECTION.containsMatchIn(match.value)) {
            hits.add("noinspection")
        }
    }
    return hits
}

internal fun scanNativeSuppressions(source: String): List<String> = NOLINT_PATTERN.findAll(source).map { it.value }.toList()

internal fun scanCmakeSuppressions(source: String): List<String> = WNO_FLAG_PATTERN.findAll(source).map { it.value }.toList()

internal fun scanQuietUnitSuppressions(source: String): List<Int> {
    val tokens = tokenizeKotlin(source)
    val closeForOpen = mutableMapOf<Int, Int>()
    val stack = ArrayDeque<Int>()
    for (i in tokens.indices) {
        when (tokens[i].kind) {
            TokKind.LPAREN -> stack.addLast(i)
            TokKind.RPAREN -> if (stack.isNotEmpty()) closeForOpen[stack.removeLast()] = i
            else -> Unit
        }
    }
    val hits = mutableListOf<Int>()
    for (i in tokens.indices) {
        val isQuietIf = tokens[i].kind == TokKind.WORD && tokens[i].text == "if"
        val bodyEnd = if (isQuietIf) quietUnitBodyEnd(tokens, i, closeForOpen) else null
        if (bodyEnd != null) hits.add(tokens[i].line)
    }
    return hits
}

private fun quietUnitBodyEnd(
    tokens: List<Tok>,
    ifIndex: Int,
    closeForOpen: Map<Int, Int>,
): Int? {
    val openParen = nextSignificant(tokens, ifIndex + 1)?.takeIf { tokens[it].kind == TokKind.LPAREN }
    val closeParen = openParen?.let(closeForOpen::get)
    val bodyEnd = closeParen?.let { nextSignificant(tokens, it + 1) }?.let { matchEmptyUnitBody(tokens, it) }
    val after = bodyEnd?.let { nextSignificant(tokens, it + 1) }
    return when {
        bodyEnd == null -> null
        after == null -> bodyEnd
        tokens[after].kind == TokKind.DOT -> null
        tokens[after].text != "else" -> bodyEnd
        else -> matchEmptyElseUnitEnd(tokens, after)
    }
}

private fun matchEmptyElseUnitEnd(
    tokens: List<Tok>,
    elseIndex: Int,
): Int? {
    val elseEnd = nextSignificant(tokens, elseIndex + 1)?.let { matchEmptyUnitBody(tokens, it) }
    val afterElse = elseEnd?.let { nextSignificant(tokens, it + 1) }
    val continuesExpr = afterElse != null && tokens[afterElse].kind == TokKind.DOT
    return if (continuesExpr) null else elseEnd
}

private fun matchEmptyUnitBody(
    tokens: List<Tok>,
    start: Int,
): Int? =
    when {
        tokens[start].kind == TokKind.WORD && tokens[start].text == "Unit" -> start
        tokens[start].kind == TokKind.LBRACE -> {
            val inside = nextSignificant(tokens, start + 1)?.takeIf { tokens[it].kind == TokKind.WORD && tokens[it].text == "Unit" }
            inside?.let { nextSignificant(tokens, it + 1) }?.takeIf { tokens[it].kind == TokKind.RBRACE }
        }
        else -> null
    }

private val NOINSPECTION_COMMENT = Regex("""\bnoinspection\b""")
private val XML_COMMENT = Regex("""<!--[\s\S]*?-->""")
private val XML_TOOLS_IGNORE = Regex("""\btools:ignore\s*=""")
private val XML_NOINSPECTION = Regex("""\bnoinspection\b""")
private val NOLINT_PATTERN = Regex("""\bNOLINT(?:NEXTLINE|BEGIN|END)?\b""")
private val WNO_FLAG_PATTERN = Regex("""-Wno-[A-Za-z0-9_-]+""")
private const val TRIPLE_QUOTE_LEN = 3

// Mirrors app/src/test/PARITY.md Section 3. Shrink this map as legacy suppressions are fixed; never add to it.
private val LEGACY_SUPPRESSIONS: Map<String, List<String>> =
    sortedMapOf(
        "app/src/main/cpp/CMakeLists.txt" to listOf("-Wno-unused-function", "-Wno-unused-variable"),
        "app/src/main/java/com/tinkernorth/dish/core/jni/PhysicalSlotNative.kt" to listOf("@Suppress"),
        "app/src/main/java/com/tinkernorth/dish/core/jni/SlotReportNative.kt" to listOf("@Suppress"),
        "app/src/main/java/com/tinkernorth/dish/core/net/TofuTrustManager.kt" to listOf("@Suppress"),
        "app/src/main/java/com/tinkernorth/dish/core/net/moonlight/MoonlightCrypto.kt" to listOf("@Suppress"),
        "app/src/main/java/com/tinkernorth/dish/hotpath/input/InputDeviceVibrators.kt" to listOf("@Suppress"),
        "app/src/main/java/com/tinkernorth/dish/hotpath/input/MoonlightGamepadBridge.kt" to listOf("@Suppress"),
        "app/src/main/java/com/tinkernorth/dish/hotpath/input/RumbleRouter.kt" to listOf("@Suppress"),
        "app/src/main/java/com/tinkernorth/dish/source/bluetooth/AndroidSteamGatt.kt" to
            listOf("@Suppress", "@Suppress", "@Suppress", "@Suppress"),
        "app/src/main/java/com/tinkernorth/dish/source/connection/NsdServiceResolver.kt" to listOf("@Suppress", "@Suppress"),
        "app/src/main/java/com/tinkernorth/dish/source/system/WifiLinkSource.kt" to listOf("@Suppress"),
        "app/src/main/java/com/tinkernorth/dish/ui/common/ActivityExtensions.kt" to listOf("@Suppress"),
        "app/src/test/java/com/tinkernorth/dish/hotpath/input/LegacyVibratorApi.kt" to listOf("@Suppress", "@Suppress"),
    )
