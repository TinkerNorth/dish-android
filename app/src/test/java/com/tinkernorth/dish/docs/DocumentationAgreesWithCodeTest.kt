// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.docs

import com.tinkernorth.dish.core.net.DISH_PROTOCOL_CURRENT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// A document that repeats a fact the code owns goes stale the day the code moves. Each fact a
// document repeats is read back here and compared with its owner: the protocol number, the
// third-party versions the CMake files pin, the navigation destinations, the design document's
// type and colour tables, and the README's release, links and the blocks it shares word for
// word with the other five READMEs.
class DocumentationAgreesWithCodeTest {
    private val repo: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .first { File(it, "THIRD_PARTY.md").exists() }

    private fun text(path: String): String = File(repo, path).readText()

    private val mainCmake = text("app/src/main/cpp/CMakeLists.txt")
    private val testCmake = text("app/src/test/cpp/CMakeLists.txt")

    @Test
    fun `the contract notes name the protocol the client speaks`() {
        val claimed = protocolClaimedBy(text("docs/contract.md"))

        assertEquals(DISH_PROTOCOL_CURRENT, claimed)
    }

    @Test
    fun `the protocol reader finds the number after implements protocol`() {
        assertEquals(4, protocolClaimedBy("This client implements protocol 4 against it."))
        assertEquals(3, protocolClaimedBy("This client\nimplements protocol 3 against it."))
        assertEquals(null, protocolClaimedBy("This client implements a protocol."))
    }

    @Test
    fun `THIRD_PARTY names the libsodium version both CMake files fetch`() {
        val named = Regex("""libsodium\*\* \(`([0-9.]+)`""").find(text("THIRD_PARTY.md"))?.groupValues?.get(1)

        assertEquals(named, pinnedVersion(mainCmake, "libsodium-"))
        assertEquals(named, pinnedVersion(testCmake, "libsodium-"))
    }

    @Test
    fun `THIRD_PARTY names the libsodium version the hand written header declares`() {
        val named = Regex("""libsodium\*\* \(`([0-9.]+)`""").find(text("THIRD_PARTY.md"))?.groupValues?.get(1)

        assertEquals(named, versionStringOf(mainCmake))
        assertEquals(named, versionStringOf(testCmake))
    }

    @Test
    fun `THIRD_PARTY names the libopus version both CMake files fetch`() {
        val named = Regex("""libopus\*\* \(`opus-([0-9.]+)`""").find(text("THIRD_PARTY.md"))?.groupValues?.get(1)

        assertEquals(named, pinnedVersion(mainCmake, "opus-"))
        assertEquals(named, pinnedVersion(testCmake, "opus-"))
    }

    @Test
    fun `THIRD_PARTY names the googletest version the host CMake fetches`() {
        val named = Regex("""googletest\*\* \(`([0-9.]+)`""").find(text("THIRD_PARTY.md"))?.groupValues?.get(1)
        val fetched = Regex("""refs/tags/v([0-9.]+)\.tar\.gz""").find(testCmake)?.groupValues?.get(1)

        assertEquals(named, fetched)
    }

    @Test
    fun `the two CMake files fetch libsodium and libopus by the same hash`() {
        assertEquals(hashOf(mainCmake, "libsodium-"), hashOf(testCmake, "libsodium-"))
        assertEquals(hashOf(mainCmake, "opus-"), hashOf(testCmake, "opus-"))
    }

    @Test
    fun `the design document lists exactly the destinations the navigation graph declares`() {
        val declared = destinationsOf(text("app/src/main/res/navigation/nav_graph.xml"))
        val documented = destinationsDocumentedIn(text("DESIGN.md"))

        assertTrue("the graph was read", declared.size >= FEWEST_DESTINATIONS)
        assertEquals(declared, documented)
    }

