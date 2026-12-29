// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckPreset
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityHierarchyCheck
import com.google.android.apps.common.testing.accessibility.framework.Parameters
import com.google.android.apps.common.testing.accessibility.framework.checks.ClassNameCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.ClickableSpanCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.DuplicateClickableBoundsCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.DuplicateSpeakableTextCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.EditableContentDescCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.ImageContrastCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.LinkPurposeUnclearCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.RedundantDescriptionCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.SpeakableTextPresentCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.TextContrastCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.TouchTargetSizeCheck
import com.google.android.apps.common.testing.accessibility.framework.checks.TraversalOrderCheck
import com.google.android.apps.common.testing.accessibility.framework.uielement.AccessibilityHierarchyAndroid
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.integration.AppSingletons
import com.tinkernorth.dish.integration.await
import com.tinkernorth.dish.integration.shell
import com.tinkernorth.dish.ui.diagnostics.DiagnosticsActivity
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.onboarding.HelpActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Runs Google Accessibility Test Framework (ATF) checks, font-scale sweeps (0.85x to 2.0x), and
 * RTL layout verification across every primary Dish screen.
 */
@RunWith(AndroidJUnit4::class)
class ScreenAccessibilityAndScalingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var savedFontScale: String = ""

    @Before
    fun setUp() {
        AppSingletons.grab()
        context
            .getSharedPreferences("user_preferences", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("onboarding_welcome_completed", true)
            .putLong("donate_pill_dismissed_at", System.currentTimeMillis())
            .commit()
        savedFontScale = shell("settings get system font_scale")
    }

    @After
    fun tearDown() {
        restoreFontScale(savedFontScale)
    }

    @Test
    fun primaryScreens_passAccessibilityChecks() {
        val failures = mutableListOf<String>()
        for ((name, intent) in primaryScreens()) {
            ActivityScenario.launch<Activity>(intent).use { scenario ->
                instrumentation.waitForIdleSync()
                runAccessibilityAudit(scenario)
                    .forEach { error -> failures.add("$name: $error") }
            }
        }
        assertEquals("Accessibility errors found across primary screens", emptyList<String>(), failures)
    }

    @Test
    fun primaryScreens_layOutCleanlyAcrossFontScales() {
        val failures = mutableListOf<String>()
        for (scale in FONT_SCALES) {
            auditFontScale(scale, failures)
        }
        assertEquals("Layout issues found across fontScale sweep", emptyList<String>(), failures)
    }

    @Test
    fun primaryScreens_layOutCleanlyInRtl() {
        val failures = mutableListOf<String>()
        for ((name, intent) in primaryScreens()) {
            ActivityScenario.launch<Activity>(intent).use { scenario ->
                instrumentation.waitForIdleSync()
                scenario.onActivity(::applyRtlLayoutDirection)
                instrumentation.waitForIdleSync()
                inspectLayout(scenario, expectRtl = true)
                    .forEach { problem -> failures.add("$name (RTL): $problem") }
                runAccessibilityAudit(scenario)
                    .forEach { error -> failures.add("$name (RTL a11y): $error") }
            }
        }
        assertEquals("Layout or accessibility issues found in RTL mode", emptyList<String>(), failures)
    }

    private fun applyRtlLayoutDirection(activity: Activity) {
        val decor = activity.window.decorView
        decor.layoutDirection = View.LAYOUT_DIRECTION_RTL
        decor.requestLayout()
    }

    private fun auditFontScale(
        scale: Float,
        failures: MutableList<String>,
    ) {
        shell("settings put system font_scale $scale")
        await(SETTING_TIMEOUT_MS) { currentFontScaleMatches(scale) }
        for ((name, intent) in primaryScreens()) {
            ActivityScenario.launch<Activity>(intent).use { scenario ->
                instrumentation.waitForIdleSync()
                inspectLayout(scenario, expectRtl = false)
                    .forEach { problem -> failures.add("$name (fontScale=$scale): $problem") }
            }
        }
    }

    private fun primaryScreens(): List<Pair<String, Intent>> =
        listOf(
            "MainActivity" to Intent(context, MainActivity::class.java),
            "ConnectionsRoute" to
                Intent(context, MainActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(Uri.parse("dish://connections")),
            "SettingsRoute" to
                Intent(context, MainActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(Uri.parse("dish://settings")),
            "EditBindingRoute" to
                Intent(context, MainActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .setData(Uri.parse("dish://bindings/$VIRTUAL_SLOT_ID")),
            "HelpActivity" to Intent(context, HelpActivity::class.java),
            "DiagnosticsActivity" to Intent(context, DiagnosticsActivity::class.java),
        )

    // Audits via AccessibilityNodeInfo rather than AccessibilityValidator(View) so Compose
    // virtual semantics trees inside AndroidComposeView are traversed alongside XML Views
    // instead of flagging the bare ComposeView host as an unlabelled leaf.
    private fun runAccessibilityAudit(scenario: ActivityScenario<Activity>): List<String> {
        val activityRef = AtomicReference<Activity?>()
        scenario.onActivity(activityRef::set)
        val activity = checkNotNull(activityRef.get()) { "Activity was unavailable for accessibility audit" }
        val packageName = activity.packageName
        val rootRef = AtomicReference<AccessibilityNodeInfo?>()
        val ready =
            await(SETTING_TIMEOUT_MS) {
                val node = instrumentation.uiAutomation.rootInActiveWindow
                if (node != null && node.packageName?.toString() == packageName && node.childCount > 0) {
                    rootRef.set(node)
                    true
                } else {
                    false
                }
            }
        assertEquals("Active window root was not ready for $packageName", true, ready)
        val rootNode = checkNotNull(rootRef.get()) { "Active AccessibilityNodeInfo root missing for $packageName" }
        val hierarchy = AccessibilityHierarchyAndroid.newBuilder(rootNode, activity).build()
        val checks: List<AccessibilityHierarchyCheck> =
            listOf(
                SpeakableTextPresentCheck::class.java,
                EditableContentDescCheck::class.java,
                TouchTargetSizeCheck::class.java,
                DuplicateSpeakableTextCheck::class.java,
                TextContrastCheck::class.java,
                ClickableSpanCheck::class.java,
                DuplicateClickableBoundsCheck::class.java,
                RedundantDescriptionCheck::class.java,
                ImageContrastCheck::class.java,
                ClassNameCheck::class.java,
                TraversalOrderCheck::class.java,
                LinkPurposeUnclearCheck::class.java,
            ).map { checkClass ->
                checkNotNull(AccessibilityCheckPreset.getHierarchyCheckForClass(checkClass)) {
                    "ATF hierarchy check missing for ${checkClass.simpleName}"
                }
            }
        val params = Parameters()
        return checks
            .flatMap { check -> check.runCheckOnHierarchy(hierarchy, null, params) }
            .filter { it.type == AccessibilityCheckResult.AccessibilityCheckResultType.ERROR }
            .map(::describeResult)
    }

    private fun inspectLayout(
        scenario: ActivityScenario<Activity>,
        expectRtl: Boolean,
    ): List<String> {
        val problems = AtomicReference<List<String>>(emptyList())
        scenario.onActivity(LayoutAction(expectRtl, problems))
        return problems.get()
    }

    private fun currentFontScaleMatches(expected: Float): Boolean {
        val actual = context.resources.configuration.fontScale
        return abs(actual - expected) < FONT_SCALE_EPSILON
    }

    private fun restoreFontScale(previous: String) {
        if (previous.isBlank() || previous == "null") {
            shell("settings delete system font_scale")
        } else {
            shell("settings put system font_scale $previous")
        }
    }

    private class LayoutAction(
        private val expectRtl: Boolean,
        private val problems: AtomicReference<List<String>>,
    ) : ActivityScenario.ActivityAction<Activity> {
        override fun perform(activity: Activity) {
            val root = activity.findViewById<View>(android.R.id.content)
            val found = mutableListOf<String>()
            if (root.width <= 0 || root.height <= 0) {
                found.add("content root has zero bounds (${root.width}x${root.height})")
            }
            if (expectRtl && activity.window.decorView.layoutDirection != View.LAYOUT_DIRECTION_RTL) {
                found.add("decorView layoutDirection was not RTL")
            }
            collectCollapsedTextViews(root, found)
            problems.set(found)
        }
    }

    private companion object {
        val FONT_SCALES = listOf(0.85f, 1.0f, 1.3f, 2.0f)
        const val FONT_SCALE_EPSILON = 0.02f
        const val SETTING_TIMEOUT_MS = 3_000L
    }
}

private fun describeResult(result: AccessibilityCheckResult): String =
    "${result.sourceCheckClass.simpleName}: ${result.getMessage(Locale.US)}"

private fun collectCollapsedTextViews(
    view: View,
    problems: MutableList<String>,
) {
    if (!view.isShown) return
    if (view is TextView && view.text.isNotBlank()) {
        val contentHeight = view.height - view.compoundPaddingTop - view.compoundPaddingBottom
        val minGlyphHeight = view.textSize.toInt()
        if (view.width <= 0 || view.height <= 0) {
            problems.add("${viewName(view)} collapsed to ${view.width}x${view.height} for '${view.text}'")
        } else if (contentHeight < minGlyphHeight) {
            problems.add("${viewName(view)} contentHeight $contentHeight < textSize $minGlyphHeight for '${view.text}'")
        }
    }
    if (view is ViewGroup) {
        for (i in 0 until view.childCount) {
            collectCollapsedTextViews(view.getChildAt(i), problems)
        }
    }
}

private fun viewName(view: View): String =
    if (view.id == View.NO_ID) {
        view.javaClass.simpleName
    } else {
        runCatching { view.resources.getResourceEntryName(view.id) }
            .getOrDefault(view.javaClass.simpleName)
    }
