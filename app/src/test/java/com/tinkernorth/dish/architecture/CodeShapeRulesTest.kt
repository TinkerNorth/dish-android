// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CodeShapeRulesTest {
    private val layout = discoverRepoLayout()

    @Test
    fun `no anonymous functions, anonymous objects, callback bags, or non-inline callback bodies in repo sources`() {
        val files = layout.allKotlinFiles()
        assertTrue("expected to scan repo kotlin files", files.size > MIN_SCANNED_FILES)
        val findings = files.flatMap(::findingsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `anonymous function literal is caught`() {
        val source = "val fn = fun(x: Int): Int { return x + 1 }\n"
        assertEquals(listOf(ShapeViolationKind.ANONYMOUS_FUN), scanCodeShape(source).map(ShapeFinding::kind))
    }

    @Test
    fun `anonymous object expression is caught`() {
        val source = "val listener = object : SlotActionListener { override fun onConfigure(slotId: String) = Unit }\n"
        assertEquals(listOf(ShapeViolationKind.ANONYMOUS_OBJECT), scanCodeShape(source).map(ShapeFinding::kind))
    }

    @Test
    fun `callback function stored in a collection or pair is caught`() {
        val source = "fun menu(actions: List<Pair<Int, () -> Unit>>) = actions\n"
        val kinds = scanCodeShape(source).map(ShapeFinding::kind)
        assertTrue(ShapeViolationKind.CALLBACK_TYPE_IN_COLLECTION in kinds)
        val adjacent = "fun dialog(names: List<String>, onDismiss: () -> Unit) = Unit\n"
        assertEquals(emptyList<ShapeFinding>(), scanCodeShape(adjacent))
    }

    @Test
    fun `multi-statement or branching callback body is caught`() {
        val source =
            """
            fun bind(button: View, enabled: Boolean) {
                button.setOnClickListener {
                    if (enabled) performAction()
                }
            }
            """.trimIndent()
        assertEquals(listOf(ShapeViolationKind.CALLBACK_WITH_BODY), scanCodeShape(source).map(ShapeFinding::kind))
    }

    @Test
    fun `named callback lambda and explicit SAM listener lambda are caught`() {
        val source =
            """
            fun bind(button: View) {
                showMenu(onInspect = { inspectHost() })
                button.setOnClickListener(View.OnClickListener { click() })
            }
            """.trimIndent()
        assertEquals(
            listOf(ShapeViolationKind.STORED_CALLBACK_LAMBDA, ShapeViolationKind.STORED_CALLBACK_LAMBDA),
            scanCodeShape(source).map(ShapeFinding::kind),
        )
    }

    @Test
    fun `one-expression forwards, function references, receiver blocks, and inline stdlib lambdas are allowed`() {
        val source =
            """
            fun ok(button: View, items: List<Int>, scope: CoroutineScope) {
                button.setOnClickListener { nav.toSettings() }
                btConnections.start(::refreshTransports)
                showMenu(onInspect = ::inspectHost)
                val doubled = items.map { it * 2 }.filter { it > 0 }
                scope.launch {
                    val value = compute()
                    emit(value)
                }
            }
            """.trimIndent()
        assertEquals(emptyList<ShapeFinding>(), scanCodeShape(source))
    }

    @Test
    fun `strings and comments mentioning anonymous syntax are ignored`() {
        val source =
            """
            // object : Listener and fun(x: Int) in comments
            val doc = "object : Foo { fun() } List<Pair<Int, () -> Unit>>"
            """.trimIndent()
        assertEquals(emptyList<ShapeFinding>(), scanCodeShape(source))
    }

    @Test
    fun `single-expression named callbacks inside Composable functions are allowed while branching ones are caught`() {
        val good =
            """
            @Composable
            fun Card(onTap: (String) -> Unit) {
                Button(onClick = { onTap("id") }) {
                    Text("Connect")
                }
            }
            """.trimIndent()
        assertEquals(emptyList<ShapeFinding>(), scanCodeShape(good))

        val bad =
            """
            @Composable
            fun Card(enabled: Boolean, onTap: () -> Unit) {
                Button(onClick = {
                    if (enabled) onTap()
                }) {
                    Text("Connect")
                }
            }
            """.trimIndent()
        assertEquals(listOf(ShapeViolationKind.CALLBACK_WITH_BODY), scanCodeShape(bad).map(ShapeFinding::kind))
    }

    @Test
    fun `apostrophes inside backtick test names do not hide later violations`() {
        val source =
            """
            fun `satellite's heartbeat reports death`() {
                connect(onDead = { died = true })
            }
            """.trimIndent()
        assertEquals(listOf(ShapeViolationKind.STORED_CALLBACK_LAMBDA), scanCodeShape(source).map(ShapeFinding::kind))
    }

    @Test
    fun `no non-Inject lateinit var in production sources (Rule N6)`() {
        val files = layout.productionKotlinFiles()
        assertTrue("expected to scan production kotlin files", files.size > MIN_SCANNED_FILES)
        val findings =
            files.flatMap { file ->
                val path = layout.relativePath(file)
                scanNonInjectLateinit(file.readText()).map { line -> "$path:$line [NON_INJECT_LATEINIT] lateinit var" }
            }
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `Rule N6 catches bare and non-Inject annotated lateinit var while allowing Inject lateinit var`() {
        val source =
            """
            class Example {
                @Inject lateinit var ok1: Foo
                @Inject
                internal lateinit var ok2: Bar
                @field:Inject
                @Named("x")
                lateinit var ok3: Baz
                private lateinit var bad1: Foo
                @Suppress("unused")
                lateinit var bad2: Bar
                lateinit internal var bad3: Baz
                val lateinit = "lateinit var ignored"
            }
            """.trimIndent()
        assertEquals(listOf(8, 10, 11), scanNonInjectLateinit(source))
    }

    @Test
    fun `production files stay within 450 code lines outside shrinking legacy ratchet (Rule N7)`() {
        val files = layout.productionKotlinFiles()
        assertTrue("expected to scan production kotlin files", files.size > MIN_SCANNED_FILES)
        val overCap = linkedMapOf<String, Int>()
        for (file in files) {
            val path = layout.relativePath(file)
            val count = countCodeLines(file.readText())
            if (count > MAX_PRODUCTION_CODE_LINES) overCap[path] = count
        }
        val unexpected =
            overCap
                .filterKeys { it !in N7_LEGACY_FILE_LOC_ALLOWLIST }
                .map { (path, count) -> "$path ($count > $MAX_PRODUCTION_CODE_LINES)" }
        val stale = N7_LEGACY_FILE_LOC_ALLOWLIST.filter { it !in overCap }.sorted()
        assertEquals("unexpected production files over $MAX_PRODUCTION_CODE_LINES code lines", emptyList<String>(), unexpected)
        assertEquals("remove shrunk or deleted files from N7_LEGACY_FILE_LOC_ALLOWLIST", emptyList<String>(), stale)
    }

    @Test
    fun `Dish types do not scatter top-level extension functions across more than 3 files (Rule N7)`() {
        val files = layout.productionKotlinFiles()
        assertTrue("expected to scan production kotlin files", files.size > MIN_SCANNED_FILES)
        val filesByReceiver = linkedMapOf<String, MutableSet<String>>()
        for (file in files) {
            val path = layout.relativePath(file)
            for (receiver in topLevelExtensionReceivers(file.readText())) {
                if (receiver !in FRAMEWORK_EXTENSION_RECEIVERS) {
                    filesByReceiver.getOrPut(receiver) { linkedSetOf() }.add(path)
                }
            }
        }
        val violations =
            filesByReceiver
                .filterValues { it.size > MAX_EXTENSION_FILES_PER_RECEIVER }
                .map { (receiver, paths) ->
                    "$receiver declared in ${paths.size} files (max $MAX_EXTENSION_FILES_PER_RECEIVER): ${paths.sorted()}"
                }
        assertEquals(emptyList<String>(), violations)
    }

    @Test
    fun `Rule N7 helpers count only code lines and detect top-level extension receivers accurately`() {
        val source =
            """
            // comment line
            /* multi-line
               comment */

            fun Foo.one() = Unit
            internal suspend fun <T> Bar<T>?.two() = Unit
            fun plainFunction() = Unit
            class Holder {
                fun IgnoredMember.ext() = Unit
            }
            """.trimIndent()
        assertEquals(6, countCodeLines(source))
        assertEquals(setOf("Foo", "Bar"), topLevelExtensionReceivers(source))
    }

    private fun findingsInFile(file: File): List<String> {
        val path = layout.relativePath(file)
        return scanCodeShape(file.readText()).map { finding ->
            "$path:${finding.line} [${finding.kind}] ${finding.context}"
        }
    }

    private companion object {
        const val MIN_SCANNED_FILES = 100
    }
}

internal enum class ShapeViolationKind {
    ANONYMOUS_FUN,
    ANONYMOUS_OBJECT,
    CALLBACK_WITH_BODY,
    STORED_CALLBACK_LAMBDA,
    CALLBACK_TYPE_IN_COLLECTION,
}

internal data class ShapeFinding(
    val line: Int,
    val kind: ShapeViolationKind,
    val context: String,
)

private data class LambdaCallSite(
    val callee: String,
    val paramName: String?,
    val label: String,
)

private val NON_INLINE_CALLBACK_CALLEES =
    setOf(
        "combine",
        "flatMapLatest",
        "collect",
        "collectLatest",
        "onEach",
        "post",
        "postDelayed",
        "Thread",
        "onActivity",
        "runOnMainSync",
        "readFrom",
        "readNow",
        "setPositiveButton",
        "setNegativeButton",
        "setNeutralButton",
        "setItems",
        "addUpdateListener",
        "setNavigationOnClickListener",
        "setFragmentResultListener",
        "setListener",
    )

private val COLLECTION_TYPE_NAMES = setOf("Pair", "List", "Map", "Set")
private val TYPE_DECL_KEYWORDS = setOf("class", "interface", "object", "enum")
private val CONTROL_KEYWORDS = setOf("if", "else", "when", "for", "while", "do", "try", "catch", "finally")
private val BLOCK_OWNER_KEYWORDS =
    setOf("class", "interface", "object", "fun", "init", "get", "set", "constructor") + CONTROL_KEYWORDS
private val BODY_ALGO_KEYWORDS = setOf("val", "var", "if", "when", "for", "while", "do", "try", "return")
private val CONTINUATION_ENDS =
    setOf("=", "+", "-", "*", "/", "%", "&&", "||", "?:", "->", ",", "(", ".", "?.", "::", "!", ":")
private val CONTINUATION_STARTS =
    setOf(".", "?.", "&&", "||", "?:", "+", "-", "*", "/", "%", ")", "}", "else", "catch", "finally")

internal fun scanCodeShape(source: String): List<ShapeFinding> {
    val tokens = tokenizeKotlin(source)
    val findings = mutableListOf<ShapeFinding>()
    val matchingClose = matchBraces(tokens)
    val matchingParen = matchParens(tokens)

    val composableRanges = findComposableBodyRanges(tokens, matchingClose)
    scanAnonymousFunctions(tokens, findings)
    scanAnonymousObjects(tokens, findings)
    scanCallbackCollections(tokens, findings)
    scanCallbacks(tokens, matchingClose, matchingParen, composableRanges, findings)

    return findings.sortedBy(ShapeFinding::line)
}

private fun scanAnonymousFunctions(
    tokens: List<Tok>,
    out: MutableList<ShapeFinding>,
) {
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind == TokKind.WORD && tok.text == "fun") {
            val next = nextSignificant(tokens, i + 1)
            if (next != null && tokens[next].kind == TokKind.LPAREN) {
                out.add(ShapeFinding(tok.line, ShapeViolationKind.ANONYMOUS_FUN, "fun(...)"))
            }
        }
    }
}

