// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import com.tinkernorth.dish.ui.common.DishNavigator

/**
 * Legacy manifest trampoline retiring the duplicate standalone ConfigureBindings activity into the
 * single-Activity [MainActivity] Compose shell (D-111, LH-AND-13).
 */
class ConfigureBindingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val slotId = intent.getStringExtra(EXTRA_SLOT_ID)?.takeIf(String::isNotBlank)
        val route =
            if (slotId != null) {
                "dish://bindings/${Uri.encode(slotId)}"
            } else {
                "dish://controllers"
            }
        DishNavigator(this).toMainShellDeepLink(route.toUri())
        finish()
    }

    companion object {
        const val EXTRA_SLOT_ID = "extra_slot_id"
        const val EXTRA_PRESELECTED_HOST_ID = "extra_preselected_host_id"
    }
}
