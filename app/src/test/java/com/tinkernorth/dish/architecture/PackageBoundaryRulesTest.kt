// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Enforces the layer and test-runner boundaries documented in `docs/ARCHITECTURE.md` and `CONTRIBUTING.md`:
 * - `core/` and `composer/` never depend on Android Views/Widgets/Material or `ui/`.
 * - `repository/` and `source/` never depend on `ui/` (except `OpenDish.kt`'s launcher `PendingIntent`).
 * - `hotpath/` never depends on `ui/` and never logs on per-event paths (cold device-registration files allowlisted).
 * - JVM unit tests under `app/src/test*` never use Robolectric or Hilt test runners, and `app/src/test/` carries no Hilt.
 */
class PackageBoundaryRulesTest {
    private val layout = discoverRepoLayout()

    @Test
    fun `production layers respect package dependency and hot-path logging boundaries`() {
        val files = layout.productionKotlinFiles()
        assertTrue("expected to scan production kotlin files", files.size > MIN_PROD_FILES)
        val findings = files.flatMap(::productionFindingsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `rule N3 prohibits raw Native JNI objects outside core jni, hotpath, di, and native adapters`() {
        val files = layout.productionKotlinFiles()
        assertTrue("expected to scan production kotlin files", files.size > MIN_PROD_FILES)
        val findings = files.flatMap(::nativeJniFindingsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `rule N3 catches raw Native object usage in ui and composer while allowing core jni and hotpath`() {
        val bad =
            """
            package com.tinkernorth.dish.ui.main
            import com.tinkernorth.dish.core.jni.SlotReportNative
            fun send() { SlotReportNative.sendText(1, 0, ByteArray(0)) }
            """.trimIndent()
        assertTrue(scanRawNativeCalls("app/src/main/java/com/tinkernorth/dish/ui/main/Bad.kt", bad).isNotEmpty())
        val good =
            """
            package com.tinkernorth.dish.core.jni
            fun send() { SlotReportNative.sendText(1, 0, ByteArray(0)) }
            """.trimIndent()
        assertEquals(emptyList<String>(), scanRawNativeCalls("app/src/main/java/com/tinkernorth/dish/core/jni/Good.kt", good))
    }

    @Test
    fun `jvm unit tests never import Robolectric or Hilt test infrastructure`() {
        val testDirs = layout.unitTestSourceDirs()
        assertTrue("expected to scan unit test source sets", testDirs.isNotEmpty())
        val findings =
            testDirs
                .flatMap(::walkKotlinFiles)
                .sortedBy(layout::relativePath)
                .flatMap(::unitTestFindingsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `core and composer importing ui or android view is caught`() {
        val source =
            """
            package com.tinkernorth.dish.composer
            import android.view.View
            import com.tinkernorth.dish.ui.main.MainActivity
            """.trimIndent()
        val hits = scanProductionBoundaries("app/src/main/java/com/tinkernorth/dish/composer/Bad.kt", source)
        assertEquals(2, hits.size)
    }

    @Test
    fun `hotpath importing ui or Log outside cold registration files is caught`() {
        val source =
            """
            package com.tinkernorth.dish.hotpath.input
            import android.util.Log
            import com.tinkernorth.dish.ui.common.ResendPacer
            """.trimIndent()
        val hits = scanProductionBoundaries("app/src/main/java/com/tinkernorth/dish/hotpath/input/Hot.kt", source)
        assertEquals(2, hits.size)
    }

    @Test
    fun `pure compose ui kit importing ViewModel, Context, or data layers is caught`() {
        val source =
            """
            package com.tinkernorth.dish.ui.kit
            import android.content.Context
            import androidx.lifecycle.ViewModel
            import com.tinkernorth.dish.source.store.DeviceNameStore
            import com.tinkernorth.dish.repository.ControllerRepository
            import com.tinkernorth.dish.hotpath.input.RumbleRouter
            """.trimIndent()
        val hits = scanProductionBoundaries("app/src/main/java/com/tinkernorth/dish/ui/kit/BadKit.kt", source)
        assertEquals(5, hits.size)
    }

    @Test
    fun `unit test importing Robolectric or Hilt is caught`() {
        val source =
            """
            package com.tinkernorth.dish.ui
            import org.robolectric.Robolectric
            import dagger.hilt.android.testing.HiltAndroidRule
            """.trimIndent()
        val hits = scanUnitTestBoundaries("app/src/test/java/com/tinkernorth/dish/ui/BadTest.kt", source)
        assertEquals(2, hits.size)
    }

    private fun productionFindingsInFile(file: File): List<String> = scanProductionBoundaries(layout.relativePath(file), file.readText())

    private fun nativeJniFindingsInFile(file: File): List<String> = scanRawNativeCalls(layout.relativePath(file), file.readText())

    private fun unitTestFindingsInFile(file: File): List<String> = scanUnitTestBoundaries(layout.relativePath(file), file.readText())

    private companion object {
        const val MIN_PROD_FILES = 100
    }
}

internal fun scanProductionBoundaries(
    relativePath: String,
    source: String,
): List<String> {
    val pkg = extractPackageName(source) ?: return emptyList()
    val imports = extractImports(source)
    return when {
        pkg.startsWith("com.tinkernorth.dish.core") || pkg.startsWith("com.tinkernorth.dish.composer") ->
            scanCoreAndComposerImports(relativePath, pkg, imports)
        pkg.startsWith("com.tinkernorth.dish.repository") || pkg.startsWith("com.tinkernorth.dish.source") ->
            scanSourceAndRepoImports(relativePath, pkg, imports)
        pkg.startsWith("com.tinkernorth.dish.hotpath") ->
            scanHotpathBoundaries(relativePath, source, imports)
        pkg.startsWith("com.tinkernorth.dish.ui.kit") ->
            scanUiKitImports(relativePath, pkg, imports)
        else -> emptyList()
    }
}

private fun scanCoreAndComposerImports(
    relativePath: String,
    pkg: String,
    imports: List<String>,
): List<String> =
    imports
        .filter { imp -> CORE_AND_COMPOSER_FORBIDDEN_IMPORTS.any(imp::startsWith) }
        .map { imp -> "$relativePath: $pkg must not import $imp" }

private fun scanSourceAndRepoImports(
    relativePath: String,
    pkg: String,
    imports: List<String>,
): List<String> =
    imports
        .filter { imp -> imp.startsWith("com.tinkernorth.dish.ui.") && !isAllowedSourceUiImport(relativePath, imp) }
        .map { imp -> "$relativePath: $pkg must not import $imp" }

private fun scanHotpathBoundaries(
    relativePath: String,
    source: String,
    imports: List<String>,
): List<String> {
    val findings = mutableListOf<String>()
    val allowsColdLog = relativePath in HOTPATH_COLD_LOG_ALLOWLIST
    for (imp in imports) {
        if (imp.startsWith("com.tinkernorth.dish.ui.")) {
            findings.add("$relativePath: hotpath must not import $imp")
        }
        if (imp == "android.util.Log" && !allowsColdLog) {
            findings.add("$relativePath: per-event hotpath file must not import android.util.Log")
        }
    }
    if (!allowsColdLog && hasFullyQualifiedAndroidLog(source)) {
        findings.add("$relativePath: per-event hotpath file must not call android.util.Log")
    }
    return findings
}

internal fun scanUnitTestBoundaries(
    relativePath: String,
    source: String,
): List<String> {
    val imports = extractImports(source)
    val isMainTestSet = relativePath.startsWith("app/src/test/")
    val findings = mutableListOf<String>()
    for (imp in imports) {
        if (imp.startsWith("org.robolectric.")) {
            findings.add("$relativePath: JVM unit test must not import Robolectric ($imp)")
        } else if (imp.startsWith("dagger.hilt.android.testing.")) {
            findings.add("$relativePath: JVM unit test must not import Hilt test runner ($imp)")
        } else if (isMainTestSet && imp.startsWith("dagger.hilt.")) {
            findings.add("$relativePath: app/src/test must not import Hilt ($imp)")
        }
    }
    return findings
}

internal fun extractPackageName(source: String): String? {
    val tokens = tokenizeKotlin(source)
    for (i in tokens.indices) {
        if (tokens[i].kind == TokKind.WORD && tokens[i].text == "package") {
            return readDottedName(tokens, i + 1)
        }
        if (tokens[i].kind == TokKind.WORD && tokens[i].text == "import") return null
    }
    return null
}

internal fun extractImports(source: String): List<String> {
    val tokens = tokenizeKotlin(source)
    val imports = mutableListOf<String>()
    var i = 0
    while (i < tokens.size) {
        if (tokens[i].kind == TokKind.WORD && tokens[i].text == "import") {
            val name = readDottedName(tokens, i + 1)
            if (name != null) imports.add(name)
        }
        i++
    }
    return imports
}

private fun readDottedName(
    tokens: List<Tok>,
    start: Int,
): String? {
    var idx = nextSignificant(tokens, start) ?: return null
    if (tokens[idx].kind != TokKind.WORD) return null
    val sb = StringBuilder(tokens[idx].text)
    while (idx + 2 < tokens.size && tokens[idx + 1].kind == TokKind.DOT) {
        val part = tokens[idx + 2]
        if (part.kind != TokKind.WORD && part.text != "*") break
        sb.append('.').append(part.text)
        idx += 2
    }
    return sb.toString()
}

private fun isAllowedSourceUiImport(
    relativePath: String,
    imp: String,
): Boolean =
    relativePath == "app/src/main/java/com/tinkernorth/dish/source/notification/OpenDish.kt" &&
        imp == "com.tinkernorth.dish.ui.main.MainActivity"

private fun hasFullyQualifiedAndroidLog(source: String): Boolean {
    val tokens = tokenizeKotlin(source)
    for (i in 0 until tokens.size - QUALIFIED_LOG_TAIL_LEN) {
        if (isQualifiedAndroidLogAt(tokens, i)) return true
    }
    return false
}

private fun isQualifiedAndroidLogAt(
    tokens: List<Tok>,
    index: Int,
): Boolean {
    val prev = prevSignificant(tokens, index - 1)
    if (prev != null && tokens[prev].text == "import") return false
    val matchesPrefix = tokens[index].text == "android" && tokens[index + 1].kind == TokKind.DOT && tokens[index + 2].text == "util"
    return matchesPrefix && tokens[index + 3].kind == TokKind.DOT && tokens[index + 4].text == "Log"
}

private fun scanUiKitImports(
    relativePath: String,
    pkg: String,
    imports: List<String>,
): List<String> =
    imports
        .filter { imp -> UI_KIT_FORBIDDEN_IMPORTS.any(imp::startsWith) }
        .map { imp -> "$relativePath: pure Compose kit $pkg must not import $imp" }

private val UI_KIT_FORBIDDEN_IMPORTS =
    listOf(
        "android.app.",
        "android.content.Context",
        "androidx.lifecycle.ViewModel",
        "androidx.lifecycle.viewmodel.",
        "dagger.",
        "javax.inject.",
        "com.tinkernorth.dish.source.",
        "com.tinkernorth.dish.repository.",
        "com.tinkernorth.dish.hotpath.",
        "com.tinkernorth.dish.composer.",
    )

private val CORE_AND_COMPOSER_FORBIDDEN_IMPORTS =
    listOf(
        "android.view.",
        "android.widget.",
        "androidx.appcompat.",
        "androidx.compose.",
        "com.google.android.material.",
        "com.tinkernorth.dish.ui.",
    )

// Cold lifecycle/device-probe files in hotpath/ that only log on device attach/re-probe, never per-event.
private val HOTPATH_COLD_LOG_ALLOWLIST =
    setOf(
        "app/src/main/java/com/tinkernorth/dish/hotpath/input/PhysicalGamepadRegistry.kt",
        "app/src/main/java/com/tinkernorth/dish/hotpath/overlay/PadTouchpadCapture.kt",
    )

private const val QUALIFIED_LOG_TAIL_LEN = 4

internal fun scanRawNativeCalls(
    relativePath: String,
    source: String,
): List<String> {
    val pkg = extractPackageName(source) ?: return emptyList()
    if (isAllowedRawNativeLocation(relativePath, pkg)) return emptyList()
    val tokens = tokenizeKotlin(source)
    val findings = mutableListOf<String>()
    for (tok in tokens) {
        if (tok.kind == TokKind.WORD && tok.text in FORBIDDEN_RAW_NATIVE_OBJECTS) {
            findings.add("$relativePath:${tok.line}: [N3] must not reference raw ${tok.text} outside core/jni, hotpath, or di")
        }
    }
    return findings
}

private fun isAllowedRawNativeLocation(
    relativePath: String,
    pkg: String,
): Boolean =
    pkg.startsWith("com.tinkernorth.dish.core.jni") ||
        pkg.startsWith("com.tinkernorth.dish.hotpath") ||
        pkg.startsWith("com.tinkernorth.dish.di") ||
        relativePath in RAW_NATIVE_ADAPTER_ALLOWLIST

private val FORBIDDEN_RAW_NATIVE_OBJECTS =
    setOf(
        "SessionNative",
        "SlotReportNative",
        "PhysicalSlotNative",
        "UsbDirectNative",
        "ModelTableNative",
        "InstrumentationNative",
        "ScreenNative",
        "MoonlightNative",
    )

// Non-UI JNI-backing adapters outside core/jni and hotpath; zero ui/ or composer/ entries permitted.
private val RAW_NATIVE_ADAPTER_ALLOWLIST =
    setOf(
        "app/src/main/java/com/tinkernorth/dish/source/connection/DiscoveryGateway.kt",
        "app/src/main/java/com/tinkernorth/dish/core/net/moonlight/MoonlightControlPacket.kt",
        "app/src/main/java/com/tinkernorth/dish/core/net/moonlight/MoonlightHotSealer.kt",
        "app/src/main/java/com/tinkernorth/dish/source/screen/NativeScreenViewers.kt",
        "app/src/main/java/com/tinkernorth/dish/source/connection/moonlight/NativeMoonlightViewer.kt",
        "app/src/main/java/com/tinkernorth/dish/bench/HotPathBenchController.kt",
    )
