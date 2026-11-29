plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.androidx.baselineprofile)
    alias(libs.plugins.ktlint)
    alias(libs.plugins.detekt)
}

android {
    namespace = "com.tinkernorth.dish.baselineprofile"
    compileSdk = 37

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

// The same style and static-analysis gates :app runs, so this module cannot drift.
ktlint {
    android.set(true)
    verbose.set(true)
}

detekt {
    config.setFrom(files("../app/detekt.yml"))
    buildUponDefaultConfig = true
    allRules = false
    // The plugin reads src/main and src/test unless told otherwise, and registers no per-variant task
    // under AGP's built-in Kotlin; every source set's Kotlin is named here (scripts/detekt_sources_test.py).
    source.setFrom(fileTree("src") { include("*/java/**/*.kt", "*/kotlin/**/*.kt") })
}

baselineProfile {
    managedDevices += "pixel6Api34"
    useConnectedDevices = false
}

dependencies {
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.core)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.rules)
    implementation(libs.androidx.junit)
}
