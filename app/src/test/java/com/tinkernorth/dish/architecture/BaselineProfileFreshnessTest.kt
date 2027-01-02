// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import com.tinkernorth.dish.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Constructor
import java.lang.reflect.Method

/**
 * Verifies that both `app/src/main/generated/baselineProfiles/baseline-prof.txt` and
 * `startup-prof.txt` stay fresh and valid against compiled bytecode:
 * 1. Both profiles exist, are non-empty, and use valid HRF flag prefixes (`[HSP]+L...`) on every
 *    method rule.
 * 2. `baseline-prof.txt` covers every required hot Compose entry point's exact JVM descriptor
 *    (`L...;->name(desc)`), and `startup-prof.txt` covers every core cold-startup symbol.
 * 3. Every `Lcom/tinkernorth/dish/...` class, constructor, and method rule resolves against the
 *    compiled classes (all rules in the Play flavor, which generates the profiles, with only the
 *    five Hilt `-IA` D8 synthetic-marker constructors explicitly exempted).
 * 4. Neither profile contains bench-only fixture classes (`ActiveBenchFixtureSeeder`), and
 *    `startup-prof.txt` contains zero `SetupInputActivity` cold-start entries.
 */
class BaselineProfileFreshnessTest {
    private val layout = discoverRepoLayout()
    private val baselineProfileFile = layout.appDir.resolve("src/main/generated/baselineProfiles/baseline-prof.txt")
    private val startupProfileFile = layout.appDir.resolve("src/main/generated/baselineProfiles/startup-prof.txt")

    @Test
    fun `baseline profile covers every required hot composable with valid HRF rules`() {
        assertTrue("Expected baseline-prof.txt at ${baselineProfileFile.absolutePath}", baselineProfileFile.isFile)
        val lines = baselineProfileFile.readLines()
        assertTrue("Expected non-empty baseline-prof.txt", lines.any { it.isNotBlank() && !it.trimStart().startsWith("#") })
        assertEquals(
            "Invalid HRF method rule prefixes in baseline-prof.txt (expected [HSP]+L...)",
            emptyList<String>(),
            findInvalidHrfMethodLines(lines),
        )
        assertEquals(
            "Bench-only fixture classes must never appear in baseline-prof.txt",
            emptyList<String>(),
            findBenchFixtureEntries(lines),
        )

        val requiredDescriptors = resolveRequiredProfileDescriptors(REQUIRED_HOT_COMPOSABLES, javaClass.classLoader)
        assertTrue(
            "Expected at least ${REQUIRED_HOT_COMPOSABLES.size} hot composable descriptors",
            requiredDescriptors.size >= REQUIRED_HOT_COMPOSABLES.size,
        )
        val profileTargets = parseBaselineMethodTargets(lines)
        val missing = findMissingHotComposables(requiredDescriptors, profileTargets)
        assertEquals(
            "Missing or drifted hot composables in baseline-prof.txt (regenerate baseline profile after signature changes)",
            emptyList<String>(),
            missing,
        )
    }

    @Test
    fun `baseline profile resolves every dish class, constructor, and method rule`() {
        assertTrue("Expected baseline-prof.txt at ${baselineProfileFile.absolutePath}", baselineProfileFile.isFile)
        val lines = baselineProfileFile.readLines()
        val stale =
            findStaleDishProfileEntries(
                lines = lines,
                classLoader = javaClass.classLoader,
                isPlayFlavor = BuildConfig.FLAVOR == "play",
            )
        assertEquals(
            "Stale com/tinkernorth/dish/ rules in baseline-prof.txt (regenerate baseline profile)",
            emptyList<String>(),
            stale,
        )
        if (BuildConfig.FLAVOR == "play") {
            val targets = parseBaselineMethodTargets(lines)
            val unusedExemptions = EXEMPT_HILT_D8_IA_CONSTRUCTORS.filterNot(targets::contains).sorted()
            assertEquals(
                "Stale Hilt -IA exemptions in BaselineProfileFreshnessTest (remove unused exemptions)",
                emptyList<String>(),
                unusedExemptions,
            )
        }
    }