private fun scanAnonymousObjects(
    tokens: List<Tok>,
    out: MutableList<ShapeFinding>,
) {
    for (i in tokens.indices) {
        inspectAnonymousObjectAt(tokens, i, out)
    }
}

private fun inspectAnonymousObjectAt(
    tokens: List<Tok>,
    index: Int,
    out: MutableList<ShapeFinding>,
) {
    val tok = tokens[index]
    if (tok.kind != TokKind.WORD || tok.text != "object") return
    val prev = prevSignificant(tokens, index - 1)
    if (prev != null && tokens[prev].text == "companion") return
    val next = nextSignificant(tokens, index + 1) ?: return
    if (tokens[next].kind == TokKind.COLON) {
        val typeIdx = nextSignificant(tokens, next + 1)
        val typeName = typeIdx?.let { tokens[it].text } ?: "?"
        out.add(ShapeFinding(tok.line, ShapeViolationKind.ANONYMOUS_OBJECT, "object : $typeName"))
    } else if (tokens[next].kind == TokKind.LBRACE) {
        out.add(ShapeFinding(tok.line, ShapeViolationKind.ANONYMOUS_OBJECT, "object { ... }"))
    }
}

private fun scanCallbackCollections(
    tokens: List<Tok>,
    out: MutableList<ShapeFinding>,
) {
    for (i in tokens.indices) {
        inspectCallbackCollectionAt(tokens, i, out)
    }
}

