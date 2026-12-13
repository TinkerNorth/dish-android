// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import org.junit.Assert.assertEquals
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Android lays a notice of its own over the first app that hides the navigation bar, a window the
 * app cannot cover and that takes the touches meant for it, until someone confirms it; an emulator
 * CI starts never has. Each test runs as someone who has confirmed it, and the device's own setting
 * is put back after the test, whatever it was.
 */
class FullScreenNoticeConfirmed : TestRule {
    override fun apply(
        base: Statement,
        description: Description,
    ): Statement = ConfirmedNoticeStatement(base)

    private inner class ConfirmedNoticeStatement(
        private val base: Statement,
    ) : Statement() {
        override fun evaluate() {
            val setting = shell("settings get secure $FULL_SCREEN_NOTICE")
            confirm()
            try {
                base.evaluate()
            } finally {
                putBack(setting)
            }
        }
    }

    private fun confirm() {
        val answer = shell("settings put secure $FULL_SCREEN_NOTICE confirmed")
        assertEquals("the setting should be taken without a word", "", answer)
    }

    private fun putBack(setting: String) {
        val wasNeverWritten = setting == NEVER_WRITTEN || setting.isBlank()
        val command = if (wasNeverWritten) "delete secure $FULL_SCREEN_NOTICE" else "put secure $FULL_SCREEN_NOTICE $setting"
        shell("settings $command")
    }

    private companion object {
        const val FULL_SCREEN_NOTICE = "immersive_mode_confirmations"

        // What `settings get` prints for a setting that was never written.
        const val NEVER_WRITTEN = "null"
    }
}
