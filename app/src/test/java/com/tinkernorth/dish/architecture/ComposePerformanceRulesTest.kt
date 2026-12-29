// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Enforces Dish's deterministic Compose and UI performance invariants across production sources:
 * 1. No raw `collectAsState(` (use `collectAsStateWithLifecycle`).
 * 2. No `BoxWithConstraints` in `ui/kit/`, `ui/screens/`, or inside any `Lazy*`/`item`/`items`/
 *    `itemsIndexed`/`stickyHeader` block in `ui/`.
 * 3. No unguarded `DropdownMenu(` in `ui/kit/` or `ui/screens/`, or unguarded
 *    `DishCardContextMenu(` anywhere in `ui/`.
 * 4. No `PointerEventPass.Initial` (qualified or static-imported) or un-remembered
 *    callback/lambda/function-reference keys in `pointerInput(...)` in `ui/kit/` or `ui/screens/`.
 * 5. No Material 3 `MediumTopAppBar` / `LargeTopAppBar` in `ui/kit/` or `ui/screens/`.
 * 6. No `FlowRow`, `DishResponsiveRow`, or Material 3 `Surface`/`*Card`/`*Button`/`RadioButton`/
 *    `*SegmentedButton*`/`*ProgressIndicator` in `DishCards.kt` or `DishCard`.
 * 7. No `setSustainedPerformanceMode` / `useSustainedPerformance = true` (expression or block getter)
 *    / `setSustainedPerformance(true)` outside play overlays, and `BaseGamepadHostActivity`
 *    defaults `useSustainedPerformance` to `false`.
 * 8. No `removeAllViews()` anywhere in `ui/` (Rule N11).
 * 9. No hidden-overlay `StateFlow` collections before an early visibility `return` (Rule N8).
 */
class ComposePerformanceRulesTest {
    private val layout = discoverRepoLayout()

    @Test
    fun `production sources obey all deterministic Compose performance rules`() {
        val files = layout.productionKotlinFiles()
        assertTrue("expected to scan production kotlin files", files.size > MIN_SCANNED_FILES)
        val findings = files.flatMap(::findingsInFile)
        assertEquals(emptyList<String>(), findings)

        val baseHost = layout.appDir.resolve("src/main/java/com/tinkernorth/dish/ui/common/BaseGamepadHostActivity.kt")
        assertTrue("BaseGamepadHostActivity.kt must exist", baseHost.isFile)
        assertTrue(
            "BaseGamepadHostActivity must default useSustainedPerformance to false",
            hasSustainedPerformanceDefaultFalse(baseHost.readText()),
        )
    }

