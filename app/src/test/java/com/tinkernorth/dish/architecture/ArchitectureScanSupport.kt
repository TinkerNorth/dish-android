// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import java.io.File

internal data class RepoLayout(
    val repoDir: File,
    val appDir: File,
)

internal fun discoverRepoLayout(): RepoLayout {
    val appDir =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(it, File(it, "app")) }
            .first { File(it, "src/main/AndroidManifest.xml").exists() }
    return RepoLayout(repoDir = requireNotNull(appDir.parentFile), appDir = appDir)
}

internal fun RepoLayout.relativePath(file: File): String = file.relativeTo(repoDir).path.replace(File.separatorChar, '/')

internal fun RepoLayout.kotlinSourceDirs(): List<File> =
    appDir
        .resolve("src")
        .listFiles()
        .orEmpty()
        .filter(File::isDirectory)
        .plus(repoDir.resolve("baselineprofile/src/main"))
        .filter(File::exists)

internal fun RepoLayout.allKotlinFiles(): List<File> =
    kotlinSourceDirs()
        .flatMap(::walkKotlinFiles)
        .sortedBy(::relativePath)

internal fun RepoLayout.productionKotlinFiles(): List<File> =
    PRODUCTION_SOURCE_SETS
        .map { name -> appDir.resolve("src/$name") }
        .filter(File::exists)
        .flatMap(::walkKotlinFiles)
        .sortedBy(::relativePath)

internal fun RepoLayout.unitTestSourceDirs(): List<File> =
    appDir
        .resolve("src")
        .listFiles()
        .orEmpty()
        .filter { dir -> dir.isDirectory && dir.name.startsWith("test") }
        .sortedBy(File::getName)

internal fun walkKotlinFiles(dir: File): List<File> =
    dir
        .walkTopDown()
        .filter { file -> file.isFile && file.extension == "kt" }
        .toList()

internal enum class TokKind {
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

internal data class Tok(
    val kind: TokKind,
    val text: String,
    val line: Int,
)

internal fun tokenizeKotlin(source: String): List<Tok> = KotlinLexer(source).tokenize()

internal fun matchBraces(tokens: List<Tok>): Map<Int, Int> {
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

internal fun matchParens(tokens: List<Tok>): Map<Int, Int> {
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

internal fun prevSignificant(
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

internal fun nextSignificant(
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
        // Kotlin raw strings ending with 4+ quotes (e.g. `""""`) keep leading quotes inside the literal.
        while (i < source.length && source[i] == '"') i++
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

private val PRODUCTION_SOURCE_SETS = listOf("main", "github", "play", "amazon", "donate", "storeUpdates")
private const val TRIPLE_QUOTE_LEN = 3
