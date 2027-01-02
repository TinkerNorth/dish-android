// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

@Serializable
internal data class TestEnumerationConfig(
    @SerialName("schema_version") val schemaVersion: Int = 1,
    @SerialName("max_exemptions") val maxExemptions: Int = 0,
    val layers: List<EnumerationLayer> = emptyList(),
    @SerialName("suite_overrides") val suiteOverrides: Map<String, List<String>> = emptyMap(),
    val exemptions: Map<String, String> = emptyMap(),
)

@Serializable
internal data class EnumerationLayer(
    val name: String,
    @SerialName("source_dir") val sourceDir: String,
    @SerialName("test_dir") val testDir: String,
    val extensions: List<String>,
    val ratchet: String,
    val tier: String,
)

/**
 * Architectural enumeration gate enforcing Round-4 Part 2.3 across `core/`, `composer/`,
 * `repository/`, `hotpath/`, and `app/src/main/cpp/`:
 * every first-party production unit must map to at least one test suite (by mirrored stem or
 * `suite_overrides`) OR hold a reasoned entry in the single shrink-only `exemptions` table in
 * `scripts/test-enumeration.json`.
 */
class TestEnumerationRulesTest {
    private val layout = discoverRepoLayout()
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `every first-party unit in core, composer, repository, hotpath, and cpp is mapped or shrink-only exempt`() {
        val enumFile = layout.repoDir.resolve("scripts/test-enumeration.json")
        assertTrue("scripts/test-enumeration.json must exist", enumFile.isFile)
        val config = json.decodeFromString<TestEnumerationConfig>(enumFile.readText())
        assertTrue(
            "max_exemptions (${config.maxExemptions}) exceeds pinned shrink-only ceiling ($MAX_ALLOWED_EXEMPTIONS)",
            config.maxExemptions <= MAX_ALLOWED_EXEMPTIONS,
        )
        val presentLayers = config.layers.map { it.name }.toSet()
        assertTrue(
            "scripts/test-enumeration.json must declare all required layers $REQUIRED_LAYER_NAMES, got $presentLayers",
            presentLayers.containsAll(REQUIRED_LAYER_NAMES),
        )
        val findings = validateEnumeration(layout.repoDir, config)
        assertEquals(
            "Test enumeration violations (map new units to mirrored tests, update scripts/test-enumeration.json, " +
                "and regenerate docs/TEST_MAP.md via `python3 scripts/generate_test_map.py`)",
            emptyList<String>(),
            findings,
        )
    }