    @Test
    fun `the destination reader takes activity ids from the graph and table rows from the document`() {
        val graph =
            """
            <navigation android:id="@+id/nav_graph">
                <activity android:id="@+id/mainActivity" android:name="a.B" />
                <activity
                    android:id="@+id/helpActivity"
                    android:name="a.C" />
            </navigation>
            """.trimIndent()
        val table =
            """
            | Destination | Activity | Args |
            |---|---|---|
            | `mainActivity` (start) | `MainActivity` | none |
            | `helpActivity` | `HelpActivity` | none |
            """.trimIndent()

        assertEquals(setOf("mainActivity", "helpActivity"), destinationsOf(graph))
        assertEquals(setOf("mainActivity", "helpActivity"), destinationsDocumentedIn(table))
    }

    @Test
    fun `the design document's type table states what each text appearance declares`() {
        val dimens = dimensIn(text(DIMENS) + text(DIMEN_PRIMITIVES))
        val declared = typeDeclaredBy(text(TEXT_APPEARANCES), dimens)
        val documented = typeLinesIn(text("DESIGN.md")).map(::typeRowOf)

        assertTrue("the styles were read", declared.size >= FEWEST_TEXT_APPEARANCES)
        assertEquals(declared, documented.toSet())
    }

    @Test
    fun `every row of the design document's colour table maps its token as the colour files do`() {
        val day = coloursIn(text(COLOURS)) + coloursIn(text(DONATE_COLOURS))
        val night = day + coloursIn(text(NIGHT_COLOURS)) + coloursIn(text(DONATE_NIGHT_COLOURS))
        val lines = colourLinesIn(text("DESIGN.md"))
        val unreadable = lines.filter { colourRowOf(it) == null }
        val rows = lines.mapNotNull(::colourRowOf)

        assertTrue("every row names one token and its primitives: $unreadable", unreadable.isEmpty())
        assertTrue("the table was read", rows.size >= FEWEST_DOCUMENTED_COLOURS)
        for (row in rows) {
            assertEquals("${row.token} by day", REFERENCE + row.day, day[row.token])
            assertEquals("${row.token} by night", REFERENCE + row.night, night[row.token])
        }
    }

    @Test
    fun `the type readers take each style from the resources and each row from the document`() {
        val styles =
            """
            <style name="TextAppearance.Dish.Hero" parent="">
                <item name="android:textSize">@dimen/text_hero</item>
                <item name="android:textColor">@color/colorLowPowerText</item>
                <item name="android:fontFamily">sans-serif-light</item>
                <item name="android:textStyle">normal</item>
                <item name="android:letterSpacing">0.04</item>
            </style>
            <style name="TextAppearance.Dish.Title" parent="">
                <item name="android:textSize">@dimen/text_15</item>
                <item name="android:textColor">@color/colorOnSurface</item>
                <item name="android:fontFamily">sans-serif-medium</item>
                <item name="android:textStyle">normal</item>
                <item name="android:lineSpacingMultiplier">1.3</item>
            </style>
            """.trimIndent()
        val dimens =
            """
            <dimen name="text_hero">@dimen/text_48</dimen>
            <dimen name="text_48">48sp</dimen>
            <dimen name="text_15">15sp</dimen>
            """.trimIndent()
        val table =
            """
            | Style | size | color | family | weight | spacing | line × |
            |---|---|---|---|---|---|---|
            | `Hero` | 48sp | low-power text | sans-serif-light | normal | 0.04 | none |
            | `Title` | 15sp | on-surface | sans-serif-medium | normal | none | 1.3 |
            """.trimIndent()
        val hero = TypeRow("Hero", "48sp", "colorLowPowerText", "sans-serif-light", "normal", "0.04", NONE)
        val title = TypeRow("Title", "15sp", "colorOnSurface", "sans-serif-medium", "normal", NONE, "1.3")

        assertEquals(setOf(hero, title), typeDeclaredBy(styles, dimensIn(dimens)))
        assertEquals(listOf(hero, title), typeLinesIn(table).map(::typeRowOf))
    }

    @Test
    fun `the colour reader takes a row's two primitives, the day's for a night that keeps it, and no shared row`() {
        val table =
            """
            | Token | Light | Dark | Role |
            |---|---|---|---|
            | `colorMuted` | `slate_500` | `slate_300` | secondary text |
            | `colorError` | `red_500` | (same) | status |
            | `colorSuccess` / `colorError` | severity primitives | (same) | status |
            """.trimIndent()
        val muted = ColourRow("colorMuted", "slate_500", "slate_300")
        val error = ColourRow("colorError", "red_500", "red_500")

        assertEquals(listOf(muted, error, null), colourLinesIn(table).map(::colourRowOf))
    }

