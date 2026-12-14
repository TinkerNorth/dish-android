// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isNotEmpty
import com.tinkernorth.dish.databinding.DiagnosticsCardActionsBinding
import com.tinkernorth.dish.databinding.DiagnosticsCardBinding

private const val TAG_ACTIONS = "dish_diag_actions"

internal data class DiagCardSpec(
    val key: String,
    val title: String,
    val lines: List<String> = emptyList(),
    val isHeader: Boolean = false,
    val hasActions: Boolean = false,
)

internal fun ViewGroup.renderKeyedCards(
    specs: List<DiagCardSpec>,
    emptyText: String? = null,
    bindActions: ((DiagnosticsCardActionsBinding, String) -> Unit)? = null,
) {
    if (specs.isEmpty()) {
        renderLines(emptyList(), emptyText)
        return
    }
    if (matchesCardStructure(specs)) {
        for (i in specs.indices) {
            updateExistingCard(getChildAt(i), specs[i], bindActions)
        }
        return
    }
    removeAllViews()
    specs.forEach { spec -> addView(buildCardView(spec, bindActions)) }
}

private fun ViewGroup.matchesCardStructure(specs: List<DiagCardSpec>): Boolean {
    if (childCount != specs.size) return false
    for (i in specs.indices) {
        if (getChildAt(i).tag != cardTag(specs[i])) return false
    }
    return true
}

private fun ViewGroup.buildCardView(
    spec: DiagCardSpec,
    bindActions: ((DiagnosticsCardActionsBinding, String) -> Unit)?,
): View {
    if (spec.isHeader) {
        return emptyRow(spec.title).apply { tag = cardTag(spec) }
    }
    val card = DiagnosticsCardBinding.inflate(LayoutInflater.from(context), this, false)
    card.root.tag = cardTag(spec)
    card.diagCardTitle.text = spec.title
    spec.lines.forEach { line -> card.diagCardColumn.addTaggedBodyRow(line) }
    if (spec.hasActions && bindActions != null) {
        val actions = DiagnosticsCardActionsBinding.inflate(LayoutInflater.from(context), card.diagCardColumn, false)
        actions.root.tag = TAG_ACTIONS
        bindActions(actions, spec.key)
        card.diagCardColumn.addView(actions.root)
    }
    return card.root
}

private fun updateExistingCard(
    view: View,
    spec: DiagCardSpec,
    bindActions: ((DiagnosticsCardActionsBinding, String) -> Unit)?,
) {
    if (spec.isHeader) {
        (view as? TextView)?.setTextIfChanged(spec.title)
        return
    }
    val card = DiagnosticsCardBinding.bind(view)
    card.diagCardTitle.setTextIfChanged(spec.title)
    val column = card.diagCardColumn
    val lastIsActions = column.isNotEmpty() && column.getChildAt(column.childCount - 1).tag == TAG_ACTIONS
    val lineCount = if (lastIsActions) column.childCount - 1 else column.childCount
    column.syncLinePrefix(lines = spec.lines, existingLineCount = lineCount, hasTrailing = lastIsActions)
    if (spec.hasActions && bindActions != null && lastIsActions) {
        val actions = DiagnosticsCardActionsBinding.bind(column.getChildAt(column.childCount - 1))
        bindActions(actions, spec.key)
    }
}

private fun cardTag(spec: DiagCardSpec): String =
    when {
        spec.isHeader -> "hdr:${spec.key}"
        else -> "card:${spec.key}:${spec.hasActions}"
    }
