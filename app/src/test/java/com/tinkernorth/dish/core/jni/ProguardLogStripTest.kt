// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.jni

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProguardLogStripTest {
    private val appDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(it, File(it, "app")) }
            .first { File(it, "proguard-rules.pro").exists() }

    @Test
    fun `proguard strips verbose and debug logs while keeping Log i intact for benchmark and support reports`() {
        val rulesText =
            File(appDir, "proguard-rules.pro")
                .readLines()
                .filterNot { it.trimStart().startsWith("#") }
                .joinToString("\n")
        val logBlock =
            Regex("""-assumenosideeffects\s+class\s+android\.util\.Log\s*\{([^}]*)}""")
                .find(rulesText)
                ?.groupValues
                ?.get(1)
                .orEmpty()
        val strippedMethods =
            logBlock
                .lines()
                .map(String::trim)
                .filter(String::isNotEmpty)
                .toSet()

        assertTrue("Log.v must stay stripped in release builds", "public static int v(...);" in strippedMethods)
        assertTrue("Log.d must stay stripped in release builds", "public static int d(...);" in strippedMethods)
        assertFalse("Log.i must stay intact for HotPathBenchController and LogcatReader", "public static int i(...);" in strippedMethods)
        assertFalse("Log.w must stay intact", "public static int w(...);" in strippedMethods)
        assertFalse("Log.e must stay intact", "public static int e(...);" in strippedMethods)
    }
}
