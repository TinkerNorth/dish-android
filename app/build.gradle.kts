import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.androidx.baselineprofile)
}

// Firebase plugins only apply when google-services.json is present so local builds without Firebase still work.
val googleServicesJson = file("google-services.json")
val firebaseEnabled = googleServicesJson.exists()
if (firebaseEnabled) {
    apply(plugin = "com.google.gms.google-services")
    apply(plugin = "com.google.firebase.crashlytics")
}

// Config-cache safe: git runs inside a ValueSource and env vars come from providers, so the version is
// not read via process/exec state at configuration time the way System.getenv/ProcessBuilder would be.
abstract class GitDescribeValueSource : ValueSource<String, ValueSourceParameters.None> {
    @get:Inject abstract val execOps: ExecOperations

    override fun obtain(): String {
        val stdout = ByteArrayOutputStream()
        val ran =
            runCatching {
                execOps.exec {
                    commandLine("git", "describe", "--tags", "--match", "[0-9]*.[0-9]*.[0-9]*", "--abbrev=0")
                    standardOutput = stdout
                    errorOutput = ByteArrayOutputStream()
                    isIgnoreExitValue = true
                }
            }
        return if (ran.isSuccess) stdout.toString().trim() else ""
    }
}

data class ResolvedVersion(
    val code: Int,
    val name: String,
)

fun resolveVersion(): ResolvedVersion {
    val envCode = providers.environmentVariable("DISH_VERSION_CODE").orNull?.toIntOrNull()
    val envName = providers.environmentVariable("DISH_VERSION_NAME").orNull?.takeIf { it.isNotBlank() }
    if (envCode != null && envName != null) return ResolvedVersion(envCode, envName)

    val describe = providers.of(GitDescribeValueSource::class.java) {}.get()
    val match =
        Regex("^(\\d+)\\.(\\d+)\\.(\\d+)").find(describe) ?: return ResolvedVersion(1, "0.0.0")
    val (major, minor, patch) = match.destructured
    return ResolvedVersion(
        code = (major.toInt() * 10000 + minor.toInt() * 100 + patch.toInt()).coerceAtLeast(1),
        name = describe,
    )
}

val resolvedVersion = resolveVersion()

