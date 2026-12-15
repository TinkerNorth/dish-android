plugins {
    base
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.ktlint)
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.firebase.crashlytics) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
}

// The root build scripts take the style gate the modules do.
ktlint {
    android.set(true)
    verbose.set(true)
}

// detekt runs from its command-line tool, as its documentation gives for a build without its Gradle
// plugin (https://detekt.dev/docs/gettingstarted/gradletask): the plugin of 1.23.8, detekt's latest
// stable release, calls two Gradle APIs that Gradle 10 and 11 remove. It reads the whole src of every
// module, so the Kotlin of every source set and flavor (scripts/detekt_sources_test.py holds the list
// to settings.gradle.kts), checks it against app/detekt.yml over detekt's defaults, fails on any
// finding, and writes its reports to build/reports/detekt.
val detektSources = listOf("app", "baselineprofile").map { "$it/src" }

val detektCli = configurations.dependencyScope("detektCli")
val detektCliClasspath =
    configurations.resolvable("detektCliClasspath") {
        extendsFrom(detektCli.get())
        // What a JVM program's runtime classpath asks for: this project applies no JVM plugin to say so.
        attributes {
            attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
            attribute(Category.CATEGORY_ATTRIBUTE, objects.named(Category.LIBRARY))
            attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
            attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.EXTERNAL))
        }
    }

dependencies {
    add(detektCli.name, libs.detekt.cli)
}

val detekt =
    tasks.register<JavaExec>("detekt") {
        group = LifecycleBasePlugin.VERIFICATION_GROUP
        description = "Runs detekt over the Kotlin of every module."
        val config = "app/detekt.yml"
        val reports = "build/reports/detekt"
        classpath(detektCliClasspath)
        mainClass = "io.gitlab.arturbosch.detekt.cli.Main"
        workingDir = rootDir
        inputs
            .files(detektSources.map { fileTree(it) { include("**/*.kt", "**/*.kts") } })
            .withPathSensitivity(PathSensitivity.RELATIVE)
            .withPropertyName("sources")
        inputs.file(config).withPathSensitivity(PathSensitivity.NONE).withPropertyName("config")
        outputs.dir(reports).withPropertyName("reports")
        args("--input", detektSources.joinToString(","))
        args("--config", config, "--build-upon-default-config")
        listOf("html", "xml", "txt", "sarif", "md").forEach { type -> args("--report", "$type:$reports/detekt.$type") }
    }

tasks.named("check") {
    dependsOn(detekt)
}
