// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() =
        rule.collect(
            packageName = "com.tinkernorth.dish",
            includeInStartupProfile = true,
        ) { runStartupProfile() }

    private fun MacrobenchmarkScope.runStartupProfile() {
        pressHome()
        startActivityAndWait()
    }
}
