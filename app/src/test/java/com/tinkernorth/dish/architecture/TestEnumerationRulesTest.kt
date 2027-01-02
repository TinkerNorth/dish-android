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
        val findings = validateEnumeration(layout.repoDir, config)
        assertEquals(
            "Test enumeration violations (map new units to mirrored tests, update scripts/test-enumeration.json, " +
                "and regenerate docs/TEST_MAP.md via `python3 scripts/generate_test_map.py`)",
            emptyList<String>(),
            findings,
        )
    }

    @Test
    fun `enumeration validator rejects unmapped, stale, dual-listed, blank-reason, and over-budget fixtures`() {
        val tempRoot = Files.createTempDirectory("dish-enum-selftest").toFile()
        try {
            val unitA = tempRoot.resolve("src/Alpha.kt").apply { parentFile?.mkdirs() }
            val unitB = tempRoot.resolve("src/Beta.kt")
            unitA.writeText("fun a() = 1\n")
            unitB.writeText("fun b() = 2\n")
            val testA = tempRoot.resolve("tests/AlphaTest.kt").apply { parentFile?.mkdirs() }
            testA.writeText("@Test fun works() {}\n")

            val layer = EnumerationLayer("core", "src", "tests", listOf(".kt"), "ratchet.json", "tier0")

            // Valid baseline: Alpha auto-mapped, Beta exempt within budget 1.
            val valid =
                TestEnumerationConfig(
                    maxExemptions = 1,
                    layers = listOf(layer),
                    exemptions = mapOf("src/Beta.kt" to "JNI wrapper"),
                )
            assertEquals(emptyList<String>(), validateEnumeration(tempRoot, valid))

            // Unmapped unit must fail.
            val unmapped = TestEnumerationConfig(maxExemptions = 1, layers = listOf(layer))
            assertTrue(validateEnumeration(tempRoot, unmapped).any { it.contains("Unmapped unit: src/Beta.kt") })

            // Stale exemption + over-budget + dual-listed + blank reason must all fail.
            val broken =
                TestEnumerationConfig(
                    maxExemptions = 1,
                    layers = listOf(layer),
                    suiteOverrides = mapOf("src/Ghost.kt" to listOf("tests/MissingTest.kt")),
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
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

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
    val testStems = discoverTestStems(repoDir.resolve(layer.testDir), isCpp)
    for (unit in units) {
        validateUnit(repoDir, unit, isCpp, testStems, config, findings)
    }
}

private fun validateUnit(
    repoDir: File,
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
        if (!repoDir.resolve(testPath).isFile) {
            findings += "Missing override test for $unit: $testPath"
        }
    }
    val hasSuite = autoMatched || explicit.isNotEmpty()
    val isExempt = unit in config.exemptions
    val reason = config.exemptions[unit]?.trim().orEmpty()
    if (isExempt && reason.isEmpty()) findings += "Blank exemption reason: $unit"
    if (hasSuite && isExempt) findings += "Dual-listed unit: $unit"
    if (!hasSuite && !isExempt) findings += "Unmapped unit: $unit"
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
