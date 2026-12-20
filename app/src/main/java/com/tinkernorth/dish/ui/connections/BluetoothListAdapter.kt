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

interface BluetoothRowListener {
    fun onConnect(id: String)

    fun onCancel(id: String)

    fun onRepair(id: String)

    fun onOpenMenu(ui: BtRowUi)
}

class BluetoothListAdapter(
    private val listener: BluetoothRowListener,
) : ListAdapter<BluetoothRow, RecyclerView.ViewHolder>(BluetoothRowDiff()) {
    override fun getItemViewType(position: Int): Int =
        when (checkNotNull(getItem(position))) {
            is BluetoothRow.Empty -> TYPE_EMPTY
            is BluetoothRow.Item -> TYPE_ROW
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
            is BluetoothRow.Empty -> (holder as EmptyVH).bind(row.message)
            is BluetoothRow.Item -> (holder as RowVH).bind(row.ui)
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
        private val listener: BluetoothRowListener,
    ) : RecyclerView.ViewHolder(views.root),
        PcCardListener {
        private var currentUi: BtRowUi? = null

        fun bind(ui: BtRowUi) {
            currentUi = ui
            views.bindPcCard(
                model = mapBluetoothHostCard(ui),
                listener = this,
                cardClickable = true,
            )
        }

        override fun onAction(kind: PcActionKind) {
            val ui = currentUi ?: return
            dispatchAction(ui, kind)
        }

        override fun onCardClick() {
            val ui = currentUi ?: return
            listener.onOpenMenu(ui)
        }

        private fun dispatchAction(
            ui: BtRowUi,
            action: PcActionKind,
        ) {
            when (action) {
                PcActionKind.CONNECT, PcActionKind.RECONNECT, PcActionKind.PAIR -> listener.onConnect(ui.summary.id)
                PcActionKind.CANCEL -> listener.onCancel(ui.summary.id)
                PcActionKind.PAIR_AGAIN -> listener.onRepair(ui.summary.id)
                PcActionKind.OPEN_MOUSE, PcActionKind.HOW_TO_UPDATE, PcActionKind.UPDATE_DISH -> Unit
            }
        }
    }

    companion object {
        private const val TYPE_ROW = 0
        private const val TYPE_EMPTY = 1
    }
}

private class BluetoothRowDiff : DiffUtil.ItemCallback<BluetoothRow>() {
    override fun areItemsTheSame(
        o: BluetoothRow,
        n: BluetoothRow,
    ): Boolean =
        when {
            o is BluetoothRow.Item && n is BluetoothRow.Item -> o.ui.summary.id == n.ui.summary.id
            o is BluetoothRow.Empty && n is BluetoothRow.Empty -> true
            else -> false
        }

    override fun areContentsTheSame(
        o: BluetoothRow,
        n: BluetoothRow,
    ): Boolean = o == n
}
