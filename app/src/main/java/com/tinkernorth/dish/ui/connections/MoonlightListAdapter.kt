// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.databinding.RowConnectionBinding

interface MoonlightRowListener {
    fun onPairKnown(summary: ConnectionSummary)

    fun onPairDiscovered(host: MoonlightHost)

    fun onOpenMouse(row: MoonlightRow.Known)

    fun onCancel(id: String)

    fun onOpenMenu(row: MoonlightRow.Known)
}

class MoonlightListAdapter(
    private val listener: MoonlightRowListener,
) : ListAdapter<MoonlightRow, RecyclerView.ViewHolder>(MoonlightRowDiff()) {
    override fun getItemViewType(position: Int): Int = if (getItem(position) is MoonlightRow.Empty) TYPE_EMPTY else TYPE_ROW

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_EMPTY) {
            EmptyVH(inflater.inflate(R.layout.item_connection_empty, parent, false))
        } else {
            RowVH(RowConnectionBinding.inflate(inflater, parent, false), listener)
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
    ) {
        when (val row = getItem(position)) {
            is MoonlightRow.Empty -> (holder as EmptyVH).bind(row.message)
            else -> (holder as RowVH).bind(row)
        }
    }

    class EmptyVH(
        view: View,
    ) : RecyclerView.ViewHolder(view) {
        fun bind(message: String) {
            (itemView as TextView).text = message
        }
    }

    class RowVH(
        private val b: RowConnectionBinding,
        private val listener: MoonlightRowListener,
    ) : RecyclerView.ViewHolder(b.root) {
        fun bind(row: MoonlightRow) {
            when (row) {
                is MoonlightRow.Known ->
                    b.bindPcCard(
                        model = mapMoonlightKnownCard(row),
                        onAction = { action -> dispatchKnownAction(row, action) },
                        onCardClick = { listener.onOpenMenu(row) },
                    )

                is MoonlightRow.Discovered ->
                    b.bindPcCard(
                        model = mapMoonlightDiscoveredCard(row.host),
                        onAction = { listener.onPairDiscovered(row.host) },
                    )

                is MoonlightRow.Empty -> Unit
            }
        }

        private fun dispatchKnownAction(
            row: MoonlightRow.Known,
            action: PcActionKind,
        ) {
            when (action) {
                PcActionKind.PAIR, PcActionKind.PAIR_AGAIN, PcActionKind.CONNECT, PcActionKind.RECONNECT ->
                    listener.onPairKnown(row.summary)
                PcActionKind.CANCEL -> listener.onCancel(row.summary.id)
                PcActionKind.OPEN_MOUSE -> listener.onOpenMouse(row)
                PcActionKind.HOW_TO_UPDATE, PcActionKind.UPDATE_DISH -> Unit
            }
        }
    }

    companion object {
        private const val TYPE_ROW = 0
        private const val TYPE_EMPTY = 1
    }
}

private class MoonlightRowDiff : DiffUtil.ItemCallback<MoonlightRow>() {
    override fun areItemsTheSame(
        o: MoonlightRow,
        n: MoonlightRow,
    ): Boolean =
        when {
            o is MoonlightRow.Known && n is MoonlightRow.Known -> o.summary.id == n.summary.id
            o is MoonlightRow.Discovered && n is MoonlightRow.Discovered -> o.host.id == n.host.id
            o is MoonlightRow.Empty && n is MoonlightRow.Empty -> true
            else -> false
        }

    override fun areContentsTheSame(
        o: MoonlightRow,
        n: MoonlightRow,
    ): Boolean = o == n
}
