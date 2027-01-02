// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.diagnostics

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.tinkernorth.dish.databinding.DiagnosticsCardActionsBinding
import com.tinkernorth.dish.databinding.DiagnosticsCardBinding

private const val ROW_KEY_TITLE = "title"
private const val ROW_KEY_ACTIONS = "actions"
private const val TAG_ACTIONS = "dish_diag_actions"

internal sealed interface DiagCardRow {
    val key: String

    data class Title(
        val text: String,
    ) : DiagCardRow {
        override val key: String = ROW_KEY_TITLE
    }

    data class Body(
        val index: Int,
        val text: String,
    ) : DiagCardRow {
        override val key: String = "body:$index"
    }

    data class Actions(
        val cardKey: String,
        val title: String,
        val signature: String,
    ) : DiagCardRow {
        override val key: String = ROW_KEY_ACTIONS
    }
}

internal data class DiagCardSpec(
    val key: String,
    val title: String,
    val lines: List<String> = emptyList(),
    val isHeader: Boolean = false,
    val hasActions: Boolean = false,
    val actionSignature: String = "",
)

// Pure model of every row inside a diagnostics card, title included, so the binder applies a keyed
// list directly and never derives row slots by counting ViewGroup children.
internal fun diagCardRowsFor(
    spec: DiagCardSpec,
    hasActionBinder: Boolean = spec.hasActions,
): List<DiagCardRow> {
    if (spec.isHeader) return listOf(DiagCardRow.Title(spec.title))
    val includeActions = spec.hasActions && hasActionBinder
    return buildList(spec.lines.size + if (includeActions) 2 else 1) {
        add(DiagCardRow.Title(spec.title))
        spec.lines.forEachIndexed { index, text -> add(DiagCardRow.Body(index = index, text = text)) }
        if (includeActions) {
            add(DiagCardRow.Actions(cardKey = spec.key, title = spec.title, signature = spec.actionSignature))
        }
    }
}

private data class BoundCardRow(
    val row: DiagCardRow,
    val view: View,
    val actionsBinding: DiagnosticsCardActionsBinding? = null,
)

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
    val boundRows: MutableList<BoundCardRow>,
    override var lastSpec: DiagCardSpec,
) : DiagHolder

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
        val tag = (child.tag as? DiagHolder)?.cardTag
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
        if ((getChildAt(i).tag as? DiagHolder)?.cardTag != cardTag(specs[i])) return false
    }
    return true
}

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
    val initialTitle = BoundCardRow(row = DiagCardRow.Title(text = ""), view = card.diagCardTitle)
    val holder =
        CardHolder(
            cardTag = tag,
            binding = card,
            boundRows = mutableListOf(initialTitle),
            lastSpec = spec,
        )
    applyCardRows(holder, diagCardRowsFor(spec, hasActionBinder = bindActions != null), bindActions)
    card.root.tag = holder
    return card.root
}

private fun updateExistingCard(
    view: View,
    spec: DiagCardSpec,
    bindActions: ((DiagnosticsCardActionsBinding, String) -> Unit)?,
) {
    val holder = view.tag as? DiagHolder ?: return
    if (holder.lastSpec == spec) return
    when (holder) {
        is HeaderHolder -> holder.textView.setTextIfChanged(spec.title)
        is CardHolder -> applyCardRows(holder, diagCardRowsFor(spec, hasActionBinder = bindActions != null), bindActions)
    }
    holder.lastSpec = spec
}

private fun applyCardRows(
    holder: CardHolder,
    targetRows: List<DiagCardRow>,
    bindActions: ((DiagnosticsCardActionsBinding, String) -> Unit)?,
) {
    val column = holder.binding.diagCardColumn
    val targetKeys = targetRows.mapTo(HashSet(targetRows.size), DiagCardRow::key)
    val iterator = holder.boundRows.iterator()
    while (iterator.hasNext()) {
        val entry = iterator.next()
        if (entry.row.key !in targetKeys) {
            column.removeView(entry.view)
            iterator.remove()
        }
    }
    val existingByKey = holder.boundRows.associateBy { it.row.key }
    targetRows.forEachIndexed { index, targetRow ->
        val existing = existingByKey[targetRow.key]
        if (existing != null) {
            if (existing.row != targetRow) {
                updateBoundRow(existing, targetRow, bindActions)
            }
            val updated = existing.copy(row = targetRow)
            val currentPos = holder.boundRows.indexOfFirst { it.row.key == targetRow.key }
            if (currentPos != index) {
                column.removeView(existing.view)
                column.addView(existing.view, index)
                holder.boundRows.removeAt(currentPos)
                holder.boundRows.add(index, updated)
            } else {
                holder.boundRows[index] = updated
            }
        } else {
            val created = inflateCardRow(column, holder.binding.diagCardTitle, targetRow, bindActions)
            column.addView(created.view, index)
            holder.boundRows.add(index, created)
        }
    }
}

private fun updateBoundRow(
    existing: BoundCardRow,
    targetRow: DiagCardRow,
    bindActions: ((DiagnosticsCardActionsBinding, String) -> Unit)?,
) {
    when (targetRow) {
        is DiagCardRow.Title -> (existing.view as? TextView)?.setTextIfChanged(targetRow.text)
        is DiagCardRow.Body -> (existing.view as? TextView)?.setTextIfChanged(targetRow.text)
        is DiagCardRow.Actions ->
            if (bindActions != null) {
                existing.actionsBinding?.let { bindActions(it, targetRow.cardKey) }
            }
    }
}

private fun inflateCardRow(
    column: ViewGroup,
    titleView: TextView,
    row: DiagCardRow,
    bindActions: ((DiagnosticsCardActionsBinding, String) -> Unit)?,
): BoundCardRow =
    when (row) {
        is DiagCardRow.Title -> {
            titleView.setTextIfChanged(row.text)
            BoundCardRow(row = row, view = titleView)
        }
        is DiagCardRow.Body -> BoundCardRow(row = row, view = column.bodyRow(row.text))
        is DiagCardRow.Actions -> {
            val actions = DiagnosticsCardActionsBinding.inflate(LayoutInflater.from(column.context), column, false)
            actions.root.tag = TAG_ACTIONS
            bindActions?.invoke(actions, row.cardKey)
            BoundCardRow(row = row, view = actions.root, actionsBinding = actions)
        }
    }

private fun cardTag(spec: DiagCardSpec): String =
    when {
        spec.isHeader -> "hdr:${spec.key}"
        else -> "card:${spec.key}:${spec.hasActions}"
    }
