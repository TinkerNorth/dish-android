// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies every Dish-owned Kotlin, C/C++, shell, and Python source carries the LGPL-3.0-or-later
 * SPDX header, excluding the four byte-identical shared fleet scripts listed in `CONTRIBUTING.md`.
 */
class SpdxHeaderRulesTest {
    private val layout = discoverRepoLayout()

    @Test
    fun `every kotlin and native source file carries the LGPL SPDX header`() {
        val files =
            layout
                .kotlinSourceDirs()
                .flatMap(::walkCodeFiles)
                .sortedBy(layout::relativePath)
        assertTrue("expected to scan kotlin and native files", files.size > MIN_CODE_FILES)
        val missing = files.filterNot(::hasSlashSpdxHeader).map(layout::relativePath)
        assertEquals("Missing `// SPDX-License-Identifier: LGPL-3.0-or-later` header", emptyList<String>(), missing)
    }

    @Test
    fun `every Dish-owned script under scripts carries the LGPL SPDX header`() {
        val scriptsDir = layout.repoDir.resolve("scripts")
        val files =
            scriptsDir
                .listFiles()
                .orEmpty()
                .filter { file -> file.isFile && (file.extension == "sh" || file.extension == "py") }
                .filterNot { file -> layout.relativePath(file) in SHARED_FLEET_SCRIPTS }
                .sortedBy(layout::relativePath)
        assertTrue("expected to scan Dish-owned scripts", files.size > MIN_SCRIPT_FILES)
        val missing = files.filterNot(::hasHashSpdxHeader).map(layout::relativePath)
        assertEquals("Missing `# SPDX-License-Identifier: LGPL-3.0-or-later` header", emptyList<String>(), missing)
    }

    @Test
    fun `header check matches within the top lines and rejects missing headers`() {
        assertTrue(hasSpdxLine("// SPDX-License-Identifier: LGPL-3.0-or-later\npackage com.example\n", SLASH_SPDX))
        assertTrue(hasSpdxLine("#!/usr/bin/env bash\n# SPDX-License-Identifier: LGPL-3.0-or-later\nset -euo pipefail\n", HASH_SPDX))
        assertFalse(hasSpdxLine("package com.example\nclass NoHeader\n", SLASH_SPDX))
    }

    private fun walkCodeFiles(dir: File): List<File> =
        dir
            .walkTopDown()
            .filter { file -> file.isFile && file.extension in CODE_EXTENSIONS }
            .toList()

    private fun hasSlashSpdxHeader(file: File): Boolean = hasSpdxLine(file.readText(), SLASH_SPDX)

    private fun hasHashSpdxHeader(file: File): Boolean = hasSpdxLine(file.readText(), HASH_SPDX)

    private companion object {
        const val MIN_CODE_FILES = 100
        const val MIN_SCRIPT_FILES = 10
        const val SLASH_SPDX = "// SPDX-License-Identifier: LGPL-3.0-or-later"
        const val HASH_SPDX = "# SPDX-License-Identifier: LGPL-3.0-or-later"
        val CODE_EXTENSIONS = setOf("kt", "cpp", "h")

        // Shared byte-identical fleet scripts; CONTRIBUTING.md forbids modifying them in this repo.
        val SHARED_FLEET_SCRIPTS =
            setOf(
                "scripts/check-action-pins.sh",
                "scripts/security-allowlist.py",
                "scripts/osv-scan.sh",
                "scripts/filter-sarif.py",
            )
    }
}

private fun hasSpdxLine(
    text: String,
    expected: String,
): Boolean =
    text
        .lineSequence()
        .take(HEADER_LINE_LIMIT)
        .any { line -> line.trim() == expected }

private const val HEADER_LINE_LIMIT = 3
