// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// A number formatted through the phone's language is written in that language's digits: the
// Moonlight pairing PIN was "%04d".format(n), and on a phone set to Arabic or Persian it was never
// the four ASCII digits the host hashed, so pairing could not succeed. Neither Android lint's
// DefaultLocale nor detekt's ImplicitDefaultLocale sees Kotlin's `"...".format(...)`, so this scan
// holds every %d and floating-point conversion in the app's own sources to a fixed locale, or to
// Locale.getDefault() only where the result goes straight into a view's text.
class NumberFormatLocaleTest {
    private val appDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(it, File(it, "app")) }
            .first { File(it, "src/main/AndroidManifest.xml").exists() }

    private val repoDir: File = requireNotNull(appDir.parentFile)

    private val nonTestSourceDirs: List<File> =
        appDir
            .resolve("src")
            .listFiles()
            .orEmpty()
            .filter { it.isDirectory && !isTestSourceSet(it.name) }
            .plus(repoDir.resolve("baselineprofile/src/main"))

    private fun kotlinSources(): List<File> =
        nonTestSourceDirs.flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }

    private fun relative(file: File): String = file.relativeTo(repoDir).path.replace(File.separatorChar, '/')

    private fun offendersIn(file: File): List<String> =
        numberFormatsOf(file.readText())
            .filterNot(NumberFormat::isLocaleSafe)
            .map { "${relative(file)}: ${it.call}" }

    @Test
    fun `no number in the app's own sources is formatted through the phone's language unless it is shown`() {
        val sources = kotlinSources()
        val offenders = sources.flatMap(::offendersIn)

        assertTrue("the scan read the tree", sources.size > MOST_FILES_A_BROKEN_SCAN_FINDS)
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun `the scan finds every number format that names a locale today`() {
        val withALocale = kotlinSources().flatMap { numberFormatsOf(it.readText()) }.filter { it.locale != null }

        assertTrue("found ${withALocale.size}", withALocale.size >= NUMBER_FORMATS_NAMING_A_LOCALE)
    }

    @Test
    fun `the pairing PIN as it shipped through 2_8_1 is caught`() {
        val shipped =
            """
            private fun randomPin(): String {
                val n = java.security.SecureRandom().nextInt(PIN_RANGE)
                return "%04d".format(n)
            }
            """.trimIndent()

        val found = numberFormatsOf(shipped)

        assertEquals(listOf("\"%04d\".format(n)"), found.map { it.call })
        assertEquals(listOf(false), found.map { it.isLocaleSafe() })
    }

    @Test
    fun `a format string held in a constant is read through the constant`() {
        val source =
            "private const val PIN_FORMAT = \"%04d\"\n" +
                "fun pin(n: Int) = PIN_FORMAT.format(n)\n" +
                "fun clock(h: Int, m: Int) = String.format(Locale.ROOT, PIN_FORMAT, h, m)\n"

        assertEquals(listOf(false, true), numberFormatsOf(source).map { it.isLocaleSafe() })
    }

    @Test
    fun `String format without a locale, on one line or several, is caught`() {
        val oneLine = "val a = String.format(\"%s has %d\", \"pad\", n)"
        val several = "val b =\n    String.format(\n        \"%.1f ms\",\n        latency,\n    )"

        val safe = numberFormatsOf(oneLine + "\n" + several).map { it.isLocaleSafe() }

        assertEquals(listOf(false, false), safe)
    }

    @Test
    fun `a fixed locale makes a format safe, in either form`() {
        val source =
            "val a = String.format(Locale.ROOT, \"%d\", port)\n" +
                "val b = String.format(\n    Locale.US,\n    \"%02d:%02d\",\n    h,\n    m,\n)\n" +
                "val c = \"%.2f\".format(Locale.ENGLISH, ratio)\n"

        assertEquals(listOf(true, true, true), numberFormatsOf(source).map { it.isLocaleSafe() })
    }

    @Test
    fun `the phone's locale is safe only for a number a view shows`() {
        val shown = "label.text = String.format(Locale.getDefault(), \"%d\", seconds)"
        val shownLater = "views?.tvTime?.text =\n    String.format(Locale.getDefault(), \"%d\", left)"
        val setText = "field.setText(String.format(Locale.getDefault(), \"%d\", port))"
        val sent = "val pin = String.format(Locale.getDefault(), \"%04d\", n)"
        val sentToo = "val pin = \"%04d\".format(Locale.getDefault(), n)"
        val passedOn = "val pin = String.format(locale, \"%04d\", n)"

        val safe = listOf(shown, shownLater, setText, sent, sentToo, passedOn).map { numberFormatsOf(it).single().isLocaleSafe() }

        assertEquals(listOf(true, true, true, false, false, false), safe)
    }

    @Test
    fun `hex, text and a literal percent sign are not numbers in the phone's digits`() {
        val source =
            "val a = \"%04x:%04X\".format(vid, pid)\n" +
                "val b = \"%s at %s\".format(name, address)\n" +
                "val c = \"100%%d\".format()\n" +
                "val d = strings.format(R.string.ml_dest_sublabel, address)\n" +
                "val e = dateFormat.format(Date(at))\n"

        assertEquals(emptyList<String>(), numberFormatsOf(source).map { it.call })
    }

    @Test
    fun `only the plain test source sets are tests`() {
        val names = listOf("main", "play", "storeUpdates", "test", "testPlay", "androidTest", "androidTestAmazon")

        assertEquals(listOf(false, false, false, true, true, true, true), names.map(::isTestSourceSet))
    }

    private companion object {
        const val MOST_FILES_A_BROKEN_SCAN_FINDS = 100

        // Eight %d formats name Locale.ROOT or Locale.getDefault(); the ninth, in SteamBleModel, is hex.
        const val NUMBER_FORMATS_NAMING_A_LOCALE = 8
    }
}

