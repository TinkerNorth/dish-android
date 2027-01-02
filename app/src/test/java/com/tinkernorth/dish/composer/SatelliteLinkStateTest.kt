// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import android.content.Context
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.DishPlatformPolicy
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.ui.connections.PcActionKind
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.mapSatelliteKnownCard
import com.tinkernorth.dish.ui.main.CardTextSpec
import com.tinkernorth.dish.ui.screens.satelliteDetailUiForPlatform
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exhaustively pins X-11: separates an explicit PC pairing refusal (`NOT_PAIRED` / `BAD_PROOF` /
 * `CLOSE_REASON_UNPAIRED` -> `LinkState.Stale`, stays in `PAIRED`) from holding no shared key
 * (backup restore / unpaired -> `LinkState.Found` when answering, `LinkState.Saved` when offline,
 * stands in `FOUND`, never `Stale`).
 */
class SatelliteLinkStateTest {
    private data class Case(
        val state: SatelliteSessionState?,
        val hasSharedKey: Boolean,
        val refusedByHost: Boolean,
        val isDiscovered: Boolean,
        val expectedLink: LinkState,
        val expectedSection: SatelliteSection,
    )

    @Test
    fun `exhaustive table over session state, key presence, host refusal, and discovery`() {
        val states =
            listOf(
                null,
                SatelliteSessionState.Idle,
                SatelliteSessionState.Linking,
                SatelliteSessionState.Faltering,
                SatelliteSessionState.Live,
            )
        val booleans = listOf(false, true)
        val cases =
            buildList {
                for (state in states) {
                    for (hasKey in booleans) {
                        for (refused in booleans) {
                            for (discovered in booleans) {
                                val expectedLink =
                                    when (state) {
                                        SatelliteSessionState.Live -> LinkState.Connected
                                        SatelliteSessionState.Linking -> LinkState.Connecting
                                        SatelliteSessionState.Faltering -> LinkState.Unstable
                                        SatelliteSessionState.Idle, null ->
                                            when {
                                                hasKey && discovered -> LinkState.Ready
                                                hasKey -> LinkState.Saved
                                                refused -> LinkState.Stale
                                                discovered -> LinkState.Found
                                                else -> LinkState.Saved
                                            }
                                    }
                                val isActiveLink =
                                    state == SatelliteSessionState.Live || state == SatelliteSessionState.Faltering
                                val expectedSection =
                                    if (isActiveLink || hasKey || refused) {
                                        SatelliteSection.PAIRED
                                    } else {
                                        SatelliteSection.FOUND
                                    }
                                add(Case(state, hasKey, refused, discovered, expectedLink, expectedSection))
                            }
                        }
                    }
                }
            }
        assertEquals(40, cases.size)
        for (c in cases) {
            val label = "state=${c.state} hasKey=${c.hasSharedKey} refused=${c.refusedByHost} discovered=${c.isDiscovered}"
            assertEquals(
                "link for $label",
                c.expectedLink,
                satelliteLinkState(c.state, c.hasSharedKey, c.refusedByHost, c.isDiscovered),
            )
            assertEquals(
                "section for $label",
                c.expectedSection,
                satelliteSectionFor(c.state, c.hasSharedKey, c.refusedByHost),
            )
        }
    }