android {
    namespace = "com.tinkernorth.dish"
    compileSdk = 37
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.tinkernorth.dish"
        minSdk = 24
        targetSdk = 37
        versionCode = resolvedVersion.code
        versionName = resolvedVersion.name

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Orchestrator wipes app data (prefs, connection store) between tests.
        testInstrumentationRunnerArguments["clearPackageData"] = "true"

        // armeabi-v7a is the whole userland of the 32-bit Fire tablets and of older phones; x86_64
        // serves emulators and Chromebooks, which lint's ChromeOsAbiSupport asks every build to keep.
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }

        // Gates the opt-in hot-path latency instrumentation (HotPathBenchController).
        // Off for release; turned on for debug and the benchmark build type below.
        buildConfigField("boolean", "HOTPATH_BENCH", "false")
    }

    // Distribution channel decides how the app takes tips and who updates it. Every flavor ships the
    // donation touchpoints from src/main (Settings › About › Support Dish), which show only where
    // the flavor's TIP_OFFER asks for tips: github links out to external payment rails, play sells
    // tips through Play Billing, which Google Play's Payments policy requires of Play-distributed
    // apps, and amazon takes none, since the Amazon Appstore allows digital sales only through
    // Amazon's own purchasing API. External payment links never compile into a store artifact.
    flavorDimensions += "distribution"
    productFlavors {
        create("github") {
            dimension = "distribution"
            isDefault = true
        }
        create("play") {
            dimension = "distribution"
        }
        create("amazon") {
            dimension = "distribution"
        }
    }

    // The two store flavors share the no-op update binding (each store updates the app itself), and
    // the two flavors with a donate screen share its copy and layout, each from one directory.
    sourceSets {
        getByName("github") {
            kotlin.directories += "src/donate/java"
            res.directories += "src/donate/res"
        }
        getByName("play") {
            kotlin.directories += listOf("src/donate/java", "src/storeUpdates/java")
            res.directories += "src/donate/res"
        }
        getByName("amazon") {
            kotlin.directories += "src/storeUpdates/java"
        }
        getByName("testGithub") {
            kotlin.directories += "src/testDonate/java"
        }
        getByName("testPlay") {
            kotlin.directories += listOf("src/testDonate/java", "src/testStoreUpdates/java")
        }
        getByName("testAmazon") {
            kotlin.directories += "src/testStoreUpdates/java"
        }
        // Custom `benchmark` buildType is outside the androidx.baselineprofile plugin's default
        // `release` hook, so wire the generated profile directory explicitly into `benchmark`.
        maybeCreate("benchmark").baselineProfiles.directories += "src/main/generated/baselineProfiles"
    }

    signingConfigs {
        val keystoreFile = System.getenv("DISH_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
        if (keystoreFile != null) {
            create("release") {
                storeFile = file(keystoreFile)
                storePassword = System.getenv("DISH_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("DISH_KEY_ALIAS")
                keyPassword = System.getenv("DISH_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // The debug build keeps the latency bench available for quick iteration.
            buildConfigField("boolean", "HOTPATH_BENCH", "true")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release")
            // Emit native-debug-symbols.zip for Play Console and strip the shipped .so.
            ndk { debugSymbolLevel = "FULL" }
            if (firebaseEnabled) {
                configure<com.google.firebase.crashlytics.buildtools.gradle.CrashlyticsExtension> {
                    // Uploaded by release.yml via uploadCrashlyticsSymbolFileRelease so native
                    // crash reports symbolicate; Play Console gets its copy from debugSymbolLevel.
                    nativeSymbolUploadEnabled = true
                }
            }
        }
        // Optimized measurement build: release-grade R8 + resource shrinking + profileable
        // ART/native (-O3 + ThinLTO) and debug-signed so it installs locally, with the
        // hot-path bench enabled and preserved via proguard-benchmark-rules.pro. Never shipped.
        create("benchmark") {
            initWith(getByName("release"))
            isMinifyEnabled = true
            isShrinkResources = true
            isProfileable = true
            proguardFile("proguard-benchmark-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            buildConfigField("boolean", "HOTPATH_BENCH", "true")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            // Every Kotlin warning (deprecations, unchecked casts, redundant code) fails the build:
            // the tree carries none, and the few deprecated platform calls that have no
            // replacement below their API gate are each marked in place with the reason.
            allWarningsAsErrors.set(true)
            extraWarnings.set(true)
            freeCompilerArgs.add("-Xreturn-value-checker=check")
        }
    }
    buildFeatures {
        compose = true
        viewBinding = true
        prefab = true
        // SettingsActivity reads BuildConfig.VERSION_* directly; AGP 8 makes this opt-in.
        buildConfig = true
    }
    packaging {
        jniLibs {
            // Map the 16KB-aligned .so straight from the APK instead of extracting to disk on install.
            useLegacyPackaging = false
        }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    lint {
        error += "MissingTranslation"
        abortOnError = true
        checkReleaseBuilds = true
        // Lint warnings fail the build like errors do: the tree carries zero, and a new one
        // is fixed at its cause rather than tolerated.
        warningsAsErrors = true
        // The three upstream-availability checks are the exception, because they are not
        // statements about this code: they fire when someone else publishes a release, so a
        // pull request that was green turns red with nothing changed here and no cause to
        // fix. Gating on them leaves only two answers, a marker in the catalog or an
        // unplanned bump inside an unrelated change, and both are worse than the finding.
        // They stay on and stay in the report CI uploads, so the signal is still on every
        // run; .github/dependabot.yml is what acts on it, weekly, as a pull request that
        // carries the diff and its own verification.
        informational +=
            listOf(
                "AndroidGradlePluginVersion",
                "GradleDependency",
                "NewerVersionAvailable",
            )
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
        // Run each instrumented test in its own process via Android Test
        // Orchestrator, clearing app state between them. The integration suite
        // drives real process-wide singletons (connection manager, stores,
        // native UDP), so per-test isolation keeps one test's session, retry
        // jobs, and sockets from leaking into the next.
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
        managedDevices {
            localDevices {
                create("pixel6Api34") {
                    device = "Pixel 6"
                    apiLevel = 34
                    // Test-optimised system image: no Play services or extra
                    // apps, so it boots faster and runs leaner in CI than the
                    // google_apis image.
                    systemImageSource = "aosp-atd"
                }
            }
        }
    }
}

composeCompiler {
    if (providers.gradleProperty("dish.composeMetrics").orNull == "true") {
        val out = layout.buildDirectory.dir("compose_compiler")
        metricsDestination.set(out)
        reportsDestination.set(out)
    }
}

baselineProfile {
    mergeIntoMain = true
    dexLayoutOptimization = true
}

// Every lint analysis runs after every Hilt compilation in the same build. One analysis of the GitHub
// unit tests failed on the Play build's generated Hilt component, missing because Play's Hilt
// compilation was writing it again at that moment. No lint model names that file, and with it made
// unreadable and no Hilt compiling, every lint analysis tried passed, so which reads it is not known.
// The order adds no task to a build: it only holds lint back while Hilt compiles.
tasks.named { it.startsWith("lintAnalyze") || it.startsWith("lintVitalAnalyze") }.configureEach {
    mustRunAfter(tasks.named { it.startsWith("hiltJavaCompile") })
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.viewpager2)
    implementation(libs.androidx.window)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.adaptive.layout)
    implementation(libs.androidx.compose.material3.adaptive.navigation)
    implementation(libs.androidx.compose.material3.adaptive.navigation.suite)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.navigation.runtime.ktx)
    implementation(libs.androidx.games.activity)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    // Firebase SDKs always on classpath; controller no-ops when google-services.json is absent.
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.crashlytics)
    implementation(libs.firebase.crashlytics.ndk)
    // Firebase Analytics is deliberately omitted: it would auto-inject AD_ID permission and break the zero-analytics privacy posture.
    // Google Play's Payments policy requires Play-distributed apps to sell digital goods through
    // Play Billing, so the client (and the BILLING permission its manifest merges in) rides the
    // `play` flavor only; the github flavor keeps its external donation links, and amazon has neither.
    "playImplementation"(libs.billing)
    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)
    // Mints the throwaway self-signed certs the Moonlight pairing test pairs
    // against, so no key material is committed to the repo.
    testImplementation(libs.okhttp.tls)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.espresso.accessibility)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.okhttp.tls)
    androidTestUtil(libs.androidx.test.orchestrator)
    "baselineProfile"(project(":baselineprofile"))
}

