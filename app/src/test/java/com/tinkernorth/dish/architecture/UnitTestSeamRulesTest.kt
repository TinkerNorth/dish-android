// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Enforces Rule N12: new and refactored unit tests must test against narrow interfaces / fakes
 * rather than constructing `mockk<ScreenController|ConnectionCoordinator|SatelliteConnectionManager|
 * MoonlightConnectionManager>(relaxed = true)`. Pre-existing legacy tests are pinned to a strictly
 * shrinking allowlist.
 */
class UnitTestSeamRulesTest {
    private val layout = discoverRepoLayout()

    @Test
    fun `no new or refactored unit test uses relaxed coordinator mocks (Rule N12)`() {
        val files = layout.unitTestSourceDirs().flatMap(::walkKotlinFiles).sortedBy(layout::relativePath)
        assertTrue("expected to scan unit test files", files.size > MIN_TEST_FILES)
        val hitsByFile = linkedMapOf<String, List<RelaxedMockFinding>>()
        for (file in files) {
            val findings = scanRelaxedCoordinatorMocks(file.readText())
            if (findings.isNotEmpty()) {
                hitsByFile[layout.relativePath(file)] = findings
            }
        }
        val unexpected =
            hitsByFile
                .filterKeys { it !in LEGACY_RELAXED_COORDINATOR_MOCK_ALLOWLIST }
                .flatMap { (path, findings) ->
                    findings.map { "$path:${it.line} [RELAXED_COORDINATOR_MOCK] mockk<${it.typeName}>(relaxed = true)" }
                }
        val stale = LEGACY_RELAXED_COORDINATOR_MOCK_ALLOWLIST.filter { it !in hitsByFile }.sorted()
        assertEquals("unexpected relaxed coordinator mocks in unit tests", emptyList<String>(), unexpected)
        assertEquals("remove cleaned-up tests from LEGACY_RELAXED_COORDINATOR_MOCK_ALLOWLIST", emptyList<String>(), stale)
    }

    @Test
    fun `scanner catches relaxed coordinator mocks while allowing strict mocks, non-coordinators, and comments`() {
        val source =
            """
            // mockk<ScreenController>(relaxed = true)
            val s = "mockk<ConnectionCoordinator>(relaxed = true)"
            val a = mockk<ScreenController>(relaxed = true)
            val b = mockk<ConnectionCoordinator>(name = "hub", relaxed = true)
            val c = mockk<SatelliteConnectionManager>(relaxUnitFun = true)
            val d = mockk<MoonlightConnectionManager>()
            val e = mockk<OtherGateway>(relaxed = true)
            val f = mockk<com.tinkernorth.dish.source.screen.ScreenController>(relaxed = true)
            """.trimIndent()
        assertEquals(
            listOf(
                RelaxedMockFinding(line = 3, typeName = "ScreenController"),
                RelaxedMockFinding(line = 4, typeName = "ConnectionCoordinator"),
                RelaxedMockFinding(line = 8, typeName = "ScreenController"),
            ),
            scanRelaxedCoordinatorMocks(source),
        )
    }

    private companion object {
        const val MIN_TEST_FILES = 100
    }
}

internal data class RelaxedMockFinding(
    val line: Int,
    val typeName: String,
)

private val GUARDED_COORDINATOR_TYPES =
    setOf(
        "ScreenController",
        "ConnectionCoordinator",
        "SatelliteConnectionManager",
        "MoonlightConnectionManager",
    )

/**
 * Shrinking legacy ratchet for pre-Round-4 unit tests.
 * Zero Round-4 Wave 2–4 coordinator/ViewModel tests appear here.
 */