    @Test
    fun `the design document lists every size and text size on the scale, and no other`() {
        val declared = dimensIn(text(DIMEN_PRIMITIVES)).keys
        val document = text("DESIGN.md")

        assertEquals(declared.filter { it.startsWith(DP_PREFIX) }.toSet(), scaleListedIn(document, "dp").toSet())
        assertEquals(declared.filter { it.startsWith(SP_PREFIX) }.toSet(), scaleListedIn(document, "sp").toSet())
    }

    @Test
    fun `the design document lists the sizes only the donate screens use`() {
        val declared = dimensIn(text(DONATE_DIMEN_PRIMITIVES)).keys

        assertEquals(declared, scaleListedIn(text("DESIGN.md"), "donate dp").toSet())
    }

    @Test
    fun `the scale reader takes each name of a list that runs over lines, and none for a scale the document lacks`() {
        val document =
            """
            - dp scale: `size_1, _2,
              _40` (literal dp value in name).
            - sp scale: `text_10, _48` (`text_48` is the low-power clock).
            """.trimIndent()

        assertEquals(listOf("size_1", "size_2", "size_40"), scaleListedIn(document, "dp"))
        assertEquals(listOf("text_10", "text_48"), scaleListedIn(document, "sp"))
        assertEquals(emptyList<String>(), scaleListedIn(document, "donate dp"))
    }

    @Test
    fun `every XML and Kotlin file the design document names is in the app`() {
        val files =
            File(repo, "app/src")
                .walkTopDown()
                .filter(File::isFile)
                .map(File::getName)
                .toSet()

        assertEquals(emptyList<String>(), appFilesNamedIn(text("DESIGN.md")).filterNot { it in files })
    }

    @Test
    fun `every semantic dimen, widget style, drawable, string, resource folder, and path in DESIGN exists in app resources`() {
        val document = text("DESIGN.md")
        val resDirs =
            File(repo, "app/src")
                .listFiles()
                .orEmpty()
                .map { File(it, "res") }
                .filter(File::isDirectory)
        val dimens = collectResourceNames(resDirs, DIMEN)
        val styles = collectResourceNames(resDirs, ANY_STYLE)
        val strings = collectResourceNames(resDirs, STRING_RES)
        val drawables = collectResourceFileStems(resDirs, "drawable")
        val layouts = collectResourceFileStems(resDirs, "layout")
        val folders =
            resDirs
                .flatMap { resDir ->
                    resDir
                        .listFiles()
                        .orEmpty()
                        .filter(File::isDirectory)
                        .map(File::getName)
                }.toSet()
        val relResPaths = collectRelativeResPaths(resDirs)

        assertEquals(
            "stale semantic dimen names in DESIGN.md",
            emptyList<String>(),
            semanticDimensDocumentedIn(document).filterNot { it in dimens },
        )
        assertEquals(
            "stale Widget.Dish.* styles in DESIGN.md",
            emptyList<String>(),
            widgetStylesNamedIn(document).filterNot { it in styles },
        )
        assertEquals(
            "stale drawables in DESIGN.md",
            emptyList<String>(),
            drawablesNamedIn(document).filterNot { it in drawables },
        )
        assertEquals(
            "stale string keys in DESIGN.md",
            emptyList<String>(),
            stringKeysNamedIn(document).filterNot { it in strings || it in layouts },
        )
        assertEquals(
            "stale resource folders in DESIGN.md",
            emptyList<String>(),
            resourceFoldersNamedIn(document).filterNot { it in folders },
        )
        assertEquals(
            "stale resource subpaths in DESIGN.md table",
            emptyList<String>(),
            whereEverythingLivesResSubpathsIn(document).filterNot { it in relResPaths },
        )
    }

