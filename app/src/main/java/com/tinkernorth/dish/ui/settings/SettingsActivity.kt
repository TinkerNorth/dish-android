// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.settings

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import com.tinkernorth.dish.ui.common.DishNavigator

/**
 * Legacy manifest trampoline retiring the duplicate standalone Settings activity into the
 * single-Activity [com.tinkernorth.dish.ui.main.MainActivity] Compose shell (D-111, LH-AND-13).
 */
class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DishNavigator(this).toMainShellDeepLink(SETTINGS_DEEP_LINK.toUri())
        finish()
    }

    private companion object {
        const val SETTINGS_DEEP_LINK = "dish://settings"
    }
}