ktlint {
    android.set(true)
    verbose.set(true)
}

// Host-built native unit tests bypass AGP NDK because AGP only cross-compiles for Android targets.
val nativeTestBuildDir = layout.buildDirectory.dir("native-test")
val nativeTestSrcDir = layout.projectDirectory.dir("src/test/cpp")

val nativeTestConfigure =
    tasks.register<Exec>("nativeTestConfigure") {
        group = "verification"
        description = "Configure the host CMake build for the native unit tests."
        inputs
            .files(
                fileTree(nativeTestSrcDir) { include("CMakeLists.txt", "**/*.cpp", "**/*.h") },
                fileTree(layout.projectDirectory.dir("src/main/cpp")) {
                    include("CMakeLists.txt", "controller_tables.cmake", "**/*.cpp", "**/*.h")
                },
                layout.projectDirectory.file("src/main/assets/controllers/v1/controllers.json"),
                layout.projectDirectory.file("src/main/assets/controllers/v1/strings/en.json"),
                rootProject.layout.projectDirectory.file("scripts/gen_controller_tables.py"),
            ).withPathSensitivity(PathSensitivity.RELATIVE)
        outputs.dir(nativeTestBuildDir)
        // Ninja on Windows (no make in a stock environment); Make everywhere else, matching CI.
        val generator =
            if (System.getProperty("os.name").startsWith("Windows")) "Ninja" else "Unix Makefiles"
        commandLine(
            "cmake",
            "-S",
            nativeTestSrcDir.asFile.absolutePath,
            "-B",
            nativeTestBuildDir.get().asFile.absolutePath,
            "-G",
            generator,
        )
    }

val nativeTestBuild =
    tasks.register<Exec>("nativeTestBuild") {
        group = "verification"
        description = "Compile the native unit-test executable."
        dependsOn(nativeTestConfigure)
        commandLine(
            "cmake",
            "--build",
            nativeTestBuildDir.get().asFile.absolutePath,
            "--parallel",
        )
    }