    @Test
    fun `the design resource readers extract semantic dimens, styles, drawables, strings, and folders accurately`() {
        val sample =
            """
            | Group | Names |
            |---|---|
            | icon sizes | `icon_dot[_lg]` |
            | chip | `chip_padding_horizontal/_vertical`, `chip_margin_end` |

            Use `Widget.Dish.StatusDot.Small` with `bg_pair_pin_field`, `donate_bar_ask`, and `layout-sw600dp`.
            Ignore placeholders like `Widget.Dish.X` and wildcards like `donate_why_*`.

            | Concern | File |
            |---|---|
            | Button styles + themes | `app/src/main/res/values/themes.xml` (+ `values-night/themes.xml`) |
            """.trimIndent()

        assertEquals(
            listOf("icon_dot", "icon_dot_lg", "chip_padding_horizontal", "chip_padding_vertical", "chip_margin_end"),
            semanticDimensDocumentedIn(sample),
        )
        assertEquals(listOf("Widget.Dish.StatusDot.Small"), widgetStylesNamedIn(sample))
        assertEquals(listOf("bg_pair_pin_field"), drawablesNamedIn(sample))
        assertEquals(listOf("donate_bar_ask"), stringKeysNamedIn(sample))
        assertEquals(listOf("layout-sw600dp", "values-night"), resourceFoldersNamedIn(sample))
        assertEquals(listOf("values/themes.xml", "values-night/themes.xml"), whereEverythingLivesResSubpathsIn(sample))
    }

    @Test
    fun `the file reader takes the names in code marks, and neither a pattern nor a build script`() {
        val document = "`res/color/a_b.xml`, `C.kt` (`*_primitives.xml`, `app/build.gradle.kts`), plain.xml"

        assertEquals(listOf("a_b.xml", "C.kt"), appFilesNamedIn(document))
    }

    @Test
    fun `the README names the newest released version in the CHANGELOG`() {
        val released = newestReleasedIn(text("CHANGELOG.md"))

        assertTrue("the CHANGELOG has a released heading", released != null)
        assertEquals(released, currentReleaseNamedBy(text("README.md")))
    }

