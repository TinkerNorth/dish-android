// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Enforces CONTRIBUTING.md's "No singletons" rule:
 * - No functions on `companion object`s (lift them to top-level functions beside the class).
 * - No mutable `var` on `companion object`s (except the documented `DishApplication.nativeLoadFailed`).
 * - No named `object` holding direct functions or mutable state unless it is a `data object`, a
 *   sealed-hierarchy payloadless subtype, a Hilt `@Module`, a `@JvmStatic`/`external fun` native
 *   bridge, or one of the two documented process-wide holders (`HotPathBenchController`, `AppSingletons`).
 */
class SingletonRulesTest {
    private val layout = discoverRepoLayout()

    @Test
    fun `no singleton functions or mutable state on objects or companion objects`() {
        val files = layout.allKotlinFiles()
        assertTrue("expected to scan repo kotlin files", files.size > MIN_SCANNED_FILES)
        val findings = files.flatMap(::findingsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `rule N5 prohibits Singleton annotations in ui production packages`() {
        val uiFiles =
            layout
                .productionKotlinFiles()
                .filter { file -> layout.relativePath(file).contains("/dish/ui/") }
        assertTrue("expected to scan ui kotlin files", uiFiles.size > MIN_UI_SCANNED_FILES)
        val findings = uiFiles.flatMap(::uiSingletonFindingsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `rule N5 catches Singleton annotation in ui while allowing HiltViewModel`() {
        val bad =
            """
            package com.tinkernorth.dish.ui.screens
            import javax.inject.Singleton
            @Singleton
            class BadCoordinator
            """.trimIndent()
        assertEquals(1, scanUiSingletonAnnotations("app/src/main/java/com/tinkernorth/dish/ui/screens/Bad.kt", bad).size)
        val good =
            """
            package com.tinkernorth.dish.ui.screens
            @HiltViewModel
            class GoodViewModel
            """.trimIndent()
        assertEquals(emptyList<String>(), scanUiSingletonAnnotations("app/src/main/java/com/tinkernorth/dish/ui/screens/Good.kt", good))
    }

    @Test
    fun `companion object function is caught`() {
        val source =
            """
            class Foo {
                companion object {
                    const val ID = 1
                    fun parse(raw: String): Foo = Foo()
                }
            }
            """.trimIndent()
        assertEquals(listOf(SingletonViolationKind.COMPANION_FUNCTION), scanSingletons("Foo.kt", source).map(SingletonFinding::kind))
    }

    @Test
    fun `companion object mutable var is caught`() {
        val source =
            """
            class Foo {
                companion object {
                    var count = 0
                }
            }
            """.trimIndent()
        assertEquals(listOf(SingletonViolationKind.COMPANION_MUTABLE_VAR), scanSingletons("Foo.kt", source).map(SingletonFinding::kind))
    }

    @Test
    fun `named singleton object with function or var is caught`() {
        val source =
            """
            object Helper {
                var state = 0
                fun work(): Int = state
            }
            """.trimIndent()
        assertEquals(
            listOf(SingletonViolationKind.OBJECT_MUTABLE_VAR, SingletonViolationKind.OBJECT_FUNCTION),
            scanSingletons("Helper.kt", source).map(SingletonFinding::kind),
        )
    }

    @Test
    fun `constants namespace, nested interface, data object, Hilt module, and JNI bridge are allowed`() {
        val source =
            """
            object Constants {
                const val MAX = 10
                fun interface Emit {
                    fun emit(value: Int)
                }
            }

            data object Idle : State() {
                fun label(): String = "idle"
            }

            @Module
            object AppModule {
                fun provideThing(): Int = 1
            }

            object NativeBridge {
                @JvmStatic
                fun onEvent(v: Int) = Unit
            }

            object NativeLib {
                external fun open(): Int
            }
            """.trimIndent()
        assertEquals(emptyList<SingletonFinding>(), scanSingletons("Allowed.kt", source))
    }

    private fun findingsInFile(file: File): List<String> {
        val path = layout.relativePath(file)
        return scanSingletons(path, file.readText()).map { finding ->
            "$path:${finding.line} [${finding.kind}] ${finding.context}"
        }
    }

    private fun uiSingletonFindingsInFile(file: File): List<String> = scanUiSingletonAnnotations(layout.relativePath(file), file.readText())

    private companion object {
        const val MIN_SCANNED_FILES = 100
        const val MIN_UI_SCANNED_FILES = 20
    }
}

internal enum class SingletonViolationKind {
    COMPANION_FUNCTION,
    COMPANION_MUTABLE_VAR,
    OBJECT_FUNCTION,
    OBJECT_MUTABLE_VAR,
}

internal data class SingletonFinding(
    val line: Int,
    val kind: SingletonViolationKind,
    val context: String,
)

internal fun scanSingletons(
    relativePath: String,
    source: String,
): List<SingletonFinding> {
    val tokens = tokenizeKotlin(source)
    val matchingClose = matchBraces(tokens)
    val findings = mutableListOf<SingletonFinding>()
    for (i in tokens.indices) {
        if (tokens[i].kind == TokKind.WORD && tokens[i].text == "object") {
            inspectObjectAt(relativePath, tokens, i, matchingClose, findings)
        }
    }
    return findings.sortedBy(SingletonFinding::line)
}

private fun inspectObjectAt(
    relativePath: String,
    tokens: List<Tok>,
    objectIdx: Int,
    matchingClose: Map<Int, Int>,
    out: MutableList<SingletonFinding>,
) {
    val prevWord = prevSignificant(tokens, objectIdx - 1)?.let { tokens[it].text }
    if (prevWord == "data") return

    val isCompanion = prevWord == "companion"
    val nextIdx = nextSignificant(tokens, objectIdx + 1) ?: return
    // Anonymous `object : Super` and `object { ... }` are enforced by CodeShapeRulesTest, not here.
    val isAnonymous = !isCompanion && (tokens[nextIdx].kind == TokKind.COLON || tokens[nextIdx].kind == TokKind.LBRACE)
    val openBraceIdx = if (isAnonymous) null else findObjectBodyBrace(tokens, objectIdx + 1)
    val closeBraceIdx = openBraceIdx?.let(matchingClose::get)
    if (openBraceIdx == null || closeBraceIdx == null) return

    val objectName = if (isCompanion) "companion object" else tokens[nextIdx].text
    if (isCompanion) {
        scanCompanionBody(relativePath, tokens, openBraceIdx, closeBraceIdx, matchingClose, out)
    } else if (!isExemptNamedObject(tokens, objectIdx, objectName, openBraceIdx, closeBraceIdx, matchingClose)) {
        scanNamedObjectBody(objectName, tokens, openBraceIdx, closeBraceIdx, matchingClose, out)
    }
}

private fun findObjectBodyBrace(
    tokens: List<Tok>,
    start: Int,
): Int? {
    var i = start
    while (i < tokens.size) {
        when (tokens[i].kind) {
            TokKind.LBRACE -> return i
            TokKind.SEMI -> return null
            TokKind.NEWLINE -> {
                val next = nextSignificant(tokens, i + 1)
                val continuesHeader =
                    next != null &&
                        (tokens[next].kind == TokKind.LBRACE || tokens[next].kind == TokKind.COLON || tokens[next].kind == TokKind.COMMA)
                if (!continuesHeader) return null
            }
            else -> Unit
        }
        i++
    }
    return null
}

private fun isExemptNamedObject(
    tokens: List<Tok>,
    objectIdx: Int,
    objectName: String,
    openBraceIdx: Int,
    closeBraceIdx: Int,
    matchingClose: Map<Int, Int>,
): Boolean {
    if (objectName in DOCUMENTED_PROCESS_HOLDERS || hasModuleAnnotationBefore(tokens, objectIdx)) return true
    if (hasDirectNativeEntryPoint(tokens, openBraceIdx, closeBraceIdx, matchingClose)) return true
    val hasSupertype = tokens.subList(objectIdx + 1, openBraceIdx).any { it.kind == TokKind.COLON }
    return hasSupertype && !hasDirectMutableOrNonOverrideMember(tokens, openBraceIdx, closeBraceIdx, matchingClose)
}

private fun hasModuleAnnotationBefore(
    tokens: List<Tok>,
    declIdx: Int,
): Boolean {
    var i = declIdx - 1
    var parenDepth = 0
    while (i >= 0) {
        val tok = tokens[i]
        when {
            tok.kind == TokKind.RPAREN -> parenDepth++
            tok.kind == TokKind.LPAREN -> parenDepth--
            parenDepth > 0 -> Unit
            tok.kind == TokKind.LBRACE || tok.kind == TokKind.RBRACE || tok.kind == TokKind.SEMI -> return false
            tok.kind == TokKind.WORD && tok.text == "Module" && isPrecededByAt(tokens, i) -> return true
            tok.kind == TokKind.WORD && tok.text in DECLARATION_STOP_WORDS -> return false
        }
        i--
    }
    return false
}

private fun isPrecededByAt(
    tokens: List<Tok>,
    wordIdx: Int,
): Boolean {
    val prev = prevSignificant(tokens, wordIdx - 1) ?: return false
    return tokens[prev].text == "@"
}

private fun hasDirectNativeEntryPoint(
    tokens: List<Tok>,
    openBraceIdx: Int,
    closeBraceIdx: Int,
    matchingClose: Map<Int, Int>,
): Boolean {
    var i = openBraceIdx + 1
    while (i < closeBraceIdx) {
        val tok = tokens[i]
        if (tok.kind == TokKind.LBRACE) {
            i = (matchingClose[i] ?: closeBraceIdx) + 1
            continue
        }
        if (tok.kind == TokKind.WORD && tok.text == "JvmStatic" && isPrecededByAt(tokens, i)) return true
        if (tok.kind == TokKind.WORD && tok.text == "external") {
            val next = nextSignificant(tokens, i + 1)
            if (next != null && tokens[next].text == "fun") return true
        }
        i++
    }
    return false
}

private fun hasDirectMutableOrNonOverrideMember(
    tokens: List<Tok>,
    openBraceIdx: Int,
    closeBraceIdx: Int,
    matchingClose: Map<Int, Int>,
): Boolean {
    var i = openBraceIdx + 1
    while (i < closeBraceIdx) {
        val tok = tokens[i]
        if (tok.kind == TokKind.LBRACE) {
            i = (matchingClose[i] ?: closeBraceIdx) + 1
            continue
        }
        if (tok.kind == TokKind.WORD && tok.text == "var") return true
        if (isDirectFunctionKeyword(tokens, i) && !hasOverrideModifierBefore(tokens, i)) return true
        i++
    }
    return false
}

private fun scanCompanionBody(
    relativePath: String,
    tokens: List<Tok>,
    openBraceIdx: Int,
    closeBraceIdx: Int,
    matchingClose: Map<Int, Int>,
    out: MutableList<SingletonFinding>,
) {
    var i = openBraceIdx + 1
    while (i < closeBraceIdx) {
        val tok = tokens[i]
        if (tok.kind == TokKind.LBRACE) {
            i = (matchingClose[i] ?: closeBraceIdx) + 1
            continue
        }
        if (isDirectFunctionKeyword(tokens, i)) {
            val name = nextSignificant(tokens, i + 1)?.let { tokens[it].text } ?: "?"
            out.add(SingletonFinding(tok.line, SingletonViolationKind.COMPANION_FUNCTION, "companion fun $name"))
        } else if (tok.kind == TokKind.WORD && tok.text == "var") {
            val name = nextSignificant(tokens, i + 1)?.let { tokens[it].text } ?: "?"
            if (!isAllowedCompanionVar(relativePath, name)) {
                out.add(SingletonFinding(tok.line, SingletonViolationKind.COMPANION_MUTABLE_VAR, "companion var $name"))
            }
        }
        i++
    }
}

private fun scanNamedObjectBody(
    objectName: String,
    tokens: List<Tok>,
    openBraceIdx: Int,
    closeBraceIdx: Int,
    matchingClose: Map<Int, Int>,
    out: MutableList<SingletonFinding>,
) {
    var i = openBraceIdx + 1
    while (i < closeBraceIdx) {
        val tok = tokens[i]
        if (tok.kind == TokKind.LBRACE) {
            i = (matchingClose[i] ?: closeBraceIdx) + 1
            continue
        }
        if (isDirectFunctionKeyword(tokens, i)) {
            val name = nextSignificant(tokens, i + 1)?.let { tokens[it].text } ?: "?"
            out.add(SingletonFinding(tok.line, SingletonViolationKind.OBJECT_FUNCTION, "object $objectName { fun $name }"))
        } else if (tok.kind == TokKind.WORD && tok.text == "var") {
            val name = nextSignificant(tokens, i + 1)?.let { tokens[it].text } ?: "?"
            out.add(SingletonFinding(tok.line, SingletonViolationKind.OBJECT_MUTABLE_VAR, "object $objectName { var $name }"))
        }
        i++
    }
}

private fun isDirectFunctionKeyword(
    tokens: List<Tok>,
    index: Int,
): Boolean {
    if (tokens[index].kind != TokKind.WORD || tokens[index].text != "fun") return false
    val next = nextSignificant(tokens, index + 1) ?: return false
    // `fun interface Emit { ... }` declares a nested SAM interface, not a function on the object.
    return tokens[next].text != "interface"
}

private fun hasOverrideModifierBefore(
    tokens: List<Tok>,
    index: Int,
): Boolean {
    var i = index - 1
    while (i >= 0) {
        val tok = tokens[i]
        when {
            tok.kind == TokKind.NEWLINE || tok.kind == TokKind.LBRACE || tok.kind == TokKind.RBRACE || tok.kind == TokKind.SEMI -> {
                return false
            }
            tok.kind == TokKind.WORD && tok.text == "override" -> return true
        }
        i--
    }
    return false
}

private fun isAllowedCompanionVar(
    relativePath: String,
    name: String,
): Boolean = relativePath == "app/src/main/java/com/tinkernorth/dish/DishApplication.kt" && name == "nativeLoadFailed"

// Process-wide holders explicitly justified in CONTRIBUTING.md ("No singletons").
private val DOCUMENTED_PROCESS_HOLDERS = setOf("HotPathBenchController", "AppSingletons")
private val DECLARATION_STOP_WORDS = setOf("class", "interface", "object", "fun", "val", "var", "package", "import")

internal fun scanUiSingletonAnnotations(
    relativePath: String,
    source: String,
): List<String> {
    val pkg = extractPackageName(source) ?: return emptyList()
    if (!pkg.startsWith("com.tinkernorth.dish.ui")) return emptyList()
    val tokens = tokenizeKotlin(source)
    val findings = mutableListOf<String>()
    for (i in 0 until tokens.size - 1) {
        if (tokens[i].text == "@" && tokens[i + 1].kind == TokKind.WORD && tokens[i + 1].text == "Singleton") {
            findings.add("$relativePath:${tokens[i].line}: [N5] @Singleton is forbidden in ui/ packages")
        }
    }
    return findings
}