private val FIXED_LOCALES = setOf("Locale.ROOT", "Locale.US", "Locale.ENGLISH")
private const val PHONE_LOCALE = "Locale.getDefault()"

// A %d or a floating-point conversion: the ones java.util.Formatter writes in the locale's digits.
private val LOCALIZED_CONVERSION = Regex("""(?<!%)(?:%%)*%(?:\d+\$)?[-#+ 0,(<]*\d*(?:\.\d+)?[dfeEgG]""")
private val CONST_STRING = Regex("""const val ([A-Z][A-Z0-9_]*) = "([^"\\\n]*+(?:\\.[^"\\\n]*+)*+)"""")
private val RECEIVER_FORMAT = Regex(""""([^"\\\n]*+(?:\\.[^"\\\n]*+)*+)"\.format\(|\b([A-Z][A-Z0-9_]*)\.format\(""")
private val STATIC_FORMAT = Regex("""\b(?:java\.lang\.)?String\.format\(""")
private val SHOWN_BY_A_VIEW = Regex("""(?:\.text\s*=|setText\()\s*$""")

private fun isTestSourceSet(name: String): Boolean = name.startsWith("test") || name.startsWith("androidTest")

private class NumberFormat(
    val call: String,
    val locale: String?,
    val isShownByAView: Boolean,
) {
    fun isLocaleSafe(): Boolean {
        val isFixed = locale in FIXED_LOCALES
        val isThePhonesForAView = locale == PHONE_LOCALE && isShownByAView
        return isFixed || isThePhonesForAView
    }
}

private fun numberFormatsOf(text: String): List<NumberFormat> {
    val constants = CONST_STRING.findAll(text).associate { it.groupValues[1] to it.groupValues[2] }
    return receiverFormatsOf(text, constants) + staticFormatsOf(text, constants)
}

private fun receiverFormatsOf(
    text: String,
    constants: Map<String, String>,
): List<NumberFormat> = RECEIVER_FORMAT.findAll(text).mapNotNull { match -> receiverFormat(text, match, constants) }.toList()

private fun receiverFormat(
    text: String,
    match: MatchResult,
    constants: Map<String, String>,
): NumberFormat? {
    val literal = match.groups[1]?.value
    val pattern = literal ?: constants[match.groupValues[2]] ?: return null
    if (!LOCALIZED_CONVERSION.containsMatchIn(pattern)) return null
    val openParen = match.range.last
    val arguments = argumentsFrom(text, openParen)
    val call = text.substring(match.range.first, closingParenOf(text, openParen) + 1)
    val locale = arguments.firstOrNull()?.takeIf { it.startsWith("Locale.") }
    return NumberFormat(call, locale, isShownByAView(text, match.range.first))
}

private fun staticFormatsOf(
    text: String,
    constants: Map<String, String>,
): List<NumberFormat> = STATIC_FORMAT.findAll(text).mapNotNull { match -> staticFormat(text, match, constants) }.toList()

private fun staticFormat(
    text: String,
    match: MatchResult,
    constants: Map<String, String>,
): NumberFormat? {
    val openParen = match.range.last
    val arguments = argumentsFrom(text, openParen)
    val first = arguments.firstOrNull() ?: return null
    val namesALocale = !isAFormatString(first, constants)
    val written = if (namesALocale) arguments.getOrNull(1) else first
    val pattern = written?.let { constants[it] ?: it }
    val isANumberFormat = pattern != null && LOCALIZED_CONVERSION.containsMatchIn(pattern)
    if (!isANumberFormat) return null
    val call = text.substring(match.range.first, closingParenOf(text, openParen) + 1)
    val locale = if (namesALocale) first else null
    return NumberFormat(call, locale, isShownByAView(text, match.range.first))
}

private fun isAFormatString(
    argument: String,
    constants: Map<String, String>,
): Boolean = argument.startsWith("\"") || argument in constants

private fun isShownByAView(
    text: String,
    callStart: Int,
): Boolean = SHOWN_BY_A_VIEW.containsMatchIn(text.substring(0, callStart))

// The top-level arguments of the call whose "(" is at openParen, each trimmed.
private fun argumentsFrom(
    text: String,
    openParen: Int,
): List<String> {
    val closeParen = closingParenOf(text, openParen)
    val inner = text.substring(openParen + 1, closeParen)
    return splitTopLevel(inner).map(String::trim).filter(String::isNotEmpty)
}

private fun closingParenOf(
    text: String,
    openParen: Int,
): Int {
    var depth = 0
    var index = openParen
    var inString = false
    while (index < text.length) {
        val c = text[index]
        val isEscaped = inString && c == '\\'
        if (isEscaped) {
            index += 2
            continue
        }
        if (c == '"') inString = !inString
        if (!inString && c == '(') depth++
        if (!inString && c == ')') depth--
        if (depth == 0) return index
        index++
    }
    return text.length - 1
}

private fun splitTopLevel(inner: String): List<String> {
    val parts = mutableListOf<String>()
    val current = StringBuilder()
    var depth = 0
    var inString = false
    var index = 0
    while (index < inner.length) {
        val c = inner[index]
        val isEscaped = inString && c == '\\'
        if (isEscaped) {
            current.append(c).append(inner.getOrElse(index + 1) { ' ' })
            index += 2
            continue
        }
        if (c == '"') inString = !inString
        if (!inString && (c == '(' || c == '[' || c == '{')) depth++
        if (!inString && (c == ')' || c == ']' || c == '}')) depth--
        val isASeparator = !inString && depth == 0 && c == ','
        if (isASeparator) {
            parts += current.toString()
            current.clear()
        } else {
            current.append(c)
        }
        index++
    }
    parts += current.toString()
    return parts
}
