// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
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
        device.waitForIdle()
        scrollFirstScrollable()
        visitTabAndScroll("Controllers")
        visitTabAndScroll("Connections")
        visitTabAndScroll("Settings")
        device.findObject(By.text("Home"))?.click()
        device.waitForIdle()
    }

    private fun MacrobenchmarkScope.visitTabAndScroll(label: String) {
        val tab = device.findObject(By.text(label)) ?: return
        tab.click()
        device.waitForIdle()
        scrollFirstScrollable()
    }

    private fun MacrobenchmarkScope.scrollFirstScrollable() {
        val scrollable = device.findObject(By.scrollable(true)) ?: return
        scrollable.scroll(Direction.DOWN, 1.0f)
        device.waitForIdle()
        scrollable.scroll(Direction.UP, 1.0f)
        device.waitForIdle()
    }
}