    @Test
    fun `startup profile covers core cold-startup symbols with valid HRF rules and zero setup or bench leaks`() {
        assertTrue("Expected startup-prof.txt at ${startupProfileFile.absolutePath}", startupProfileFile.isFile)
        val lines = startupProfileFile.readLines()
        assertTrue("Expected non-empty startup-prof.txt", lines.any { it.isNotBlank() && !it.trimStart().startsWith("#") })
        assertEquals(
            "Invalid HRF method rule prefixes in startup-prof.txt (expected [HSP]+L...)",
            emptyList<String>(),
            findInvalidHrfMethodLines(lines),
        )
        assertEquals(
            "Forbidden SetupInputActivity or bench-fixture entries in startup-prof.txt",
            emptyList<String>(),
            findForbiddenStartupEntries(lines),
        )

        val requiredDescriptors = resolveRequiredProfileDescriptors(REQUIRED_STARTUP_SYMBOLS, javaClass.classLoader)
        assertTrue(
            "Expected at least ${REQUIRED_STARTUP_SYMBOLS.size} core startup descriptors",
            requiredDescriptors.size >= REQUIRED_STARTUP_SYMBOLS.size,
        )
        val profileTargets = parseBaselineMethodTargets(lines)
        val missing = findMissingHotComposables(requiredDescriptors, profileTargets)
        assertEquals(
            "Missing or drifted core cold-startup symbols in startup-prof.txt (regenerate baseline profile)",
            emptyList<String>(),
            missing,
        )
    }

    @Test
    fun `startup profile resolves every dish class, constructor, and method rule`() {
        assertTrue("Expected startup-prof.txt at ${startupProfileFile.absolutePath}", startupProfileFile.isFile)
        val stale =
            findStaleDishProfileEntries(
                lines = startupProfileFile.readLines(),
                classLoader = javaClass.classLoader,
                isPlayFlavor = BuildConfig.FLAVOR == "play",
            )
        assertEquals(
            "Stale com/tinkernorth/dish/ rules in startup-prof.txt (regenerate baseline profile)",
            emptyList<String>(),
            stale,
        )
    }

