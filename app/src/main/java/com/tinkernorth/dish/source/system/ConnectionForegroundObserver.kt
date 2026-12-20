// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.system

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.composer.ConnectionCoordinator
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ConnectionForegroundObserver
    @Inject
    constructor(
        private val hub: ConnectionCoordinator,
    ) : DefaultLifecycleObserver {
        @Volatile private var suppressedForFixture = false

        val isSuppressedForFixture: Boolean get() = suppressedForFixture

        /** Prevents automatic LAN and Bluetooth reconnects while a benchmark fixture is active. */
        fun suppressAutoReconnectForFixture() {
            suppressedForFixture = true
        }

        override fun onStart(owner: LifecycleOwner) {
            if (suppressedForFixture) return
            hub.autoReconnectAll()
        }
    }