    @Test
    fun `rule 1 catches raw collectAsState import and calls while allowing collectAsStateWithLifecycle`() {
        val bad =
            """
            import androidx.compose.runtime.collectAsState
            @Composable
            fun Bad(flow: StateFlow<Int>) {
                val a by flow.collectAsState()
                val b by flow.collectAsState<Int>(0)
            }
            """.trimIndent()
        assertEquals(
            listOf(
                ComposePerfViolationKind.RAW_COLLECT_AS_STATE,
                ComposePerfViolationKind.RAW_COLLECT_AS_STATE,
                ComposePerfViolationKind.RAW_COLLECT_AS_STATE,
            ),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/screens/Bad.kt", bad).map(ComposePerfFinding::kind),
        )

        val good =
            """
            import androidx.lifecycle.compose.collectAsStateWithLifecycle
            @Composable
            fun Good(flow: StateFlow<Int>) {
                val a by flow.collectAsStateWithLifecycle()
            }
            """.trimIndent()
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/screens/Good.kt", good),
        )
    }

    @Test
    fun `rule 2 catches BoxWithConstraints in kit, screens, and lazy blocks while allowing comments and non-lazy other ui`() {
        val inKit = "@Composable fun Bad() { BoxWithConstraints { Text(\"hi\") } }\n"
        assertEquals(
            listOf(ComposePerfViolationKind.BOX_WITH_CONSTRAINTS),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/Bad.kt", inKit).map(ComposePerfFinding::kind),
        )
        assertEquals(
            listOf(ComposePerfViolationKind.BOX_WITH_CONSTRAINTS),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/screens/Bad.kt", inKit).map(ComposePerfFinding::kind),
        )

        val inLazy =
            """
            @Composable
            fun BadLazy(rows: List<String>) {
                LazyColumn {
                    stickyHeader { BoxWithConstraints { Text("hdr") } }
                    items<String>(rows) { BoxWithConstraints { Text(it) } }
                    itemsIndexed(rows) { _, item -> BoxWithConstraints { Text(item) } }
                }
                LazyHorizontalGrid {
                    item { BoxWithConstraints { Text("grid") } }
                }
                LazyVerticalStaggeredGrid {
                    item { BoxWithConstraints { Text("staggered") } }
                }
            }
            """.trimIndent()
        assertEquals(
            List(5) { ComposePerfViolationKind.BOX_WITH_CONSTRAINTS },
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/main/BadLazy.kt", inLazy).map(ComposePerfFinding::kind),
        )

        val commentOnly = "// Zero BoxWithConstraints here\nval note = \"BoxWithConstraints()\"\n"
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/screens/Good.kt", commentOnly),
        )
        val outsideLazy = "@Composable fun Standalone() { BoxWithConstraints { Text(\"ok\") } }\n"
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/other/Standalone.kt", outsideLazy),
        )
    }

    @Test
    fun `rule 3 catches unguarded DropdownMenu while allowing early-return and expanded block forms`() {
        val badDropdown =
            """
            @Composable
            fun Menu(expanded: Boolean, other: Boolean) {
                DropdownMenu(expanded = expanded, onDismissRequest = {}) {}
                if (expanded || other) {
                    DropdownMenu(expanded = true, onDismissRequest = {}) {}
                }
                if (expanded == false) {
                    DropdownMenu(expanded = true, onDismissRequest = {}) {}
                }
                if (!expanded && other) return
                DropdownMenu(expanded = true, onDismissRequest = {}) {}
            }
            """.trimIndent()
        assertEquals(
            List(4) { ComposePerfViolationKind.UNGUARDED_DROPDOWN_MENU },
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/Menu.kt", badDropdown).map(ComposePerfFinding::kind),
        )
        assertEquals(
            List(4) { ComposePerfViolationKind.UNGUARDED_DROPDOWN_MENU },
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/screens/Menu.kt", badDropdown)
                .map(ComposePerfFinding::kind),
        )

        val goodDropdownEarlyReturn =
            """
            @Composable
            fun Menu(expanded: Boolean, items: List<String>) {
                if (!expanded || items.isEmpty()) return
                DropdownMenu(expanded = true, onDismissRequest = {}) {}
            }
            """.trimIndent()
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/Menu.kt", goodDropdownEarlyReturn),
        )

        val goodDropdownBlock =
            """
            @Composable
            fun Menu(expanded: Boolean) {
                if (expanded) {
                    DropdownMenu(expanded = true, onDismissRequest = {}) {}
                }
            }
            """.trimIndent()
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/Menu.kt", goodDropdownBlock),
        )
    }

    @Test
    fun `rule 3 catches unguarded DishCardContextMenu across ui while allowing non-null open items guard`() {
        val badCardsMenu =
            """
            @Composable
            fun Card(hasMenu: Boolean, menuItems: DishList<DishCardMenuItem>?) {
                DishCardContextMenu(expanded = false, items = emptyDishList(), onDismiss = {}, onSelectItem = {})
                if (hasMenu) {
                    DishCardContextMenu(expanded = false, items = emptyDishList(), onDismiss = {}, onSelectItem = {})
                }
                if (menuItems != null || hasMenu) {
                    DishCardContextMenu(expanded = true, items = emptyDishList(), onDismiss = {}, onSelectItem = {})
                }
            }
            """.trimIndent()
        assertEquals(
            List(3) { ComposePerfViolationKind.UNGUARDED_CONTEXT_MENU },
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/DishCards.kt", badCardsMenu)
                .map(ComposePerfFinding::kind),
        )
        assertEquals(
            List(3) { ComposePerfViolationKind.UNGUARDED_CONTEXT_MENU },
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/screens/SomeCard.kt", badCardsMenu)
                .map(ComposePerfFinding::kind),
        )

        val goodCardsMenu =
            """
            @Composable
            fun Card(openMenuItems: DishList<DishCardMenuItem>?) {
                val menuItems = openMenuItems
                if (menuItems != null) {
                    DishCardContextMenu(expanded = true, items = menuItems, onDismiss = {}, onSelectItem = {})
                }
            }
            """.trimIndent()
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/DishCards.kt", goodCardsMenu),
        )
    }

    @Test
    fun `rule 4 catches PointerEventPass Initial and unremembered callback, lambda, or ref pointerInput keys across kit and screens`() {
        val bad =
            """
            fun Modifier.bad(onTap: () -> Unit, triggerMenu: () -> Unit, actionClick: () -> Unit): Modifier =
                this
                    .pointerInput(onTap) { awaitPointerEventScope { awaitPointerEvent(PointerEventPass.Initial) } }
                    .pointerInput(triggerMenu) {}
                    .pointerInput(actionClick) {}
                    .pointerInput({ onTap() }) {}
                    .pointerInput(::handleTap) {}
            """.trimIndent()
        assertEquals(
            listOf(
                ComposePerfViolationKind.UNREMEMBERED_POINTER_INPUT_KEY,
                ComposePerfViolationKind.POINTER_EVENT_PASS_INITIAL,
                ComposePerfViolationKind.UNREMEMBERED_POINTER_INPUT_KEY,
                ComposePerfViolationKind.UNREMEMBERED_POINTER_INPUT_KEY,
                ComposePerfViolationKind.UNREMEMBERED_POINTER_INPUT_KEY,
                ComposePerfViolationKind.UNREMEMBERED_POINTER_INPUT_KEY,
            ),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/BadInput.kt", bad).map(ComposePerfFinding::kind),
        )
        assertEquals(
            6,
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/screens/BadInput.kt", bad).size,
        )

        val staticImportedInitial =
            """
            import androidx.compose.ui.input.pointer.PointerEventPass.*
            fun Modifier.badStatic(): Modifier =
                this.pointerInput(Unit) { awaitPointerEventScope { awaitPointerEvent(Initial) } }
            """.trimIndent()
        assertEquals(
            listOf(ComposePerfViolationKind.POINTER_EVENT_PASS_INITIAL),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/screens/BadStatic.kt", staticImportedInitial)
                .map(ComposePerfFinding::kind),
        )

        val good =
            """
            fun Modifier.good(cardId: String): Modifier =
                this.pointerInput(Unit, cardId) {
                    awaitPointerEventScope { awaitPointerEvent(PointerEventPass.Main) }
                }
            """.trimIndent()
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/GoodInput.kt", good),
        )
    }

    @Test
    fun `rule 5 catches MediumTopAppBar and LargeTopAppBar anywhere in kit and screens`() {
        val bad =
            """
            @Composable
            fun BadScreen() {
                MediumTopAppBar(title = {})
                Column(modifier = Modifier.fillMaxSize()) {
                    LargeTopAppBar(title = {})
                }
            }
            """.trimIndent()
        assertEquals(
            listOf(
                ComposePerfViolationKind.COLLAPSING_TOP_BAR_IN_COLUMN,
                ComposePerfViolationKind.COLLAPSING_TOP_BAR_IN_COLUMN,
            ),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/screens/Bad.kt", bad).map(ComposePerfFinding::kind),
        )
        assertEquals(
            listOf(
                ComposePerfViolationKind.COLLAPSING_TOP_BAR_IN_COLUMN,
                ComposePerfViolationKind.COLLAPSING_TOP_BAR_IN_COLUMN,
            ),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/Bad.kt", bad).map(ComposePerfFinding::kind),
        )

        val good =
            """
            @Composable
            fun GoodScreen(listState: LazyListState) {
                DishMediumTopAppBarContainer(title = "Dish", listState = listState) {
                    LazyColumn(state = listState) {}
                }
            }
            """.trimIndent()
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/screens/Good.kt", good),
        )
    }

    @Test
    fun `rule 6 catches FlowRow, DishResponsiveRow, and heavy M3 controls in DishCards and block DishCard`() {
        val badCards =
            """
            @Composable
            fun BadCard() {
                OutlinedCard {}; Card {}; ElevatedCard {}; Surface {}
                FlowRow {}; DishResponsiveRow {}
                Button(onClick = {}) {}; FilledTonalButton(onClick = {}) {}
                OutlinedButton(onClick = {}) {}; TextButton(onClick = {}) {}
                IconButton(onClick = {}) {}; FilledTonalIconButton(onClick = {}) {}
                RadioButton(selected = true, onClick = {})
                SingleChoiceSegmentedButtonRow { SegmentedButton(selected = true, onClick = {}, shape = CircleShape) {} }
                CircularProgressIndicator(); LinearProgressIndicator()
            }
            """.trimIndent()
        assertEquals(
            List(17) { ComposePerfViolationKind.HEAVY_CARD_COMPONENT },
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/DishCards.kt", badCards)
                .map(ComposePerfFinding::kind),
        )

        val badPrimitive =
            """
            @Composable
            fun DishCard(content: @Composable ColumnScope.() -> Unit) {
                Surface { Column(content = content) }
            }
            """.trimIndent()
        assertEquals(
            listOf(ComposePerfViolationKind.HEAVY_CARD_COMPONENT),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/DishPrimitives.kt", badPrimitive)
                .map(ComposePerfFinding::kind),
        )

        val goodCards =
            """
            @Composable
            fun GoodCard() {
                DishCard {
                    DishWrapRow {
                        DishPrimaryButton(text = "Play", onClick = {})
                        DishTonalButton(text = "Edit", onClick = {})
                        DishTextButton(text = "Fix", onClick = {})
                    }
                }
            }
            """.trimIndent()
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/DishCards.kt", goodCards),
        )
    }

    @Test
    fun `rule 6 catches expression-bodied DishCard wrapping M3 Surface`() {
        val badExprPrimitive =
            """
            @Composable
            fun DishCard(content: @Composable ColumnScope.() -> Unit) =
                Surface { Column(content = content) }
            """.trimIndent()
        assertEquals(
            listOf(ComposePerfViolationKind.HEAVY_CARD_COMPONENT),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/kit/DishPrimitives.kt", badExprPrimitive)
                .map(ComposePerfFinding::kind),
        )
    }

    @Test
    fun `rule 7 catches sustained performance mode outside play overlays and verifies BaseGamepadHostActivity default`() {
        val badWindowCall = "fun start(w: Window) { w.setSustainedPerformanceMode(true) }\n"
        assertEquals(
            listOf(ComposePerfViolationKind.SUSTAINED_PERFORMANCE_OUTSIDE_OVERLAY),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/main/MainActivity.kt", badWindowCall)
                .map(ComposePerfFinding::kind),
        )
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/hotpath/overlay/GamepadActivityHost.kt", badWindowCall),
        )

        val badOverride =
            """
            class SettingsActivity : BaseGamepadHostActivity() {
                override val useSustainedPerformance: Boolean get() = true
            }
            """.trimIndent()
        assertEquals(
            listOf(ComposePerfViolationKind.SUSTAINED_PERFORMANCE_OUTSIDE_OVERLAY),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/settings/SettingsActivity.kt", badOverride)
                .map(ComposePerfFinding::kind),
        )
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/main/BaseInputOverlayActivity.kt", badOverride),
        )

        val baseTrue = "abstract class BaseGamepadHostActivity { protected open val useSustainedPerformance: Boolean get() = true }\n"
        val baseFalse = "abstract class BaseGamepadHostActivity { protected open val useSustainedPerformance: Boolean get() = false }\n"
        assertFalse(hasSustainedPerformanceDefaultFalse(baseTrue))
        assertTrue(hasSustainedPerformanceDefaultFalse(baseFalse))
    }

    @Test
    fun `rule 7 catches block-bodied sustained performance getter and named true argument`() {
        val badBlockAndNamed =
            """
            class BadActivity : BaseGamepadHostActivity() {
                override val useSustainedPerformance: Boolean
                    get() {
                        return true
                    }

                fun enable(host: GamepadActivityHost) {
                    host.setSustainedPerformance(enabled = true)
                }
            }
            """.trimIndent()
        assertEquals(
            listOf(
                ComposePerfViolationKind.SUSTAINED_PERFORMANCE_OUTSIDE_OVERLAY,
                ComposePerfViolationKind.SUSTAINED_PERFORMANCE_OUTSIDE_OVERLAY,
            ),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/settings/BadActivity.kt", badBlockAndNamed)
                .map(ComposePerfFinding::kind),
        )
        val baseBlockTrue =
            "abstract class BaseGamepadHostActivity { protected open val useSustainedPerformance: Boolean get() { return true } }\n"
        val baseBlockFalse =
            "abstract class BaseGamepadHostActivity { protected open val useSustainedPerformance: Boolean get() { return false } }\n"
        assertFalse(hasSustainedPerformanceDefaultFalse(baseBlockTrue))
        assertTrue(hasSustainedPerformanceDefaultFalse(baseBlockFalse))
    }

    @Test
    fun `rule 8 and N11 catch removeAllViews anywhere in ui while allowing non-ui packages`() {
        val source = "fun render(container: LinearLayout) { container.removeAllViews() }\n"
        assertEquals(
            listOf(ComposePerfViolationKind.UI_REMOVE_ALL_VIEWS),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/diagnostics/DiagRows.kt", source)
                .map(ComposePerfFinding::kind),
        )
        assertEquals(
            listOf(ComposePerfViolationKind.UI_REMOVE_ALL_VIEWS),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/setup/SetupUsbActivity.kt", source)
                .map(ComposePerfFinding::kind),
        )
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/source/system/Example.kt", source),
        )
    }

    @Test
    fun `rule N8 catches hidden-overlay StateFlow collections before early visibility return while allowing visibility-first guard`() {
        val bad =
            """
            @Composable
            fun Overlay() {
                val isVisible by visible.collectAsStateWithLifecycle()
                val data by dataFlow.collectAsStateWithLifecycle()
                if (!isVisible) return
                Body(data)
            }
            """.trimIndent()
        assertEquals(
            listOf(ComposePerfViolationKind.COLLECT_BEFORE_VISIBILITY_RETURN),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/main/BadOverlay.kt", bad)
                .map(ComposePerfFinding::kind),
        )

        val good =
            """
            @Composable
            fun Overlay() {
                val isVisible by visible.collectAsStateWithLifecycle()
                if (!isVisible) return
                val data by dataFlow.collectAsStateWithLifecycle()
                Body(data)
            }
            """.trimIndent()
        assertEquals(
            emptyList<ComposePerfFinding>(),
            scanComposePerformance("app/src/main/java/com/tinkernorth/dish/ui/main/GoodOverlay.kt", good),
        )
    }

    private fun findingsInFile(file: File): List<String> {
        val path = layout.relativePath(file)
        return scanComposePerformance(path, file.readText()).map { finding ->
            "$path:${finding.line} [${finding.kind}] ${finding.context}"
        }
    }

    private companion object {
        const val MIN_SCANNED_FILES = 100
    }
}

