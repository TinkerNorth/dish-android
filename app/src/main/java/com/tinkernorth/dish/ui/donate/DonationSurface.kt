// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.donate

import androidx.appcompat.app.AppCompatActivity
import com.tinkernorth.dish.ui.common.DishNavigator

/**
 * D-63: Support Dish lives strictly LAST inside Settings › About and Support Dish (never as a
 * floating pill or toolbar heart on chrome screens).
 */
internal fun AppCompatActivity.openDonateScreen() {
    DishNavigator(this).toDonate()
}