tasks.register<Exec>("nativeTest") {
    group = "verification"
    description = "Run host unit tests for the pure gamepad-input layer."
    dependsOn(nativeTestBuild)
    workingDir = nativeTestBuildDir.get().asFile
    commandLine("ctest", "--output-on-failure", "--no-tests=error")
}

tasks.named("check") {
    dependsOn("nativeTest")
}

// The compiled identity tables, generated from the bundled controller database exactly as both
// CMake builds generate them, for GeneratedTablesSyncTest to hold against the asset.
val controllerDbDir = layout.projectDirectory.dir("src/main/assets/controllers/v1")
val controllerTablesScript = rootProject.layout.projectDirectory.file("scripts/gen_controller_tables.py")
val controllerTablesHeader = layout.buildDirectory.file("generated/controller-db/known_devices.generated.h")

val generateControllerTablesForTests =
    tasks.register<Exec>("generateControllerTablesForTests") {
        group = "verification"
        description = "Generate the native identity tables the JVM sync test reads."
        inputs.file(controllerTablesScript)
        inputs.file(controllerDbDir.file("controllers.json"))
        inputs.file(controllerDbDir.file("strings/en.json"))
        outputs.file(controllerTablesHeader)
        val python = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
        commandLine(
            python,
            "-I",
            controllerTablesScript.asFile.absolutePath,
            controllerDbDir.file("controllers.json").asFile.absolutePath,
            controllerDbDir.file("strings/en.json").asFile.absolutePath,
            controllerTablesHeader.get().asFile.absolutePath,
        )
    }

tasks.withType<Test>().configureEach {
    dependsOn(generateControllerTablesForTests)
    systemProperty("dish.controllerTablesHeader", controllerTablesHeader.get().asFile.absolutePath)
    // The documents, build files and resource files DocumentationAgreesWithCodeTest,
    // SuppressionRulesTest, and SpdxHeaderRulesTest read back, so a change to one of them
    // re-runs the tests instead of being served from the up-to-date check.
    inputs
        .files(
            rootProject.layout.projectDirectory.files(
                "THIRD_PARTY.md",
                "DESIGN.md",
                "docs/contract.md",
                "README.md",
                "CHANGELOG.md",
            ),
            rootProject.fileTree("scripts") { include("*.sh", "*.py") },
            layout.projectDirectory.files(
                "src/test/PARITY.md",
                "src/main/cpp/CMakeLists.txt",
                "src/test/cpp/CMakeLists.txt",
                "src/main/res/navigation/nav_graph.xml",
                "src/main/res/values/text_appearance.xml",
                "src/main/res/values/dimens.xml",
                "src/main/res/values/dimens_primitives.xml",
                "src/main/res/values/colors.xml",
                "src/main/res/values-night/colors.xml",
                "src/donate/res/values/dimens_primitives.xml",
            ),
        ).withPropertyName("documentedFacts")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    maxHeapSize = "1g"
    // An OOM in a test worker must kill the worker loudly, not wedge the
    // JVM mid-instrumentation and hang the build until a CI timeout.
    jvmArgs("-XX:+ExitOnOutOfMemoryError")
    // mockk's inline agent appends to the bootstrap class path, which the JVM's class data
    // sharing archive cannot be used with, and the JVM says so on stderr once per worker.
    // The test JVM starts without the archive instead of starting with a warning.
    jvmArgs("-Xshare:off")
    // No escape analysis, so compiled code allocates everything the source does: C2 would remove a
    // short-lived object that ART, whose own analysis is weaker, may still make, and an allocation
    // test whose code earlier test classes had warmed would pass on a path the phone allocates on
    // (ThreadAllocationTest).
    jvmArgs("-XX:-DoEscapeAnalysis")
}

afterEvaluate {
    val unitTest = tasks.named<Test>("testGithubDebugUnitTest").get()
    tasks.register<Test>("checkArchitecture") {
        group = "verification"
        description = "Run architecture, code-shape, suppression, singleton, boundary, UI, SPDX, and doc invariant tests."
        testClassesDirs = unitTest.testClassesDirs
        classpath = unitTest.classpath
        filter {
            includeTestsMatching("com.tinkernorth.dish.architecture.*")
            includeTestsMatching("com.tinkernorth.dish.res.LayoutResourceRulesTest")
            includeTestsMatching("com.tinkernorth.dish.ui.common.StreamingScreenCoverageTest")
            includeTestsMatching("com.tinkernorth.dish.core.jni.NativeLookupKeepRulesTest")
            includeTestsMatching("com.tinkernorth.dish.docs.DocumentationAgreesWithCodeTest")
            includeTestsMatching("com.tinkernorth.dish.source.store.BackupRulesTest")
        }
    }
}