private fun inspectCallbackCollectionAt(
    tokens: List<Tok>,
    index: Int,
    out: MutableList<ShapeFinding>,
) {
    val tok = tokens[index]
    if (tok.kind != TokKind.WORD || tok.text !in COLLECTION_TYPE_NAMES) return
    val openAngle = nextSignificant(tokens, index + 1) ?: return
    val closeAngle = if (tokens[openAngle].text == "<") findMatchingAngleClose(tokens, openAngle) else null
    if (closeAngle == null) return
    val slice = tokens.subList(openAngle, closeAngle + 1).joinToString("") { it.text }
    if (slice.contains("()->")) {
        out.add(ShapeFinding(tok.line, ShapeViolationKind.CALLBACK_TYPE_IN_COLLECTION, "${tok.text}<... () -> ...>"))
    }
}

private fun findMatchingAngleClose(
    tokens: List<Tok>,
    openAngleIdx: Int,
): Int? {
    var depth = 0
    val limit = minOf(tokens.size, openAngleIdx + CALLBACK_TYPE_LOOKAHEAD)
    for (i in openAngleIdx until limit) {
        when (tokens[i].text) {
            "<" -> depth++
            ">" -> {
                depth--
                if (depth == 0) return i
            }
        }
    }
    return null
}

private fun scanCallbacks(
    tokens: List<Tok>,
    matchingClose: Map<Int, Int>,
    matchingParen: Map<Int, Int>,
    composableRanges: List<IntRange>,
    out: MutableList<ShapeFinding>,
) {
    for (i in tokens.indices) {
        inspectCallbackBraceAt(tokens, i, matchingClose, matchingParen, composableRanges, out)
    }
}

