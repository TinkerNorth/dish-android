// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Enforces Round-4 Layer Purification guardrails (`N1`, `N2`, `N9`, `N10`) with zero allowlist entries:
 * - **N1:** `core/` is a strict DAG leaf (never imports upward layers, `R`, or Android runtime).
 * - **N2:** `composer/` is pure Android-free Kotlin, and `runtime/` never depends on `ui/`.
 * - **N9:** `@Composable` files under `ui/screens/` and `ui/main/` never import stateful `source.*` or `repository.*`.
 * - **N10:** Hardcoded `Dispatchers.*` singletons are restricted strictly to `di/`.
 */
class LayerPurificationRulesTest {
    private val layout = discoverRepoLayout()

    @Test
    fun `rule N1 enforces strict DAG leaf purity across core`() {
        val files = layout.productionKotlinFiles()
        assertTrue("expected to scan production kotlin files", files.size > MIN_PROD_FILES)
        val findings = files.flatMap(::coreDagFindingsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `rule N1 catches upward layer, R, and Android runtime imports in core while allowing annotations`() {
        val bad =
            """
            package com.tinkernorth.dish.core.net
            import android.util.Log
            import com.tinkernorth.dish.R
            import com.tinkernorth.dish.composer.ConnectionSummary
            import com.tinkernorth.dish.repository.SatellitePinRepository
            import com.tinkernorth.dish.source.connection.MdnsDiscovery
            import com.tinkernorth.dish.di.IoDispatcher
            """.trimIndent()
        assertEquals(6, scanCoreDagBoundaries("app/src/main/java/com/tinkernorth/dish/core/net/Bad.kt", bad).size)

        val good =
            """
            package com.tinkernorth.dish.core.model
            import androidx.annotation.DrawableRes
            import com.tinkernorth.dish.core.input.GamepadProfile
            """.trimIndent()
        assertEquals(emptyList<String>(), scanCoreDagBoundaries("app/src/main/java/com/tinkernorth/dish/core/model/Good.kt", good))
    }

    @Test
    fun `rule N2 enforces pure Android-free composer and runtime isolation from ui`() {
        val files = layout.productionKotlinFiles()
        assertTrue("expected to scan production kotlin files", files.size > MIN_PROD_FILES)
        val findings = files.flatMap(::composerAndRuntimeFindingsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `rule N2 catches Android, R, di, and runtime imports in composer and ui imports in runtime`() {
        val badComposer =
            """
            package com.tinkernorth.dish.composer
            import android.content.Context
            import androidx.lifecycle.LifecycleOwner
            import com.tinkernorth.dish.R
            import com.tinkernorth.dish.di.MainDispatcher
            import com.tinkernorth.dish.runtime.StreamingLifecycle
            """.trimIndent()
        assertEquals(
            5,
            scanComposerAndRuntimeBoundaries("app/src/main/java/com/tinkernorth/dish/composer/Bad.kt", badComposer).size,
        )

        val badRuntime =
            """
            package com.tinkernorth.dish.runtime
            import com.tinkernorth.dish.ui.main.MainActivity
            """.trimIndent()
        assertEquals(
            1,
            scanComposerAndRuntimeBoundaries("app/src/main/java/com/tinkernorth/dish/runtime/Bad.kt", badRuntime).size,
        )
    }

    @Test
    fun `rule N9 prohibits stateful source and repository imports in Composable UI files`() {
        val files = layout.productionKotlinFiles()
        assertTrue("expected to scan production kotlin files", files.size > MIN_PROD_FILES)
        val findings = files.flatMap(::composableDataImportsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `rule N9 catches source and repository imports in Composable files while allowing non-Composable files`() {
        val badComposable =
            """
            package com.tinkernorth.dish.ui.screens
            import androidx.compose.runtime.Composable
            import com.tinkernorth.dish.source.screen.ScreenController
            import com.tinkernorth.dish.repository.AppArtRepository
            @Composable fun BadScreen() {}
            """.trimIndent()
        assertEquals(
            2,
            scanComposableDataImports("app/src/main/java/com/tinkernorth/dish/ui/screens/BadScreen.kt", badComposable).size,
        )

        val okNonComposable =
            """
            package com.tinkernorth.dish.ui.screens
            import com.tinkernorth.dish.source.screen.ScreenController
            class HelperVm(val sc: ScreenController)
            """.trimIndent()
        assertEquals(
            emptyList<String>(),
            scanComposableDataImports("app/src/main/java/com/tinkernorth/dish/ui/screens/HelperVm.kt", okNonComposable),
        )
    }

    @Test
    fun `rule N10 prohibits hardcoded Dispatchers singletons outside di`() {
        val files = layout.productionKotlinFiles()
        assertTrue("expected to scan production kotlin files", files.size > MIN_PROD_FILES)
        val findings = files.flatMap(::dispatchersInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `rule N10 catches hardcoded Dispatchers outside di while ignoring comments and allowing di`() {
        val bad =
            """
            package com.tinkernorth.dish.source.usb
            import kotlinx.coroutines.Dispatchers
            fun run() = Dispatchers.IO
            """.trimIndent()
        assertTrue(scanHardcodedDispatchers("app/src/main/java/com/tinkernorth/dish/source/usb/Bad.kt", bad).isNotEmpty())

        val commentOnly =
            """
            package com.tinkernorth.dish.core.net
            // Blocking. Call on Dispatchers.IO.
            fun run() = Unit
            """.trimIndent()
        assertEquals(
            emptyList<String>(),
            scanHardcodedDispatchers("app/src/main/java/com/tinkernorth/dish/core/net/Ok.kt", commentOnly),
        )

        val inDi =
            """
            package com.tinkernorth.dish.di
            import kotlinx.coroutines.Dispatchers
            fun io() = Dispatchers.IO
            """.trimIndent()
        assertEquals(
            emptyList<String>(),
            scanHardcodedDispatchers("app/src/main/java/com/tinkernorth/dish/di/AppModule.kt", inDi),
        )
    }

    private fun coreDagFindingsInFile(file: File): List<String> = scanCoreDagBoundaries(layout.relativePath(file), file.readText())

    private fun composerAndRuntimeFindingsInFile(file: File): List<String> =
        scanComposerAndRuntimeBoundaries(layout.relativePath(file), file.readText())

    private fun composableDataImportsInFile(file: File): List<String> =
        scanComposableDataImports(layout.relativePath(file), file.readText())

    private fun dispatchersInFile(file: File): List<String> = scanHardcodedDispatchers(layout.relativePath(file), file.readText())

    private companion object {
        const val MIN_PROD_FILES = 100
    }
}

internal fun scanCoreDagBoundaries(
    relativePath: String,
    source: String,
): List<String> {
    val pkg = extractPackageName(source) ?: return emptyList()
    if (!pkg.startsWith("com.tinkernorth.dish.core")) return emptyList()
    val inCoreJni = pkg.startsWith("com.tinkernorth.dish.core.jni")
    return extractImports(source)
        .filter { imp -> isForbiddenCoreImport(imp, inCoreJni) }
        .map { imp -> "$relativePath: [N1] $pkg must not import $imp" }
}

private fun isForbiddenCoreImport(
    imp: String,
    inCoreJni: Boolean,
): Boolean {
    if (imp.startsWith("androidx.annotation.")) return false
    if (inCoreJni && imp in CORE_JNI_ALLOWED_ANDROID_IMPORTS) return false
    return imp == "com.tinkernorth.dish.R" || CORE_FORBIDDEN_PREFIXES.any(imp::startsWith)
}

internal fun scanComposerAndRuntimeBoundaries(
    relativePath: String,
    source: String,
): List<String> {
    val pkg = extractPackageName(source) ?: return emptyList()
    val imports = extractImports(source)
    return when {
        pkg.startsWith("com.tinkernorth.dish.composer") ->
            imports
                .filter { imp -> imp == "com.tinkernorth.dish.R" || COMPOSER_FORBIDDEN_PREFIXES.any(imp::startsWith) }
                .map { imp -> "$relativePath: [N2] pure composer $pkg must not import $imp" }
        pkg.startsWith("com.tinkernorth.dish.runtime") ->
            imports
                .filter { imp -> imp.startsWith("com.tinkernorth.dish.ui.") }
                .map { imp -> "$relativePath: [N2] runtime $pkg must not import $imp" }
        else -> emptyList()
    }
}

internal fun scanComposableDataImports(
    relativePath: String,
    source: String,
): List<String> {
    val pkg = extractPackageName(source) ?: return emptyList()
    val isCheckedUiPkg = pkg.startsWith("com.tinkernorth.dish.ui.screens") || pkg.startsWith("com.tinkernorth.dish.ui.main")
    if (!isCheckedUiPkg || !containsComposableAnnotation(source)) return emptyList()
    return extractImports(source)
        .filter { imp -> imp.startsWith("com.tinkernorth.dish.source.") || imp.startsWith("com.tinkernorth.dish.repository.") }
        .map { imp -> "$relativePath: [N9] @Composable UI file must not import stateful layer $imp" }
}

private fun containsComposableAnnotation(source: String): Boolean {
    val tokens = tokenizeKotlin(source)
    for (i in 0 until tokens.size - 1) {
        if (tokens[i].text == "@" && tokens[i + 1].kind == TokKind.WORD && tokens[i + 1].text == "Composable") {
            return true
        }
    }
    return false
}

internal fun scanHardcodedDispatchers(
    relativePath: String,
    source: String,
): List<String> {
    val pkg = extractPackageName(source) ?: return emptyList()
    if (pkg.startsWith("com.tinkernorth.dish.di")) return emptyList()
    val tokens = tokenizeKotlin(source)
    val findings = mutableListOf<String>()
    for (i in 0 until tokens.size - 2) {
        val tok = tokens[i]
        if (tok.kind == TokKind.WORD && tok.text == "Dispatchers" && tokens[i + 1].kind == TokKind.DOT) {
            val member = tokens[i + 2]
            if (member.kind == TokKind.WORD && member.text in DISPATCHER_SINGLETON_MEMBERS) {
                findings.add("$relativePath:${tok.line}: [N10] must not use hardcoded Dispatchers.${member.text}; inject a dispatcher")
            }
        }
    }
    return findings
}

private val CORE_JNI_ALLOWED_ANDROID_IMPORTS =
    setOf(
        "android.view.Surface",
        "android.os.Build",
    )

private val CORE_FORBIDDEN_PREFIXES =
    listOf(
        "android.",
        "androidx.",
        "com.google.android.material.",
        "com.tinkernorth.dish.composer.",
        "com.tinkernorth.dish.runtime.",
        "com.tinkernorth.dish.source.",
        "com.tinkernorth.dish.repository.",
        "com.tinkernorth.dish.hotpath.",
        "com.tinkernorth.dish.ui.",
        "com.tinkernorth.dish.di.",
    )

private val COMPOSER_FORBIDDEN_PREFIXES =
    listOf(
        "android.",
        "androidx.",
        "com.google.android.material.",
        "com.tinkernorth.dish.ui.",
        "com.tinkernorth.dish.runtime.",
        "com.tinkernorth.dish.di.",
    )

private val DISPATCHER_SINGLETON_MEMBERS = setOf("IO", "Default", "Main", "Unconfined")
