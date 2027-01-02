// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Prevents unreachable or test-only top-level functions and types from accumulating in production
 * source sets. Declarations referenced exclusively by XML, manifests, native JNI, ProGuard rules,
 * Hilt/DI annotations, `@Keep`, or generated design-token files are recognized automatically.
 */
class DeadProductionCodeRulesTest {
    private val layout = discoverRepoLayout()

    @Test
    fun `every non-private top-level production function and type has a production caller`() {
        val prodFiles = collectAllProductionKotlinFiles()
        val prodSources = prodFiles.associate { layout.relativePath(it) to it.readText() }
        val externalText = collectExternalProductionReferences()
        val violations = findUnreachableTopLevelDeclarations(prodSources, externalText)
        assertEquals(
            "Unreachable or test-only production top-level symbols found. Delete dead code or move test-only helpers into app/src/test.",
            emptyList<String>(),
            violations,
        )
    }

    @Test
    fun `scanner catches unreachable and test-only symbols while honoring DI, manifest, and generated exemptions`() {
        val prodSources =
            mapOf(
                "app/src/main/java/com/example/Live.kt" to
                    """
                    @Module
                    object AppDiModule

                    @Keep
                    class KeptReflectiveType

                    class ManifestService

                    fun usedHelper() = 1
                    fun interpolatedHelper() = "ok"
                    private fun caller(): String = "${'$'}{usedHelper()}-${'$'}{interpolatedHelper()}"

                    @Composable
                    fun DeadComposable() = Unit

                    fun orphanHelper() = 2
                    class TestOnlyModel(val x: Int)
                    """.trimIndent(),
                "app/src/main/java/com/tinkernorth/dish/ui/theme/DishTheme.kt" to
                    """
                    // Generated from the Dish design tokens. Do not edit by hand.
                    object GeneratedUnusedPalette
                    """.trimIndent(),
            )
        val external = "<service android:name=\".ManifestService\" />"
        val findings = findUnreachableTopLevelDeclarations(prodSources, external)
        assertEquals(
            listOf(
                "app/src/main/java/com/example/Live.kt:14: fun DeadComposable",
                "app/src/main/java/com/example/Live.kt:16: fun orphanHelper",
                "app/src/main/java/com/example/Live.kt:17: class TestOnlyModel",
            ),
            findings,
        )
    }

    private fun collectAllProductionKotlinFiles(): List<File> =
        ALL_PROD_SOURCE_SETS
            .map { name -> layout.appDir.resolve("src/$name") }
            .filter(File::exists)
            .flatMap(::walkKotlinFiles)
            .sortedBy(layout::relativePath)

    private fun collectExternalProductionReferences(): String {
        val roots =
            listOf(
                layout.appDir.resolve("src/main/AndroidManifest.xml"),
                layout.appDir.resolve("src/main/res"),
                layout.appDir.resolve("src/github/res"),
                layout.appDir.resolve("src/play/res"),
                layout.appDir.resolve("src/amazon/res"),
                layout.appDir.resolve("src/main/cpp"),
                layout.appDir.resolve("proguard-rules.pro"),
                layout.appDir.resolve("proguard-benchmark-rules.pro"),
            )
        val sb = StringBuilder()
        for (root in roots) {
            if (!root.exists()) continue
            val files = if (root.isFile) listOf(root) else root.walkTopDown().filter(File::isFile).toList()
            for (file in files) {
                if (file.extension in EXTERNAL_EXTENSIONS) {
                    sb.append(file.readText()).append('\n')
                }
            }
        }
        return sb.toString()
    }
}

internal data class TopLevelDecl(
    val path: String,
    val line: Int,
    val kind: String,
    val name: String,
)