// Dependency locking for what ships: the three flavors' release runtime classpaths, whose resolved
// versions are committed in app/gradle.lockfile, where OSV-Scanner reads them (security.yml). A build
// resolves exactly the locked versions, and one that resolves another version or a module the lock
// lacks fails. kotlin-stdlib-common is ignored: kotlin-stdlib 2.4 lists it only as a constraint (its
// classes live in kotlin-stdlib now), so no artifact comes from it and Gradle never writes it to a
// lockfile, yet it rejects the resolution that mentions it. scripts/check-dependency-locks.sh also
// regenerates the lock and fails on a difference. CONTRIBUTING.md, "Dependency locking", has the
// --write-locks step.
dependencyLocking {
    lockMode = LockMode.STRICT
    ignoredDependencies.add("org.jetbrains.kotlin:kotlin-stdlib-common")
}

configurations.configureEach {
    if (Regex("(github|play|amazon)ReleaseRuntimeClasspath").matches(name)) {
        resolutionStrategy.activateDependencyLocking()
    }
}

// Resolves the locked configurations and nothing else: `./gradlew :app:resolveShippedDependencies
// --write-locks` rewrites app/gradle.lockfile, and the same task without the flag fails on a stale one
// (scripts/check-dependency-locks.sh).
tasks.register("resolveShippedDependencies") {
    group = "verification"
    description = "Resolves the flavors' release runtime classpaths against app/gradle.lockfile."
    notCompatibleWithConfigurationCache("Resolves configurations at execution time.")
    doLast {
        listOf("github", "play", "amazon").forEach { flavor ->
            configurations.getByName("${flavor}ReleaseRuntimeClasspath").resolve()
        }
    }
}

val licensesOutputFile =
    layout.projectDirectory.file("src/main/assets/licenses/licenses.json")

val knownLicenseOverrides: Map<String, List<Map<String, String?>>> =
    mapOf(
        "com.google.guava:listenablefuture" to
            listOf(
                mapOf(
                    "name" to "Apache License 2.0",
                    "url" to "http://www.apache.org/licenses/LICENSE-2.0.txt",
                ),
            ),
    )

tasks.register("generateLicenseManifest") {
    group = "build"
    description =
        "Generate src/main/assets/licenses/licenses.json from the release runtime classpath POMs of every flavor."
    // Resolves dependency POM metadata at execution time: degrade gracefully (skip the cache for this
    // build) rather than failing config-cache, leaving the license/resource generation logic untouched.
    notCompatibleWithConfigurationCache("Resolves dependency POM metadata at execution time.")

    outputs.file(licensesOutputFile)

    doLast {
        val moduleIds =
            listOf("github", "play", "amazon")
                .flatMap { flavor ->
                    configurations
                        .getByName("${flavor}ReleaseRuntimeClasspath")
                        .incoming
                        .resolutionResult
                        .allComponents
                }.mapNotNull { it.id as? org.gradle.api.artifacts.component.ModuleComponentIdentifier }
                .distinctBy { "${it.group}:${it.module}:${it.version}" }
                .sortedBy { "${it.group}:${it.module}:${it.version}" }

        val pomDeps =
            moduleIds.map { id ->
                dependencies.create("${id.group}:${id.module}:${id.version}@pom")
            }
        val pomConfig =
            configurations.detachedConfiguration(*pomDeps.toTypedArray()).apply {
                isTransitive = false
            }

        val entries =
            pomConfig
                .resolve()
                .mapNotNull { parsePomFile(it) }
                .map { entry ->
                    val licenses = entry["licenses"] as? List<*>
                    if (licenses.isNullOrEmpty()) {
                        val key = "${entry["group"]}:${entry["artifact"]}"
                        knownLicenseOverrides[key]?.let { entry + ("licenses" to it) } ?: entry
                    } else {
                        entry
                    }
                }.sortedBy { "${it["group"]}:${it["artifact"]}" }

        val payload =
            mapOf(
                "generatedBy" to "generateLicenseManifest",
                "libraries" to entries,
            )

        val outFile = licensesOutputFile.asFile
        outFile.parentFile.mkdirs()
        outFile.writeText(renderJson(payload))
    }
}

