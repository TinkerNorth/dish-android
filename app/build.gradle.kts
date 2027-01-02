import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.attributes.Bundling
import org.gradle.api.attributes.Category
import org.gradle.api.attributes.LibraryElements
import org.gradle.api.attributes.Usage
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.compile.JavaCompile
import org.gradle.jvm.tasks.Jar
import org.gradle.process.CommandLineArgumentProvider
import org.gradle.process.ExecOperations
import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import org.gradle.testing.jacoco.tasks.JacocoReport
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.androidx.baselineprofile)
    jacoco
}

// Firebase plugins only apply when google-services.json is present so local builds without Firebase still work.
val googleServicesJson = file("google-services.json")
val firebaseEnabled = googleServicesJson.exists()
if (firebaseEnabled) {
    apply(plugin = "com.google.gms.google-services")
    apply(plugin = "com.google.firebase.crashlytics")
}

// Opt-in per-ABI sideload APKs (`-Pdish.abiSplit=true`) alongside the universal APK.
// Default stays false so CI tasks, release.yml, and check-builds.sh keep exact single-APK paths.
val abiSplitEnabled = providers.gradleProperty("dish.abiSplit").orNull == "true"

// Dedicated Google Play Android TV bundle (`-Pdish.playFormFactor=tv`) vs the default Play mobile
// bundle (`phone`). Uses the same com.tinkernorth.dish package with a non-colliding TV versionCode
// (+100_000_000) and android.software.leanback required=true so Play's TV track is reviewed
// independently of phone updates (D-92).
val playFormFactor = providers.gradleProperty("dish.playFormFactor").orNull?.lowercase() ?: "phone"
require(playFormFactor == "phone" || playFormFactor == "tv") {
    "dish.playFormFactor must be 'phone' or 'tv', got '$playFormFactor'"
}
val isPlayTvBundle = playFormFactor == "tv"
val playTvVersionCodeOffset = 100_000_000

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
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 1
            }
    }
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.tinkernorth.dish"
        minSdk = 24
        targetSdk = 37
        versionCode = resolvedVersion.code
        versionName = resolvedVersion.name

        testInstrumentationRunner = "com.tinkernorth.dish.integration.DishHermeticTestRunner"
        // Orchestrator wipes app data (prefs, connection store) between tests.
        testInstrumentationRunnerArguments["clearPackageData"] = "true"

        if (!abiSplitEnabled) {
            // armeabi-v7a is the whole userland of the 32-bit Fire tablets and of older phones; x86_64
            // serves emulators and Chromebooks, which lint's ChromeOsAbiSupport asks every build to keep.
            ndk {
                abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86_64")
            }
        }

        // Gates the opt-in hot-path latency instrumentation (HotPathBenchController).
        // Off for release; turned on for debug and the benchmark build type below.
        buildConfigField("boolean", "HOTPATH_BENCH", "false")

        // Opt-in native compiler cache (-Pdish.ccache=true) and pre-populated FetchContent source
        // cache (-Pdish.cmakeDepsCache=<dir>) for CI builds. Never enabled in CodeQL so CodeQL's
        // C++ extractor traces every compile and filters app/.cxx/**/_deps/ third-party sources.
        val useCcache = providers.gradleProperty("dish.ccache").orNull == "true"
        val cmakeDepsCache = providers.gradleProperty("dish.cmakeDepsCache").orNull?.takeIf { it.isNotBlank() }
        if (useCcache || cmakeDepsCache != null) {
            externalNativeBuild {
                cmake {
                    if (useCcache) {
                        arguments +=
                            listOf(
                                "-DCMAKE_C_COMPILER_LAUNCHER=ccache",
                                "-DCMAKE_CXX_COMPILER_LAUNCHER=ccache",
                            )
                    }
                    if (cmakeDepsCache != null) {
                        val depsDir = File(cmakeDepsCache)
                        arguments +=
                            listOf(
                                "-DFETCHCONTENT_SOURCE_DIR_LIBSODIUM=${File(depsDir, "libsodium-src").absolutePath}",
                                "-DFETCHCONTENT_SOURCE_DIR_OPUS=${File(depsDir, "opus-src").absolutePath}",
                            )
                    }
                }
            }
        }
    }

    if (abiSplitEnabled) {
        splits {
            abi {
                isEnable = true
                reset()
                include("armeabi-v7a", "arm64-v8a", "x86_64")
                isUniversalApk = true
            }
        }
        // Keep 32-bit x86 transitive AAR libs (e.g. Crashlytics NDK) out of the universal split
        // APK since Dish only builds libsatellite.so for armeabi-v7a, arm64-v8a, and x86_64.
        packaging {
            jniLibs {
                excludes += "lib/x86/**"
            }
        }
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
            if (isPlayTvBundle) {
                versionCode = resolvedVersion.code + playTvVersionCodeOffset
            }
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
            manifest.srcFile("src/universalTv/AndroidManifest.xml")
        }
        getByName("play") {
            kotlin.directories += listOf("src/donate/java", "src/storeUpdates/java")
            res.directories += "src/donate/res"
            if (isPlayTvBundle) {
                manifest.srcFile("src/playTv/AndroidManifest.xml")
            }
        }
        getByName("amazon") {
            kotlin.directories += "src/storeUpdates/java"
            manifest.srcFile("src/universalTv/AndroidManifest.xml")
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
        // Deterministic Compose benchmark & baseline-profile fixtures live outside `release` so
        // shipped APKs compile only `src/release/java`'s no-op seeder.
        listOf("debug", "benchmark", "nonMinifiedRelease", "benchmarkRelease").forEach { buildTypeName ->
            maybeCreate(buildTypeName).kotlin.directories += "src/benchFixtures/java"
        }
    }

    signingConfigs {
        val keystoreFile = providers.environmentVariable("DISH_KEYSTORE_FILE").orNull?.takeIf { it.isNotBlank() }
        if (keystoreFile != null) {
            create("release") {
                storeFile = file(keystoreFile)
                storePassword = providers.environmentVariable("DISH_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("DISH_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("DISH_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        debug {
            // The debug build keeps the latency bench available for quick iteration.
            buildConfigField("boolean", "HOTPATH_BENCH", "true")
            // Collect JVM unit-test coverage via AGP's built-in JaCoCo integration (zero
            // Gradle 9 deprecation warnings, unlike kotlinx-kover 0.9.11 which calls deprecated
            // Configuration.setVisible; zero APK instrumentation since enableAndroidTestCoverage
            // stays false).
            enableUnitTestCoverage = true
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
        matching { it.name == "benchmarkRelease" }.configureEach {
            proguardFile("proguard-benchmark-rules.pro")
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
    androidResources {
        localeFilters += listOf("en", "bs", "de", "es", "fr", "pt-rBR")
    }
    packaging {
        jniLibs {
            // Map the 16KB-aligned .so straight from the APK instead of extracting to disk on install.
            useLegacyPackaging = false
        }
        resources {
            excludes +=
                setOf(
                    "/META-INF/{AL2.0,LGPL2.1}",
                    "DebugProbesKt.bin",
                    "kotlin-tooling-metadata.json",
                    "META-INF/androidx.*.version",
                )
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

    testCoverage {
        jacocoVersion = "0.8.16"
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
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose_compiler_config.conf"))
}

if (providers.gradleProperty("dish.composeMetrics").orNull == "true") {
    val metricsOutDir = layout.buildDirectory.dir("compose_compiler/githubDebug")
    tasks.withType<KotlinCompile>().configureEach {
        if (name == "compileGithubDebugKotlin") {
            outputs.dir(metricsOutDir)
            compilerOptions.freeCompilerArgs.addAll(
                metricsOutDir.map { dir ->
                    val path = dir.asFile.absolutePath
                    listOf(
                        "-P",
                        "plugin:androidx.compose.compiler.plugins.kotlin:metricsDestination=$path",
                        "-P",
                        "plugin:androidx.compose.compiler.plugins.kotlin:reportsDestination=$path",
                    )
                },
            )
        }
    }
}

baselineProfile {
    mergeIntoMain = true
    dexLayoutOptimization = true
    filter {
        // Bench-only fixture seeders live outside `release` and must never enter shipped ART profiles.
        exclude("com.tinkernorth.dish.bench.**")
    }
}

val generatedBaselineProfilesDir = layout.projectDirectory.dir("src/main/generated/baselineProfiles")
tasks.matching { it.name == "copyBaselineProfileIntoSrc" }.configureEach {
    val dirProvider = generatedBaselineProfilesDir
    doLast {
        // androidx.baselineprofile:1.5.0 applies `filter { exclude(...) }` to baseline-profile
        // entries but does not filter startup-profile entries before merging them into
        // startup-prof.txt and baseline-prof.txt. Mirror the `dish.bench.**` exclude here so
        // generated profiles never reference benchFixtures-only classes absent from release APKs.
        val dir = dirProvider.asFile
        listOf("baseline-prof.txt", "startup-prof.txt").forEach { fileName ->
            val file = dir.resolve(fileName)
            check(file.isFile) { "$fileName is gone: the profile generator's tests did not run" }
            val filtered = file.readLines().filterNot { it.contains("Lcom/tinkernorth/dish/bench/") }
            file.writeText(filtered.joinToString(separator = "\n", postfix = "\n"))
        }
    }
}

// Every lint analysis runs after every Hilt compilation in the same build. One analysis of the GitHub
// unit tests failed on the Play build's generated Hilt component, missing because Play's Hilt
// compilation was writing it again at that moment. No lint model names that file, and with it made
// unreadable and no Hilt compiling, every lint analysis tried passed, so which reads it is not known.
// The order adds no task to a build: it only holds lint back while Hilt compiles.
tasks.named { it.startsWith("lintAnalyze") || it.startsWith("lintVitalAnalyze") }.configureEach {
    mustRunAfter(tasks.named { it.startsWith("hiltJavaCompile") })
}

val hermeticGuardAsm = configurations.dependencyScope("hermeticGuardAsm")
val hermeticGuardAsmClasspath =
    configurations.resolvable("hermeticGuardAsmClasspath") {
        extendsFrom(hermeticGuardAsm.get())
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
            attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        }
    }

val pitestCli = configurations.dependencyScope("pitestCli")
val pitestCliClasspath =
    configurations.resolvable("pitestCliClasspath") {
        extendsFrom(pitestCli.get())
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
            attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        }
    }

dependencies {
    add(hermeticGuardAsm.name, libs.asm)
    add(pitestCli.name, libs.pitest.command.line)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.profileinstaller)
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
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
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
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.okhttp.tls)
    androidTestUtil(libs.androidx.test.orchestrator)
    "baselineProfile"(project(":baselineprofile"))
}

ktlint {
    android.set(true)
    verbose.set(true)
}

jacoco {
    toolVersion = "0.8.16"
}

val jacocoClassExcludes =
    listOf(
        "**/BuildConfig.class",
        "**/BuildConfig$*.class",
        "**/R.class",
        "**/R$*.class",
        "**/*_Factory*.class",
        "**/*_HiltModules*.class",
        "**/Hilt_*.class",
        "**/*_MembersInjector*.class",
        "dagger/hilt/**",
        "hilt_aggregated_deps/**",
        "**/*ComposableSingletons*.class",
        "com/tinkernorth/dish/bench/**",
        "com/tinkernorth/dish/di/**",
        "com/tinkernorth/dish/databinding/**",
    )

tasks.register<JacocoReport>("jacocoGithubDebugXmlReport") {
    group = "verification"
    description = "Generates filtered JaCoCo XML coverage report from testGithubDebugUnitTest (zero double test run)."
    dependsOn("testGithubDebugUnitTest")

    reports {
        xml.required.set(true)
        xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/githubDebug/report.xml"))
        html.required.set(false)
        csv.required.set(false)
    }

    val excludes = jacocoClassExcludes
    val kotlinDir = tasks.named<KotlinCompile>("compileGithubDebugKotlin").flatMap { it.destinationDirectory }
    val javaDir = tasks.named<JavaCompile>("compileGithubDebugJavaWithJavac").flatMap { it.destinationDirectory }

    classDirectories.from(
        objects.fileTree().from(kotlinDir).matching { exclude(excludes) },
        objects.fileTree().from(javaDir).matching { exclude(excludes) },
    )
    sourceDirectories.from(
        layout.projectDirectory.dir("src/main/java"),
        layout.projectDirectory.dir("src/github/java"),
        layout.projectDirectory.dir("src/donate/java"),
    )
    executionData.from(
        layout.buildDirectory.file("outputs/unit_test_code_coverage/githubDebugUnitTest/testGithubDebugUnitTest.exec"),
    )
}

class PitestCliArgumentProvider(
    @get:OutputDirectory
    val reportDir: DirectoryProperty,
    @get:InputFiles
    @get:Classpath
    val testClasspath: ConfigurableFileCollection,
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val mutableCodeDirs: ConfigurableFileCollection,
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    val sourceDirs: ConfigurableFileCollection,
    @get:Input
    val targetClasses: Property<String>,
    @get:Input
    val excludedClasses: Property<String>,
    @get:Input
    val targetTests: Property<String>,
    @get:Input
    val excludedTestClasses: Property<String>,
    @get:Input
    val threads: Property<String>,
    @get:Input
    val mutationThreshold: Property<String>,
    @get:Input
    val failWhenNoMutations: Property<String>,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> {
        val outDir = reportDir.get().asFile
        outDir.mkdirs()
        val cpFile = File(outDir, "pitest-classpath.txt")
        val mutableExisting = mutableCodeDirs.files.filter(File::exists)
        val classRegexes =
            targetClasses
                .get()
                .split(',')
                .map(String::trim)
                .filter(String::isNotEmpty)
                .map { glob ->
                    val pattern =
                        buildString {
                            append('^')
                            for (ch in glob) {
                                when (ch) {
                                    '*' -> append(".*")
                                    '?' -> append('.')
                                    else -> append(Regex.escape(ch.toString()))
                                }
                            }
                            append('$')
                        }
                    Regex(pattern)
                }
        val matchedCompiledClass =
            mutableExisting.any { root ->
                root
                    .walkTopDown()
                    .filter { it.isFile && it.extension == "class" }
                    .any { cls ->
                        val fqcn =
                            cls
                                .relativeTo(root)
                                .path
                                .replace(File.separatorChar, '.')
                                .removeSuffix(".class")
                        classRegexes.any { it.matches(fqcn) }
                    }
            }
        if (!matchedCompiledClass) {
            throw GradleException(
                "PITest targetClasses matched 0 compiled .class files in mutableCodeDirs: ${targetClasses.get()}",
            )
        }
        val orderedEntries = LinkedHashSet<File>()
        orderedEntries.addAll(mutableExisting)
        orderedEntries.addAll(testClasspath.files.filter(File::exists))
        cpFile.writeText(
            orderedEntries.joinToString(separator = "\n", postfix = "\n") { it.absolutePath },
        )
        return listOf(
            "--reportDir",
            outDir.absolutePath,
            "--classPathFile",
            cpFile.absolutePath,
            "--includeLaunchClasspath",
            "true",
            "--targetClasses",
            targetClasses.get(),
            "--excludedClasses",
            excludedClasses.get(),
            "--targetTests",
            targetTests.get(),
            "--excludedTestClasses",
            excludedTestClasses.get(),
            "--sourceDirs",
            sourceDirs.files.filter(File::exists).joinToString(",") { it.absolutePath },
            "--mutableCodePaths",
            mutableCodeDirs.files.filter(File::exists).joinToString(",") { it.absolutePath },
            "--threads",
            threads.get(),
            "--avoidCallsTo",
            "kotlin.jvm.internal.Intrinsics,android.util.Log",
            "--outputFormats",
            "XML,HTML",
            "--timestampedReports",
            "false",
            "--useClasspathJar",
            "true",
            "--jvmArgs",
            "-Xshare:off,-XX:+ExitOnOutOfMemoryError",
            "--mutationThreshold",
            mutationThreshold.get(),
            "--failWhenNoMutations",
            failWhenNoMutations.get(),
        )
    }
}

val pitestDefaultTargetClasses =
    "com.tinkernorth.dish.core.*,com.tinkernorth.dish.composer.*,com.tinkernorth.dish.hotpath.*"
val pitestExcludedClasses =
    listOf(
        "com.tinkernorth.dish.core.jni.*",
        "com.tinkernorth.dish.hotpath.audio.SpeakerAudioBridge*",
        "com.tinkernorth.dish.hotpath.input.BluetoothGamepadBridge*",
        "com.tinkernorth.dish.hotpath.input.FeedbackBridge*",
        "com.tinkernorth.dish.hotpath.input.MicMuteBridge*",
        "com.tinkernorth.dish.hotpath.input.MoonlightGamepadBridge*",
        "com.tinkernorth.dish.hotpath.input.RumbleBridge*",
        "com.tinkernorth.dish.hotpath.input.SteamBleBridge*",
        "com.tinkernorth.dish.hotpath.overlay.GamepadActivityHost*",
        "com.tinkernorth.dish.hotpath.overlay.PadTouchpadCapture*",
    ).joinToString(",")
val pitestExcludedTestClasses =
    listOf(
        "com.tinkernorth.dish.architecture.*",
        "com.tinkernorth.dish.docs.*",
        "com.tinkernorth.dish.res.*",
        "*ThreadAllocation*",
        "*AllocationTest",
        "*HermeticNetworkGuardTest",
        "*GeneratedTablesSyncTest",
    ).joinToString(",")

tasks.register<JavaExec>("pitestMutationTest") {
    group = "verification"
    description = "Runs PITest mutation testing via JavaExec CLI over core/, composer/, and hotpath/ (Gradle 9 + CC safe)."
    dependsOn(
        "compileGithubDebugKotlin",
        "compileGithubDebugJavaWithJavac",
        "compileGithubDebugUnitTestKotlin",
        "compileGithubDebugUnitTestJavaWithJavac",
    )
    mainClass.set("org.pitest.mutationtest.commandline.MutationCoverageReport")
    workingDir = projectDir

    val unitTest = tasks.named<Test>("testGithubDebugUnitTest").get()
    classpath(pitestCliClasspath)

    val kotlinOut = tasks.named<KotlinCompile>("compileGithubDebugKotlin").flatMap { it.destinationDirectory }
    val javaOut = tasks.named<JavaCompile>("compileGithubDebugJavaWithJavac").flatMap { it.destinationDirectory }

    argumentProviders.add(
        PitestCliArgumentProvider(
            reportDir = objects.directoryProperty().convention(layout.buildDirectory.dir("reports/pitest")),
            testClasspath = objects.fileCollection().from(unitTest.classpath),
            mutableCodeDirs = objects.fileCollection().from(kotlinOut, javaOut),
            sourceDirs =
                objects.fileCollection().from(
                    layout.projectDirectory.dir("src/main/java"),
                    layout.projectDirectory.dir("src/github/java"),
                    layout.projectDirectory.dir("src/donate/java"),
                ),
            targetClasses =
                objects.property(String::class.java).convention(
                    providers.gradleProperty("dish.pitestTargetClasses").orElse(pitestDefaultTargetClasses),
                ),
            excludedClasses = objects.property(String::class.java).convention(pitestExcludedClasses),
            targetTests =
                objects.property(String::class.java).convention(
                    providers.gradleProperty("dish.pitestTargetTests").orElse("com.tinkernorth.dish.*"),
                ),
            excludedTestClasses = objects.property(String::class.java).convention(pitestExcludedTestClasses),
            threads =
                objects.property(String::class.java).convention(
                    providers.gradleProperty("dish.pitestThreads").orElse("4"),
                ),
            mutationThreshold =
                objects.property(String::class.java).convention(
                    providers.gradleProperty("dish.pitestThreshold").orElse("80"),
                ),
            failWhenNoMutations =
                objects.property(String::class.java).convention(
                    providers.gradleProperty("dish.pitestFailWhenNoMutations").orElse("true"),
                ),
        ),
    )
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
        // Ninja on Windows (no make in a stock environment) or when requested via -Pdish.cmakeGenerator=Ninja;
        // Make everywhere else by default.
        val defaultGenerator =
            if (System.getProperty("os.name").startsWith("Windows")) "Ninja" else "Unix Makefiles"
        val generator =
            providers.gradleProperty("dish.cmakeGenerator").orNull?.takeIf { it.isNotBlank() } ?: defaultGenerator
        val useCcache = providers.gradleProperty("dish.ccache").orNull == "true"
        val cmakeDepsCache = providers.gradleProperty("dish.cmakeDepsCache").orNull?.takeIf { it.isNotBlank() }
        val args =
            mutableListOf(
                "cmake",
                "-S",
                nativeTestSrcDir.asFile.absolutePath,
                "-B",
                nativeTestBuildDir.get().asFile.absolutePath,
                "-G",
                generator,
                "-DCMAKE_BUILD_TYPE=RelWithDebInfo",
            )
        if (useCcache) {
            args += "-DCMAKE_C_COMPILER_LAUNCHER=ccache"
            args += "-DCMAKE_CXX_COMPILER_LAUNCHER=ccache"
        }
        if (cmakeDepsCache != null) {
            val depsDir = File(cmakeDepsCache)
            args += "-DFETCHCONTENT_SOURCE_DIR_LIBSODIUM=${File(depsDir, "libsodium-src").absolutePath}"
            args += "-DFETCHCONTENT_SOURCE_DIR_OPUS=${File(depsDir, "opus-src").absolutePath}"
            args += "-DFETCHCONTENT_SOURCE_DIR_GOOGLETEST=${File(depsDir, "googletest-src").absolutePath}"
        }
        commandLine(
            args,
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
            // Without a number Make starts every compile at once, which has taken a CI runner down.
            "--parallel",
            Runtime.getRuntime().availableProcessors().toString(),
        )
    }

tasks.register<Exec>("nativeTest") {
    group = "verification"
    description = "Run host unit tests for the pure gamepad-input layer."
    dependsOn(nativeTestBuild)
    workingDir = nativeTestBuildDir.get().asFile
    commandLine(
        "ctest",
        "--output-on-failure",
        "--no-tests=error",
        "--parallel",
        Runtime.getRuntime().availableProcessors().toString(),
    )
}

// AGP 9.5.3's UTP worker drops ANDROID_ADB_SERVER_PORT and falls back to the default adb server
// on port 5037. Refuse connected*AndroidTest execution while a non-default port is set so builds
// never silently reach unrelated devices on the default server (see CONTRIBUTING.md).
val nonDefaultAdbServerPort =
    providers
        .environmentVariable("ANDROID_ADB_SERVER_PORT")
        .orElse(providers.systemProperty("ANDROID_ADB_SERVER_PORT"))
        .map { it.trim() }
        .map { port -> if (port.isNotEmpty() && port != "5037") port else "" }
        .orElse("")

tasks.matching { it.name.startsWith("connected") && it.name.endsWith("AndroidTest") }.configureEach {
    val portProvider = nonDefaultAdbServerPort
    val taskPath = path
    doFirst {
        val port = portProvider.get()
        if (port.isNotEmpty()) {
            throw GradleException(
                "Refusing $taskPath while ANDROID_ADB_SERVER_PORT=$port (non-default): AGP's UTP " +
                    "worker drops ANDROID_ADB_SERVER_PORT and talks to the default adb server on " +
                    "port 5037, which can reach unrelated devices. Run instrumented tests against a " +
                    "private adb server via scripts/ci_run_orchestrator.sh (see CONTRIBUTING.md).",
            )
        }
    }
}

tasks.register<Copy>("copyAndroidTestUtilApks") {
    group = "verification"
    description = "Copy Android Test Orchestrator and test-services APKs for pre-built CI emulator shards."
    from(configurations.named("androidTestUtil"))
    into(layout.buildDirectory.dir("outputs/androidTestUtil"))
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

val hermeticGuardBootClasses = layout.buildDirectory.dir("hermetic-guard/boot-classes")
val hermeticGuardAgentClasses = layout.buildDirectory.dir("hermetic-guard/agent-classes")
val hermeticGuardBootJarFile = layout.buildDirectory.file("hermetic-guard/hermetic-guard-boot.jar")
val hermeticGuardAgentJarFile = layout.buildDirectory.file("hermetic-guard/hermetic-guard-agent.jar")

val compileHermeticGuardBoot =
    tasks.register<JavaCompile>("compileHermeticGuardBoot") {
        group = "verification"
        description = "Compile the bootstrap jar for the JVM unit-test hermetic-network guard."
        source = fileTree(layout.projectDirectory.dir("src/testHermeticGuard/boot")) { include("**/*.java") }
        classpath = files()
        destinationDirectory.set(hermeticGuardBootClasses)
        options.release.set(21)
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
    }

val hermeticGuardBootJar =
    tasks.register<Jar>("hermeticGuardBootJar") {
        group = "verification"
        description = "Package the bootstrap classes for the JVM unit-test hermetic-network guard."
        dependsOn(compileHermeticGuardBoot)
        from(hermeticGuardBootClasses)
        archiveFileName.set(hermeticGuardBootJarFile.map { it.asFile.name })
        destinationDirectory.set(layout.buildDirectory.dir("hermetic-guard"))
    }

val compileHermeticGuardAgent =
    tasks.register<JavaCompile>("compileHermeticGuardAgent") {
        group = "verification"
        description = "Compile the -javaagent and DNS resolver SPI for the JVM unit-test hermetic guard."
        dependsOn(compileHermeticGuardBoot)
        source = fileTree(layout.projectDirectory.dir("src/testHermeticGuard/agent")) { include("**/*.java") }
        classpath = files(hermeticGuardBootClasses, hermeticGuardAsmClasspath)
        destinationDirectory.set(hermeticGuardAgentClasses)
        options.release.set(21)
        options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
    }

abstract class UnpackHermeticGuardAsmTask : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val asmJars: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val archiveOps: ArchiveOperations

    @get:Inject
    abstract val fileSystemOps: FileSystemOperations

    @TaskAction
    fun unpack() {
        fileSystemOps.sync {
            from(asmJars.files.map { jar -> archiveOps.zipTree(jar) })
            exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "module-info.class")
            into(outputDir)
        }
    }
}

val hermeticGuardAsmUnpackedDir = layout.buildDirectory.dir("hermetic-guard/asm-classes")

val unpackHermeticGuardAsm =
    tasks.register<UnpackHermeticGuardAsmTask>("unpackHermeticGuardAsm") {
        group = "verification"
        description = "Unpack ASM classes for packaging into the JVM unit-test hermetic guard jar."
        asmJars.from(hermeticGuardAsmClasspath)
        outputDir.set(hermeticGuardAsmUnpackedDir)
    }

val hermeticGuardAgentJar =
    tasks.register<Jar>("hermeticGuardAgentJar") {
        group = "verification"
        description = "Package the self-contained JVM unit-test hermetic-network -javaagent jar."
        dependsOn(compileHermeticGuardAgent, unpackHermeticGuardAsm)
        from(hermeticGuardAgentClasses)
        from(layout.projectDirectory.dir("src/testHermeticGuard/resources"))
        from(hermeticGuardAsmUnpackedDir)
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        manifest {
            attributes(
                "Premain-Class" to "com.tinkernorth.dish.testing.hermetic.HermeticTestAgent",
                "Can-Retransform-Classes" to "true",
            )
        }
        archiveFileName.set(hermeticGuardAgentJarFile.map { it.asFile.name })
        destinationDirectory.set(layout.buildDirectory.dir("hermetic-guard"))
    }

class HermeticTestJvmArgs(
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    val agentJar: RegularFileProperty,
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    val bootJar: RegularFileProperty,
    @get:Internal
    val sandboxDir: DirectoryProperty,
) : CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> {
        val base = sandboxDir.get().asFile
        val homeDir = File(base, "home")
        val tmpDir = File(base, "tmp")
        return listOf(
            "-javaagent:${agentJar.get().asFile.absolutePath}=${bootJar.get().asFile.absolutePath}",
            "-Duser.home=${homeDir.absolutePath}",
            "-Djava.io.tmpdir=${tmpDir.absolutePath}",
            "-Ddish.hermeticTestGuard=true",
        )
    }
}

tasks.withType<Test>().configureEach {
    dependsOn(generateControllerTablesForTests, hermeticGuardAgentJar, hermeticGuardBootJar)
    // Pin a static JaCoCo sessionId so JaCoCo's -javaagent premain never calls
    // InetAddress.getLocalHost() before HermeticInetAddressResolverProvider installs, and never
    // instruments the hermetic guard classes themselves.
    extensions.findByType<JacocoTaskExtension>()?.apply {
        sessionId = "dish-unit-test"
        excludes = listOf("com.tinkernorth.dish.testing.hermetic.*")
    }
    val testSandboxDir = layout.buildDirectory.dir("test-sandbox/$name")
    doFirst {
        val base = testSandboxDir.get().asFile
        File(base, "home").mkdirs()
        File(base, "tmp").mkdirs()
    }
    jvmArgumentProviders.add(
        HermeticTestJvmArgs(
            agentJar = objects.fileProperty().fileProvider(hermeticGuardAgentJar.flatMap { it.archiveFile.map { f -> f.asFile } }),
            bootJar = objects.fileProperty().fileProvider(hermeticGuardBootJar.flatMap { it.archiveFile.map { f -> f.asFile } }),
            sandboxDir = objects.directoryProperty().convention(testSandboxDir),
        ),
    )
    systemProperty("dish.controllerTablesHeader", controllerTablesHeader.get().asFile.absolutePath)
    // The documents, build files and resource files DocumentationAgreesWithCodeTest,
    // SuppressionRulesTest, SpdxHeaderRulesTest, and BackupRulesTest read back, so a change to one
    // of them re-runs the tests instead of being served from the up-to-date check.
    inputs
        .files(
            rootProject.layout.projectDirectory.files(
                "THIRD_PARTY.md",
                "DESIGN.md",
                "docs/contract.md",
                "README.md",
                "CHANGELOG.md",
                "scripts/test-enumeration.json",
            ),
            rootProject.fileTree("scripts") { include("*.sh", "*.py") },
            rootProject.fileTree("baselineprofile/src/main") { include("**/*.kt") },
            fileTree(layout.projectDirectory.dir("src/main/res/drawable")) { include("*.xml") },
            fileTree(layout.projectDirectory.dir("src/main/res/layout")) { include("*.xml") },
            fileTree(layout.projectDirectory.dir("src/main/res/xml")) { include("*.xml") },
            layout.projectDirectory.files(
                "proguard-rules.pro",
                "src/main/AndroidManifest.xml",
                "src/test/PARITY.md",
                "src/main/generated/baselineProfiles/baseline-prof.txt",
                "src/main/generated/baselineProfiles/startup-prof.txt",
                "src/main/cpp/CMakeLists.txt",
                "src/test/cpp/CMakeLists.txt",
                "src/main/res/navigation/nav_graph.xml",
                "src/main/res/values/text_appearance.xml",
                "src/main/res/values/dimens.xml",
                "src/main/res/values/dimens_primitives.xml",
                "src/main/res/values/colors.xml",
                "src/main/res/values-night/colors.xml",
                "src/donate/res/values/colors.xml",
                "src/donate/res/values-night/colors.xml",
                "src/donate/res/values/dimens_primitives.xml",
            ),
        ).withPropertyName("documentedFacts")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    maxHeapSize = "1g"
    val configuredMaxParallelForks =
        providers
            .gradleProperty("dish.testMaxParallelForks")
            .orNull
            ?.toIntOrNull()
            ?.coerceAtLeast(1)
    maxParallelForks =
        configuredMaxParallelForks ?: (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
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

tasks.register<Test>("checkArchitecture") {
    group = "verification"
    description = "Run architecture, code-shape, suppression, singleton, boundary, UI, SPDX, and doc invariant tests."
    extensions.configure<JacocoTaskExtension> {
        isEnabled = false
    }
    // tasks.register defers realization until checkArchitecture is requested; copying FileCollections
    // via TaskProvider.map would attach testGithubDebugUnitTest as a task dependency and run the full suite.
    val unitTest = tasks.named<Test>("testGithubDebugUnitTest").get()
    testClassesDirs = unitTest.testClassesDirs
    classpath = unitTest.classpath
    filter {
        includeTestsMatching("com.tinkernorth.dish.architecture.*")
        includeTestsMatching("com.tinkernorth.dish.res.LayoutResourceRulesTest")
        includeTestsMatching("com.tinkernorth.dish.ui.common.StreamingScreenCoverageTest")
        includeTestsMatching("com.tinkernorth.dish.core.jni.NativeLookupKeepRulesTest")
        includeTestsMatching("com.tinkernorth.dish.docs.DocumentationAgreesWithCodeTest")
        includeTestsMatching("com.tinkernorth.dish.source.store.BackupRulesTest")
        includeTestsMatching("com.tinkernorth.dish.ui.screens.D82ScrollAndChromeContractTest")
        includeTestsMatching("com.tinkernorth.dish.ui.screens.D83CtaAndLoaderContractTest")
        includeTestsMatching("com.tinkernorth.dish.ui.screens.D84BluetoothAndChromeContractTest")
        includeTestsMatching("com.tinkernorth.dish.ui.screens.MainShellComposeRootIsolationTest")
        includeTestsMatching("com.tinkernorth.dish.ui.screens.CardContextMenuAndRefreshPolicyTest")
        includeTestsMatching("com.tinkernorth.dish.ui.kit.DishFoundationKitContractTest")
    }
}

abstract class VerifyComposeMetricsTask : DefaultTask() {
    @get:Input
    abstract val metricsEnabled: Property<Boolean>

    @get:Input
    abstract val incrementalDisabled: Property<Boolean>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val reportFiles: ConfigurableFileCollection

    @get:Internal
    abstract val metricsDir: DirectoryProperty

    @get:OutputFile
    abstract val markerFile: RegularFileProperty

    @TaskAction
    fun verify() {
        if (!metricsEnabled.get() || !incrementalDisabled.get()) {
            throw GradleException(
                "verifyComposeMetrics requires -Pdish.composeMetrics=true -Pkotlin.incremental=false " +
                    "(run: ./gradlew :app:verifyComposeMetrics -Pdish.composeMetrics=true -Pkotlin.incremental=false).",
            )
        }
        val dir = metricsDir.get().asFile
        val csvFile = dir.resolve("app-composables.csv")
        val composablesFile = dir.resolve("app-composables.txt")
        val classesFile = dir.resolve("app-classes.txt")
        val logFile = dir.resolve("app-composables.log")
        listOf(csvFile, composablesFile, classesFile).forEach { file ->
            if (!file.isFile) {
                throw GradleException("Expected Compose compiler report missing: ${file.absolutePath}")
            }
        }

        val failures = mutableListOf<String>()
        val uiComposableCount = checkCsv(csvFile, failures)
        val matchedParamFunctions = checkParams(composablesFile, failures)
        val uiClassCount = checkClasses(classesFile, failures)
        checkApplierLog(logFile, failures)

        if (failures.isNotEmpty()) {
            val detail = failures.joinToString(separator = "\n  - ", prefix = "  - ")
            throw GradleException("Compose compiler metrics gate failed (${failures.size} finding(s)):\n$detail")
        }

        val marker = markerFile.get().asFile
        marker.parentFile.mkdirs()
        marker.writeText(
            "verified_composables=$uiComposableCount\n" +
                "verified_param_functions=$matchedParamFunctions\n" +
                "verified_classes=$uiClassCount\n",
        )
        logger.lifecycle(
            "verifyComposeMetrics PASSED: $uiComposableCount UI composables ($matchedParamFunctions restartable checked), " +
                "$uiClassCount Compose UI classes, 0 stability/skippability regressions.",
        )
    }

    private fun isTargetComposablePackage(fqn: String): Boolean = COMPOSABLE_TARGET_PREFIXES.any(fqn::startsWith)

    private fun isTargetClassPackage(fqn: String): Boolean = CLASS_TARGET_PREFIXES.any(fqn::startsWith)

    private fun checkCsv(
        csvFile: File,
        failures: MutableList<String>,
    ): Int {
        val lines = csvFile.readLines().filter { it.isNotBlank() }
        if (lines.isEmpty() || !lines.first().startsWith("package,name,composable,skippable,restartable")) {
            failures.add("Unexpected header in ${csvFile.name}: ${lines.firstOrNull().orEmpty()}")
            return 0
        }
        var uiCount = 0
        for (line in lines.drop(1)) {
            val cols = line.split(',')
            if (cols.size < 5) continue
            val fqn = cols[0]
            if (!isTargetComposablePackage(fqn)) continue
            uiCount++
            val name = cols[1]
            val skippable = cols[3] == "1"
            val restartable = cols[4] == "1"
            if (restartable && !skippable) {
                failures.add("Non-skippable restartable composable: $fqn ($name)")
            }
        }
        if (uiCount < MIN_UI_COMPOSABLES) {
            failures.add("Completeness floor failed: expected >= $MIN_UI_COMPOSABLES UI composables, found $uiCount")
        }
        return uiCount
    }

    private fun checkParams(
        composablesFile: File,
        failures: MutableList<String>,
    ): Int {
        val headerRegex =
            Regex("""\bfun (com\.tinkernorth\.dish\.ui\.(?:kit|screens|connections|main|settings|setup|theme)\.\S+)\(""")
        var currentFqn: String? = null
        var checkCurrent = false
        var matchedUiFunctions = 0
        for (line in composablesFile.readLines()) {
            if (!line.startsWith(" ") && !line.startsWith(")")) {
                val match = headerRegex.find(line)
                currentFqn = match?.groupValues?.get(1)
                checkCurrent = currentFqn != null && line.contains("restartable ")
                if (checkCurrent) matchedUiFunctions++
                continue
            }
            if (!checkCurrent || currentFqn == null) continue
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith(")")) {
                checkCurrent = false
                continue
            }
            if (trimmed.startsWith("stable ") || trimmed.startsWith("unused ")) continue
            val normalized =
                trimmed
                    .removePrefix("unstable ")
                    .removePrefix("runtime ")
                    .substringBefore(" = ")
                    .trim()
            val paramType = normalized.substringAfter(":", "").trim()
            if (!isAllowedNonStableParam(currentFqn, paramType)) {
                failures.add("Non-stable parameter on restartable composable $currentFqn: $trimmed")
            }
        }
        if (matchedUiFunctions < MIN_UI_COMPOSABLES) {
            failures.add(
                "Completeness floor failed in ${composablesFile.name}: " +
                    "expected >= $MIN_UI_COMPOSABLES restartable UI composables, matched $matchedUiFunctions",
            )
        }
        return matchedUiFunctions
    }

    private fun isAllowedNonStableParam(
        funcFqn: String,
        paramType: String,
    ): Boolean =
        when {
            funcFqn.startsWith("com.tinkernorth.dish.ui.kit.") ->
                funcFqn == "com.tinkernorth.dish.ui.kit.DishSegmentedChoice" && paramType == "T"
            funcFqn.startsWith("com.tinkernorth.dish.ui.screens.") ->
                paramType.endsWith("ViewModel") ||
                    paramType == "ContextStringLookup"
            else -> paramType.endsWith("ViewModel") || paramType in ACTIVITY_BRIDGE_PARAM_TYPES
        }

    private fun checkClasses(
        classesFile: File,
        failures: MutableList<String>,
    ): Int {
        val allowedNonStableClasses =
            setOf(
                "com.tinkernorth.dish.ui.screens.SettingsStores",
                "com.tinkernorth.dish.ui.screens.SettingsPlatformServices",
                "com.tinkernorth.dish.ui.kit.DishWrapRowLayoutPlan",
                "com.tinkernorth.dish.ui.kit.AdaptiveSegmentPlan",
                "com.tinkernorth.dish.ui.kit.DishSheetScrollBarrier",
                "com.tinkernorth.dish.ui.theme.DishOverlayResourceCatalog",
            )
        val classRegex = Regex("""^(stable|unstable|runtime) class (\S+)""")
        var uiClassCount = 0
        for (line in classesFile.readLines()) {
            val match = classRegex.find(line) ?: continue
            val stability = match.groupValues[1]
            val className = match.groupValues[2]
            if (!isTargetClassPackage(className)) continue
            uiClassCount++
            if (stability != "stable" && !className.endsWith("ViewModel") && className !in allowedNonStableClasses) {
                failures.add("Non-stable UI class ($stability): $className")
            }
        }
        if (uiClassCount < MIN_UI_CLASSES) {
            failures.add(
                "Completeness floor failed: expected >= $MIN_UI_CLASSES ui.kit/ui.screens/ui.theme classes, found $uiClassCount",
            )
        }
        return uiClassCount
    }

    private fun checkApplierLog(
        logFile: File,
        failures: MutableList<String>,
    ) {
        if (!logFile.isFile) return
        val lines = logFile.readLines().filter { it.isNotBlank() }
        // Zero applier-inference diagnostics are permitted anywhere in the app now that
        // DishListDetailScaffold uses pure compose.foundation rather than material3-adaptive.
        lines.forEach { line ->
            failures.add("Unexpected applier-inference diagnostic in ${logFile.name}: $line")
        }
    }

    private companion object {
        const val MIN_UI_COMPOSABLES = 150
        const val MIN_UI_CLASSES = 80
        val COMPOSABLE_TARGET_PREFIXES =
            listOf(
                "com.tinkernorth.dish.ui.kit.",
                "com.tinkernorth.dish.ui.screens.",
                "com.tinkernorth.dish.ui.connections.",
                "com.tinkernorth.dish.ui.main.",
                "com.tinkernorth.dish.ui.settings.",
                "com.tinkernorth.dish.ui.setup.",
                "com.tinkernorth.dish.ui.theme.",
            )
        val CLASS_TARGET_PREFIXES =
            listOf(
                "com.tinkernorth.dish.ui.kit.",
                "com.tinkernorth.dish.ui.main.overlay.",
                "com.tinkernorth.dish.ui.screens.",
                "com.tinkernorth.dish.ui.theme.",
            )

        // Hilt-injected Activity-scoped stores/coordinators accepted by Activity Compose root bridges
        // in ui.connections, ui.main, ui.settings, and ui.setup.
        val ACTIVITY_BRIDGE_PARAM_TYPES =
            setOf(
                "ForegroundDiscoveryCoordinator",
                "ConnectionsBlockerFeed",
                "DeviceNameStore",
                "ThemePreferenceStore",
            )
    }
}

tasks.register<VerifyComposeMetricsTask>("verifyComposeMetrics") {
    group = "verification"
    description = "Verify Compose compiler skippability, stability, and applier metrics across UI packages."
    dependsOn("compileGithubDebugKotlin")
    metricsEnabled.set(providers.gradleProperty("dish.composeMetrics").map { it == "true" }.orElse(false))
    incrementalDisabled.set(providers.gradleProperty("kotlin.incremental").map { it == "false" }.orElse(false))
    val outDir = layout.buildDirectory.dir("compose_compiler/githubDebug")
    metricsDir.set(outDir)
    reportFiles.from(
        outDir.map { dir ->
            dir.files(
                "app-composables.csv",
                "app-composables.txt",
                "app-classes.txt",
                "app-composables.log",
            )
        },
    )
    markerFile.set(layout.buildDirectory.file("reports/compose_metrics/verified.txt"))
}

// Dependency locking for what ships: the three flavors' release runtime classpaths, whose resolved
// versions are committed in app/gradle.lockfile, where OSV-Scanner reads them (security.yml). A build
// resolves exactly the locked versions, and one that resolves another version or a module the lock
// lacks fails. kotlin-stdlib-common is ignored: kotlin-stdlib 2.x lists it only as a constraint (its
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