    @Test
    fun `freshness parser catches missing hot descriptors, invalid HRF prefixes, and stale dish rules outside ui`() {
        val sampleClass = SampleDescriptorTarget::class.java
        val method = sampleClass.declaredMethods.first { it.name == "ping" }
        assertEquals("(IZ[Ljava/lang/String;)Ljava/lang/String;", jvmMethodDescriptor(method))

        val required = listOf("Lcom/tinkernorth/dish/ui/kit/DishPrimitivesKt;->DishCard(I)V")
        val presentLines = listOf("HSPLcom/tinkernorth/dish/ui/kit/DishPrimitivesKt;->DishCard(I)V")
        val driftedLines = listOf("SPLcom/tinkernorth/dish/ui/kit/DishPrimitivesKt;->DishCard(II)V")
        val unprefixedLines = listOf("Lcom/tinkernorth/dish/ui/kit/DishPrimitivesKt;->DishCard(I)V")
        assertEquals(emptyList<String>(), findMissingHotComposables(required, parseBaselineMethodTargets(presentLines)))
        assertEquals(required, findMissingHotComposables(required, parseBaselineMethodTargets(driftedLines)))
        assertEquals(required, findMissingHotComposables(required, parseBaselineMethodTargets(unprefixedLines)))
        assertEquals(unprefixedLines, findInvalidHrfMethodLines(presentLines + unprefixedLines + listOf("# comment", "Lcom/foo/Bar;")))

        val probeLines =
            listOf(
                "HSPLcom/tinkernorth/dish/ui/kit/DishPrimitivesKt;->DishCardBody(I)V",
                "Lcom/tinkernorth/dish/ui/kit/DeletedLegacyBarKt;",
                "Lcom/tinkernorth/dish/source/DeletedNonUiStore;",
                "HSPLcom/tinkernorth/dish/DishApplication;->deletedMethod()V",
                "SPLcom/tinkernorth/dish/DishApplication;-><init>(I)V",
                "SPLcom/tinkernorth/dish/DishApplication;-><init>()V",
                "SPLcom/tinkernorth/dish/DishApplication;-><clinit>()V",
                "HSPLcom/tinkernorth/dish/source/DeletedOwner\$\$ExternalSyntheticLambda0;->run()V",
                "HSPLcom/tinkernorth/dish/DishApplication\$\$ExternalSyntheticLambda0;->run()V",
                "HSPLcom/tinkernorth/dish/DishApplication;->\$r8\$lambda\$fake()V",
                "HSPLcom/tinkernorth/dish/DishApplication;->-$\$Nest\$fgetfake()V",
                "HSPLcom/tinkernorth/dish/DishApplication;-><init>(Lcom/tinkernorth/dish/DishApplication-IA;)V",
                "Lcom/tinkernorth/dish/ui/kit/DishPrimitivesKt;",
                "HSPLcom/tinkernorth/dish/ui/kit/*;->*(*)*",
            )
        val stale = findStaleDishProfileEntries(probeLines, javaClass.classLoader, isPlayFlavor = true)
        assertEquals(
            listOf(
                "Lcom/tinkernorth/dish/DishApplication;-><init>(I)V",
                "Lcom/tinkernorth/dish/DishApplication;-><init>(Lcom/tinkernorth/dish/DishApplication-IA;)V",
                "Lcom/tinkernorth/dish/DishApplication;->deletedMethod()V",
                "Lcom/tinkernorth/dish/source/DeletedNonUiStore;",
                "Lcom/tinkernorth/dish/source/DeletedOwner\$\$ExternalSyntheticLambda0;->run()V",
                "Lcom/tinkernorth/dish/ui/kit/DeletedLegacyBarKt;",
                "Lcom/tinkernorth/dish/ui/kit/DishPrimitivesKt;->DishCardBody(I)V",
            ),
            stale,
        )
    }

    @Test
    fun `freshness parser catches SetupInputActivity and bench fixture leaks while allowing Hilt generated injectors`() {
        val sampleLines =
            listOf(
                "Lcom/tinkernorth/dish/ui/setup/SetupInputActivity_GeneratedInjector;",
                "Lcom/tinkernorth/dish/ui/setup/SetupInputActivity;",
                "HSPLcom/tinkernorth/dish/ui/setup/SetupInputActivity;->onCreate(Landroid/os/Bundle;)V",
                "Lcom/tinkernorth/dish/bench/ActiveBenchFixtureSeeder;",
                "SPLcom/tinkernorth/dish/bench/ActiveBenchFixtureSeeder;->seedIfRequested()V",
                "SPLcom/tinkernorth/dish/DishApplication;->onCreate()V",
            )
        assertEquals(
            listOf(
                "Lcom/tinkernorth/dish/bench/ActiveBenchFixtureSeeder;",
                "SPLcom/tinkernorth/dish/bench/ActiveBenchFixtureSeeder;->seedIfRequested()V",
            ),
            findBenchFixtureEntries(sampleLines),
        )
        assertEquals(
            listOf(
                "HSPLcom/tinkernorth/dish/ui/setup/SetupInputActivity;->onCreate(Landroid/os/Bundle;)V",
                "Lcom/tinkernorth/dish/bench/ActiveBenchFixtureSeeder;",
                "Lcom/tinkernorth/dish/ui/setup/SetupInputActivity;",
                "SPLcom/tinkernorth/dish/bench/ActiveBenchFixtureSeeder;->seedIfRequested()V",
            ),
            findForbiddenStartupEntries(sampleLines),
        )
    }
}

private class SampleDescriptorTarget {
    fun ping(
        count: Int,
        flag: Boolean,
        tags: Array<String>,
    ): String = "$count:$flag:${tags.size}"
}

