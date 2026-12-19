// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.tinkernorth.dish.databinding.DiagnosticsCardActionsBinding
import com.tinkernorth.dish.databinding.DiagnosticsCardBinding

private const val TAG_ACTIONS = "dish_diag_actions"

private sealed interface DiagHolder {
    val cardTag: String
    var lastSpec: DiagCardSpec
}

private class HeaderHolder(
    override val cardTag: String,
    val textView: TextView,
    override var lastSpec: DiagCardSpec,
) : DiagHolder

private class CardHolder(
    override val cardTag: String,
    val binding: DiagnosticsCardBinding,
    val actionsBinding: DiagnosticsCardActionsBinding?,
    override var lastSpec: DiagCardSpec,
) : DiagHolder

internal data class DiagCardSpec(
    val key: String,
    val title: String,
    val lines: List<String> = emptyList(),
    val isHeader: Boolean = false,
    val hasActions: Boolean = false,
    val actionSignature: String = "",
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
    reconcileKeyedCards(specs, bindActions)
}

private fun ViewGroup.reconcileKeyedCards(
    specs: List<DiagCardSpec>,
    bindActions: ((DiagnosticsCardActionsBinding, String) -> Unit)?,
) {
    val wantedTags = specs.mapTo(HashSet(specs.size), ::cardTag)
    val existingByTag = HashMap<String, View>(childCount)
    for (i in childCount - 1 downTo 0) {
        val child = getChildAt(i)
        val tag = cardTagOf(child)
        if (tag != null && tag in wantedTags && tag !in existingByTag) {
            existingByTag[tag] = child
        } else {
            removeViewAt(i)
        }
    }
    for (i in specs.indices) {
        val spec = specs[i]
        val existing = existingByTag.remove(cardTag(spec))
        if (existing != null) {
            val currentIndex = indexOfChild(existing)
            if (currentIndex != i) {
                removeViewAt(currentIndex)
                addView(existing, i)
            }
            updateExistingCard(existing, spec, bindActions)
        } else {
            addView(buildCardView(spec, bindActions), i)
        }
    }
}

private fun ViewGroup.matchesCardStructure(specs: List<DiagCardSpec>): Boolean {
    if (childCount != specs.size) return false
    for (i in specs.indices) {
        if (cardTagOf(getChildAt(i)) != cardTag(specs[i])) return false
    }
    return true
}

private fun cardTagOf(view: View): String? = (view.tag as? DiagHolder)?.cardTag

private fun ViewGroup.buildCardView(
    spec: DiagCardSpec,
    bindActions: ((DiagnosticsCardActionsBinding, String) -> Unit)?,
): View {
    val tag = cardTag(spec)
    if (spec.isHeader) {
        val header = emptyRow(spec.title)
        header.tag = HeaderHolder(cardTag = tag, textView = header, lastSpec = spec)
        return header
    }
    val card = DiagnosticsCardBinding.inflate(LayoutInflater.from(context), this, false)
    card.diagCardTitle.text = spec.title
    spec.lines.forEach { line -> card.diagCardColumn.addTaggedBodyRow(line) }
    val actions =
        if (spec.hasActions && bindActions != null) {
            DiagnosticsCardActionsBinding.inflate(LayoutInflater.from(context), card.diagCardColumn, false).also { bound ->
                bound.root.tag = TAG_ACTIONS
                bindActions(bound, spec.key)
                card.diagCardColumn.addView(bound.root)
            }
        } else {
            null
        }
    card.root.tag = CardHolder(cardTag = tag, binding = card, actionsBinding = actions, lastSpec = spec)
    return card.root
}

private fun updateExistingCard(
    view: View,
    spec: DiagCardSpec,
    bindActions: ((DiagnosticsCardActionsBinding, String) -> Unit)?,
) {
    val holder = view.tag as? DiagHolder ?: return
    val previous = holder.lastSpec
    if (previous == spec) return
    when (holder) {
        is HeaderHolder -> holder.textView.setTextIfChanged(spec.title)
        is CardHolder -> updateCardHolder(holder, previous, spec, bindActions)
    }
    holder.lastSpec = spec
}

private fun updateCardHolder(
    holder: CardHolder,
    previous: DiagCardSpec,
    spec: DiagCardSpec,
    bindActions: ((DiagnosticsCardActionsBinding, String) -> Unit)?,
) {
    if (previous.title != spec.title) {
        holder.binding.diagCardTitle.setTextIfChanged(spec.title)
    }
    if (previous.lines != spec.lines) {
        val column = holder.binding.diagCardColumn
        val hasTrailing = holder.actionsBinding != null
        val lineCount = if (hasTrailing) column.childCount - 1 else column.childCount
        column.syncLinePrefix(lines = spec.lines, existingLineCount = lineCount, hasTrailing = hasTrailing)
    }
    val actions = holder.actionsBinding ?: return
    val actionsChanged = previous.title != spec.title || previous.actionSignature != spec.actionSignature
    if (spec.hasActions && bindActions != null && actionsChanged) {
        bindActions(actions, spec.key)
    }
}

private fun cardTag(spec: DiagCardSpec): String =
    when {
        spec.isHeader -> "hdr:${spec.key}"
        else -> "card:${spec.key}:${spec.hasActions}"
    }