internal enum class ComposePerfViolationKind {
    RAW_COLLECT_AS_STATE,
    BOX_WITH_CONSTRAINTS,
    UNGUARDED_DROPDOWN_MENU,
    UNGUARDED_CONTEXT_MENU,
    POINTER_EVENT_PASS_INITIAL,
    UNREMEMBERED_POINTER_INPUT_KEY,
    COLLAPSING_TOP_BAR_IN_COLUMN,
    HEAVY_CARD_COMPONENT,
    SUSTAINED_PERFORMANCE_OUTSIDE_OVERLAY,
    UI_REMOVE_ALL_VIEWS,
    COLLECT_BEFORE_VISIBILITY_RETURN,
}

internal data class ComposePerfFinding(
    val line: Int,
    val kind: ComposePerfViolationKind,
    val context: String,
)

internal fun scanComposePerformance(
    relativePath: String,
    source: String,
): List<ComposePerfFinding> {
    val tokens = tokenizeKotlin(source)
    val matchingClose = matchBraces(tokens)
    val matchingParen = matchParens(tokens)
    val findings = mutableListOf<ComposePerfFinding>()

    scanRawCollectAsState(tokens, findings)
    scanBoxWithConstraints(relativePath, tokens, matchingClose, findings)
    scanGuardedMenus(relativePath, tokens, matchingClose, matchingParen, findings)
    scanPointerInputDiscipline(relativePath, tokens, findings)
    scanCollapsingTopBars(relativePath, tokens, findings)
    scanHeavyCardComponents(relativePath, tokens, matchingClose, findings)
    scanSustainedPerformance(relativePath, tokens, matchingClose, findings)
    scanUiRemoveAllViews(relativePath, tokens, findings)
    scanVisibilityGuardedCollects(tokens, matchingClose, findings)

    return findings.sortedBy(ComposePerfFinding::line)
}

internal fun hasSustainedPerformanceDefaultFalse(source: String): Boolean {
    val tokens = tokenizeKotlin(source)
    val matchingClose = matchBraces(tokens)
    for (i in tokens.indices) {
        if (tokens[i].kind == TokKind.WORD && tokens[i].text == "useSustainedPerformance") {
            val rhs = assignedBooleanLiteralAfter(tokens, i, matchingClose)
            if (rhs == "false") return true
        }
    }
    return false
}

private fun scanRawCollectAsState(
    tokens: List<Tok>,
    out: MutableList<ComposePerfFinding>,
) {
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind != TokKind.WORD) continue
        if (tok.text == "import" && isRawCollectAsStateImport(tokens, i)) {
            out.add(ComposePerfFinding(tok.line, ComposePerfViolationKind.RAW_COLLECT_AS_STATE, "import collectAsState"))
        } else if (tok.text == "collectAsState") {
            val next = nextSignificant(tokens, i + 1)
            val isCall = next != null && (tokens[next].kind == TokKind.LPAREN || tokens[next].text == "<")
            if (isCall) {
                out.add(ComposePerfFinding(tok.line, ComposePerfViolationKind.RAW_COLLECT_AS_STATE, "collectAsState(...)"))
            }
        }
    }
}

private fun isRawCollectAsStateImport(
    tokens: List<Tok>,
    importIdx: Int,
): Boolean {
    val sb = StringBuilder()
    var idx = nextSignificant(tokens, importIdx + 1) ?: return false
    if (tokens[idx].kind != TokKind.WORD) return false
    sb.append(tokens[idx].text)
    while (idx + 2 < tokens.size && tokens[idx + 1].kind == TokKind.DOT) {
        val part = tokens[idx + 2]
        if (part.kind != TokKind.WORD && part.text != "*") break
        sb.append('.').append(part.text)
        idx += 2
    }
    return sb.toString() == "androidx.compose.runtime.collectAsState"
}

private fun scanBoxWithConstraints(
    relativePath: String,
    tokens: List<Tok>,
    matchingClose: Map<Int, Int>,
    out: MutableList<ComposePerfFinding>,
) {
    if (!relativePath.contains("/dish/ui/")) return
    val alwaysForbidden = relativePath.contains("/dish/ui/kit/") || relativePath.contains("/dish/ui/screens/")
    val lazyRanges = if (alwaysForbidden) emptyList() else findCallBlockRanges(tokens, matchingClose, LAZY_CONTAINER_CALLEES)
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind != TokKind.WORD || tok.text != "BoxWithConstraints") continue
        val next = nextSignificant(tokens, i + 1) ?: continue
        val isCall = tokens[next].kind == TokKind.LPAREN || tokens[next].kind == TokKind.LBRACE
        if (isCall && (alwaysForbidden || lazyRanges.any { i in it })) {
            out.add(ComposePerfFinding(tok.line, ComposePerfViolationKind.BOX_WITH_CONSTRAINTS, "BoxWithConstraints"))
        }
    }
}