internal fun findUnreachableTopLevelDeclarations(
    prodSources: Map<String, String>,
    externalText: String,
): List<String> {
    val wordCounts = HashMap<String, Int>()
    val declarations = mutableListOf<TopLevelDecl>()

    for ((path, source) in prodSources) {
        val tokens = tokenizeKotlin(source)
        for (tok in tokens) {
            if (tok.kind == TokKind.WORD) {
                wordCounts[tok.text] = (wordCounts[tok.text] ?: 0) + 1
            }
        }
        countStringTemplateIdentifiers(source, wordCounts)
        if (!isGeneratedTokenFile(path)) {
            declarations.addAll(extractTopLevelDeclarations(path, tokens))
        }
    }

    val externalWords = WORD_REGEX.findAll(externalText).map { it.value }.toHashSet()
    val violations = mutableListOf<String>()
    for (decl in declarations) {
        val prodCount = wordCounts[decl.name] ?: 0
        if (prodCount <= 1 && decl.name !in externalWords) {
            violations.add("${decl.path}:${decl.line}: ${decl.kind} ${decl.name}")
        }
    }
    return violations
}

private fun isGeneratedTokenFile(path: String): Boolean = path.endsWith("ui/theme/DishTheme.kt")

private fun extractTopLevelDeclarations(
    path: String,
    tokens: List<Tok>,
): List<TopLevelDecl> {
    val out = mutableListOf<TopLevelDecl>()
    var braceDepth = 0
    var parenDepth = 0
    for (i in tokens.indices) {
        val tok = tokens[i]
        when (tok.kind) {
            TokKind.LBRACE -> braceDepth++
            TokKind.RBRACE -> if (braceDepth > 0) braceDepth--
            TokKind.LPAREN -> parenDepth++
            TokKind.RPAREN -> if (parenDepth > 0) parenDepth--
            TokKind.WORD ->
                if (braceDepth == 0 && parenDepth == 0 && tok.text in DECL_KEYWORDS) {
                    parseTopLevelDecl(path, tokens, i)?.let(out::add)
                }
            else -> Unit
        }
    }
    return out
}

private fun parseTopLevelDecl(
    path: String,
    tokens: List<Tok>,
    keywordIdx: Int,
): TopLevelDecl? {
    val kind = tokens[keywordIdx].text
    if (kind == "fun" && nextSignificant(tokens, keywordIdx + 1)?.let { tokens[it].text } == "interface") {
        return null
    }
    if (hasPrivateOrExemptHeader(tokens, keywordIdx)) return null
    val name =
        if (kind == "fun") {
            extractFunName(tokens, keywordIdx)
        } else {
            nextSignificant(tokens, keywordIdx + 1)?.takeIf { tokens[it].kind == TokKind.WORD }?.let { tokens[it].text }
        }
    return name?.let { TopLevelDecl(path, tokens[keywordIdx].line, kind, it) }
}

private fun countStringTemplateIdentifiers(
    source: String,
    wordCounts: MutableMap<String, Int>,
) {
    for (match in TEMPLATE_BLOCK_REGEX.findAll(source)) {
        for (word in WORD_REGEX.findAll(match.groupValues[1])) {
            wordCounts[word.value] = (wordCounts[word.value] ?: 0) + 1
        }
    }
    for (match in TEMPLATE_IDENT_REGEX.findAll(source)) {
        val name = match.groupValues[1]
        wordCounts[name] = (wordCounts[name] ?: 0) + 1
    }
}

private enum class HeaderStep { CONTINUE, EXEMPT, STOP }

private fun hasPrivateOrExemptHeader(
    tokens: List<Tok>,
    keywordIdx: Int,
): Boolean {
    var cursor = keywordIdx - 1
    var parenDepth = 0
    while (cursor >= 0) {
        val tok = tokens[cursor]
        val step =
            when {
                tok.kind == TokKind.RPAREN -> {
                    parenDepth++
                    HeaderStep.CONTINUE
                }
                tok.kind == TokKind.LPAREN -> {
                    if (parenDepth > 0) {
                        parenDepth--
                        HeaderStep.CONTINUE
                    } else {
                        HeaderStep.STOP
                    }
                }
                parenDepth > 0 -> HeaderStep.CONTINUE
                else -> classifyHeaderToken(tokens, cursor)
            }
        if (step != HeaderStep.CONTINUE) return step == HeaderStep.EXEMPT
        cursor--
    }
    return false
}

