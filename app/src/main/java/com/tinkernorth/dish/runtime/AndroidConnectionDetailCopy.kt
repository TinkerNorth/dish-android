// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.runtime

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionDetailCopy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Android-resources implementation of [ConnectionDetailCopy]. */
@Singleton
class AndroidConnectionDetailCopy
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) : ConnectionDetailCopy {
        override fun btRowDetail(
            profileName: String,
            mac: String,
        ): String = context.getString(R.string.bt_row_detail, profileName, mac)

        override fun btTransientReadyToPair(): String = context.getString(R.string.bt_transient_ready_to_pair)

        override fun btTransientAcquiring(): String = context.getString(R.string.bt_transient_acquiring)

        override fun btTransientIdle(): String = context.getString(R.string.bt_transient_idle)

        override fun defaultBluetoothGamepadLabel(): String = context.getString(R.string.default_bluetooth_gamepad_label)

        override fun discoveredRowDetail(
            ip: String,
            udpPort: Int,
        ): String = context.getString(R.string.discovered_row_detail, ip, udpPort)

        override fun moonlightRowDetail(endpoint: String): String = context.getString(R.string.moonlight_row_detail, endpoint)
    }