private fun scanGuardedMenus(
    relativePath: String,
    tokens: List<Tok>,
    matchingClose: Map<Int, Int>,
    matchingParen: Map<Int, Int>,
    out: MutableList<ComposePerfFinding>,
) {
    if (!relativePath.contains("/dish/ui/")) return
    val inDropdownScope = relativePath.contains("/dish/ui/kit/") || relativePath.contains("/dish/ui/screens/")
    for (i in tokens.indices) {
        checkMenuCallSite(
            inDropdownScope = inDropdownScope,
            tokens = tokens,
            index = i,
            matchingClose = matchingClose,
            matchingParen = matchingParen,
            out = out,
        )
    }
}

private fun checkMenuCallSite(
    inDropdownScope: Boolean,
    tokens: List<Tok>,
    index: Int,
    matchingClose: Map<Int, Int>,
    matchingParen: Map<Int, Int>,
    out: MutableList<ComposePerfFinding>,
) {
    val tok = tokens[index]
    if (tok.kind != TokKind.WORD || !isCallSite(tokens, index)) return
    val isDropdown = inDropdownScope && tok.text == "DropdownMenu"
    if (isDropdown && !isDropdownMenuGuarded(tokens, index, matchingClose, matchingParen)) {
        out.add(ComposePerfFinding(tok.line, ComposePerfViolationKind.UNGUARDED_DROPDOWN_MENU, "DropdownMenu(...)"))
    } else if (tok.text == "DishCardContextMenu" && !isContextMenuGuarded(tokens, index, matchingClose, matchingParen)) {
        out.add(ComposePerfFinding(tok.line, ComposePerfViolationKind.UNGUARDED_CONTEXT_MENU, "DishCardContextMenu(...)"))
    }
}

private fun isDropdownMenuGuarded(
    tokens: List<Tok>,
    callIdx: Int,
    matchingClose: Map<Int, Int>,
    matchingParen: Map<Int, Int>,
): Boolean {
    val enclosingBraces = findEnclosingBraces(callIdx, matchingClose)
    val guardedByIfBlock =
        enclosingBraces.any { openBrace ->
            val cond = ifConditionRangeForBrace(tokens, openBrace, matchingParen)
            cond != null && conditionChecksPositiveExpanded(tokens, cond)
        }
    if (guardedByIfBlock) return true
    return enclosingBraces.any { openBrace -> hasEarlierNotExpandedReturnGuard(tokens, openBrace, callIdx, matchingClose) }
}

private fun conditionChecksPositiveExpanded(
    tokens: List<Tok>,
    condRange: IntRange,
): Boolean {
    val trimmed = stripOuterParens(tokens, condRange)
    if (trimmed.isEmpty() || splitTopLevelByOperator(tokens, trimmed, "||").size > 1) return false
    return splitTopLevelByOperator(tokens, trimmed, "&&").any { conjunct ->
        isSinglePositiveBoolTerm(tokens, conjunct, EXPANDED_ONLY_WORDS)
    }
}

private fun hasEarlierNotExpandedReturnGuard(
    tokens: List<Tok>,
    blockOpen: Int,
    beforeIdx: Int,
    matchingClose: Map<Int, Int>,
): Boolean {
    var i = blockOpen + 1
    while (i < beforeIdx) {
        val tok = tokens[i]
        if (tok.kind == TokKind.LBRACE) {
            i = (matchingClose[i] ?: beforeIdx) + 1
        } else if (tok.kind == TokKind.WORD && tok.text == "if") {
            val after = inspectEarlyReturnIf(tokens, i, beforeIdx, matchingClose)
            if (after == EARLY_RETURN_MATCH) return true
            i = after
        } else {
            i++
        }
    }
    return false
}

private fun inspectEarlyReturnIf(
    tokens: List<Tok>,
    ifIdx: Int,
    beforeIdx: Int,
    matchingClose: Map<Int, Int>,
): Int {
    val openParen = nextSignificant(tokens, ifIdx + 1) ?: return ifIdx + 1
    val closeParen = if (tokens[openParen].kind == TokKind.LPAREN) findMatchingCloseParen(tokens, openParen) else null
    if (closeParen == null || closeParen >= beforeIdx) return ifIdx + 1
    val hasNotExpanded = conditionChecksNegatedExpanded(tokens, (openParen + 1) until closeParen)
    val bodyStart = nextSignificant(tokens, closeParen + 1) ?: return closeParen + 1
    val bodyReturns = hasNotExpanded && branchStartsWithReturn(tokens, bodyStart, beforeIdx, matchingClose)
    return if (bodyReturns) EARLY_RETURN_MATCH else closeParen + 1
}

private fun conditionChecksNegatedExpanded(
    tokens: List<Tok>,
    condRange: IntRange,
): Boolean {
    val trimmed = stripOuterParens(tokens, condRange)
    if (trimmed.isEmpty()) return false
    return splitTopLevelByOperator(tokens, trimmed, "||").any { disjunct ->
        isSingleNegatedExpandedTerm(tokens, disjunct)
    }
}

private fun isSinglePositiveBoolTerm(
    tokens: List<Tok>,
    termRange: IntRange,
    allowedWords: Set<String>,
): Boolean {
    val items = significantTokens(tokens, stripOuterParens(tokens, termRange))
    if (items.size == 1) {
        return items[0].kind == TokKind.WORD && items[0].text in allowedWords
    }
    if (items.size != BOOL_COMPARISON_TOKEN_COUNT) return false
    val isEq = items[1].kind == TokKind.EQ && items[2].kind == TokKind.EQ
    val isNeq = items[1].text == "!" && items[2].kind == TokKind.EQ
    val expectedLiteral =
        when {
            isEq -> "true"
            isNeq -> "false"
            else -> return false
        }
    return matchesWordAndLiteral(items[0], items[3], allowedWords, expectedLiteral)
}

private fun isSingleNegatedExpandedTerm(
    tokens: List<Tok>,
    termRange: IntRange,
): Boolean {
    val items = significantTokens(tokens, stripOuterParens(tokens, termRange))
    if (items.size == 2) {
        return items[0].text == "!" && items[1].kind == TokKind.WORD && items[1].text == "expanded"
    }
    if (items.size != BOOL_COMPARISON_TOKEN_COUNT) return false
    val isEq = items[1].kind == TokKind.EQ && items[2].kind == TokKind.EQ
    val isNeq = items[1].text == "!" && items[2].kind == TokKind.EQ
    val expectedLiteral =
        when {
            isEq -> "false"
            isNeq -> "true"
            else -> return false
        }
    return matchesWordAndLiteral(items[0], items[3], EXPANDED_ONLY_WORDS, expectedLiteral)
}

private fun matchesWordAndLiteral(
    left: Tok,
    right: Tok,
    allowedWords: Set<String>,
    literal: String,
): Boolean {
    val leftMatches = left.kind == TokKind.WORD && left.text in allowedWords && right.text == literal
    val rightMatches = right.kind == TokKind.WORD && right.text in allowedWords && left.text == literal
    return leftMatches || rightMatches
}

private fun branchStartsWithReturn(
    tokens: List<Tok>,
    bodyStart: Int,
    beforeIdx: Int,
    matchingClose: Map<Int, Int>,
): Boolean {
    if (bodyStart >= beforeIdx) return false
    val tok = tokens[bodyStart]
    return when {
        tok.kind == TokKind.WORD && tok.text == "return" -> true
        tok.kind == TokKind.LBRACE -> braceStartsWithReturn(tokens, bodyStart, matchingClose)
        else -> false
    }
}

private fun braceStartsWithReturn(
    tokens: List<Tok>,
    openBrace: Int,
    matchingClose: Map<Int, Int>,
): Boolean {
    val closeBrace = matchingClose[openBrace] ?: return false
    val firstInBrace = nextSignificant(tokens, openBrace + 1) ?: return false
    return firstInBrace < closeBrace && tokens[firstInBrace].kind == TokKind.WORD && tokens[firstInBrace].text == "return"
}

private fun isContextMenuGuarded(
    tokens: List<Tok>,
    callIdx: Int,
    matchingClose: Map<Int, Int>,
    matchingParen: Map<Int, Int>,
): Boolean =
    findEnclosingBraces(callIdx, matchingClose).any { openBrace ->
        val cond = ifConditionRangeForBrace(tokens, openBrace, matchingParen)
        cond != null && conditionChecksOpenMenuItems(tokens, cond)
    }