internal data class RequiredProfileSymbol(
    val className: String,
    val methodBaseName: String,
    val requireComposer: Boolean = true,
)

internal data class ParsedDishMethodRule(
    val classInternalName: String,
    val methodName: String,
    val methodDescriptor: String,
) {
    val target: String get() = "L$classInternalName;->$methodName$methodDescriptor"
}

internal fun resolveRequiredProfileDescriptors(
    symbols: List<RequiredProfileSymbol>,
    classLoader: ClassLoader?,
): List<String> =
    symbols.flatMap { spec ->
        val clazz = Class.forName(spec.className, false, classLoader)
        val internalName = spec.className.replace('.', '/')
        val methods =
            clazz.declaredMethods.filter { method ->
                matchesRequiredSymbol(method, spec)
            }
        require(methods.isNotEmpty()) {
            "Could not resolve ${spec.className}.${spec.methodBaseName} via reflection"
        }
        methods.map { method -> "L$internalName;->${method.name}${jvmMethodDescriptor(method)}" }.sorted()
    }

private fun matchesRequiredSymbol(
    method: Method,
    spec: RequiredProfileSymbol,
): Boolean {
    if (method.isSynthetic || method.isBridge) return false
    val nameMatches =
        if (spec.requireComposer) {
            method.name == spec.methodBaseName || method.name.startsWith("${spec.methodBaseName}-")
        } else {
            method.name == spec.methodBaseName
        }
    val composerMatches = !spec.requireComposer || method.parameterTypes.any { it.name == COMPOSER_CLASS_NAME }
    return nameMatches && composerMatches
}

internal fun parseBaselineMethodTargets(lines: List<String>): Set<String> {
    val targets = HashSet<String>(lines.size)
    for (raw in lines) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val match = VALID_METHOD_RULE_REGEX.matchEntire(line)
        if (match != null) {
            targets.add(match.groupValues[1])
        }
    }
    return targets
}

internal fun findInvalidHrfMethodLines(lines: List<String>): List<String> {
    val invalid = mutableListOf<String>()
    for (raw in lines) {
        val line = raw.trim()
        val isMethodLine = line.isNotEmpty() && !line.startsWith("#") && line.contains("->")
        if (isMethodLine && !VALID_METHOD_RULE_REGEX.matches(line)) {
            invalid.add(line)
        }
    }
    return invalid
}

internal fun findBenchFixtureEntries(lines: List<String>): List<String> =
    lines
        .map(String::trim)
        .filter { line ->
            line.isNotEmpty() &&
                !line.startsWith("#") &&
                BENCH_FIXTURE_RULE_REGEX.containsMatchIn(line)
        }.distinct()
        .sorted()

internal fun findForbiddenStartupEntries(lines: List<String>): List<String> =
    lines
        .map(String::trim)
        .filter { line ->
            line.isNotEmpty() &&
                !line.startsWith("#") &&
                (BENCH_FIXTURE_RULE_REGEX.containsMatchIn(line) || isForbiddenStartupSetupRule(line))
        }.distinct()
        .sorted()

private fun isForbiddenStartupSetupRule(line: String): Boolean =
    line.contains(SETUP_INPUT_MARKER) && !HILT_GENERATED_INJECTOR_REGEX.containsMatchIn(line)

internal fun findMissingHotComposables(
    requiredDescriptors: List<String>,
    profileTargets: Set<String>,
): List<String> = requiredDescriptors.filterNot(profileTargets::contains)

internal fun findStaleDishProfileEntries(
    lines: List<String>,
    classLoader: ClassLoader?,
    isPlayFlavor: Boolean,
): List<String> {
    val memberCache = HashMap<String, Set<String>?>()
    val stale = mutableListOf<String>()
    for (raw in lines) {
        val staleEntry = checkStaleDishProfileLine(raw, classLoader, isPlayFlavor, memberCache)
        if (staleEntry != null) {
            stale.add(staleEntry)
        }
    }
    return stale.distinct().sorted()
}