private fun inspectCallbackBraceAt(
    tokens: List<Tok>,
    openIdx: Int,
    matchingClose: Map<Int, Int>,
    matchingParen: Map<Int, Int>,
    composableRanges: List<IntRange>,
    out: MutableList<ShapeFinding>,
) {
    if (tokens[openIdx].kind != TokKind.LBRACE) return
    val closeIdx = matchingClose[openIdx] ?: return
    val prevIdx = prevSignificant(tokens, openIdx - 1) ?: return
    if (isNonLambdaBlock(tokens, prevIdx, matchingParen)) return

    val site = describeLambdaCallSite(tokens, prevIdx, matchingParen)
    val hasBody = lambdaHasAlgorithmBody(tokens, openIdx, closeIdx)
    val insideComposable = composableRanges.any { openIdx in it }
    if (hasBody && isBodyCheckedCallback(site)) {
        out.add(ShapeFinding(tokens[openIdx].line, ShapeViolationKind.CALLBACK_WITH_BODY, site.label))
    } else if (isStoredCallbackSite(site) && !(insideComposable && isNamedCallbackParam(site.paramName))) {
        out.add(ShapeFinding(tokens[openIdx].line, ShapeViolationKind.STORED_CALLBACK_LAMBDA, site.label))
    }
}

private fun findComposableBodyRanges(
    tokens: List<Tok>,
    matchingClose: Map<Int, Int>,
): List<IntRange> = tokens.indices.mapNotNull { i -> composableBodyRangeAt(tokens, i, matchingClose) }

private fun composableBodyRangeAt(
    tokens: List<Tok>,
    index: Int,
    matchingClose: Map<Int, Int>,
): IntRange? {
    if (tokens[index].text != "@") return null
    val ann = nextSignificant(tokens, index + 1) ?: return null
    val isComposable = tokens[ann].kind == TokKind.WORD && tokens[ann].text == "Composable"
    val funIdx = if (isComposable) findDecoratedFunIndex(tokens, ann + 1) else null
    return funIdx?.let { findAnnotatedFunctionRange(tokens, it + 1, matchingClose) }
}

private fun findDecoratedFunIndex(
    tokens: List<Tok>,
    startIdx: Int,
): Int? {
    var i = startIdx
    while (i < tokens.size) {
        val tok = tokens[i]
        when {
            tok.kind == TokKind.NEWLINE -> i++
            tok.kind == TokKind.WORD && tok.text == "fun" -> return i
            tok.kind == TokKind.WORD && tok.text in FUN_MODIFIERS -> i++
            tok.text == "@" -> i = skipAnnotation(tokens, i + 1)
            else -> return null
        }
    }
    return null
}

private fun skipAnnotation(
    tokens: List<Tok>,
    startIdx: Int,
): Int {
    val nameIdx = nextSignificant(tokens, startIdx) ?: return tokens.size
    if (tokens[nameIdx].kind != TokKind.WORD) return nameIdx
    val afterName = nextSignificant(tokens, nameIdx + 1)
    return if (afterName != null && tokens[afterName].kind == TokKind.LPAREN) {
        skipParenGroup(tokens, afterName)
    } else {
        nameIdx + 1
    }
}

private fun skipParenGroup(
    tokens: List<Tok>,
    openParenIdx: Int,
): Int {
    var depth = 0
    var cur = openParenIdx
    while (cur < tokens.size) {
        if (tokens[cur].kind == TokKind.LPAREN) depth++
        if (tokens[cur].kind == TokKind.RPAREN) {
            depth--
            if (depth == 0) return cur + 1
        }
        cur++
    }
    return tokens.size
}

private val FUN_MODIFIERS = setOf("public", "private", "internal", "protected", "inline", "override", "open", "final")