private fun conditionChecksOpenMenuItems(
    tokens: List<Tok>,
    condRange: IntRange,
): Boolean {
    val trimmed = stripOuterParens(tokens, condRange)
    if (trimmed.isEmpty() || splitTopLevelByOperator(tokens, trimmed, "||").size > 1) return false
    return splitTopLevelByOperator(tokens, trimmed, "&&").any { conjunct ->
        isNotNullComparison(tokens, conjunct) || isSinglePositiveBoolTerm(tokens, conjunct, OPEN_MENU_CONDITION_WORDS)
    }
}

private fun isNotNullComparison(
    tokens: List<Tok>,
    termRange: IntRange,
): Boolean {
    val trimmed = stripOuterParens(tokens, termRange)
    val isSingleAtomicTerm =
        !trimmed.isEmpty() &&
            splitTopLevelByOperator(tokens, trimmed, "||").size <= 1 &&
            splitTopLevelByOperator(tokens, trimmed, "&&").size <= 1
    if (!isSingleAtomicTerm) return false
    val items = significantTokens(tokens, trimmed)
    if (items.size < MIN_NOT_NULL_TOKENS) return false
    val trailingNotNull =
        items[items.lastIndex - 2].text == "!" &&
            items[items.lastIndex - 1].kind == TokKind.EQ &&
            items.last().text == "null"
    val leadingNotNull =
        items[0].text == "null" &&
            items[1].text == "!" &&
            items[2].kind == TokKind.EQ
    return trailingNotNull || leadingNotNull
}

private fun stripOuterParens(
    tokens: List<Tok>,
    range: IntRange,
): IntRange {
    var start = nextSignificant(tokens, range.first)
    var end = prevSignificant(tokens, range.last)
    while (start != null && end != null && start <= end) {
        val wrapped = tokens[start].kind == TokKind.LPAREN && findMatchingCloseParen(tokens, start) == end
        if (!wrapped) break
        start = nextSignificant(tokens, start + 1)
        end = prevSignificant(tokens, end - 1)
    }
    return if (start != null && end != null && start <= end) start..end else IntRange.EMPTY
}

private fun splitTopLevelByOperator(
    tokens: List<Tok>,
    range: IntRange,
    operatorText: String,
): List<IntRange> {
    val parts = mutableListOf<IntRange>()
    var segStart = range.first
    var parenDepth = 0
    var braceDepth = 0
    for (i in range) {
        val tok = tokens[i]
        val isSplit = parenDepth == 0 && braceDepth == 0 && tok.text == operatorText
        when {
            tok.kind == TokKind.LPAREN -> parenDepth++
            tok.kind == TokKind.RPAREN -> parenDepth--
            tok.kind == TokKind.LBRACE -> braceDepth++
            tok.kind == TokKind.RBRACE -> braceDepth--
            isSplit -> {
                if (segStart < i) parts.add(segStart until i)
                segStart = i + 1
            }
        }
    }
    if (segStart <= range.last) parts.add(segStart..range.last)
    return parts
}

private fun significantTokens(
    tokens: List<Tok>,
    range: IntRange,
): List<Tok> =
    if (range.isEmpty()) {
        emptyList()
    } else {
        range.mapNotNull { idx -> tokens[idx].takeIf { it.kind != TokKind.NEWLINE } }
    }

private fun scanPointerInputDiscipline(
    relativePath: String,
    tokens: List<Tok>,
    out: MutableList<ComposePerfFinding>,
) {
    if (!relativePath.contains("/dish/ui/kit/") && !relativePath.contains("/dish/ui/screens/")) return
    val hasWildcardPassImport = hasWildcardPointerEventPassImport(tokens)
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind != TokKind.WORD) continue
        if (tok.text == "PointerEventPass" && isPointerEventPassInitial(tokens, i)) {
            out.add(ComposePerfFinding(tok.line, ComposePerfViolationKind.POINTER_EVENT_PASS_INITIAL, "PointerEventPass.Initial"))
        } else if (hasWildcardPassImport && tok.text == "Initial" && !isPrecededByDot(tokens, i)) {
            out.add(ComposePerfFinding(tok.line, ComposePerfViolationKind.POINTER_EVENT_PASS_INITIAL, "Initial (PointerEventPass.*)"))
        } else if (tok.text == "pointerInput") {
            inspectPointerInputKeys(tokens, i, out)
        }
    }
}

private fun hasWildcardPointerEventPassImport(tokens: List<Tok>): Boolean {
    for (i in tokens.indices) {
        if (tokens[i].kind == TokKind.WORD && tokens[i].text == "import") {
            if (readImportPath(tokens, i) == "androidx.compose.ui.input.pointer.PointerEventPass.*") {
                return true
            }
        }
    }
    return false
}

private fun readImportPath(
    tokens: List<Tok>,
    importIdx: Int,
): String {
    val sb = StringBuilder()
    var idx = nextSignificant(tokens, importIdx + 1) ?: return ""
    if (tokens[idx].kind != TokKind.WORD) return ""
    sb.append(tokens[idx].text)
    while (idx + 2 < tokens.size && tokens[idx + 1].kind == TokKind.DOT) {
        val part = tokens[idx + 2]
        if (part.kind != TokKind.WORD && part.text != "*") break
        sb.append('.').append(part.text)
        idx += 2
    }
    return sb.toString()
}

private fun isPrecededByDot(
    tokens: List<Tok>,
    idx: Int,
): Boolean {
    val prev = prevSignificant(tokens, idx - 1)
    return prev != null && tokens[prev].kind == TokKind.DOT
}

private fun isPointerEventPassInitial(
    tokens: List<Tok>,
    idx: Int,
): Boolean {
    val dot = nextSignificant(tokens, idx + 1) ?: return false
    val member = nextSignificant(tokens, dot + 1) ?: return false
    return tokens[dot].kind == TokKind.DOT && tokens[member].kind == TokKind.WORD && tokens[member].text == "Initial"
}

private fun inspectPointerInputKeys(
    tokens: List<Tok>,
    callIdx: Int,
    out: MutableList<ComposePerfFinding>,
) {
    val openParen = nextSignificant(tokens, callIdx + 1) ?: return
    if (tokens[openParen].kind != TokKind.LPAREN) return
    val closeParen = findMatchingCloseParen(tokens, openParen) ?: return
    val argRanges = splitTopLevelArgs(tokens, openParen + 1, closeParen)
    for (range in argRanges) {
        val badKey = findForbiddenPointerInputKey(tokens, range)
        if (badKey != null) {
            out.add(ComposePerfFinding(tokens[range.first].line, ComposePerfViolationKind.UNREMEMBERED_POINTER_INPUT_KEY, badKey))
        }
    }
}

private fun findForbiddenPointerInputKey(
    tokens: List<Tok>,
    argRange: IntRange,
): String? {
    val first = nextSignificant(tokens, argRange.first)?.takeIf { it <= argRange.last }
    val exprStart = first?.let { stripNamedKeyParam(tokens, it, argRange.last) } ?: return null
    val hasLambda = (exprStart..argRange.last).any { tokens[it].kind == TokKind.LBRACE }
    val hasMethodRef = (exprStart..argRange.last).any { tokens[it].text == "::" }
    val lastIdent = if (hasLambda || hasMethodRef) null else trailingIdentifier(tokens, exprStart, argRange.last)
    return when {
        hasLambda -> "pointerInput({ ... })"
        hasMethodRef -> "pointerInput(::...)"
        lastIdent != null && isCallbackIdentifier(lastIdent) -> "pointerInput($lastIdent)"
        else -> null
    }
}

private fun stripNamedKeyParam(
    tokens: List<Tok>,
    first: Int,
    last: Int,
): Int? {
    val second = nextSignificant(tokens, first + 1)
    val isNamed = second != null && second <= last && tokens[first].kind == TokKind.WORD && tokens[second].kind == TokKind.EQ
    if (!isNamed) return first
    if (tokens[first].text == "block") return null
    return nextSignificant(tokens, second + 1)?.takeIf { it <= last }
}