private fun checkStaleDishProfileLine(
    rawLine: String,
    classLoader: ClassLoader?,
    isPlayFlavor: Boolean,
    memberCache: MutableMap<String, Set<String>?>,
): String? {
    val methodRule = parseExactDishMethodRule(rawLine, isPlayFlavor)
    if (methodRule != null) {
        return checkDishMethodRule(methodRule, classLoader, memberCache)
    }
    val classInternal = parseExactDishClassRule(rawLine, isPlayFlavor) ?: return null
    val resolvedClass = resolveClassOwner(classInternal)
    val declared = declaredMemberSignatures(resolvedClass, classLoader, memberCache)
    return if (declared == null) "L$classInternal;" else null
}

private fun checkDishMethodRule(
    rule: ParsedDishMethodRule,
    classLoader: ClassLoader?,
    memberCache: MutableMap<String, Set<String>?>,
): String? {
    if (rule.classInternalName.contains(EXTERNAL_SYNTHETIC_MARKER)) {
        val owner = resolveClassOwner(rule.classInternalName)
        return if (declaredMemberSignatures(owner, classLoader, memberCache) == null) rule.target else null
    }
    val declared = declaredMemberSignatures(rule.classInternalName, classLoader, memberCache) ?: return rule.target
    if (isD8OrStaticInitMember(rule)) {
        return null
    }
    val key = "${rule.methodName}${rule.methodDescriptor}"
    return if (key in declared) null else rule.target
}

private fun isD8OrStaticInitMember(rule: ParsedDishMethodRule): Boolean =
    rule.methodName == "<clinit>" ||
        rule.methodName.contains(R8_LAMBDA_MARKER) ||
        rule.methodName.contains(EXTERNAL_SYNTHETIC_MARKER) ||
        rule.methodName.startsWith(D8_NEST_ACCESS_PREFIX) ||
        rule.target in EXEMPT_HILT_D8_IA_CONSTRUCTORS

private fun resolveClassOwner(classInternalName: String): String = classInternalName.substringBefore(EXTERNAL_SYNTHETIC_MARKER)

private fun parseExactDishMethodRule(
    rawLine: String,
    isPlayFlavor: Boolean,
): ParsedDishMethodRule? {
    val line = rawLine.trim()
    if (line.isEmpty() || line.startsWith("#") || line.contains('*')) return null
    val match = DISH_METHOD_RULE_REGEX.matchEntire(line) ?: return null
    val classInternal = match.groupValues[1]
    val skipForFlavor = !isPlayFlavor && isFlavorDivergentDishClass(classInternal)
    return if (skipForFlavor) {
        null
    } else {
        ParsedDishMethodRule(classInternal, match.groupValues[2], match.groupValues[3])
    }
}

private fun parseExactDishClassRule(
    rawLine: String,
    isPlayFlavor: Boolean,
): String? {
    val line = rawLine.trim()
    if (line.isEmpty() || line.startsWith("#") || line.contains('*')) return null
    val match = DISH_CLASS_RULE_REGEX.matchEntire(line) ?: return null
    val classInternal = match.groupValues[1]
    val skipForFlavor = !isPlayFlavor && isFlavorDivergentDishClass(classInternal)
    return if (skipForFlavor) null else classInternal
}

private fun isFlavorDivergentDishClass(classInternalName: String): Boolean =
    FLAVOR_DIVERGENT_CLASS_PREFIXES.any(classInternalName::startsWith)

private fun declaredMemberSignatures(
    classInternalName: String,
    classLoader: ClassLoader?,
    cache: MutableMap<String, Set<String>?>,
): Set<String>? =
    cache.getOrPut(classInternalName) {
        val binaryName = classInternalName.replace('/', '.')
        val clazz =
            try {
                Class.forName(binaryName, false, classLoader)
            } catch (_: ClassNotFoundException) {
                return@getOrPut null
            }
        val signatures = HashSet<String>()
        clazz.declaredMethods.mapTo(signatures) { method -> "${method.name}${jvmMethodDescriptor(method)}" }
        clazz.declaredConstructors.mapTo(signatures) { ctor -> "<init>${jvmConstructorDescriptor(ctor)}" }
        signatures
    }

