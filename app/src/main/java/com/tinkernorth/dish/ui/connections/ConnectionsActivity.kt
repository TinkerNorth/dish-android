// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.net.toUri
import com.tinkernorth.dish.ui.common.DishNavigator

/**
 * Legacy manifest trampoline retiring the duplicate standalone Connections activity into the
 * single-Activity [com.tinkernorth.dish.ui.main.MainActivity] Compose shell (D-111, LH-AND-13).
 */
class ConnectionsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pairId = intent.getStringExtra(EXTRA_PAIR_PROMPT_FOR_ID)?.takeIf(String::isNotBlank)
        val route =
            if (pairId != null) {
                "dish://connections/${Uri.encode(pairId)}"
            } else {
                "dish://connections"
            }
        DishNavigator(this).toMainShellDeepLink(route.toUri())
        finish()
    }

    companion object {
        const val EXTRA_PAIR_PROMPT_FOR_ID = "extra_pair_prompt_for_id"
    }
}