private fun trailingIdentifier(
    tokens: List<Tok>,
    start: Int,
    end: Int,
): String? {
    var lastWord: String? = null
    for (i in start..end) {
        val tok = tokens[i]
        when (tok.kind) {
            TokKind.NEWLINE -> Unit
            TokKind.WORD -> lastWord = tok.text
            TokKind.DOT -> Unit
            else -> return null
        }
    }
    return lastWord
}

private fun isCallbackIdentifier(name: String): Boolean =
    hasPrefixFollowedByUpper(name, "on") ||
        hasPrefixFollowedByUpper(name, "trigger") ||
        hasPrefixFollowedByUpper(name, "action") ||
        name == "action"

private fun hasPrefixFollowedByUpper(
    name: String,
    prefix: String,
): Boolean = name.startsWith(prefix) && name.length > prefix.length && name[prefix.length].isUpperCase()

private fun scanCollapsingTopBars(
    relativePath: String,
    tokens: List<Tok>,
    out: MutableList<ComposePerfFinding>,
) {
    if (!relativePath.contains("/dish/ui/kit/") && !relativePath.contains("/dish/ui/screens/")) return
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind == TokKind.WORD && tok.text in FORBIDDEN_COLLAPSING_TOP_BARS && isCallSite(tokens, i)) {
            out.add(ComposePerfFinding(tok.line, ComposePerfViolationKind.COLLAPSING_TOP_BAR_IN_COLUMN, "${tok.text}(...)"))
        }
    }
}

private fun scanHeavyCardComponents(
    relativePath: String,
    tokens: List<Tok>,
    matchingClose: Map<Int, Int>,
    out: MutableList<ComposePerfFinding>,
) {
    val ranges =
        when {
            relativePath.endsWith("/ui/kit/DishCards.kt") -> listOf(tokens.indices)
            relativePath.endsWith("/ui/kit/DishPrimitives.kt") -> findFunctionBodyRanges(tokens, matchingClose, "DishCard")
            else -> emptyList()
        }
    if (ranges.isEmpty()) return
    for (range in ranges) {
        for (i in range) {
            val tok = tokens[i]
            if (tok.kind != TokKind.WORD || tok.text !in FORBIDDEN_CARD_COMPONENTS) continue
            val prev = prevSignificant(tokens, i - 1)
            val isMemberOrDecl = prev != null && (tokens[prev].kind == TokKind.DOT || tokens[prev].text == "fun")
            val next = nextSignificant(tokens, i + 1)
            val isCall = next != null && (tokens[next].kind == TokKind.LPAREN || tokens[next].kind == TokKind.LBRACE)
            if (!isMemberOrDecl && isCall) {
                out.add(ComposePerfFinding(tok.line, ComposePerfViolationKind.HEAVY_CARD_COMPONENT, "${tok.text}(...)"))
            }
        }
    }
}

private fun scanSustainedPerformance(
    relativePath: String,
    tokens: List<Tok>,
    matchingClose: Map<Int, Int>,
    out: MutableList<ComposePerfFinding>,
) {
    val allowWindowCall = relativePath == GAMEPAD_HOST_PATH
    val allowOverlayOptIn = relativePath in SUSTAINED_PERFORMANCE_OVERLAY_ALLOWLIST
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind != TokKind.WORD) continue
        if (!allowWindowCall && tok.text == "setSustainedPerformanceMode" && isCallSite(tokens, i)) {
            out.add(
                ComposePerfFinding(
                    tok.line,
                    ComposePerfViolationKind.SUSTAINED_PERFORMANCE_OUTSIDE_OVERLAY,
                    "setSustainedPerformanceMode(...)",
                ),
            )
        } else if (
            !allowOverlayOptIn &&
            tok.text == "useSustainedPerformance" &&
            assignedBooleanLiteralAfter(tokens, i, matchingClose) == "true"
        ) {
            out.add(
                ComposePerfFinding(
                    tok.line,
                    ComposePerfViolationKind.SUSTAINED_PERFORMANCE_OUTSIDE_OVERLAY,
                    "useSustainedPerformance = true",
                ),
            )
        } else if (!allowOverlayOptIn && tok.text == "setSustainedPerformance" && isSingleTrueArgCall(tokens, i)) {
            out.add(
                ComposePerfFinding(
                    tok.line,
                    ComposePerfViolationKind.SUSTAINED_PERFORMANCE_OUTSIDE_OVERLAY,
                    "setSustainedPerformance(true)",
                ),
            )
        }
    }
}

private fun assignedBooleanLiteralAfter(
    tokens: List<Tok>,
    nameIdx: Int,
    matchingClose: Map<Int, Int>,
): String? {
    var i = nameIdx + 1
    while (i < tokens.size) {
        val tok = tokens[i]
        val stop =
            tok.kind == TokKind.SEMI ||
                tok.kind == TokKind.RBRACE ||
                (tok.kind == TokKind.WORD && tok.text in DECL_BOUNDARY_WORDS)
        if (tok.kind == TokKind.EQ) {
            return nextSignificant(tokens, i + 1)?.let { tokens[it].text }?.takeIf { it == "true" || it == "false" }
        }
        if (tok.kind == TokKind.LBRACE) {
            return blockReturnedBooleanLiteral(tokens, i, matchingClose)
        }
        if (stop) return null
        i++
    }
    return null
}

private fun blockReturnedBooleanLiteral(
    tokens: List<Tok>,
    openBrace: Int,
    matchingClose: Map<Int, Int>,
): String? {
    val closeBrace = matchingClose[openBrace] ?: return null
    var sawFalse = false
    for (i in (openBrace + 1) until closeBrace) {
        if (tokens[i].kind != TokKind.WORD || tokens[i].text != "return") continue
        val returned = nextSignificant(tokens, i + 1)?.takeIf { it < closeBrace }?.let { tokens[it].text }
        if (returned == "true") return "true"
        if (returned == "false") sawFalse = true
    }
    return if (sawFalse) "false" else null
}

private fun isSingleTrueArgCall(
    tokens: List<Tok>,
    nameIdx: Int,
): Boolean {
    val open = nextSignificant(tokens, nameIdx + 1)?.takeIf { tokens[it].kind == TokKind.LPAREN } ?: return false
    val close = findMatchingCloseParen(tokens, open) ?: return false
    val args = significantTokens(tokens, (open + 1) until close)
    val positionalTrue = args.size == 1 && args[0].kind == TokKind.WORD && args[0].text == "true"
    val namedTrue =
        args.size == NAMED_TRUE_ARG_TOKEN_COUNT &&
            args[0].kind == TokKind.WORD &&
            args[1].kind == TokKind.EQ &&
            args[2].kind == TokKind.WORD &&
            args[2].text == "true"
    return positionalTrue || namedTrue
}

private fun scanUiRemoveAllViews(
    relativePath: String,
    tokens: List<Tok>,
    out: MutableList<ComposePerfFinding>,
) {
    if (!relativePath.contains("/dish/ui/")) return
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind == TokKind.WORD && tok.text == "removeAllViews" && isCallSite(tokens, i)) {
            out.add(ComposePerfFinding(tok.line, ComposePerfViolationKind.UI_REMOVE_ALL_VIEWS, "removeAllViews()"))
        }
    }
}

private fun scanVisibilityGuardedCollects(
    tokens: List<Tok>,
    matchingClose: Map<Int, Int>,
    out: MutableList<ComposePerfFinding>,
) {
    for (range in findComposableBlockRanges(tokens, matchingClose)) {
        val earlyReturnIdx = findEarlyVisibilityReturn(tokens, range.first, range.last, matchingClose) ?: continue
        val collectIndices = findCollectWithLifecycleCalls(tokens, range.first + 1, earlyReturnIdx)
        if (collectIndices.size > 1) {
            for (idx in collectIndices.drop(1)) {
                out.add(
                    ComposePerfFinding(
                        tokens[idx].line,
                        ComposePerfViolationKind.COLLECT_BEFORE_VISIBILITY_RETURN,
                        "collectAsStateWithLifecycle() before visibility early return",
                    ),
                )
            }
        }
    }
}

private fun findComposableBlockRanges(
    tokens: List<Tok>,
    matchingClose: Map<Int, Int>,
): List<IntRange> = tokens.indices.mapNotNull { i -> composableBlockRangeAt(tokens, i, matchingClose) }