internal fun jvmMethodDescriptor(method: Method): String {
    val params = method.parameterTypes.joinToString(separator = "", transform = ::jvmTypeDescriptor)
    return "($params)${jvmTypeDescriptor(method.returnType)}"
}

internal fun jvmConstructorDescriptor(constructor: Constructor<*>): String {
    val params = constructor.parameterTypes.joinToString(separator = "", transform = ::jvmTypeDescriptor)
    return "($params)V"
}

internal fun jvmTypeDescriptor(type: Class<*>): String =
    when {
        type.isArray -> "[${jvmTypeDescriptor(checkNotNull(type.componentType))}"
        type == Void.TYPE -> "V"
        type == java.lang.Boolean.TYPE -> "Z"
        type == java.lang.Byte.TYPE -> "B"
        type == java.lang.Character.TYPE -> "C"
        type == java.lang.Short.TYPE -> "S"
        type == java.lang.Integer.TYPE -> "I"
        type == java.lang.Long.TYPE -> "J"
        type == java.lang.Float.TYPE -> "F"
        type == java.lang.Double.TYPE -> "D"
        else -> "L${type.name.replace('.', '/')};"
    }

private const val COMPOSER_CLASS_NAME = "androidx.compose.runtime.Composer"
private const val SETUP_INPUT_MARKER = "SetupInput"
private const val EXTERNAL_SYNTHETIC_MARKER = "\$\$ExternalSynthetic"
private const val R8_LAMBDA_MARKER = "\$r8\$lambda\$"
private const val D8_NEST_ACCESS_PREFIX = "-\$\$Nest\$"
private val VALID_METHOD_RULE_REGEX = Regex("""^[HSP]+(L[^;]+;->.+)$""")
private val DISH_METHOD_RULE_REGEX = Regex("""^[HSP]+L(com/tinkernorth/dish/[^;]+);->([^(]+)(\([^)]*\).+)$""")
private val DISH_CLASS_RULE_REGEX = Regex("""^L(com/tinkernorth/dish/[^;]+);$""")
private val BENCH_FIXTURE_RULE_REGEX = Regex("""com/tinkernorth/dish/bench/ActiveBenchFixture""")
private val HILT_GENERATED_INJECTOR_REGEX = Regex("""SetupInput[^;]*_GeneratedInjector;""")

// Classes whose bytecode exists only in the Play flavor (which generates the profiles) or varies
// across distribution flavors. Ignored on GitHub/Amazon unit-test runs; never ignored on Play.
private val FLAVOR_DIVERGENT_CLASS_PREFIXES =
    listOf(
        "com/tinkernorth/dish/ui/donate/",
        "com/tinkernorth/dish/source/billing/",
        "com/tinkernorth/dish/di/BillingModule",
        "com/tinkernorth/dish/source/store/SupporterPlanStore",
        "com/tinkernorth/dish/source/update/NoUpdateNotices",
        "com/tinkernorth/dish/di/UpdateModule",
        "com/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC",
    )

// D8 replaces javac's synthetic `$1` marker class on private nested Hilt builder constructors
// with a `-IA` marker class during DEX compilation, so these five constructors carry `-IA` in
// generated ART profiles while compiled JVM bytecode carries `$1`.
private val EXEMPT_HILT_D8_IA_CONSTRUCTORS =
    setOf(
        "Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC\$ActivityCBuilder;->" +
            "<init>(Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC\$ComponentImpl;" +
            "Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC\$ActivityRetainedCImpl;" +
            "Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC-IA;)V",
        "Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC\$ActivityRetainedCBuilder;->" +
            "<init>(Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC\$ComponentImpl;" +
            "Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC-IA;)V",
        "Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC\$Builder;->" +
            "<init>(Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC-IA;)V",
        "Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC\$ServiceCBuilder;->" +
            "<init>(Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC\$ComponentImpl;" +
            "Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC-IA;)V",
        "Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC\$ViewModelCBuilder;->" +
            "<init>(Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC\$ComponentImpl;" +
            "Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC\$ActivityRetainedCImpl;" +
            "Lcom/tinkernorth/dish/DaggerDishApplication_HiltComponents_SingletonC-IA;)V",
    )