private fun findAnnotatedFunctionRange(
    tokens: List<Tok>,
    startIdx: Int,
    matchingClose: Map<Int, Int>,
): IntRange? {
    var i = startIdx
    var parenDepth = 0
    while (i < tokens.size) {
        val tok = tokens[i]
        when {
            tok.kind == TokKind.LPAREN -> parenDepth++
            tok.kind == TokKind.RPAREN && parenDepth > 0 -> parenDepth--
            parenDepth == 0 && tok.kind == TokKind.LBRACE -> return matchingClose[i]?.let { i..it }
            parenDepth == 0 && tok.kind == TokKind.EQ -> return findExpressionFunctionEnd(tokens, i + 1, matchingClose)
            parenDepth == 0 && tok.kind == TokKind.RBRACE -> break
        }
        i++
    }
    return null
}

private fun findExpressionFunctionEnd(
    tokens: List<Tok>,
    startIdx: Int,
    matchingClose: Map<Int, Int>,
): IntRange {
    var i = startIdx
    var parenDepth = 0
    var braceDepth = 0
    while (i < tokens.size) {
        val tok = tokens[i]
        when {
            tok.kind == TokKind.LPAREN -> parenDepth++
            tok.kind == TokKind.RPAREN && parenDepth > 0 -> parenDepth--
            tok.kind == TokKind.LBRACE -> {
                val close = matchingClose[i]
                if (close != null) {
                    i = close
                } else {
                    braceDepth++
                }
            }
            tok.kind == TokKind.RBRACE && braceDepth == 0 && parenDepth == 0 -> return startIdx until i
            parenDepth == 0 && braceDepth == 0 && tok.kind == TokKind.WORD && tok.text in TOP_DECL_STARTERS ->
                return startIdx until i
        }
        i++
    }
    return startIdx until tokens.size
}

private val TOP_DECL_STARTERS = setOf("fun", "class", "interface", "object", "val", "var")

private fun describeLambdaCallSite(
    tokens: List<Tok>,
    prevIdx: Int,
    matchingParen: Map<Int, Int>,
): LambdaCallSite {
    val prev = tokens[prevIdx]
    return when (prev.kind) {
        TokKind.EQ -> {
            val lhsIdx = prevSignificant(tokens, prevIdx - 1)
            val lhs = lhsIdx?.let { tokens[it].text } ?: "="
            LambdaCallSite(callee = lhs, paramName = lhs, label = "$lhs = { ... }")
        }
        TokKind.RPAREN -> {
            val openParen = matchingParen[prevIdx]
            val beforeParen = openParen?.let { prevSignificant(tokens, it - 1) }
            val name = beforeParen?.let { tokens[it].text } ?: "call"
            LambdaCallSite(callee = name, paramName = null, label = "$name(...) { ... }")
        }
        else -> LambdaCallSite(callee = prev.text, paramName = null, label = "${prev.text} { ... }")
    }
}

private fun isNamedCallbackParam(name: String?): Boolean = name != null && name.startsWith("on") && name.length > 2 && name[2].isUpperCase()

private fun isSamListenerType(name: String): Boolean = name.isNotEmpty() && name[0].isUpperCase() && name.endsWith("Listener")

private fun isListenerSetter(name: String): Boolean = name.startsWith("setOn") && name.endsWith("Listener")

private fun isStoredCallbackSite(site: LambdaCallSite): Boolean = isNamedCallbackParam(site.paramName) || isSamListenerType(site.callee)

private fun isBodyCheckedCallback(site: LambdaCallSite): Boolean =
    isStoredCallbackSite(site) || isListenerSetter(site.callee) || site.callee in NON_INLINE_CALLBACK_CALLEES

private fun isNonLambdaBlock(
    tokens: List<Tok>,
    prevIdx: Int,
    matchingParen: Map<Int, Int>,
): Boolean {
    val prev = tokens[prevIdx]
    val directOwner = prev.kind == TokKind.ARROW || (prev.kind == TokKind.WORD && prev.text in BLOCK_OWNER_KEYWORDS)
    val parenOwner = prev.kind == TokKind.RPAREN && isBlockOwnerParen(tokens, prevIdx, matchingParen)
    return directOwner || parenOwner || isDeclarationHeaderBefore(tokens, prevIdx)
}

private fun isBlockOwnerParen(
    tokens: List<Tok>,
    closeParenIdx: Int,
    matchingParen: Map<Int, Int>,
): Boolean {
    val openParen = matchingParen[closeParenIdx] ?: return false
    val beforeParen = prevSignificant(tokens, openParen - 1) ?: return false
    val ownerWord = tokens[beforeParen].kind == TokKind.WORD && tokens[beforeParen].text in BLOCK_OWNER_KEYWORDS
    val beforeOwner = prevSignificant(tokens, beforeParen - 1)
    val funBeforeName = beforeOwner != null && tokens[beforeOwner].kind == TokKind.WORD && tokens[beforeOwner].text == "fun"
    return ownerWord || funBeforeName
}