// Not wired into the release builds: it is not configuration-cache compatible, and a build that
// rewrote a tracked file would differ from the commit it was built from. scripts/check-dependency-locks.sh
// regenerates it with the lock and fails on a difference, so the committed list always matches what ships.

fun parsePomFile(pomFile: java.io.File): Map<String, Any?>? {
    return try {
        val factory =
            javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
        val doc = factory.newDocumentBuilder().parse(pomFile)
        val root: org.w3c.dom.Element = doc.documentElement

        fun directChild(
            parent: org.w3c.dom.Element,
            tag: String,
        ): org.w3c.dom.Element? {
            val children = parent.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i)
                if (node is org.w3c.dom.Element && node.tagName == tag) return node
            }
            return null
        }

        val parent = directChild(root, "parent")
        val group =
            directChild(root, "groupId")?.textContent
                ?: parent?.let { directChild(it, "groupId") }?.textContent
        val artifact = directChild(root, "artifactId")?.textContent
        val version =
            directChild(root, "version")?.textContent
                ?: parent?.let { directChild(it, "version") }?.textContent
        val displayName =
            directChild(root, "name")?.textContent?.takeIf { it.isNotBlank() }
                ?: "$group:$artifact"
        val url = directChild(root, "url")?.textContent

        val licensesEl = directChild(root, "licenses")
        val licenses: List<Map<String, String?>> =
            if (licensesEl != null) {
                val list = mutableListOf<Map<String, String?>>()
                val kids = licensesEl.childNodes
                for (i in 0 until kids.length) {
                    val node = kids.item(i)
                    if (node is org.w3c.dom.Element && node.tagName == "license") {
                        list.add(
                            mapOf(
                                "name" to directChild(node, "name")?.textContent,
                                "url" to directChild(node, "url")?.textContent,
                            ),
                        )
                    }
                }
                list
            } else {
                emptyList()
            }

        mapOf(
            "group" to group,
            "artifact" to artifact,
            "version" to version,
            "name" to displayName,
            "url" to url,
            "licenses" to licenses,
        )
    } catch (e: Exception) {
        logger.warn("generateLicenseManifest: failed to parse ${pomFile.name}: ${e.message}")
        null
    }
}

fun renderJson(value: Any?): String = StringBuilder().also { renderJsonTo(it, value, 0) }.append('\n').toString()

fun renderJsonTo(
    sb: StringBuilder,
    value: Any?,
    indent: Int,
) {
    when (value) {
        null -> sb.append("null")
        is Boolean -> sb.append(value.toString())
        is Number -> sb.append(value.toString())
        is String -> appendJsonString(sb, value)
        is Map<*, *> -> {
            if (value.isEmpty()) {
                sb.append("{}")
                return
            }
            sb.append("{\n")
            val entries = value.entries.toList()
            for ((i, e) in entries.withIndex()) {
                repeat(indent + 1) { sb.append("  ") }
                appendJsonString(sb, e.key.toString())
                sb.append(": ")
                renderJsonTo(sb, e.value, indent + 1)
                if (i < entries.size - 1) sb.append(',')
                sb.append('\n')
            }
            repeat(indent) { sb.append("  ") }
            sb.append('}')
        }
        is Iterable<*> -> {
            val list = value.toList()
            if (list.isEmpty()) {
                sb.append("[]")
                return
            }
            sb.append("[\n")
            for ((i, item) in list.withIndex()) {
                repeat(indent + 1) { sb.append("  ") }
                renderJsonTo(sb, item, indent + 1)
                if (i < list.size - 1) sb.append(',')
                sb.append('\n')
            }
            repeat(indent) { sb.append("  ") }
            sb.append(']')
        }
        else -> appendJsonString(sb, value.toString())
    }
}

fun appendJsonString(
    sb: StringBuilder,
    s: String,
) {
    sb.append('"')
    for (c in s) {
        when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
    }
    sb.append('"')
}