    @Test
    fun `backup-restored PC without key shows Found or Offline Not paired yet with Pair action`() {
        val discoveredSummary =
            ConnectionSummary(
                id = "satellite:mid:restored",
                kind = ConnectionKind.SATELLITE,
                label = "Gaming PC",
                detail = "10.0.0.5:9876",
                live = satelliteLinkState(null, hasSharedKey = false, refusedByHost = false, isDiscovered = true),
                boundSlotIds = emptyList(),
                holdsPairing = satelliteHoldsPairing(null, hasSharedKey = false, refusedByHost = false),
            )
        val discoveredCard = mapSatelliteKnownCard(SatelliteRow.Known(discoveredSummary))
        assertEquals(R.string.pc_status_found, discoveredCard.status.stateRes)
        assertEquals(CardTextSpec.Text(R.string.pc_session_not_paired), discoveredCard.session.text)
        assertEquals(PcActionKind.PAIR, discoveredCard.action?.kind)

        val offlineSummary =
            ConnectionSummary(
                id = "satellite:mid:restored",
                kind = ConnectionKind.SATELLITE,
                label = "Gaming PC",
                detail = "10.0.0.5:9876",
                live = satelliteLinkState(null, hasSharedKey = false, refusedByHost = false, isDiscovered = false),
                boundSlotIds = emptyList(),
                holdsPairing = satelliteHoldsPairing(null, hasSharedKey = false, refusedByHost = false),
            )
        val offlineCard = mapSatelliteKnownCard(SatelliteRow.Known(offlineSummary))
        assertEquals(R.string.pc_status_offline, offlineCard.status.stateRes)
        assertEquals(CardTextSpec.Text(R.string.pc_session_not_paired), offlineCard.session.text)
        assertEquals(PcActionKind.PAIR, offlineCard.action?.kind)
    }

    @Test
    fun `explicitly refused PC stays in Paired with Needs pairing and Pair again`() {
        val refusedSummary =
            ConnectionSummary(
                id = "satellite:mid:refused",
                kind = ConnectionKind.SATELLITE,
                label = "Gaming PC",
                detail = "10.0.0.5:9876",
                live = satelliteLinkState(SatelliteSessionState.Idle, hasSharedKey = false, refusedByHost = true, isDiscovered = true),
                boundSlotIds = emptyList(),
                holdsPairing = satelliteHoldsPairing(SatelliteSessionState.Idle, hasSharedKey = false, refusedByHost = true),
            )
        assertEquals(true, refusedSummary.holdsPairing)
        val refusedCard = mapSatelliteKnownCard(SatelliteRow.Known(refusedSummary))
        assertEquals(R.string.pc_status_needs_pairing, refusedCard.status.stateRes)
        assertEquals(CardTextSpec.Text(R.string.pc_session_needs_pairing), refusedCard.session.text)
        assertEquals(PcActionKind.PAIR_AGAIN, refusedCard.action?.kind)
    }

    @Test
    fun `unpaired backup-restored PC cannot pin a shortcut, bind controllers, or edit address until paired`() {
        val context =
            mockk<Context>(relaxed = true) {
                every { getString(any()) } returns "label"
                every { getString(any(), *anyVararg()) } returns "label"
            }
        val unpairedSummary =
            ConnectionSummary(
                id = "satellite:mid:restored",
                kind = ConnectionKind.SATELLITE,
                label = "Gaming PC",
                detail = "10.0.0.5:9876",
                live = LinkState.Saved,
                boundSlotIds = emptyList(),
                holdsPairing = false,
            )
        val unpairedDetail =
            satelliteDetailUiForPlatform(
                context = context,
                row = SatelliteRow.Known(unpairedSummary),
                padNames = emptyMap(),
                fingerprint = null,
                canPinShortcut = true,
                policy = DishPlatformPolicy.Phone,
            )
        assertFalse(unpairedDetail.canPinShortcut)
        assertFalse(unpairedDetail.canBindController)
        assertFalse(unpairedDetail.canEditAddress)

        val pairedDetail =
            satelliteDetailUiForPlatform(
                context = context,
                row = SatelliteRow.Known(unpairedSummary.copy(live = LinkState.Ready, holdsPairing = true)),
                padNames = emptyMap(),
                fingerprint = null,
                canPinShortcut = true,
                policy = DishPlatformPolicy.Phone,
            )
        assertTrue(pairedDetail.canPinShortcut)
        assertTrue(pairedDetail.canBindController)
        assertTrue(pairedDetail.canEditAddress)
    }
}
