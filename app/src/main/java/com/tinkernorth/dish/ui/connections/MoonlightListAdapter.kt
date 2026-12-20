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
    override fun getItemViewType(position: Int): Int =
        when (checkNotNull(getItem(position))) {
            is MoonlightRow.Empty -> TYPE_EMPTY
            is MoonlightRow.Known, is MoonlightRow.Discovered -> TYPE_ROW
        }

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == TYPE_EMPTY) {
            EmptyVH(inflater.inflate(R.layout.item_connection_empty, parent, false))
        } else {
            RowVH(inflatePcCardViews(parent), listener)
        }
    }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
    ) {
        when (val row = checkNotNull(getItem(position))) {
            is MoonlightRow.Empty -> (holder as EmptyVH).bind(row.message)
            is MoonlightRow.Known -> (holder as RowVH).bindKnown(row)
            is MoonlightRow.Discovered -> (holder as RowVH).bindDiscovered(row)
        }
    }

    class EmptyVH(
        view: View,
    ) : RecyclerView.ViewHolder(view) {
        fun bind(message: String) {
            (itemView as TextView).text = message
        }
    }

    internal class RowVH(
        private val views: PcCardViews,
        private val listener: MoonlightRowListener,
    ) : RecyclerView.ViewHolder(views.root),
        PcCardListener {
        private var currentRow: MoonlightRow? = null

        fun bindKnown(row: MoonlightRow.Known) {
            currentRow = row
            views.bindPcCard(
                model = mapMoonlightKnownCard(row),
                listener = this,
                cardClickable = true,
            )
        }

        fun bindDiscovered(row: MoonlightRow.Discovered) {
            currentRow = row
            views.bindPcCard(
                model = mapMoonlightDiscoveredCard(row.host),
                listener = this,
            )
        }

        override fun onAction(kind: PcActionKind) {
            when (val row = currentRow) {
                is MoonlightRow.Known -> dispatchKnownAction(row, kind)
                is MoonlightRow.Discovered -> listener.onPairDiscovered(row.host)
                is MoonlightRow.Empty, null -> Unit
            }
        }

        override fun onCardClick() {
            val row = currentRow as? MoonlightRow.Known ?: return
            listener.onOpenMenu(row)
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