private fun composableBlockRangeAt(
    tokens: List<Tok>,
    index: Int,
    matchingClose: Map<Int, Int>,
): IntRange? {
    if (tokens[index].text != "@") return null
    val ann = nextSignificant(tokens, index + 1) ?: return null
    val isComposable = tokens[ann].kind == TokKind.WORD && tokens[ann].text == "Composable"
    val funIdx = if (isComposable) findFunAfterAnnotations(tokens, ann + 1) else null
    val openBrace = funIdx?.let { findBlockBodyOpenBrace(tokens, it + 1) }
    return openBrace?.let { brace -> matchingClose[brace]?.let { close -> brace..close } }
}

private fun findFunAfterAnnotations(
    tokens: List<Tok>,
    startIdx: Int,
): Int? {
    var i = startIdx
    while (i < tokens.size) {
        val tok = tokens[i]
        when {
            tok.kind == TokKind.NEWLINE -> i++
            tok.kind == TokKind.WORD && tok.text == "fun" -> return i
            tok.kind == TokKind.WORD && tok.text in COMPOSABLE_FUN_MODIFIERS -> i++
            tok.text == "@" -> i = skipOneAnnotation(tokens, i + 1) ?: return null
            else -> return null
        }
    }
    return null
}

private fun skipOneAnnotation(
    tokens: List<Tok>,
    startIdx: Int,
): Int? {
    val next = nextSignificant(tokens, startIdx) ?: return null
    val after = nextSignificant(tokens, next + 1)
    if (after == null || tokens[after].kind != TokKind.LPAREN) return next + 1
    val close = findMatchingCloseParen(tokens, after) ?: tokens.size
    return close + 1
}

private fun findBlockBodyOpenBrace(
    tokens: List<Tok>,
    startIdx: Int,
): Int? {
    var i = startIdx
    var parenDepth = 0
    while (i < tokens.size) {
        val tok = tokens[i]
        when {
            tok.kind == TokKind.LPAREN -> parenDepth++
            tok.kind == TokKind.RPAREN && parenDepth > 0 -> parenDepth--
            parenDepth == 0 && tok.kind == TokKind.LBRACE -> return i
            parenDepth == 0 && (tok.kind == TokKind.EQ || tok.kind == TokKind.SEMI || tok.kind == TokKind.RBRACE) -> return null
        }
        i++
    }
    return null
}

private fun findEarlyVisibilityReturn(
    tokens: List<Tok>,
    blockOpen: Int,
    blockClose: Int,
    matchingClose: Map<Int, Int>,
): Int? {
    var i = blockOpen + 1
    while (i < blockClose) {
        val tok = tokens[i]
        if (tok.kind == TokKind.LBRACE) {
            i = (matchingClose[i] ?: blockClose) + 1
        } else if (tok.kind == TokKind.WORD && tok.text == "if") {
            val step = inspectVisibilityGuardIf(tokens, i, blockClose, matchingClose)
            if (step == EARLY_RETURN_MATCH) return i
            i = step
        } else {
            i++
        }
    }
    return null
}

private fun inspectVisibilityGuardIf(
    tokens: List<Tok>,
    ifIdx: Int,
    blockClose: Int,
    matchingClose: Map<Int, Int>,
): Int {
    val openParen = nextSignificant(tokens, ifIdx + 1) ?: return ifIdx + 1
    val closeParen = if (tokens[openParen].kind == TokKind.LPAREN) findMatchingCloseParen(tokens, openParen) else null
    if (closeParen == null || closeParen >= blockClose) return ifIdx + 1
    val bodyStart = nextSignificant(tokens, closeParen + 1) ?: return closeParen + 1
    val isGuard =
        conditionChecksNegatedVisibility(tokens, (openParen + 1) until closeParen) &&
            branchStartsWithReturn(tokens, bodyStart, blockClose, matchingClose)
    return if (isGuard) EARLY_RETURN_MATCH else closeParen + 1
}

private fun conditionChecksNegatedVisibility(
    tokens: List<Tok>,
    condRange: IntRange,
): Boolean {
    val trimmed = stripOuterParens(tokens, condRange)
    if (trimmed.isEmpty()) return false
    return splitTopLevelByOperator(tokens, trimmed, "||").any { disjunct ->
        isSingleNegatedVisibilityTerm(tokens, disjunct)
    }
}

private fun isSingleNegatedVisibilityTerm(
    tokens: List<Tok>,
    termRange: IntRange,
): Boolean {
    val items = significantTokens(tokens, stripOuterParens(tokens, termRange))
    if (items.size == 2) {
        return items[0].text == "!" && items[1].kind == TokKind.WORD && items[1].text in VISIBILITY_GUARD_WORDS
    }
    if (items.size != BOOL_COMPARISON_TOKEN_COUNT) return false
    val isEq = items[1].kind == TokKind.EQ && items[2].kind == TokKind.EQ
    val isNeq = items[1].text == "!" && items[2].kind == TokKind.EQ
    val expectedLiteral =
        when {
            isEq -> "false"
            isNeq -> "true"
            else -> return false
        }
    return matchesWordAndLiteral(items[0], items[3], VISIBILITY_GUARD_WORDS, expectedLiteral)
}

private fun findCollectWithLifecycleCalls(
    tokens: List<Tok>,
    startIdx: Int,
    endExclusive: Int,
): List<Int> {
    val hits = mutableListOf<Int>()
    for (i in startIdx until endExclusive) {
        if (tokens[i].kind == TokKind.WORD && tokens[i].text == "collectAsStateWithLifecycle" && isCallSite(tokens, i)) {
            hits.add(i)
        }
    }
    return hits
}

private fun isCallSite(
    tokens: List<Tok>,
    nameIdx: Int,
): Boolean {
    val prev = prevSignificant(tokens, nameIdx - 1)
    if (prev != null && tokens[prev].kind == TokKind.WORD && tokens[prev].text == "fun") return false
    val next = nextSignificant(tokens, nameIdx + 1)
    return next != null && tokens[next].kind == TokKind.LPAREN
}

private fun findCallBlockRanges(
    tokens: List<Tok>,
    matchingClose: Map<Int, Int>,
    callees: Set<String>,
): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind == TokKind.WORD && tok.text in callees) {
            collectCallBlockRangesAt(tokens, i, matchingClose, ranges)
        }
    }
    return ranges
}

private fun collectCallBlockRangesAt(
    tokens: List<Tok>,
    calleeIdx: Int,
    matchingClose: Map<Int, Int>,
    out: MutableList<IntRange>,
) {
    val next = nextAfterOptionalTypeArgs(tokens, calleeIdx + 1) ?: return
    if (tokens[next].kind == TokKind.LBRACE) {
        matchingClose[next]?.let { out.add(next..it) }
        return
    }
    val closeParen = if (tokens[next].kind == TokKind.LPAREN) findMatchingCloseParen(tokens, next) else null
    if (closeParen == null) return
    val trailing = nextSignificant(tokens, closeParen + 1)
    if (trailing != null && tokens[trailing].kind == TokKind.LBRACE) {
        matchingClose[trailing]?.let { out.add(trailing..it) }
    }
    addNamedContentBraceRanges(tokens, next, closeParen, matchingClose, out)
}

private fun nextAfterOptionalTypeArgs(
    tokens: List<Tok>,
    startIdx: Int,
): Int? {
    val next = nextSignificant(tokens, startIdx) ?: return null
    return if (tokens[next].text == "<") skipAngleBrackets(tokens, next) else next
}

private fun skipAngleBrackets(
    tokens: List<Tok>,
    openIdx: Int,
): Int? {
    var depth = 0
    for (i in openIdx until tokens.size) {
        when (tokens[i].text) {
            "<" -> depth++
            ">" -> {
                depth--
                if (depth == 0) return nextSignificant(tokens, i + 1)
            }
        }
    }
    return null
}

private fun addNamedContentBraceRanges(
    tokens: List<Tok>,
    openParen: Int,
    closeParen: Int,
    matchingClose: Map<Int, Int>,
    out: MutableList<IntRange>,
) {
    for (i in (openParen + 1) until closeParen) {
        namedContentBraceRangeAt(tokens, i, matchingClose)?.let(out::add)
    }
}

