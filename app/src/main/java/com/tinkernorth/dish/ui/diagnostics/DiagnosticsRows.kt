// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.diagnostics

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isNotEmpty
import com.tinkernorth.dish.databinding.DiagnosticsBodyRowBinding
import com.tinkernorth.dish.databinding.DiagnosticsEmptyRowBinding

private const val TAG_EMPTY = "dish_diag_empty"
private const val TAG_BODY = "dish_diag_body"

internal fun ViewGroup.bodyRow(text: String): View =
    DiagnosticsBodyRowBinding.inflate(LayoutInflater.from(context), this, false).root.apply { this.text = text }

internal fun ViewGroup.emptyRow(text: String): TextView =
    DiagnosticsEmptyRowBinding.inflate(LayoutInflater.from(context), this, false).root.apply { this.text = text }

internal fun ViewGroup.addTaggedBodyRow(text: String) {
    addView(bodyRow(text).apply { tag = TAG_BODY })
}

internal fun ViewGroup.renderLines(
    lines: List<String>,
    emptyText: String? = null,
) {
    if (lines.isEmpty()) {
        renderEmptyState(emptyText)
        return
    }
    removeNonBodyChildren(childCount)
    syncLinePrefix(lines = lines, existingLineCount = childCount, hasTrailing = false)
}

internal fun ViewGroup.renderLinesWithSparkline(
    lines: List<String>,
    hasSparkline: Boolean,
    createSparkline: (ViewGroup) -> View,
    updateSparkline: (View) -> Unit,
) {
    val existingSpark = if (isNotEmpty() && getChildAt(childCount - 1) is SparklineView) getChildAt(childCount - 1) else null
    val lineChildCount = if (existingSpark != null) childCount - 1 else childCount
    removeNonBodyChildren(lineChildCount)
    val remainingLines = if (existingSpark != null) childCount - 1 else childCount
    syncLinePrefix(lines = lines, existingLineCount = remainingLines, hasTrailing = existingSpark != null)
    if (hasSparkline) {
        val spark = existingSpark ?: createSparkline(this).also { addView(it) }
        updateSparkline(spark)
    } else if (existingSpark != null) {
        removeView(existingSpark)
    }
}

private fun ViewGroup.removeNonBodyChildren(count: Int) {
    for (i in count - 1 downTo 0) {
        if (getChildAt(i).tag != TAG_BODY) removeViewAt(i)
    }
}

internal fun ViewGroup.syncLinePrefix(
    lines: List<String>,
    existingLineCount: Int,
    hasTrailing: Boolean,
) {
    if (existingLineCount > lines.size) {
        removeViews(lines.size, existingLineCount - lines.size)
    }
    for (i in lines.indices) {
        if (i < existingLineCount) {
            (getChildAt(i) as? TextView)?.setTextIfChanged(lines[i])
        } else {
            val row = bodyRow(lines[i]).apply { tag = TAG_BODY }
            if (hasTrailing) addView(row, childCount - 1) else addView(row)
        }
    }
}

internal fun TextView.setTextIfChanged(value: String) {
    if (text.toString() != value) text = value
}

private fun ViewGroup.renderEmptyState(emptyText: String?) {
    if (emptyText == null) {
        if (isNotEmpty()) removeViews(0, childCount)
        return
    }
    if (childCount == 1 && getChildAt(0).tag == TAG_EMPTY) {
        (getChildAt(0) as? TextView)?.setTextIfChanged(emptyText)
        return
    }
    if (isNotEmpty()) removeViews(0, childCount)
    addView(emptyRow(emptyText).apply { tag = TAG_EMPTY })
}