private fun isDeclarationHeaderBefore(
    tokens: List<Tok>,
    endIdx: Int,
): Boolean {
    var i = endIdx
    var parenDepth = 0
    var angleDepth = 0
    while (i >= 0) {
        val t = tokens[i]
        val verdict = declarationHeaderStep(t, parenDepth, angleDepth)
        if (verdict != null) return verdict
        when {
            t.kind == TokKind.RPAREN -> parenDepth++
            t.kind == TokKind.LPAREN -> parenDepth--
            t.text == ">" -> angleDepth++
            t.text == "<" && angleDepth > 0 -> angleDepth--
        }
        i--
    }
    return false
}

private fun declarationHeaderStep(
    tok: Tok,
    parenDepth: Int,
    angleDepth: Int,
): Boolean? {
    val atTop = parenDepth == 0 && angleDepth == 0
    val isStop =
        tok.kind == TokKind.LBRACE ||
            tok.kind == TokKind.RBRACE ||
            tok.kind == TokKind.SEMI ||
            (tok.kind == TokKind.LPAREN && parenDepth == 0) ||
            (atTop && tok.kind == TokKind.EQ)
    val isHeader = atTop && tok.kind == TokKind.WORD && (tok.text == "fun" || tok.text in TYPE_DECL_KEYWORDS)
    return when {
        isStop -> false
        isHeader -> true
        else -> null
    }
}

private fun lambdaHasAlgorithmBody(
    tokens: List<Tok>,
    openIdx: Int,
    closeIdx: Int,
): Boolean = LambdaBodyScanner(tokens, closeIdx).hasAlgorithmBody(findLambdaBodyStart(tokens, openIdx, closeIdx))

private class LambdaBodyScanner(
    private val tokens: List<Tok>,
    private val closeIdx: Int,
) {
    private var braceDepth = 0
    private var parenDepth = 0
    private var statements = 0
    private var inStatement = false
    private var prevNonNewline: Tok? = null

    fun hasAlgorithmBody(bodyStart: Int): Boolean {
        for (i in bodyStart until closeIdx) {
            if (visit(i)) return true
        }
        return statements > 1
    }

    private fun visit(index: Int): Boolean {
        val tok = tokens[index]
        val atTop = braceDepth == 0 && parenDepth == 0
        if (atTop && tok.kind == TokKind.WORD && tok.text in BODY_ALGO_KEYWORDS) return true
        when (tok.kind) {
            TokKind.LBRACE -> onOpenGroup(atTop, tok, isBrace = true)
            TokKind.RBRACE -> onCloseGroup(tok, isBrace = true)
            TokKind.LPAREN -> onOpenGroup(atTop, tok, isBrace = false)
            TokKind.RPAREN -> onCloseGroup(tok, isBrace = false)
            TokKind.SEMI -> onSemicolon(atTop, tok)
            TokKind.NEWLINE -> onNewline(atTop, index)
            else -> onRegularToken(atTop, tok)
        }
        return false
    }

    private fun onOpenGroup(
        atTop: Boolean,
        tok: Tok,
        isBrace: Boolean,
    ) {
        startStatementIfNeeded(atTop)
        if (isBrace) braceDepth++ else parenDepth++
        prevNonNewline = tok
    }

    private fun onCloseGroup(
        tok: Tok,
        isBrace: Boolean,
    ) {
        if (isBrace) braceDepth-- else parenDepth--
        prevNonNewline = tok
    }

    private fun onSemicolon(
        atTop: Boolean,
        tok: Tok,
    ) {
        if (atTop) inStatement = false
        prevNonNewline = tok
    }

    private fun onNewline(
        atTop: Boolean,
        index: Int,
    ) {
        if (atTop && inStatement && endsStatementAtNewline(tokens, index, closeIdx, prevNonNewline)) {
            inStatement = false
        }
    }

    private fun onRegularToken(
        atTop: Boolean,
        tok: Tok,
    ) {
        startStatementIfNeeded(atTop)
        prevNonNewline = tok
    }

    private fun startStatementIfNeeded(atTop: Boolean) {
        if (atTop && !inStatement) {
            statements++
            inStatement = true
        }
    }
}

private fun endsStatementAtNewline(
    tokens: List<Tok>,
    newlineIdx: Int,
    closeIdx: Int,
    prevNonNewline: Tok?,
): Boolean {
    val nextSig = nextSignificant(tokens, newlineIdx + 1)
    val endsContinuation = prevNonNewline != null && prevNonNewline.text in CONTINUATION_ENDS
    val startsContinuation = nextSig != null && nextSig < closeIdx && tokens[nextSig].text in CONTINUATION_STARTS
    return !endsContinuation && !startsContinuation
}

