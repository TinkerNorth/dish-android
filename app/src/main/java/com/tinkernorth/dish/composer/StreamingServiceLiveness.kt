// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import javax.inject.Inject
import javax.inject.Singleton

// How far the streaming service has come: not running, asked for and on its way, or up.
enum class ServiceLife {
    GONE,
    STARTING,
    LIVE,
    ;

    // A service that has been asked for counts from then on. Android lets a start made while Dish
    // was on screen complete after Dish has left it, and one that fails says so by going back to
    // GONE, so nothing is kept alive on the strength of a service that never came.
    val keepsDishAlive: Boolean get() = this != GONE
}

@Singleton
class StreamingServiceLiveness
    @Inject
    constructor() : AbstractStateSource<ServiceLife>(ServiceLife.GONE) {
        // Said before the service is asked for, so that it can only be followed by the service
        // coming up or the start failing. Asking again for one that is up changes nothing.
        fun markStarting() = setState { life -> if (life == ServiceLife.LIVE) life else ServiceLife.STARTING }

        fun markLive() = setState(ServiceLife.LIVE)

        fun markGone() = setState(ServiceLife.GONE)
    }
