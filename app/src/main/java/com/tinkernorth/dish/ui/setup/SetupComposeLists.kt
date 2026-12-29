// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.setup

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.kit.DishCapabilityChip
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.foreground
import com.tinkernorth.dish.ui.main.PillTone
import com.tinkernorth.dish.ui.main.compatPillParts
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.flow.StateFlow

@Immutable
internal data class SetupListCardUi(
    val id: String,
    @param:DrawableRes val iconRes: Int? = null,
    val title: String,
    val subtitle: String? = null,
    val subtitleTone: DishTone = DishTone.MUTED,
    val badge: String? = null,
    val badgeTone: DishTone = DishTone.PRIMARY,
    val selected: Boolean = false,
    val showChevron: Boolean = true,
)

@Immutable
internal data class SetupReviewCardUi(
    val key: String,
    @param:DrawableRes val iconRes: Int,
    val kindLabel: String,
    val name: String,
    val sublabel: String,
    val compat: DishProtocolCompat,
    val sends: DishList<ReviewFlow>,
    val gets: DishList<ReviewFlow>,
)

internal fun installSetupCardList(
    composeView: ComposeView,
    itemsFlow: StateFlow<DishList<SetupListCardUi>>,
    themePreferenceStore: ThemePreferenceStore,
    onItemClick: (String) -> Unit,
) {
    composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
    composeView.setContent {
        val items by itemsFlow.collectAsStateWithLifecycle()
        val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
        DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
            SetupCardListContent(items = items, onItemClick = onItemClick)
        }
    }
}

internal fun installSetupReviewCards(
    composeView: ComposeView,
    cardsFlow: StateFlow<DishList<SetupReviewCardUi>>,
    themePreferenceStore: ThemePreferenceStore,
) {
    composeView.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
    composeView.setContent {
        val cards by cardsFlow.collectAsStateWithLifecycle()
        val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
        DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
            SetupReviewCardListContent(cards = cards)
        }
    }
}

@Composable
private fun SetupCardListContent(
    items: DishList<SetupListCardUi>,
    onItemClick: (String) -> Unit,
) {
    if (items.isEmpty()) return
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth().padding(top = DishSpace.s2),
    ) {
        items.forEach { item ->
            SetupChoiceItemCard(item = item, onClick = { onItemClick(item.id) })
        }
    }
}

@Composable
internal fun SetupChoiceItemCard(
    item: SetupListCardUi,
    onClick: () -> Unit,
) {
    val colors = DishTheme.colors
    DishCard(selected = item.selected, onClick = onClick) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (item.iconRes != null) {
                DishIcon(iconRes = item.iconRes, tint = colors.primary, size = DishSize.glyphMd)
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(DishSpace.s1),
                modifier = Modifier.weight(1f),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
                ) {
                    DishText(
                        text = item.title,
                        style = DishType.title,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (item.badge != null) {
                        DishCapabilityChip(label = item.badge, tone = item.badgeTone)
                    }
                }
                if (item.subtitle != null) {
                    DishText(
                        text = item.subtitle,
                        style = DishType.detail,
                        color = item.subtitleTone.foreground(),
                    )
                }
            }
            if (item.showChevron) {
                DishIcon(iconRes = R.drawable.ic_chevron_right, tint = colors.muted, size = DishSize.glyphSm)
            }
        }
    }
}

@Composable
private fun SetupReviewCardListContent(cards: DishList<SetupReviewCardUi>) {
    if (cards.isEmpty()) return
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        cards.forEach { card -> SetupReviewCard(card) }
    }
}

@Composable
private fun SetupReviewCard(card: SetupReviewCardUi) {
    val colors = DishTheme.colors
    DishCard {
        Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3), modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
                modifier = Modifier.fillMaxWidth(),
            ) {
                DishIcon(iconRes = card.iconRes, tint = colors.primary, size = DishSize.glyphMd)
                Column(modifier = Modifier.weight(1f)) {
                    DishEyebrow(text = card.kindLabel, tone = DishTone.MUTED)
                    DishText(text = card.name, style = DishType.title, color = colors.onSurface)
                    if (card.sublabel.isNotBlank()) {
                        DishText(text = card.sublabel, style = DishType.detail, color = colors.muted)
                    }
                }
                CompatBadge(card.compat)
            }
            if (card.sends.isNotEmpty()) {
                SetupFlowRow(
                    iconRes = R.drawable.ic_arrow_upward,
                    label = stringResource(R.string.setup_cfg_review_sends),
                    flows = card.sends,
                )
            }
            if (card.gets.isNotEmpty()) {
                SetupFlowRow(
                    iconRes = R.drawable.ic_arrow_downward,
                    label = stringResource(R.string.setup_cfg_review_gets),
                    flows = card.gets,
                )
            }
        }
    }
}

@Composable
private fun CompatBadge(compat: DishProtocolCompat) {
    val parts = compatPillParts(compat) ?: return
    val tone =
        when (parts.second) {
            PillTone.WARN -> DishTone.WARNING
            PillTone.ON -> DishTone.SUCCESS
            PillTone.OFF -> DishTone.MUTED
            else -> DishTone.PRIMARY
        }
    DishCapabilityChip(label = stringResource(parts.first), tone = tone)
}

@Composable
private fun SetupFlowRow(
    @DrawableRes iconRes: Int,
    label: String,
    flows: DishList<ReviewFlow>,
) {
    val colors = DishTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s1),
        ) {
            DishIcon(iconRes = iconRes, tint = colors.muted, size = DishSize.glyphSm)
            DishEyebrow(text = label, tone = DishTone.MUTED)
        }
        DishWrapRow(horizontalSpacing = DishSpace.s2, verticalSpacing = DishSpace.s2) {
            flows.forEach { flow ->
                DishCapabilityChip(
                    label = stringResource(flow.label),
                    tone = DishTone.MUTED,
                    iconRes = flow.icon,
                )
            }
        }
    }
}