private fun classifyHeaderToken(
    tokens: List<Tok>,
    cursor: Int,
): HeaderStep {
    val tok = tokens[cursor]
    return when {
        tok.kind == TokKind.RBRACE || tok.kind == TokKind.SEMI || tok.kind == TokKind.EQ -> HeaderStep.STOP
        tok.kind == TokKind.WORD && tok.text == "private" -> HeaderStep.EXEMPT
        tok.kind == TokKind.WORD && tok.text in EXEMPT_ANNOTATIONS && isPrecededByAt(tokens, cursor) -> HeaderStep.EXEMPT
        tok.kind == TokKind.WORD && tok.text !in HEADER_WORDS && !isPrecededByAt(tokens, cursor) -> HeaderStep.STOP
        else -> HeaderStep.CONTINUE
    }
}

private fun isPrecededByAt(
    tokens: List<Tok>,
    idx: Int,
): Boolean = prevSignificant(tokens, idx - 1)?.let { tokens[it].text == "@" } == true

private fun extractFunName(
    tokens: List<Tok>,
    funIdx: Int,
): String? {
    var cursor: Int? = nextSignificant(tokens, funIdx + 1)
    if (cursor != null && tokens[cursor].text == "<") {
        cursor = skipAngleGroup(tokens, cursor)
    }
    var lastWord: String? = null
    while (cursor != null && cursor < tokens.size) {
        val tok = tokens[cursor]
        if (tok.kind == TokKind.LPAREN) return lastWord
        if (tok.kind == TokKind.WORD) lastWord = tok.text
        cursor = if (tok.text == "<") skipAngleGroup(tokens, cursor) else cursor + 1
    }
    return null
}

private fun skipAngleGroup(
    tokens: List<Tok>,
    openIdx: Int,
): Int? {
    var depth = 0
    var i = openIdx
    while (i < tokens.size) {
        when (tokens[i].text) {
            "<" -> depth++
            ">" -> {
                depth--
                if (depth == 0) return nextSignificant(tokens, i + 1)
            }
        }
        i++
    }
    return null
}

private val ALL_PROD_SOURCE_SETS =
    listOf("main", "github", "play", "amazon", "donate", "storeUpdates", "debug", "release", "benchFixtures")
private val EXTERNAL_EXTENSIONS = setOf("xml", "cpp", "h", "c", "pro")
private val DECL_KEYWORDS = setOf("fun", "class", "interface", "object")
private val EXEMPT_ANNOTATIONS =
    setOf("Module", "EntryPoint", "AndroidEntryPoint", "HiltViewModel", "HiltAndroidApp", "Keep", "Preview")
private val HEADER_WORDS =
    setOf(
        "public",
        "internal",
        "protected",
        "private",
        "abstract",
        "final",
        "open",
        "sealed",
        "data",
        "enum",
        "value",
        "inline",
        "noinline",
        "crossinline",
        "suspend",
        "operator",
        "infix",
        "tailrec",
        "external",
        "expect",
        "actual",
        "annotation",
        "fun",
        "const",
        "lateinit",
        "override",
        "Composable",
        "JvmInline",
        "Immutable",
        "Stable",
        "Serializable",
        "Singleton",
        "OptIn",
        "Suppress",
    )
private val WORD_REGEX = Regex("""\b[A-Za-z_][A-Za-z0-9_]*\b""")
private val TEMPLATE_BLOCK_REGEX = Regex("""\$\{([^}]+)\}""")
private val TEMPLATE_IDENT_REGEX = Regex("""\$([A-Za-z_][A-Za-z0-9_]*)""")