private fun namedContentBraceRangeAt(
    tokens: List<Tok>,
    idx: Int,
    matchingClose: Map<Int, Int>,
): IntRange? {
    if (tokens[idx].kind != TokKind.WORD || tokens[idx].text != "content") return null
    val eq = nextSignificant(tokens, idx + 1)?.takeIf { tokens[it].kind == TokKind.EQ } ?: return null
    val brace = nextSignificant(tokens, eq + 1)?.takeIf { tokens[it].kind == TokKind.LBRACE } ?: return null
    return matchingClose[brace]?.let { brace..it }
}

private fun findFunctionBodyRanges(
    tokens: List<Tok>,
    matchingClose: Map<Int, Int>,
    functionName: String,
): List<IntRange> = tokens.indices.mapNotNull { i -> functionBodyRangeAt(tokens, i, matchingClose, functionName) }

private fun functionBodyRangeAt(
    tokens: List<Tok>,
    funIdx: Int,
    matchingClose: Map<Int, Int>,
    functionName: String,
): IntRange? {
    if (tokens[funIdx].kind != TokKind.WORD || tokens[funIdx].text != "fun") return null
    val nameIdx = nextSignificant(tokens, funIdx + 1)
    val matchesName = nameIdx != null && tokens[nameIdx].kind == TokKind.WORD && tokens[nameIdx].text == functionName
    val openParen = if (matchesName) nextSignificant(tokens, nameIdx + 1) else null
    val closeParen =
        if (openParen != null && tokens[openParen].kind == TokKind.LPAREN) {
            findMatchingCloseParen(tokens, openParen)
        } else {
            null
        }
    return closeParen?.let { resolveFunctionBodyRange(tokens, it + 1, matchingClose) }
}

private fun resolveFunctionBodyRange(
    tokens: List<Tok>,
    startIdx: Int,
    matchingClose: Map<Int, Int>,
): IntRange? {
    var i = startIdx
    while (i < tokens.size) {
        when (tokens[i].kind) {
            TokKind.LBRACE -> return matchingClose[i]?.let { i..it }
            TokKind.EQ -> return (i + 1) until findExpressionBodyEnd(tokens, i + 1)
            TokKind.SEMI -> return null
            else -> i++
        }
    }
    return null
}

private fun findExpressionBodyEnd(
    tokens: List<Tok>,
    startIdx: Int,
): Int {
    var parenDepth = 0
    var braceDepth = 0
    var sawToken = false
    var afterNewline = false
    for (i in startIdx until tokens.size) {
        val tok = tokens[i]
        val atTopLevel = parenDepth == 0 && braceDepth == 0
        val isBoundary = atTopLevel && sawToken && afterNewline && isTopLevelDeclStarter(tok)
        if (isBoundary || (atTopLevel && tok.kind == TokKind.SEMI)) return i
        when (tok.kind) {
            TokKind.NEWLINE -> afterNewline = true
            TokKind.LPAREN -> {
                parenDepth++
                sawToken = true
                afterNewline = false
            }
            TokKind.RPAREN -> {
                parenDepth--
                sawToken = true
                afterNewline = false
            }
            TokKind.LBRACE -> {
                braceDepth++
                sawToken = true
                afterNewline = false
            }
            TokKind.RBRACE -> {
                braceDepth--
                sawToken = true
                afterNewline = false
            }
            else -> {
                sawToken = true
                afterNewline = false
            }
        }
    }
    return tokens.size
}

private fun isTopLevelDeclStarter(tok: Tok): Boolean = tok.text == "@" || (tok.kind == TokKind.WORD && tok.text in DECL_BOUNDARY_WORDS)

private fun findEnclosingBraces(
    targetIdx: Int,
    matchingClose: Map<Int, Int>,
): List<Int> =
    matchingClose.entries
        .filter { (open, close) -> targetIdx in (open + 1) until close }
        .map { it.key }
        .sortedDescending()

private fun ifConditionRangeForBrace(
    tokens: List<Tok>,
    openBrace: Int,
    matchingParen: Map<Int, Int>,
): IntRange? {
    val closeParen = prevSignificant(tokens, openBrace - 1)?.takeIf { tokens[it].kind == TokKind.RPAREN }
    val openParen = closeParen?.let(matchingParen::get)
    val beforeParen = openParen?.let { prevSignificant(tokens, it - 1) }
    val isIf = beforeParen != null && tokens[beforeParen].kind == TokKind.WORD && tokens[beforeParen].text == "if"
    return if (isIf) (openParen + 1) until closeParen else null
}

private fun findMatchingCloseParen(
    tokens: List<Tok>,
    openParenIdx: Int,
): Int? {
    var depth = 0
    for (i in openParenIdx until tokens.size) {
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

private fun splitTopLevelArgs(
    tokens: List<Tok>,
    start: Int,
    endExclusive: Int,
): List<IntRange> {
    val ranges = mutableListOf<IntRange>()
    var segStart = start
    var parenDepth = 0
    var braceDepth = 0
    for (i in start until endExclusive) {
        val kind = tokens[i].kind
        val isTopLevelComma = kind == TokKind.COMMA && parenDepth == 0 && braceDepth == 0
        when {
            kind == TokKind.LPAREN -> parenDepth++
            kind == TokKind.RPAREN -> parenDepth--
            kind == TokKind.LBRACE -> braceDepth++
            kind == TokKind.RBRACE -> braceDepth--
            isTopLevelComma -> {
                if (segStart < i) ranges.add(segStart until i)
                segStart = i + 1
            }
        }
    }
    if (segStart < endExclusive) ranges.add(segStart until endExclusive)
    return ranges
}

private const val EARLY_RETURN_MATCH = -1
private const val BOOL_COMPARISON_TOKEN_COUNT = 4
private const val MIN_NOT_NULL_TOKENS = 4
private const val NAMED_TRUE_ARG_TOKEN_COUNT = 3
private const val GAMEPAD_HOST_PATH = "app/src/main/java/com/tinkernorth/dish/hotpath/overlay/GamepadActivityHost.kt"

private val LAZY_CONTAINER_CALLEES =
    setOf(
        "LazyColumn",
        "LazyRow",
        "LazyVerticalGrid",
        "LazyHorizontalGrid",
        "LazyVerticalStaggeredGrid",
        "LazyHorizontalStaggeredGrid",
        "item",
        "items",
        "itemsIndexed",
        "stickyHeader",
    )
private val FORBIDDEN_COLLAPSING_TOP_BARS = setOf("MediumTopAppBar", "LargeTopAppBar")
private val FORBIDDEN_CARD_COMPONENTS =
    setOf(
        "FlowRow",
        "DishResponsiveRow",
        "Surface",
        "OutlinedCard",
        "Card",
        "ElevatedCard",
        "Button",
        "FilledTonalButton",
        "OutlinedButton",
        "TextButton",
        "IconButton",
        "FilledTonalIconButton",
        "RadioButton",
        "SingleChoiceSegmentedButtonRow",
        "SegmentedButton",
        "CircularProgressIndicator",
        "LinearProgressIndicator",
    )
private val EXPANDED_ONLY_WORDS = setOf("expanded")
private val VISIBILITY_GUARD_WORDS = setOf("visible", "isVisible", "expanded")
private val COMPOSABLE_FUN_MODIFIERS = setOf("public", "private", "internal", "protected", "inline", "override", "open", "final")
private val OPEN_MENU_CONDITION_WORDS = setOf("expanded", "menuOpen", "isMenuOpen", "showMenu")
private val DECL_BOUNDARY_WORDS =
    setOf("fun", "val", "var", "class", "interface", "object", "override", "private", "protected", "public", "internal")
private val SUSTAINED_PERFORMANCE_OVERLAY_ALLOWLIST =
    setOf(
        GAMEPAD_HOST_PATH,
        "app/src/main/java/com/tinkernorth/dish/ui/main/BaseInputOverlayActivity.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/main/GamepadOverlayActivity.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/main/TouchpadOverlayActivity.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/main/MouseOverlayActivity.kt",
    )