private fun findLambdaBodyStart(
    tokens: List<Tok>,
    openIdx: Int,
    closeIdx: Int,
): Int {
    var braceDepth = 0
    var parenDepth = 0
    for (i in (openIdx + 1) until closeIdx) {
        when (tokens[i].kind) {
            TokKind.LBRACE -> braceDepth++
            TokKind.RBRACE -> braceDepth--
            TokKind.LPAREN -> parenDepth++
            TokKind.RPAREN -> parenDepth--
            TokKind.ARROW -> if (braceDepth == 0 && parenDepth == 0) return i + 1
            else -> Unit
        }
    }
    return openIdx + 1
}

private const val CALLBACK_TYPE_LOOKAHEAD = 20
private const val MAX_PRODUCTION_CODE_LINES = 450
private const val MAX_EXTENSION_FILES_PER_RECEIVER = 3

private val PROPERTY_MODIFIERS =
    setOf("public", "private", "internal", "protected", "override", "open", "final", "abstract", "actual", "expect")

private val FRAMEWORK_EXTENSION_RECEIVERS =
    setOf("Context", "Modifier", "LazyListScope", "BoxScope", "Activity", "AppCompatActivity")

/**
 * Shrinking legacy ratchet for Rule N7: generated theme file + 22 untouched protocol/hotpath/Canvas/screen files.
 * Zero Round-4 refactored coordinators, ViewModels, Activities, or command handlers appear here.
 */
private val N7_LEGACY_FILE_LOC_ALLOWLIST =
    setOf(
        "app/src/main/java/com/tinkernorth/dish/core/model/ScreenV8Models.kt",
        "app/src/main/java/com/tinkernorth/dish/core/net/SatelliteHttpClient.kt",
        "app/src/main/java/com/tinkernorth/dish/core/net/moonlight/MoonlightControlSession.kt",
        "app/src/main/java/com/tinkernorth/dish/core/net/moonlight/enet/EnetClient.kt",
        "app/src/main/java/com/tinkernorth/dish/hotpath/input/PhysicalGamepadRegistry.kt",
        "app/src/main/java/com/tinkernorth/dish/hotpath/input/RumbleRouter.kt",
        "app/src/main/java/com/tinkernorth/dish/hotpath/overlay/ScreenMouseTouchEngine.kt",
        "app/src/main/java/com/tinkernorth/dish/repository/AppArtRepository.kt",
        "app/src/main/java/com/tinkernorth/dish/source/connection/SatelliteConnection.kt",
        "app/src/main/java/com/tinkernorth/dish/source/connection/moonlight/MoonlightConnection.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/GamepadGestureRecognizer.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/GamepadPadRenderer.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/GamepadTouchView.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/kit/DishListDetailScaffold.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/kit/DishPlayCard.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/kit/DishSegmentedChoice.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/screens/AddByAddressSheet.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/screens/ConnectionsScreen.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/screens/DishNavChrome.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/screens/PcDetailScreen.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/screens/TvAppLibraryScreen.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/screens/TvPairingDialog.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/theme/DishTheme.kt",
    )

internal fun scanNonInjectLateinit(source: String): List<Int> {
    val tokens = tokenizeKotlin(source)
    val matchingParen = matchParens(tokens)
    val lines = mutableListOf<Int>()
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind == TokKind.WORD && tok.text == "lateinit" && isLateinitVarDecl(tokens, i)) {
            if (!hasInjectAnnotationBefore(tokens, i, matchingParen)) {
                lines.add(tok.line)
            }
        }
    }
    return lines
}

private fun isLateinitVarDecl(
    tokens: List<Tok>,
    lateinitIdx: Int,
): Boolean {
    var cur = nextSignificant(tokens, lateinitIdx + 1)
    while (cur != null && tokens[cur].kind == TokKind.WORD && tokens[cur].text in PROPERTY_MODIFIERS) {
        cur = nextSignificant(tokens, cur + 1)
    }
    return cur != null && tokens[cur].kind == TokKind.WORD && tokens[cur].text == "var"
}

private fun hasInjectAnnotationBefore(
    tokens: List<Tok>,
    lateinitIdx: Int,
    matchingParen: Map<Int, Int>,
): Boolean {
    var cur = prevSignificant(tokens, lateinitIdx - 1)
    while (cur != null) {
        val tok = tokens[cur]
        if (tok.kind == TokKind.WORD && tok.text in PROPERTY_MODIFIERS) {
            cur = prevSignificant(tokens, cur - 1)
            continue
        }
        val ann = parsePrecedingAnnotation(tokens, cur, matchingParen) ?: return false
        if (ann.first == "Inject") return true
        cur = prevSignificant(tokens, ann.second - 1)
    }
    return false
}