private val REQUIRED_STARTUP_SYMBOLS =
    listOf(
        RequiredProfileSymbol("com.tinkernorth.dish.DishApplication", "onCreate", requireComposer = false),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.main.MainActivity", "onCreate", requireComposer = false),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.theme.DishThemeKt", "DishTheme"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.MainShellComposeRootKt", "MainShellComposeRoot"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.DishMainShellKt", "DishMainShell"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.DishNavChromeKt", "DishAppChrome"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.DishRetainedTabHostKt", "DishRetainedTabHost"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.HomeScreenKt", "HomeScreen"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishTopAppBarKt", "DishMediumTopAppBarContainer"),
    )

private val REQUIRED_HOT_COMPOSABLES =
    listOf(
        RequiredProfileSymbol("com.tinkernorth.dish.ui.theme.DishThemeKt", "DishTheme"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.MainShellComposeRootKt", "MainShellComposeRoot"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.DishMainShellKt", "DishMainShell"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.DishRetainedTabHostKt", "DishRetainedTabHost"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishTopAppBarKt", "DishMediumTopAppBarContainer"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishTopAppBarKt", "DishCollapsingExpandedTitle"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishTopAppBarKt", "DishOverlayDetailTopAppBarContainer"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishFoundationPrimitivesKt", "DishText"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishFoundationPrimitivesKt", "DishIcon"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishFoundationPrimitivesKt", "DishIconButton"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishButtonsKt", "DishWrapRow"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishButtonsKt", "DishPrimaryButton"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishButtonsKt", "DishTonalButton"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishButtonsKt", "DishTextButton"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishSegmentedChoiceKt", "DishSegmentedChoice"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishPrimitivesKt", "DishSelectableRadioRow"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishSlotMeterKt", "DishSlotMeter"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishSessionChromeKt", "DishSessionBar"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishKitExtensionsKt", "DishCardContextMenu"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishCardsKt", "DishBindingCard"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishCardsKt", "DishControllerCard"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishCardsKt", "DishPcCard"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishCardsKt", "DishEmptyCard"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.kit.DishPrimitivesKt", "DishCard"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.HomeScreenKt", "HomeScreen"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.ControllersScreenKt", "ControllersScreen"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.ConnectionsScreenKt", "ConnectionsScreen"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.ConnectionsEmptyCardsKt", "ConnectionsEmptyDiscoveryCanvas"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.SettingsScreenKt", "SettingsScreen"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.DishNavChromeKt", "DishAppChrome"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.DishFloatingDockKt", "FloatingDockOverlay"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.EditBindingScreenKt", "EditBindingScreen"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.ControllerDetailScreenKt", "ControllerDetailScreen"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.PcDetailScreenKt", "PcDetailScreen"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.BluetoothHostSheetKt", "BluetoothHostSheet"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.AddByAddressSheetKt", "AddByAddressModalSheet"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.ShellTelemetryLeavesKt", "ControllerBatteryLeaf"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.ShellTelemetryLeavesKt", "ControllerRateLeaf"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.ShellTelemetryLeavesKt", "BindingRateLeaf"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.PcTelemetryLeavesKt", "PcStatusTelemetryLeaf"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.PcTelemetryLeavesKt", "PcSessionTelemetryLeaf"),
        RequiredProfileSymbol("com.tinkernorth.dish.ui.screens.PcTelemetryLeavesKt", "PcLiveTelemetryCardLeaf"),
    )
