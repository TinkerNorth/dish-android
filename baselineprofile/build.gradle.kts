import org.gradle.api.GradleException

plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.androidx.baselineprofile)
    alias(libs.plugins.ktlint)
}

android {
    namespace = "com.tinkernorth.dish.baselineprofile"
    compileSdk {
        version =
            release(37) {
                minorApiLevel = 1
            }
    }

    defaultConfig {
        minSdk = 28
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // :app carries a `distribution` flavor dimension (github/play/amazon) that
        // this module has no opinion about; without a strategy the dependency on
        // :app can't resolve. The profile is generated against the Play build, and
        // the flavors differ only in the donation UI and the update check, so it
        // applies to all three.
        missingDimensionStrategy("distribution", "play")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            // Same bar as :app: a Kotlin warning here fails the build too.
            allWarningsAsErrors.set(true)
            extraWarnings.set(true)
            freeCompilerArgs.add("-Xreturn-value-checker=check")
        }
    }

    targetProjectPath = ":app"
    experimentalProperties["android.experimental.self-instrumenting"] = true

    testOptions {
        managedDevices {
            localDevices {
                create("pixel6Api34") {
                    device = "Pixel 6"
                    apiLevel = 34
                    systemImageSource = "aosp"
                }
            }
        }
    }
}

// The same style gate :app runs, so this module cannot drift. detekt reads it from the root build script.
ktlint {
    android.set(true)
    verbose.set(true)
}

val useConnectedDevicesForBench =
    providers.gradleProperty("dish.useConnectedDevices").orNull?.toBoolean() == true

// AGP 9.5.3's UTP worker (UtpTestUtils.runUtpTestSuiteAndWait) forks an isolated worker JVM that
// forwards only HOME and drops ANDROID_ADB_SERVER_PORT, causing adb commands to target the default
// port 5037 instead of the caller's private server. Refuse connected-device runs while a
// non-default adb server port is configured.
val nonDefaultAdbServerPort =
    providers
        .environmentVariable("ANDROID_ADB_SERVER_PORT")
        .orElse(providers.systemProperty("ANDROID_ADB_SERVER_PORT"))
        .map { it.trim() }
        .map { port -> if (port.isNotEmpty() && port != "5037") port else "" }
        .orElse("")

fun refuseNonDefaultAdbPort(
    port: String,
    context: String,
) {
    if (port.isNotEmpty()) {
        throw GradleException(
            "Refusing $context while ANDROID_ADB_SERVER_PORT=$port (non-default): AGP's UTP worker " +
                "drops ANDROID_ADB_SERVER_PORT and talks to the default adb server on port 5037, which " +
                "can reach unrelated devices. Unset ANDROID_ADB_SERVER_PORT for the default server, use " +
                "the pixel6Api34 managed device, or run instrumented tests over a private adb server " +
                "with scripts/ci_run_orchestrator.sh (see CONTRIBUTING.md).",
        )
    }
}

if (useConnectedDevicesForBench) {
    refuseNonDefaultAdbPort(nonDefaultAdbServerPort.get(), "-Pdish.useConnectedDevices=true")
}

tasks.matching { it.name.startsWith("connected") && it.name.endsWith("AndroidTest") }.configureEach {
    val portProvider = nonDefaultAdbServerPort
    val taskPath = path
    doFirst {
        refuseNonDefaultAdbPort(portProvider.get(), taskPath)
    }
}

baselineProfile {
    if (useConnectedDevicesForBench) {
        managedDevices.clear()
        useConnectedDevices = true
    } else {
        managedDevices += "pixel6Api34"
        useConnectedDevices = false
    }
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.core)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.rules)
    implementation(libs.androidx.junit)
}
