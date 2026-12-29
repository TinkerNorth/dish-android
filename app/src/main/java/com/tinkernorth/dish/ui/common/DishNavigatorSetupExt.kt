// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.os.Bundle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.setup.EXTRA_CONNECTION_ID
import com.tinkernorth.dish.ui.setup.EXTRA_INPUT_TYPE
import com.tinkernorth.dish.ui.setup.EXTRA_SLOT_ID

fun DishNavigator.toSetupUsb() {
    go(R.id.setupUsbActivity, propagatedSetupArgs())
}

fun DishNavigator.toSetupBluetoothController() {
    go(R.id.setupBluetoothControllerActivity, propagatedSetupArgs())
}

fun DishNavigator.toSetupConnection(
    inputType: String,
    slotId: String,
) {
    go(
        R.id.setupConnectionActivity,
        propagatedSetupArgs(
            Bundle().apply {
                putString(EXTRA_INPUT_TYPE, inputType)
                putString(EXTRA_SLOT_ID, slotId)
            },
        ),
    )
}

fun DishNavigator.toSetupBluetoothHost(
    inputType: String,
    slotId: String,
) {
    go(
        R.id.setupBluetoothHostActivity,
        propagatedSetupArgs(
            Bundle().apply {
                putString(EXTRA_INPUT_TYPE, inputType)
                putString(EXTRA_SLOT_ID, slotId)
            },
        ),
    )
}

fun DishNavigator.toSetupConfigure(
    slotId: String,
    connectionId: String,
) {
    go(
        R.id.setupConfigureActivity,
        propagatedSetupArgs(
            Bundle().apply {
                putString(EXTRA_SLOT_ID, slotId)
                putString(EXTRA_CONNECTION_ID, connectionId)
            },
        ),
    )
}

fun DishNavigator.rewindSetupToStart() {
    reset(StackReset.SETUP_TO_START)
}