    @Test
    fun `enumeration validator rejects unmapped, stale, dual-listed, blank-reason, invalid-override, and over-budget fixtures`() {
        val tempRoot = Files.createTempDirectory("dish-enum-selftest").toFile()
        try {
            val unitA = tempRoot.resolve("src/Alpha.kt").apply { parentFile?.mkdirs() }
            val unitB = tempRoot.resolve("src/Beta.kt")
            val unitC = tempRoot.resolve("src/Gamma.kt")
            unitA.writeText("fun a() = 1\n")
            unitB.writeText("fun b() = 2\n")
            unitC.writeText("fun c() = 3\n")
            val testA = tempRoot.resolve("tests/AlphaTest.kt").apply { parentFile?.mkdirs() }
            testA.writeText("@Test fun works() {}\n")
            val emptyTest = tempRoot.resolve("tests/EmptyHelper.kt")
            emptyTest.writeText("fun notATest() = 1\n")
            val outsideFile = tempRoot.resolve("other/OutsideTest.kt").apply { parentFile?.mkdirs() }
            outsideFile.writeText("@Test fun escaped() {}\n")

            val layer = EnumerationLayer("core", "src", "tests", listOf(".kt"), "ratchet.json", "tier0")

            val valid =
                TestEnumerationConfig(
                    maxExemptions = 1,
                    layers = listOf(layer),
                    suiteOverrides = mapOf("src/Gamma.kt" to listOf("tests/AlphaTest.kt")),
                    exemptions = mapOf("src/Beta.kt" to "JNI wrapper"),
                )
            assertEquals(emptyList<String>(), validateEnumeration(tempRoot, valid))

            val unmapped =
                TestEnumerationConfig(
                    maxExemptions = 1,
                    layers = listOf(layer),
                    suiteOverrides = mapOf("src/Gamma.kt" to listOf("tests/AlphaTest.kt")),
                )
            assertTrue(validateEnumeration(tempRoot, unmapped).any { it.contains("Unmapped unit: src/Beta.kt") })

            val broken =
                TestEnumerationConfig(
                    maxExemptions = 1,
                    layers = listOf(layer),
                    suiteOverrides =
                        mapOf(
                            "src/Ghost.kt" to listOf("tests/MissingTest.kt"),
                            "src/Gamma.kt" to listOf("other/OutsideTest.kt", "tests/EmptyHelper.kt"),
                        ),
                    exemptions =
                        mapOf(
                            "src/Alpha.kt" to "dual listed",
                            "src/Beta.kt" to "   ",
                            "src/Stale.kt" to "gone",
                        ),
                )
            val errors = validateEnumeration(tempRoot, broken)
            assertTrue(errors.any { it.contains("exceeds shrink-only ceiling") })
            assertTrue(errors.any { it.contains("Dual-listed unit: src/Alpha.kt") })
            assertTrue(errors.any { it.contains("Blank exemption reason: src/Beta.kt") })
            assertTrue(errors.any { it.contains("Stale exemption: src/Stale.kt") })
            assertTrue(errors.any { it.contains("Stale suite_override: src/Ghost.kt") })
            assertTrue(errors.any { it.contains("Override test outside tests for src/Gamma.kt") })
            assertTrue(errors.any { it.contains("Override test has zero tests for src/Gamma.kt") })
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

private val REQUIRED_LAYER_NAMES = setOf("core", "composer", "repository", "hotpath", "cpp")
private const val MAX_ALLOWED_EXEMPTIONS = 47
private val KT_TEST_MARKER = Regex("@Test\\b")
private val CPP_TEST_MARKER = Regex("\\bTEST(?:_F|_P)?\\s*\\(")

private fun validateEnumeration(
    repoDir: File,
    config: TestEnumerationConfig,
): List<String> {
    val findings = mutableListOf<String>()
    if (config.exemptions.size > config.maxExemptions) {
        findings +=
            "Exemption count ${config.exemptions.size} exceeds shrink-only ceiling ${config.maxExemptions}"
    }
    val allUnits = mutableSetOf<String>()
    for (layer in config.layers) {
        validateLayer(repoDir, layer, config, allUnits, findings)
    }
    for (key in config.suiteOverrides.keys.sorted()) {
        if (key !in allUnits) findings += "Stale suite_override: $key"
    }
    for (key in config.exemptions.keys.sorted()) {
        if (key !in allUnits) findings += "Stale exemption: $key"
    }
    return findings
}

private fun validateLayer(
    repoDir: File,
    layer: EnumerationLayer,
    config: TestEnumerationConfig,
    allUnits: MutableSet<String>,
    findings: MutableList<String>,
) {
    val srcDir = repoDir.resolve(layer.sourceDir)
    if (!srcDir.isDirectory) {
        findings += "Missing layer source_dir: ${layer.sourceDir}"
        return
    }
    val exts = layer.extensions.toSet()
    val isCpp = ".cpp" in exts || ".h" in exts
    val units = walkFilesByExtensions(repoDir, srcDir, exts)
    allUnits += units
    val testDir = repoDir.resolve(layer.testDir)
    val testStems = discoverTestStems(testDir, isCpp)
    for (unit in units) {
        validateUnit(repoDir, layer, testDir.canonicalFile, unit, isCpp, testStems, config, findings)
    }
}

private fun validateUnit(
    repoDir: File,
    layer: EnumerationLayer,
    testRootCanonical: File,
    unit: String,
    isCpp: Boolean,
    testStems: Set<String>,
    config: TestEnumerationConfig,
    findings: MutableList<String>,
) {
    val stem = File(unit).nameWithoutExtension
    val expectedStems =
        if (isCpp) {
            listOf("${stem}_test", "${stem}_tests")
        } else {
            listOf("${stem}Test", "${stem}PropertyTest", "${stem}UnitTest", "${stem}Tests")
        }
    val autoMatched = expectedStems.any { it in testStems }
    val explicit = config.suiteOverrides[unit].orEmpty()
    for (testPath in explicit) {
        validateOverrideTest(repoDir, layer.testDir, testRootCanonical, unit, testPath, isCpp, findings)
    }
    val hasSuite = autoMatched || explicit.isNotEmpty()
    val isExempt = unit in config.exemptions
    val reason = config.exemptions[unit]?.trim().orEmpty()
    if (isExempt && reason.isEmpty()) findings += "Blank exemption reason: $unit"
    if (hasSuite && isExempt) findings += "Dual-listed unit: $unit"
    if (!hasSuite && !isExempt) findings += "Unmapped unit: $unit"
}

private fun validateOverrideTest(
    repoDir: File,
    testDirLabel: String,
    testRootCanonical: File,
    unit: String,
    testPath: String,
    isCpp: Boolean,
    findings: MutableList<String>,
) {
    val testFile = repoDir.resolve(testPath)
    if (!testFile.isFile) {
        findings += "Missing override test for $unit: $testPath"
        return
    }
    val canonical = testFile.canonicalFile
    val insideTestDir = canonical.path.startsWith(testRootCanonical.path + File.separator)
    if (!insideTestDir) {
        findings += "Override test outside $testDirLabel for $unit: $testPath"
        return
    }
    val marker = if (isCpp) CPP_TEST_MARKER else KT_TEST_MARKER
    if (!marker.containsMatchIn(testFile.readText())) {
        findings += "Override test has zero tests for $unit: $testPath"
    }
}

private fun walkFilesByExtensions(
    repoDir: File,
    dir: File,
    exts: Set<String>,
): List<String> =
    dir
        .walkTopDown()
        .filter { file -> file.isFile && ".${file.extension}" in exts }
        .map { file -> file.relativeTo(repoDir).path.replace(File.separatorChar, '/') }
        .sorted()
        .toList()

private fun discoverTestStems(
    testDir: File,
    isCpp: Boolean,
): Set<String> {
    if (!testDir.isDirectory) return emptySet()
    val ext = if (isCpp) "cpp" else "kt"
    return testDir
        .walkTopDown()
        .filter { file -> file.isFile && file.extension == ext }
        .map { file -> file.nameWithoutExtension }
        .toSet()
}
