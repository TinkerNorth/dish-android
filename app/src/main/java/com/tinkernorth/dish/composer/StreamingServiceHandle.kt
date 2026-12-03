// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import javax.inject.Inject
import javax.inject.Singleton

// The streaming service while it runs, for what must reach it at once and must never start it: Stop
// and a swipe of its notification. Set and cleared by the service itself. Main thread only.
@Singleton
class StreamingServiceHandle
    @Inject
    constructor() {
        private var running: StreamingService? = null

        internal fun attach(service: StreamingService) {
            running = service
        }

        internal fun detach(service: StreamingService) {
            if (running === service) running = null
        }

        fun quiet() {
            running?.quiet()
        }

        fun letGo() {
            running?.letGo()
        }

        fun noteDismissal() {
            running?.noteDismissal()
        }
    }