private fun parsePrecedingAnnotation(
    tokens: List<Tok>,
    endIdx: Int,
    matchingParen: Map<Int, Int>,
): Pair<String, Int>? {
    val nameIdx = annotationNameIndex(tokens, endIdx, matchingParen) ?: return null
    val qualifiedStart = walkBackQualifiedName(tokens, nameIdx)
    val atIdx = findAnnotationAtIndex(tokens, qualifiedStart) ?: return null
    return tokens[nameIdx].text to atIdx
}

private fun annotationNameIndex(
    tokens: List<Tok>,
    endIdx: Int,
    matchingParen: Map<Int, Int>,
): Int? {
    val candidate =
        if (tokens[endIdx].kind == TokKind.RPAREN) {
            matchingParen[endIdx]?.let { prevSignificant(tokens, it - 1) }
        } else {
            endIdx
        }
    return candidate?.takeIf { tokens[it].kind == TokKind.WORD }
}

private fun walkBackQualifiedName(
    tokens: List<Tok>,
    nameIdx: Int,
): Int {
    var cur = nameIdx
    var prev = prevSignificant(tokens, cur - 1)
    while (prev != null && tokens[prev].kind == TokKind.DOT) {
        val beforeDot = prevSignificant(tokens, prev - 1)
        if (beforeDot == null || tokens[beforeDot].kind != TokKind.WORD) break
        cur = beforeDot
        prev = prevSignificant(tokens, cur - 1)
    }
    return cur
}

private fun findAnnotationAtIndex(
    tokens: List<Tok>,
    qualifiedStart: Int,
): Int? {
    val beforeName = prevSignificant(tokens, qualifiedStart - 1) ?: return null
    val atIdx =
        if (tokens[beforeName].kind == TokKind.COLON) {
            val targetIdx = prevSignificant(tokens, beforeName - 1)?.takeIf { tokens[it].kind == TokKind.WORD }
            targetIdx?.let { prevSignificant(tokens, it - 1) }
        } else {
            beforeName
        }
    return atIdx?.takeIf { tokens[it].text == "@" }
}

internal fun countCodeLines(source: String): Int =
    tokenizeKotlin(source)
        .asSequence()
        .filter { it.kind != TokKind.NEWLINE }
        .map(Tok::line)
        .distinct()
        .count()

internal fun topLevelExtensionReceivers(source: String): Set<String> {
    val tokens = tokenizeKotlin(source)
    val receivers = linkedSetOf<String>()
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
                if (braceDepth == 0 && parenDepth == 0 && tok.text == "fun") {
                    extractExtensionReceiver(tokens, i)?.let(receivers::add)
                }
            else -> Unit
        }
    }
    return receivers
}

private fun extractExtensionReceiver(
    tokens: List<Tok>,
    funIdx: Int,
): String? {
    val start = skipOptionalTypeParams(tokens, funIdx + 1) ?: return null
    var cur: Int? = start
    var lastReceiver: String? = null
    while (cur != null && tokens[cur].kind == TokKind.WORD) {
        val dotIdx = findDotAfterTypeSegment(tokens, cur) ?: break
        lastReceiver = tokens[cur].text
        cur = nextSignificant(tokens, dotIdx + 1)
    }
    return lastReceiver?.takeIf { it.isNotEmpty() && it[0].isUpperCase() }
}

private fun skipOptionalTypeParams(
    tokens: List<Tok>,
    startIdx: Int,
): Int? {
    val first = nextSignificant(tokens, startIdx) ?: return null
    if (tokens[first].text != "<") return first
    val closeAngle = findBalancedAngleClose(tokens, first) ?: return null
    return nextSignificant(tokens, closeAngle + 1)
}

private fun findDotAfterTypeSegment(
    tokens: List<Tok>,
    wordIdx: Int,
): Int? {
    val afterWord = nextSignificant(tokens, wordIdx + 1) ?: return null
    val afterTypeArgs =
        if (tokens[afterWord].text == "<") {
            findBalancedAngleClose(tokens, afterWord)?.let { nextSignificant(tokens, it + 1) }
        } else {
            afterWord
        }
    val afterNullability =
        afterTypeArgs?.let { idx ->
            if (tokens[idx].text == "?") nextSignificant(tokens, idx + 1) else idx
        }
    return afterNullability?.takeIf { tokens[it].kind == TokKind.DOT || tokens[it].text == "?." }
}

private fun findBalancedAngleClose(
    tokens: List<Tok>,
    openIdx: Int,
): Int? {
    var depth = 0
    for (i in openIdx until tokens.size) {
        when (tokens[i].text) {
            "<" -> depth++
            ">" -> {
                depth--
                if (depth == 0) return i
            }
        }
    }
    return null
}
