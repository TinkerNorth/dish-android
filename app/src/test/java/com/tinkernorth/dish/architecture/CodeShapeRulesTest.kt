// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CodeShapeRulesTest {
    private val appDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(it, File(it, "app")) }
            .first { File(it, "src/main/AndroidManifest.xml").exists() }

    private val repoDir: File = requireNotNull(appDir.parentFile)

    private val sourceDirs: List<File> =
        appDir
            .resolve("src")
            .listFiles()
            .orEmpty()
            .filter(File::isDirectory)
            .plus(repoDir.resolve("baselineprofile/src/main"))
            .filter(File::exists)

    private fun kotlinFiles(): List<File> =
        sourceDirs
            .flatMap(::walkKotlinFiles)
            .sortedBy(::relativePath)

    private fun walkKotlinFiles(dir: File): List<File> = dir.walkTopDown().filter(::isKotlinFile).toList()

    private fun isKotlinFile(file: File): Boolean = file.isFile && file.extension == "kt"

    private fun relativePath(file: File): String = file.relativeTo(repoDir).path.replace(File.separatorChar, '/')

    @Test
    fun `no anonymous functions, anonymous objects, callback bags, or non-inline callback bodies in repo sources`() {
        val files = kotlinFiles()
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
    fun `apostrophes inside backtick test names do not hide later violations`() {
        val source =
            """
            fun `satellite's heartbeat reports death`() {
                connect(onDead = { died = true })
            }
            """.trimIndent()
        assertEquals(listOf(ShapeViolationKind.STORED_CALLBACK_LAMBDA), scanCodeShape(source).map(ShapeFinding::kind))
    }

    private fun findingsInFile(file: File): List<String> {
        val path = relativePath(file)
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

private enum class TokKind {
    WORD,
    LBRACE,
    RBRACE,
    LPAREN,
    RPAREN,
    COLON,
    ARROW,
    EQ,
    DOT,
    COMMA,
    SEMI,
    NEWLINE,
    OTHER,
}

private data class Tok(
    val kind: TokKind,
    val text: String,
    val line: Int,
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

    scanAnonymousFunctions(tokens, findings)
    scanAnonymousObjects(tokens, findings)
    scanCallbackCollections(tokens, findings)
    scanCallbacks(tokens, matchingClose, matchingParen, findings)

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
    val next = nextSignificant(tokens, index + 1) ?: return
    if (tokens[next].kind != TokKind.COLON) return
    val typeIdx = nextSignificant(tokens, next + 1)
    val typeName = typeIdx?.let { tokens[it].text } ?: "?"
    out.add(ShapeFinding(tok.line, ShapeViolationKind.ANONYMOUS_OBJECT, "object : $typeName"))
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
    val next = nextSignificant(tokens, index + 1) ?: return
    if (tokens[next].text != "<") return
    val windowEnd = minOf(tokens.size, index + CALLBACK_TYPE_LOOKAHEAD)
    val slice = tokens.subList(index, windowEnd).joinToString("") { it.text }
    if (slice.contains("()->")) {
        out.add(ShapeFinding(tok.line, ShapeViolationKind.CALLBACK_TYPE_IN_COLLECTION, "${tok.text}<... () -> ...>"))
    }
}

private fun scanCallbacks(
    tokens: List<Tok>,
    matchingClose: Map<Int, Int>,
    matchingParen: Map<Int, Int>,
    out: MutableList<ShapeFinding>,
) {
    for (i in tokens.indices) {
        inspectCallbackBraceAt(tokens, i, matchingClose, matchingParen, out)
    }
}

private fun inspectCallbackBraceAt(
    tokens: List<Tok>,
    openIdx: Int,
    matchingClose: Map<Int, Int>,
    matchingParen: Map<Int, Int>,
    out: MutableList<ShapeFinding>,
) {
    if (tokens[openIdx].kind != TokKind.LBRACE) return
    val closeIdx = matchingClose[openIdx] ?: return
    val prevIdx = prevSignificant(tokens, openIdx - 1) ?: return
    if (isNonLambdaBlock(tokens, prevIdx, matchingParen)) return

    val site = describeLambdaCallSite(tokens, prevIdx, matchingParen)
    val hasBody = lambdaHasAlgorithmBody(tokens, openIdx, closeIdx)
    if (hasBody && isBodyCheckedCallback(site)) {
        out.add(ShapeFinding(tokens[openIdx].line, ShapeViolationKind.CALLBACK_WITH_BODY, site.label))
    } else if (isStoredCallbackSite(site)) {
        out.add(ShapeFinding(tokens[openIdx].line, ShapeViolationKind.STORED_CALLBACK_LAMBDA, site.label))
    }
}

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

private fun matchBraces(tokens: List<Tok>): Map<Int, Int> {
    val stack = ArrayDeque<Int>()
    val map = mutableMapOf<Int, Int>()
    for (i in tokens.indices) {
        when (tokens[i].kind) {
            TokKind.LBRACE -> stack.addLast(i)
            TokKind.RBRACE -> if (stack.isNotEmpty()) map[stack.removeLast()] = i
            else -> Unit
        }
    }
    return map
}

private fun matchParens(tokens: List<Tok>): Map<Int, Int> {
    val stack = ArrayDeque<Int>()
    val map = mutableMapOf<Int, Int>()
    for (i in tokens.indices) {
        when (tokens[i].kind) {
            TokKind.LPAREN -> stack.addLast(i)
            TokKind.RPAREN -> if (stack.isNotEmpty()) map[i] = stack.removeLast()
            else -> Unit
        }
    }
    return map
}

private fun prevSignificant(
    tokens: List<Tok>,
    start: Int,
): Int? {
    var i = start
    while (i >= 0) {
        if (tokens[i].kind != TokKind.NEWLINE) return i
        i--
    }
    return null
}

private fun nextSignificant(
    tokens: List<Tok>,
    start: Int,
): Int? {
    var i = start
    while (i < tokens.size) {
        if (tokens[i].kind != TokKind.NEWLINE) return i
        i++
    }
    return null
}

private class KotlinLexer(
    private val source: String,
) {
    private val tokens = mutableListOf<Tok>()
    private var i = 0
    private var line = 1

    fun tokenize(): List<Tok> {
        while (i < source.length) {
            step()
        }
        return tokens
    }

    private fun step() {
        val c = source[i]
        when {
            c == '\n' -> {
                tokens.add(Tok(TokKind.NEWLINE, "\n", line))
                line++
                i++
            }
            c == ' ' || c == '\t' || c == '\r' -> i++
            startsWith("//") -> skipLineComment()
            startsWith("/*") -> skipBlockComment()
            startsWith("\"\"\"") -> skipRawString()
            c == '"' -> skipString()
            c == '\'' -> skipCharLiteral()
            c == '`' -> readBacktickIdentifier()
            else -> readCodeToken(c)
        }
    }

    private fun readCodeToken(c: Char) {
        val twoChar = readTwoCharToken()
        if (twoChar != null) {
            tokens.add(twoChar)
            return
        }
        val singleKind = singleCharKind(c)
        if (singleKind != null) {
            tokens.add(Tok(singleKind, c.toString(), line))
            i++
            return
        }
        if (c.isLetter() || c == '_') {
            readWord()
            return
        }
        tokens.add(Tok(TokKind.OTHER, c.toString(), line))
        i++
    }

    private fun readTwoCharToken(): Tok? {
        if (i + 1 >= source.length) return null
        val pair = source.substring(i, i + 2)
        val kind =
            when (pair) {
                "->" -> TokKind.ARROW
                "?.", "?:", "::", "&&", "||" -> TokKind.OTHER
                else -> return null
            }
        i += 2
        return Tok(kind, pair, line)
    }

    private fun readWord() {
        val start = i
        while (i < source.length && (source[i].isLetterOrDigit() || source[i] == '_')) i++
        tokens.add(Tok(TokKind.WORD, source.substring(start, i), line))
    }

    private fun skipLineComment() {
        i += 2
        while (i < source.length && source[i] != '\n') i++
    }

    private fun skipBlockComment() {
        var depth = 1
        i += 2
        while (i < source.length && depth > 0) {
            if (source[i] == '\n') line++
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
        val startLine = line
        i += TRIPLE_QUOTE_LEN
        while (i < source.length && !startsWith("\"\"\"")) {
            if (source[i] == '\n') line++
            i++
        }
        i = minOf(source.length, i + TRIPLE_QUOTE_LEN)
        tokens.add(Tok(TokKind.OTHER, "\"\"", startLine))
    }

    private fun skipString() {
        val startLine = line
        i++
        while (i < source.length && source[i] != '"') {
            if (source[i] == '\\') {
                i += 2
            } else {
                if (source[i] == '\n') line++
                i++
            }
        }
        i = minOf(source.length, i + 1)
        tokens.add(Tok(TokKind.OTHER, "\"\"", startLine))
    }

    private fun skipCharLiteral() {
        val startLine = line
        i++
        while (i < source.length && source[i] != '\'') {
            if (source[i] == '\n') line++
            i += if (source[i] == '\\') 2 else 1
        }
        i = minOf(source.length, i + 1)
        tokens.add(Tok(TokKind.OTHER, "''", startLine))
    }

    private fun readBacktickIdentifier() {
        val start = i
        val startLine = line
        i++
        while (i < source.length && source[i] != '`') {
            if (source[i] == '\n') line++
            i++
        }
        i = minOf(source.length, i + 1)
        tokens.add(Tok(TokKind.WORD, source.substring(start, i), startLine))
    }

    private fun startsWith(prefix: String): Boolean = source.regionMatches(i, prefix, 0, prefix.length)
}

private fun singleCharKind(c: Char): TokKind? =
    when (c) {
        '{' -> TokKind.LBRACE
        '}' -> TokKind.RBRACE
        '(' -> TokKind.LPAREN
        ')' -> TokKind.RPAREN
        ':' -> TokKind.COLON
        '=' -> TokKind.EQ
        '.' -> TokKind.DOT
        ',' -> TokKind.COMMA
        ';' -> TokKind.SEMI
        else -> null
    }

private fun tokenizeKotlin(source: String): List<Tok> = KotlinLexer(source).tokenize()

private const val CALLBACK_TYPE_LOOKAHEAD = 20
private const val TRIPLE_QUOTE_LEN = 3
