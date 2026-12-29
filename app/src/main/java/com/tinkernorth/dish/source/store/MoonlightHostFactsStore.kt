// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.MoonlightHostFacts
import com.tinkernorth.dish.core.net.moonlight.ServerInfo
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MoonlightHostFactsStore
    @Inject
    constructor() : AbstractStateSource<Map<String, MoonlightHostFacts>>(emptyMap()) {
        fun note(
            hostId: String,
            info: ServerInfo,
            nowMs: Long = System.currentTimeMillis(),
        ) {
            val facts =
                MoonlightHostFacts(
                    hostname = info.hostname,
                    state = info.state,
                    appVersion = info.appVersion,
                    gfeVersion = info.gfeVersion,
                    currentGame = info.currentGame,
                    probedAtMs = nowMs,
                    supportsVirtualDisplay = info.supportsVirtualDisplay,
                    supportsDoubleRefresh = info.supportsDoubleRefresh,
                    supportsAv1 = info.supportsAv1,
                    supportsHevc = info.supportsHevc,
                    supportsAv1Hdr10 = info.supportsAv1Hdr10,
                    supportsHevcHdr10 = info.supportsHevcHdr10,
                    supportsYuv444 = info.supportsYuv444,
                )
            setState { it + (hostId to facts) }
        }

        fun factsFor(hostId: String): MoonlightHostFacts? = state.value[hostId]

        fun forget(hostId: String) {
            setState { it - hostId }
        }
    }
