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
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor

interface SatelliteRowListener {
    fun onConnect(row: SatelliteRow)

    fun onCancel(id: String)

    fun onRepair(id: String)

    fun onOpenMouse(row: SatelliteRow.Known)

    fun onHowToUpdate(row: SatelliteRow.Known)

    fun onUpdateDish(row: SatelliteRow.Known)

    fun onOpenMenu(row: SatelliteRow.Known)
}

class SatelliteListAdapter(
    private val listener: SatelliteRowListener,
) : ListAdapter<SatelliteRow, RecyclerView.ViewHolder>(SatelliteRowDiff()) {
    override fun getItemViewType(position: Int): Int =
        when (checkNotNull(getItem(position))) {
            is SatelliteRow.Empty -> TYPE_EMPTY
            is SatelliteRow.Known, is SatelliteRow.Discovered -> TYPE_ROW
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
            is SatelliteRow.Empty -> (holder as EmptyVH).bind(row.message)
            is SatelliteRow.Known -> (holder as RowVH).bindKnown(row)
            is SatelliteRow.Discovered -> (holder as RowVH).bindDiscovered(row)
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
        private val listener: SatelliteRowListener,
    ) : RecyclerView.ViewHolder(views.root),
        PcCardListener {
        private var currentRow: SatelliteRow? = null

        fun bindKnown(row: SatelliteRow.Known) {
            currentRow = row
            views.bindPcCard(
                model = mapSatelliteKnownCard(row),
                listener = this,
                cardClickable = true,
            )
        }

        fun bindDiscovered(row: SatelliteRow.Discovered) {
            currentRow = row
            views.bindPcCard(
                model = mapSatelliteDiscoveredCard(row.server),
                listener = this,
            )
        }

        override fun onAction(kind: PcActionKind) {
            when (val row = currentRow) {
                is SatelliteRow.Known -> dispatchKnownAction(row, kind)
                is SatelliteRow.Discovered -> listener.onConnect(row)
                is SatelliteRow.Empty, null -> Unit
            }
        }

        override fun onCardClick() {
            val row = currentRow as? SatelliteRow.Known ?: return
            listener.onOpenMenu(row)
        }

        private fun dispatchKnownAction(
            row: SatelliteRow.Known,
            action: PcActionKind,
        ) {
            when (action) {
                PcActionKind.PAIR, PcActionKind.CONNECT, PcActionKind.RECONNECT -> listener.onConnect(row)
                PcActionKind.CANCEL -> listener.onCancel(row.summary.id)
                PcActionKind.PAIR_AGAIN -> listener.onRepair(row.summary.id)
                PcActionKind.HOW_TO_UPDATE -> listener.onHowToUpdate(row)
                PcActionKind.UPDATE_DISH -> listener.onUpdateDish(row)
                PcActionKind.OPEN_MOUSE -> listener.onOpenMouse(row)
            }
        }
    }

    companion object {
        private const val TYPE_ROW = 0
        private const val TYPE_EMPTY = 1
    }
}

private class SatelliteRowDiff : DiffUtil.ItemCallback<SatelliteRow>() {
    override fun areItemsTheSame(
        o: SatelliteRow,
        n: SatelliteRow,
    ): Boolean =
        when {
            o is SatelliteRow.Known && n is SatelliteRow.Known -> o.summary.id == n.summary.id
            o is SatelliteRow.Discovered && n is SatelliteRow.Discovered ->
                satelliteConnectionIdFor(o.server) == satelliteConnectionIdFor(n.server)
            o is SatelliteRow.Empty && n is SatelliteRow.Empty -> true
            else -> false
        }

    override fun areContentsTheSame(
        o: SatelliteRow,
        n: SatelliteRow,
    ): Boolean = o == n
}