private val LEGACY_RELAXED_COORDINATOR_MOCK_ALLOWLIST =
    setOf(
        "app/src/test/java/com/tinkernorth/dish/composer/CatalogPrewarmerTest.kt",
        "app/src/test/java/com/tinkernorth/dish/composer/HostCapabilitiesProbeTest.kt",
        "app/src/test/java/com/tinkernorth/dish/composer/HostTelemetryStoreTest.kt",
        "app/src/test/java/com/tinkernorth/dish/composer/MoonlightPadDepartureTest.kt",
        "app/src/test/java/com/tinkernorth/dish/composer/PlayAutoBindTest.kt",
        "app/src/test/java/com/tinkernorth/dish/di/AppStartupTest.kt",
        "app/src/test/java/com/tinkernorth/dish/hotpath/input/PhysicalSlotBindingObserverLifecycleTest.kt",
        "app/src/test/java/com/tinkernorth/dish/runtime/ForegroundDiscoveryCoordinatorTest.kt",
        "app/src/test/java/com/tinkernorth/dish/runtime/SoundAloneAndFocusTest.kt",
        "app/src/test/java/com/tinkernorth/dish/runtime/StreamingStopTest.kt",
        "app/src/test/java/com/tinkernorth/dish/source/connection/DiscoveryNoChurnDiffTest.kt",
        "app/src/test/java/com/tinkernorth/dish/source/system/ConnectionForegroundObserverTest.kt",
        "app/src/test/java/com/tinkernorth/dish/source/usb/UsbGamepadManagerTest.kt",
        "app/src/test/java/com/tinkernorth/dish/source/usb/UsbReceiverManagerTest.kt",
        "app/src/test/java/com/tinkernorth/dish/source/usb/UsbSameModelDevicesTest.kt",
        "app/src/test/java/com/tinkernorth/dish/tv/TvFormFactorAndPolicyTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/connections/ConnectionsViewModelOptimizationTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/connections/PairPinDialogPolicyTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/main/ConfigureBindingsApplyTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/main/ConfigureBindingsAudioTogglesTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/main/ConfigureBindingsHardeningTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/main/ConfigureBindingsMoonlightActionsTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/main/UnifiedBindingFlowTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/screens/ControllerDetailViewModelTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/screens/D84BluetoothAndChromeContractTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/screens/D88AdversarialFixesTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/screens/D88FourObjectIaTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/screens/MainShellComposeRootIsolationTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/screens/MainShellConnectionActionsTest.kt",
        "app/src/test/java/com/tinkernorth/dish/ui/screens/PairingContinuityTest.kt",
    )

internal fun scanRelaxedCoordinatorMocks(source: String): List<RelaxedMockFinding> {
    val tokens = tokenizeKotlin(source)
    val findings = mutableListOf<RelaxedMockFinding>()
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind == TokKind.WORD && tok.text == "mockk") {
            inspectMockkCall(tokens, i)?.let(findings::add)
        }
    }
    return findings
}

private fun inspectMockkCall(
    tokens: List<Tok>,
    mockkIdx: Int,
): RelaxedMockFinding? {
    val typeMatch = matchGuardedTypeArg(tokens, mockkIdx) ?: return null
    val openParen = nextSignificant(tokens, typeMatch.second + 1)?.takeIf { tokens[it].kind == TokKind.LPAREN }
    val closeParen = openParen?.let { findParenClose(tokens, it) }
    val hasRelaxed = openParen != null && closeParen != null && hasRelaxedTrueArg(tokens, openParen + 1, closeParen)
    return if (hasRelaxed) RelaxedMockFinding(line = tokens[mockkIdx].line, typeName = typeMatch.first) else null
}

private fun matchGuardedTypeArg(
    tokens: List<Tok>,
    mockkIdx: Int,
): Pair<String, Int>? {
    val openAngle = nextSignificant(tokens, mockkIdx + 1)?.takeIf { tokens[it].text == "<" } ?: return null
    val closeAngle = findAngleClose(tokens, openAngle) ?: return null
    val typeName = simpleTypeNameInRange(tokens, openAngle + 1, closeAngle) ?: return null
    return if (typeName in GUARDED_COORDINATOR_TYPES) typeName to closeAngle else null
}

private fun simpleTypeNameInRange(
    tokens: List<Tok>,
    start: Int,
    endExclusive: Int,
): String? {
    var lastWord: String? = null
    for (i in start until endExclusive) {
        if (tokens[i].kind == TokKind.WORD) lastWord = tokens[i].text
    }
    return lastWord
}

private fun hasRelaxedTrueArg(
    tokens: List<Tok>,
    start: Int,
    endExclusive: Int,
): Boolean {
    var parenDepth = 0
    for (i in start until endExclusive) {
        val tok = tokens[i]
        when (tok.kind) {
            TokKind.LPAREN -> parenDepth++
            TokKind.RPAREN -> if (parenDepth > 0) parenDepth--
            TokKind.WORD -> if (parenDepth == 0 && isRelaxedTrueAt(tokens, i, endExclusive)) return true
            else -> Unit
        }
    }
    return false
}

private fun isRelaxedTrueAt(
    tokens: List<Tok>,
    index: Int,
    endExclusive: Int,
): Boolean {
    if (tokens[index].text != "relaxed") return false
    val eqIdx = nextSignificant(tokens, index + 1)
    val valIdx = eqIdx?.let { nextSignificant(tokens, it + 1) }
    return eqIdx != null &&
        valIdx != null &&
        valIdx < endExclusive &&
        tokens[eqIdx].kind == TokKind.EQ &&
        tokens[valIdx].kind == TokKind.WORD &&
        tokens[valIdx].text == "true"
}

private fun findAngleClose(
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

private fun findParenClose(
    tokens: List<Tok>,
    openIdx: Int,
): Int? {
    var depth = 0
    for (i in openIdx until tokens.size) {
        when (tokens[i].kind) {
            TokKind.LPAREN -> depth++
            TokKind.RPAREN -> {
                depth--
                if (depth == 0) return i
            }
            else -> Unit
        }
    }
    return null
}
