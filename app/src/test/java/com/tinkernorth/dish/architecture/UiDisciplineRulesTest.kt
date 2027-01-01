// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Enforces CONTRIBUTING.md's UI rules:
 * - Views are inflated from XML, never constructed programmatically in Kotlin.
 * - No raw dp/sp density math in `ui/` outside custom canvas `View` subclasses.
 * - All in-app Activity navigation goes through `DishNavigator` (plus `OpenDish.kt`'s launcher `PendingIntent`).
 */
class UiDisciplineRulesTest {
    private val layout = discoverRepoLayout()

    @Test
    fun `no programmatic view construction or raw density math in ui sources`() {
        val uiFiles =
            layout
                .productionKotlinFiles()
                .filter { file -> layout.relativePath(file).contains("/dish/ui/") }
        assertTrue("expected to scan ui kotlin files", uiFiles.size > MIN_UI_FILES)
        val findings = uiFiles.flatMap(::uiFindingsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `all in-app activity navigation goes through DishNavigator`() {
        val prodFiles = layout.productionKotlinFiles()
        assertTrue("expected to scan production kotlin files", prodFiles.size > MIN_UI_FILES)
        val findings = prodFiles.flatMap(::navigationFindingsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `rule N4 prohibits concrete Activity parameters on non-Activity ui controllers`() {
        val uiFiles =
            layout
                .productionKotlinFiles()
                .filter { file -> layout.relativePath(file).contains("/dish/ui/") }
        assertTrue("expected to scan ui kotlin files", uiFiles.size > MIN_UI_FILES)
        val findings = uiFiles.flatMap(::activityParamFindingsInFile)
        assertEquals(emptyList<String>(), findings)
    }

    @Test
    fun `rule N4 catches concrete Activity parameter in ui controller while allowing Context and Activity classes`() {
        val bad =
            """
            package com.tinkernorth.dish.ui.main
            internal class BadController(private val activity: PlaySurfaceActivity)
            """.trimIndent()
        assertEquals(
            listOf(UiViolationKind.ACTIVITY_PARAM_ON_CONTROLLER),
            scanActivityParameters("app/src/main/java/com/tinkernorth/dish/ui/main/BadController.kt", bad).map(UiFinding::kind),
        )
        val good =
            """
            package com.tinkernorth.dish.ui.main
            internal class GoodBinder(private val context: Context)
            """.trimIndent()
        assertEquals(
            emptyList<UiFinding>(),
            scanActivityParameters("app/src/main/java/com/tinkernorth/dish/ui/main/GoodBinder.kt", good),
        )
    }

    @Test
    fun `programmatic view construction is caught while inheritance and findViewById are allowed`() {
        val bad =
            """
            fun build(context: Context): View {
                val frame = FrameLayout(context)
                val label = TextView(context)
                return frame
            }
            """.trimIndent()
        assertEquals(
            listOf(UiViolationKind.PROGRAMMATIC_VIEW, UiViolationKind.PROGRAMMATIC_VIEW),
            scanUiDiscipline("app/src/main/java/com/tinkernorth/dish/ui/Bad.kt", bad).map(UiFinding::kind),
        )

        val good =
            """
            class HoldButtonView(context: Context) : MaterialButton(context) {
                fun find(root: View) = root.findViewById<TextView>(R.id.label)
            }
            """.trimIndent()
        assertEquals(
            emptyList<UiFinding>(),
            scanUiDiscipline("app/src/main/java/com/tinkernorth/dish/ui/Good.kt", good),
        )
        val composeGood =
            """
            import androidx.compose.material3.Button
            @Composable
            fun Action(onTap: () -> Unit) {
                Button(onClick = onTap) {}
            }
            """.trimIndent()
        assertEquals(
            emptyList<UiFinding>(),
            scanUiDiscipline("app/src/main/java/com/tinkernorth/dish/ui/GoodCompose.kt", composeGood),
        )
    }

    @Test
    fun `raw density math outside custom canvas views is caught`() {
        val source =
            """
            fun px(resources: Resources): Float =
                TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 8f, resources.displayMetrics) +
                    resources.displayMetrics.density
            """.trimIndent()
        assertEquals(
            listOf(UiViolationKind.RAW_DENSITY_MATH, UiViolationKind.RAW_DENSITY_MATH),
            scanUiDiscipline("app/src/main/java/com/tinkernorth/dish/ui/Bad.kt", source).map(UiFinding::kind),
        )
    }

    @Test
    fun `direct activity class navigation outside DishNavigator is caught`() {
        val source = "fun open(ctx: Context) = ctx.startActivity(Intent(ctx, SettingsActivity::class.java))\n"
        assertEquals(
            listOf(UiViolationKind.DIRECT_ACTIVITY_NAV),
            scanActivityNavigation("app/src/main/java/com/tinkernorth/dish/ui/Bad.kt", source).map(UiFinding::kind),
        )
        assertEquals(
            emptyList<UiFinding>(),
            scanActivityNavigation("app/src/main/java/com/tinkernorth/dish/ui/common/DishNavigator.kt", source),
        )
    }

    @Test
    fun `reversed fillMaxSize or fillMaxWidth before widthIn is caught while widthIn first is allowed`() {
        val bad =
            """
            @Composable
            fun Broken() {
                Box(modifier = Modifier.fillMaxSize().widthIn(max = DishLayout.contentMaxReading)) {}
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(insets)
                            .widthIn(max = DishLayout.contentMaxGrid),
                ) {}
            }
            """.trimIndent()
        assertEquals(
            listOf(UiViolationKind.REVERSED_WIDTH_CAP, UiViolationKind.REVERSED_WIDTH_CAP),
            scanUiDiscipline("app/src/main/java/com/tinkernorth/dish/ui/Bad.kt", bad).map(UiFinding::kind),
        )

        val good =
            """
            @Composable
            fun Centered() {
                Box(modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize()) {}
                Column(
                    modifier =
                        Modifier
                            .windowInsetsPadding(insets)
                            .widthIn(max = DishLayout.contentMaxReading)
                            .fillMaxSize(),
                ) {}
            }
            """.trimIndent()
        assertEquals(
            emptyList<UiFinding>(),
            scanUiDiscipline("app/src/main/java/com/tinkernorth/dish/ui/Good.kt", good),
        )
    }

    @Test
    fun `fixed-offset removeViews and diagnostics card syncLinePrefix are caught`() {
        val badOffset =
            """
            fun update(group: ChipGroup) {
                group.removeViews(1, group.childCount - 1)
            }
            """.trimIndent()
        assertEquals(
            listOf(UiViolationKind.CHILD_OFFSET_BOOKKEEPING),
            scanUiDiscipline("app/src/main/java/com/tinkernorth/dish/ui/diagnostics/SupportReportActivity.kt", badOffset)
                .map(UiFinding::kind),
        )

        val badCardSync =
            """
            fun updateCard(column: LinearLayout, lines: List<String>) {
                column.syncLinePrefix(lines, column.childCount, false)
            }
            """.trimIndent()
        assertEquals(
            listOf(UiViolationKind.CHILD_OFFSET_BOOKKEEPING),
            scanUiDiscipline("app/src/main/java/com/tinkernorth/dish/ui/diagnostics/DiagnosticsCardRows.kt", badCardSync)
                .map(UiFinding::kind),
        )

        val good =
            """
            fun clear(group: ViewGroup, views: List<View>) {
                views.forEach(group::removeView)
                group.removeViews(0, group.childCount)
            }
            """.trimIndent()
        assertEquals(
            emptyList<UiFinding>(),
            scanUiDiscipline("app/src/main/java/com/tinkernorth/dish/ui/diagnostics/DiagnosticsRows.kt", good),
        )
    }

    private fun uiFindingsInFile(file: File): List<String> {
        val path = layout.relativePath(file)
        return scanUiDiscipline(path, file.readText()).map { finding ->
            "$path:${finding.line} [${finding.kind}] ${finding.context}"
        }
    }

    private fun navigationFindingsInFile(file: File): List<String> {
        val path = layout.relativePath(file)
        return scanActivityNavigation(path, file.readText()).map { finding ->
            "$path:${finding.line} [${finding.kind}] ${finding.context}"
        }
    }

    private fun activityParamFindingsInFile(file: File): List<String> {
        val path = layout.relativePath(file)
        return scanActivityParameters(path, file.readText()).map { finding ->
            "$path:${finding.line} [${finding.kind}] ${finding.context}"
        }
    }

    private companion object {
        const val MIN_UI_FILES = 20
    }
}

internal enum class UiViolationKind {
    PROGRAMMATIC_VIEW,
    RAW_DENSITY_MATH,
    DIRECT_ACTIVITY_NAV,
    REVERSED_WIDTH_CAP,
    ACTIVITY_PARAM_ON_CONTROLLER,
    CHILD_OFFSET_BOOKKEEPING,
}

internal data class UiFinding(
    val line: Int,
    val kind: UiViolationKind,
    val context: String,
)

internal fun scanUiDiscipline(
    relativePath: String,
    source: String,
): List<UiFinding> {
    val tokens = tokenizeKotlin(source)
    val imports = extractImports(source)
    val usesComposeButton =
        ("androidx.compose.material3.Button" in imports || "androidx.compose.material3.*" in imports) &&
            "android.widget.Button" !in imports
    val findings = mutableListOf<UiFinding>()
    scanProgrammaticViews(tokens, usesComposeButton, findings)
    scanReversedWidthCaps(tokens, findings)
    scanChildOffsetBookkeeping(relativePath, tokens, findings)
    if (relativePath !in CANVAS_VIEW_DENSITY_ALLOWLIST) {
        scanDensityMath(tokens, findings)
    }
    return findings.sortedBy(UiFinding::line)
}

internal fun scanActivityNavigation(
    relativePath: String,
    source: String,
): List<UiFinding> {
    if (relativePath in ACTIVITY_NAV_ALLOWLIST) return emptyList()
    val tokens = tokenizeKotlin(source)
    val findings = mutableListOf<UiFinding>()
    for (i in 0 until tokens.size - 2) {
        val tok = tokens[i]
        val isActivityWord = tok.kind == TokKind.WORD && tok.text.endsWith("Activity")
        val isClassLiteral = tokens[i + 1].text == "::" && tokens[i + 2].text == "class"
        if (isActivityWord && isClassLiteral) {
            findings.add(UiFinding(tok.line, UiViolationKind.DIRECT_ACTIVITY_NAV, "${tok.text}::class"))
        }
    }
    return findings
}

private fun scanProgrammaticViews(
    tokens: List<Tok>,
    usesComposeButton: Boolean,
    out: MutableList<UiFinding>,
) {
    for (i in tokens.indices) {
        inspectProgrammaticViewAt(tokens, i, usesComposeButton, out)
    }
}

private fun inspectProgrammaticViewAt(
    tokens: List<Tok>,
    index: Int,
    usesComposeButton: Boolean,
    out: MutableList<UiFinding>,
) {
    val tok = tokens[index]
    val isComposeButton = usesComposeButton && tok.text == "Button"
    if (tok.kind != TokKind.WORD || tok.text !in FORBIDDEN_VIEW_CONSTRUCTORS || isComposeButton) return
    val next = nextSignificant(tokens, index + 1) ?: return
    if (tokens[next].kind == TokKind.LPAREN && !isSupertypeDelegation(tokens, index)) {
        out.add(UiFinding(tok.line, UiViolationKind.PROGRAMMATIC_VIEW, "${tok.text}(...)"))
    }
}

private fun isSupertypeDelegation(
    tokens: List<Tok>,
    typeIdx: Int,
): Boolean {
    var i = typeIdx - 1
    var parenDepth = 0
    while (i >= 0) {
        val tok = tokens[i]
        when {
            tok.kind == TokKind.RPAREN -> parenDepth++
            tok.kind == TokKind.LPAREN ->
                if (parenDepth > 0) {
                    parenDepth--
                } else {
                    return false
                }
            parenDepth > 0 -> Unit
            tok.kind == TokKind.COLON -> return isPrecededByClassHeader(tokens, i - 1)
            tok.kind == TokKind.COMMA -> Unit
            tok.kind == TokKind.DOT -> Unit
            tok.kind == TokKind.NEWLINE -> Unit
            else -> return false
        }
        i--
    }
    return false
}

private fun isPrecededByClassHeader(
    tokens: List<Tok>,
    start: Int,
): Boolean {
    var i = start
    var parenDepth = 0
    var angleDepth = 0
    while (i >= 0) {
        val tok = tokens[i]
        parenDepth = adjustBackwardDepth(parenDepth, tok.kind == TokKind.RPAREN, tok.kind == TokKind.LPAREN)
        angleDepth = adjustBackwardDepth(angleDepth, tok.text == ">", tok.text == "<")
        if (parenDepth == 0 && angleDepth == 0) {
            if (tok.kind == TokKind.WORD && tok.text == "class") return true
            if (isClassHeaderStop(tok)) return false
        }
        i--
    }
    return false
}

private fun adjustBackwardDepth(
    depth: Int,
    closes: Boolean,
    opens: Boolean,
): Int =
    when {
        closes -> depth + 1
        opens && depth > 0 -> depth - 1
        else -> depth
    }

private fun isClassHeaderStop(tok: Tok): Boolean =
    tok.kind in CLASS_HEADER_STOP_KINDS || (tok.kind == TokKind.WORD && tok.text in NON_CLASS_HEADER_STOPS)

private val CLASS_HEADER_STOP_KINDS = setOf(TokKind.LBRACE, TokKind.RBRACE, TokKind.SEMI, TokKind.EQ)

private fun scanDensityMath(
    tokens: List<Tok>,
    out: MutableList<UiFinding>,
) {
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind == TokKind.WORD && tok.text == "applyDimension") {
            out.add(UiFinding(tok.line, UiViolationKind.RAW_DENSITY_MATH, "applyDimension"))
        } else if (tok.kind == TokKind.WORD && tok.text == "displayMetrics") {
            val dot = nextSignificant(tokens, i + 1)
            val prop = dot?.let { nextSignificant(tokens, it + 1) }
            val hasDot = dot != null && tokens[dot].kind == TokKind.DOT
            val isDensityProp = prop != null && tokens[prop].text in DENSITY_PROPS
            if (hasDot && isDensityProp) {
                out.add(UiFinding(tok.line, UiViolationKind.RAW_DENSITY_MATH, "displayMetrics.${tokens[prop].text}"))
            }
        }
    }
}

private fun scanReversedWidthCaps(
    tokens: List<Tok>,
    out: MutableList<UiFinding>,
) {
    for (i in tokens.indices) {
        val tok = tokens[i]
        if (tok.kind == TokKind.WORD && tok.text in FULL_WIDTH_MODIFIERS) {
            findChainedWidthIn(tokens, i)?.let { widthInTok ->
                out.add(UiFinding(widthInTok.line, UiViolationKind.REVERSED_WIDTH_CAP, "${tok.text}().widthIn(...)"))
            }
        }
    }
}

private data class ChainedCall(
    val method: Tok,
    val afterCloseParen: Int,
)

private fun findChainedWidthIn(
    tokens: List<Tok>,
    fillIdx: Int,
): Tok? {
    val start = afterModifierCall(tokens, fillIdx) ?: return null
    var cur = start
    var match: Tok? = null
    while (match == null && cur < tokens.size) {
        val next = nextChainedCall(tokens, cur)
        if (next == null) {
            cur = tokens.size
        } else if (next.method.text == "widthIn") {
            match = next.method
        } else {
            cur = next.afterCloseParen
        }
    }
    return match
}

private fun afterModifierCall(
    tokens: List<Tok>,
    nameIdx: Int,
): Int? {
    val prev = prevSignificant(tokens, nameIdx - 1)
    val open = nextSignificant(tokens, nameIdx + 1)
    val isDotCall = prev != null && tokens[prev].kind == TokKind.DOT && open != null && tokens[open].kind == TokKind.LPAREN
    return if (isDotCall) skipCallParens(tokens, open) else null
}

private fun nextChainedCall(
    tokens: List<Tok>,
    fromIdx: Int,
): ChainedCall? {
    val dot = nextSignificant(tokens, fromIdx)
    val methodIdx = if (dot != null && tokens[dot].kind == TokKind.DOT) nextSignificant(tokens, dot + 1) else null
    val open = methodIdx?.let { nextSignificant(tokens, it + 1) }
    val after = if (open != null && tokens[open].kind == TokKind.LPAREN) skipCallParens(tokens, open) else null
    return if (methodIdx != null && after != null) ChainedCall(tokens[methodIdx], after) else null
}

private fun skipCallParens(
    tokens: List<Tok>,
    openParenIdx: Int,
): Int? {
    var depth = 0
    for (i in openParenIdx until tokens.size) {
        when (tokens[i].kind) {
            TokKind.LPAREN -> depth++
            TokKind.RPAREN -> {
                depth--
                if (depth == 0) return i + 1
            }
            else -> Unit
        }
    }
    return null
}

private val FULL_WIDTH_MODIFIERS = setOf("fillMaxSize", "fillMaxWidth")

private fun scanChildOffsetBookkeeping(
    relativePath: String,
    tokens: List<Tok>,
    out: MutableList<UiFinding>,
) {
    val isDiagCardRows = relativePath.endsWith("/ui/diagnostics/DiagnosticsCardRows.kt")
    for (i in tokens.indices) {
        inspectChildOffsetAt(isDiagCardRows, tokens, i, out)
    }
}

private fun inspectChildOffsetAt(
    isDiagCardRows: Boolean,
    tokens: List<Tok>,
    index: Int,
    out: MutableList<UiFinding>,
) {
    val tok = tokens[index]
    if (tok.kind != TokKind.WORD) return
    if (tok.text == "removeViews") {
        val open = nextSignificant(tokens, index + 1) ?: return
        val firstArg = nextSignificant(tokens, open + 1) ?: return
        val offset = tokens[firstArg].text.toIntOrNull()
        if (tokens[open].kind == TokKind.LPAREN && offset != null && offset > 0) {
            out.add(UiFinding(tok.line, UiViolationKind.CHILD_OFFSET_BOOKKEEPING, "removeViews($offset, ...)"))
        }
    } else if (isDiagCardRows && tok.text == "syncLinePrefix") {
        out.add(UiFinding(tok.line, UiViolationKind.CHILD_OFFSET_BOOKKEEPING, "syncLinePrefix(...) in DiagnosticsCardRows"))
    }
}

private val FORBIDDEN_VIEW_CONSTRUCTORS =
    setOf(
        "TextView",
        "LinearLayout",
        "ImageView",
        "Button",
        "MaterialButton",
        "FrameLayout",
        "RelativeLayout",
        "ConstraintLayout",
        "ScrollView",
        "HorizontalScrollView",
        "CheckBox",
        "SwitchMaterial",
        "MaterialSwitch",
        "MaterialCardView",
        "EditText",
        "RecyclerView",
        "ProgressBar",
        "Space",
    )

private val DENSITY_PROPS = setOf("density", "scaledDensity")
private val NON_CLASS_HEADER_STOPS = setOf("fun", "val", "var", "return")

// Custom canvas Views where drawing metrics are measured in canvas pixels rather than XML dimens.
private val CANVAS_VIEW_DENSITY_ALLOWLIST =
    setOf(
        "app/src/main/java/com/tinkernorth/dish/ui/common/GamepadTouchView.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/ScrollStripView.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/TouchpadSurfaceView.kt",
    )

// DishNavigator owns all in-app Activity routing; OpenDish builds the notification launcher PendingIntent.
private val ACTIVITY_NAV_ALLOWLIST =
    setOf(
        "app/src/main/java/com/tinkernorth/dish/ui/common/DishNavigator.kt",
        "app/src/main/java/com/tinkernorth/dish/source/notification/OpenDish.kt",
    )

internal fun scanActivityParameters(
    relativePath: String,
    source: String,
): List<UiFinding> {
    if (relativePath in ACTIVITY_PARAM_ALLOWLIST || relativePath.endsWith("Activity.kt")) return emptyList()
    val tokens = tokenizeKotlin(source)
    val findings = mutableListOf<UiFinding>()
    for (i in 0 until tokens.size - 1) {
        if (tokens[i].kind != TokKind.COLON) continue
        val typeIdx = nextSignificant(tokens, i + 1) ?: continue
        val typeTok = tokens[typeIdx]
        val isAndroidActivityType =
            typeTok.kind == TokKind.WORD &&
                typeTok.text.endsWith("Activity") &&
                typeTok.text !in NON_ANDROID_ACTIVITY_TYPES
        if (isAndroidActivityType && !isClassInheritanceColon(tokens, i)) {
            findings.add(UiFinding(typeTok.line, UiViolationKind.ACTIVITY_PARAM_ON_CONTROLLER, ": ${typeTok.text}"))
        }
    }
    return findings
}

private fun isClassInheritanceColon(
    tokens: List<Tok>,
    colonIdx: Int,
): Boolean {
    var i = colonIdx - 1
    var parenDepth = 0
    var result: Boolean? = null
    while (i >= 0 && result == null) {
        val tok = tokens[i]
        when {
            tok.kind == TokKind.RPAREN -> parenDepth++
            tok.kind == TokKind.LPAREN -> if (parenDepth > 0) parenDepth-- else result = false
            parenDepth > 0 -> Unit
            tok.kind == TokKind.LBRACE || tok.kind == TokKind.RBRACE || tok.kind == TokKind.SEMI -> result = false
            tok.kind == TokKind.WORD && tok.text in CLASS_DECL_KEYWORDS -> result = true
            tok.kind == TokKind.WORD && tok.text == "fun" -> result = false
        }
        i--
    }
    return result == true
}

private val CLASS_DECL_KEYWORDS = setOf("class", "interface", "object")
private val NON_ANDROID_ACTIVITY_TYPES = setOf("FeedbackActivity")

// Explicit thin Activity-hook allowlist (Rule N4); ZERO PlaySurface or MainShell controllers permitted.
private val ACTIVITY_PARAM_ALLOWLIST =
    setOf(
        "app/src/main/java/com/tinkernorth/dish/ui/common/ActivityExtensions.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/DishNavigator.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/FoldAwareSession.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/ImmersiveFrame.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/LowPowerDim.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/MicChipController.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/NotificationsAsk.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/NotificationsOffer.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/PipWindowHost.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/common/StreamTileController.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/connections/BluetoothHostPairingFlow.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/setup/SetupErrorDialog.kt",
        "app/src/main/java/com/tinkernorth/dish/ui/system/DishStreamTileService.kt",
        "app/src/play/java/com/tinkernorth/dish/ui/donate/DonateViewModel.kt",
    )