    @Test
    fun `every relative link in the README points at a file in the repository`() {
        val links = relativeLinksIn(text("README.md"))
        val missing = links.filterNot { File(repo, it).exists() }

        assertTrue("the README links to files", links.isNotEmpty())
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun `the README carries every block the family shares word for word`() {
        val blocks = sharedBlocksIn(text(SHARED_BLOCKS))
        val readme = text("README.md")

        assertTrue("the shared blocks were read", blocks.size >= FEWEST_SHARED_BLOCKS)
        assertEquals(emptyList<String>(), blocks.filterNot { it in readme })
    }

    @Test
    fun `the README readers find the version, the relative links and the shared blocks`() {
        val changelog = "## [Unreleased]\n\n## [2.7.0] - 2026-11-23\n\n## [2.6.1] - 2026-11-19\n"
        val readme =
            """
            Dish for Android 2.7.0 is the current release.
            [SECURITY.md](SECURITY.md), [site](https://dish.tinkernorth.com), [mail](mailto:a@b.c),
            [top](#download), [arch](docs/ARCHITECTURE.md#pipeline)
            <img src="play/a.png" width="260"> <img src="https://example.com/b.png">
            """.trimIndent()
        val fixture = "first\nblock\n\n<!-- shared block -->\n\nsecond block\n"

        assertEquals("2.7.0", newestReleasedIn(changelog))
        assertEquals("2.7.0", currentReleaseNamedBy(readme))
        assertEquals(listOf("SECURITY.md", "docs/ARCHITECTURE.md", "play/a.png"), relativeLinksIn(readme))
        assertEquals(listOf("first\nblock", "second block"), sharedBlocksIn(fixture))
    }

    private companion object {
        const val FEWEST_DESTINATIONS = 15
        const val FEWEST_SHARED_BLOCKS = 7
        const val FEWEST_TEXT_APPEARANCES = 15
        const val FEWEST_DOCUMENTED_COLOURS = 10
        const val SHARED_BLOCKS = "app/src/test/resources/readme/shared-blocks.md"
        const val TEXT_APPEARANCES = "app/src/main/res/values/text_appearance.xml"
        const val DIMENS = "app/src/main/res/values/dimens.xml"
        const val DIMEN_PRIMITIVES = "app/src/main/res/values/dimens_primitives.xml"
        const val DONATE_DIMEN_PRIMITIVES = "app/src/donate/res/values/dimens_primitives.xml"
        const val DP_PREFIX = "size_"
        const val SP_PREFIX = "text_"
        const val COLOURS = "app/src/main/res/values/colors.xml"
        const val NIGHT_COLOURS = "app/src/main/res/values-night/colors.xml"
        const val DONATE_COLOURS = "app/src/donate/res/values/colors.xml"
        const val DONATE_NIGHT_COLOURS = "app/src/donate/res/values-night/colors.xml"
    }
}

private data class TypeRow(
    val style: String,
    val size: String,
    val colour: String,
    val family: String,
    val weight: String,
    val letterSpacing: String,
    val lineSpacing: String,
)

private data class ColourRow(
    val token: String,
    val day: String,
    val night: String,
)

private const val TYPE_HEADER = "| Style | size | color | family | weight | spacing | line × |"
private const val COLOUR_HEADER = "| Token | Light | Dark | Role |"
private const val STYLE_PREFIX = "TextAppearance.Dish."
private const val DIMEN_REFERENCE = "@dimen/"
private const val REFERENCE = "@color/"
private const val NONE = "none"

private val STYLE = Regex("""<style name="${Regex.escape(STYLE_PREFIX)}([\w.]+)"[^>]*>(.*?)</style>""", RegexOption.DOT_MATCHES_ALL)
private val ANY_STYLE = Regex("""<style name="([\w.]+)"""")
private val STRING_RES = Regex("""<string name="(\w+)"""")
private val ITEM = Regex("""<item name="android:(\w+)">([^<]*)</item>""")
private val DIMEN = Regex("""<dimen name="(\w+)">\s*([^<\s]+)\s*</dimen>""")
private val COLOUR = Regex("""<color name="(\w+)">([^<]+)</color>""")
private val TYPE_ROW =
    Regex(
        """^\|\s*`([\w.]+)`\s*\|\s*(\d+sp)\s*\|\s*([\w -]+?)\s*\|\s*([\w-]+)\s*\|\s*(\w+)\s*\|\s*([\w.]+)\s*\|\s*([\w.]+)\s*\|$""",
    )
private val COLOUR_ROW = Regex("""^\|\s*`(color\w+)`\s*\|\s*`(\w+)`\s*\|\s*(?:`(\w+)`|\(same\))\s*\|[^|]*\|$""")

private fun tokenNamed(words: String): String =
    "color" + words.split('-', ' ').joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }

private fun tableLinesAfter(
    document: String,
    header: String,
): List<String> =
    document
        .substringAfter(header)
        .lineSequence()
        .drop(2)
        .takeWhile { it.startsWith("|") }
        .toList()

private fun typeLinesIn(document: String): List<String> = tableLinesAfter(document, TYPE_HEADER)

private fun scaleListedIn(
    document: String,
    scale: String,
): List<String> {
    val list = Regex("""^- ${Regex.escape(scale)} scale: `([^`]+)`""", RegexOption.MULTILINE)
    val names =
        list
            .find(document)
            ?.groupValues
            ?.get(1)
            ?.split(',')
            ?.map(String::trim)
            .orEmpty()
    val prefix = names.firstOrNull()?.substringBefore('_').orEmpty()
    return names.map { if (it.startsWith('_')) prefix + it else it }
}

private fun typeRowOf(line: String): TypeRow? {
    val cells = TYPE_ROW.find(line)?.groupValues ?: return null
    return TypeRow(cells[1], cells[2], tokenNamed(cells[3]), cells[4], cells[5], cells[6], cells[7])
}

private fun dimensIn(xml: String): Map<String, String> = DIMEN.findAll(xml).associate { it.groupValues[1] to it.groupValues[2] }

private fun resolvedDimen(
    value: String,
    dimens: Map<String, String>,
): String {
    val named = value.removePrefix(DIMEN_REFERENCE)
    val isAReference = named != value
    return if (isAReference) resolvedDimen(checkNotNull(dimens[named]) { "no dimen named $named" }, dimens) else value
}

private fun typeDeclaredBy(
    xml: String,
    dimens: Map<String, String>,
): Set<TypeRow> =
    STYLE
        .findAll(xml)
        .map { style ->
            val items = ITEM.findAll(style.groupValues[2]).associate { it.groupValues[1] to it.groupValues[2] }
            TypeRow(
                style = style.groupValues[1],
                size = resolvedDimen(items["textSize"] ?: NONE, dimens),
                colour = (items["textColor"] ?: NONE).removePrefix(REFERENCE),
                family = items["fontFamily"] ?: NONE,
                weight = items["textStyle"] ?: NONE,
                letterSpacing = items["letterSpacing"] ?: NONE,
                lineSpacing = items["lineSpacingMultiplier"] ?: NONE,
            )
        }.toSet()

private fun colourLinesIn(document: String): List<String> = tableLinesAfter(document, COLOUR_HEADER)

private fun colourRowOf(line: String): ColourRow? {
    val cells = COLOUR_ROW.find(line)?.groupValues ?: return null
    val day = cells[2]
    val night = cells[3].ifEmpty { day }
    return ColourRow(cells[1], day, night)
}

private fun coloursIn(xml: String): Map<String, String> = COLOUR.findAll(xml).associate { it.groupValues[1] to it.groupValues[2].trim() }

private fun appFilesNamedIn(document: String): List<String> =
    Regex("""`([^`\n]+)`""")
        .findAll(document)
        .flatMap { Regex("""(?<![*\w-])[\w-]+\.(?:xml|kt)\b""").findAll(it.groupValues[1]) }
        .map { it.value }
        .toList()

private fun collectResourceNames(
    resDirs: List<File>,
    regex: Regex,
): Set<String> =
    resDirs
        .flatMap { it.walkTopDown().filter { f -> f.isFile && f.extension == "xml" }.toList() }
        .flatMap { file -> regex.findAll(file.readText()).map { it.groupValues[1] }.toList() }
        .toSet()

private fun collectResourceFileStems(
    resDirs: List<File>,
    folderPrefix: String,
): Set<String> =
    resDirs
        .flatMap { it.listFiles().orEmpty().filter { dir -> dir.isDirectory && dir.name.startsWith(folderPrefix) } }
        .flatMap { dir ->
            dir
                .listFiles()
                .orEmpty()
                .filter(File::isFile)
                .map(File::nameWithoutExtension)
        }.toSet()

private fun collectRelativeResPaths(resDirs: List<File>): Set<String> =
    resDirs
        .flatMap { rd ->
            rd
                .walkTopDown()
                .filter(File::isFile)
                .map { it.relativeTo(rd).path.replace('\\', '/') }
                .toList()
        }.toSet()

private fun semanticDimensDocumentedIn(document: String): List<String> =
    tableLinesAfter(document, "| Group | Names |")
        .flatMap { line ->
            val namesCell = line.split('|').getOrNull(2).orEmpty()
            Regex("""`([^`\n]+)`""")
                .findAll(namesCell)
                .flatMap { expandShorthandDimen(it.groupValues[1]) }
                .toList()
        }

private fun expandShorthandDimen(token: String): List<String> {
    val bracket = Regex("""^(\w+)\[(_\w+)]$""").matchEntire(token)
    if (bracket != null) return listOf(bracket.groupValues[1], bracket.groupValues[1] + bracket.groupValues[2])
    if ('/' in token && !token.contains(' ')) {
        val parts = token.split('/')
        val first = parts.first()
        val prefix = first.substringBeforeLast('_', missingDelimiterValue = "")
        if (prefix.isNotEmpty()) {
            return listOf(first) + parts.drop(1).map { suffix -> prefix + suffix }
        }
    }
    return if (Regex("""^[a-z][a-z0-9_]+$""").matches(token)) listOf(token) else emptyList()
}

private fun widgetStylesNamedIn(document: String): List<String> =
    codeTokensIn(document)
        .filter { Regex("""^Widget\.Dish\.[A-Za-z0-9_.]+$""").matches(it) && it != "Widget.Dish.X" }
        .distinct()

private fun drawablesNamedIn(document: String): List<String> =
    codeTokensIn(document)
        .filter { Regex("""^(?:bg|ic|dot)_[a-z0-9_]+$""").matches(it) }
        .distinct()

private fun stringKeysNamedIn(document: String): List<String> =
    codeTokensIn(document)
        .filter { Regex("""^(?:donate|settings)_[a-z0-9_]+$""").matches(it) }
        .distinct()

private fun resourceFoldersNamedIn(document: String): List<String> =
    codeTokensIn(document)
        .filter { Regex("""^(?:values|layout|drawable|color|anim|interpolator)-[a-z0-9-]+$""").matches(it) }
        .distinct()

private fun whereEverythingLivesResSubpathsIn(document: String): List<String> =
    tableLinesAfter(document, "| Concern | File |")
        .flatMap { line ->
            Regex("""`([^`\n]+)`""")
                .findAll(line)
                .flatMap {
                    Regex("""(?:values|layout|drawable|color|anim|interpolator|navigation)(?:-[a-z0-9-]+)?/[\w.-]+""")
                        .findAll(it.groupValues[1])
                }.map { it.value }
                .filterNot { '*' in it }
                .toList()
        }.distinct()

private fun codeTokensIn(document: String): List<String> =
    Regex("""`([^`\n]+)`""")
        .findAll(document)
        .flatMap { Regex("""[A-Za-z][A-Za-z0-9_.*-]+""").findAll(it.groupValues[1]) }
        .map { it.value }
        .filterNot { it.endsWith("*") }
        .toList()

private fun newestReleasedIn(changelog: String): String? =
    Regex("""^## \[(\d+\.\d+\.\d+)]""", RegexOption.MULTILINE).find(changelog)?.groupValues?.get(1)

private fun currentReleaseNamedBy(readme: String): String? =
    Regex("""Dish for Android (\d+\.\d+\.\d+) is the current release""").find(readme)?.groupValues?.get(1)

private fun relativeLinksIn(readme: String): List<String> =
    Regex("""]\(([^)\s]+)\)|<img\s[^>]*?src="([^"]+)"""")
        .findAll(readme)
        .map { match -> match.groupValues.drop(1).first { it.isNotEmpty() } }
        .filterNot { it.startsWith("#") || Regex("""^[a-z]+:""").containsMatchIn(it) }
        .map { it.substringBefore('#') }
        .toList()

private fun sharedBlocksIn(fixture: String): List<String> =
    fixture
        .split("<!-- shared block -->")
        .map { it.trim() }
        .filter { it.isNotEmpty() }

private fun protocolClaimedBy(document: String): Int? =
    Regex("""implements\s+protocol\s+(\d+)""")
        .find(document)
        ?.groupValues
        ?.get(1)
        ?.toInt()

private fun pinnedVersion(
    cmake: String,
    artifact: String,
): String? =
    Regex("""$artifact([0-9]+\.[0-9]+(?:\.[0-9]+)?)(?:-stable)?\.tar\.gz""")
        .find(cmake)
        ?.groupValues
        ?.get(1)

private fun versionStringOf(cmake: String): String? = Regex("""SODIUM_VERSION_STRING \\"([0-9.]+)\\"""").find(cmake)?.groupValues?.get(1)

private fun hashOf(
    cmake: String,
    artifact: String,
): String? =
    Regex("""$artifact[0-9.]+(?:-stable)?\.tar\.gz[\s\S]*?URL_HASH SHA256=([0-9a-f]{64})""")
        .find(cmake)
        ?.groupValues
        ?.get(1)

private fun destinationsOf(graph: String): Set<String> =
    Regex("""<activity\s[^>]*?android:id="@\+id/(\w+)"""")
        .findAll(graph)
        .map { it.groupValues[1] }
        .toSet()

private fun destinationsDocumentedIn(document: String): Set<String> =
    tableLinesAfter(document, "| Destination | Activity | Args |")
        .mapNotNull { Regex("""^\|\s*`(\w+)`""").find(it)?.groupValues?.get(1) }
        .toSet()
