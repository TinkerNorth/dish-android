// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.tinkernorth.dish.databinding.ItemControllerAddBinding
import com.tinkernorth.dish.ui.common.cardMetricsFor
import com.tinkernorth.dish.ui.common.dpToPx

class AddControllerAdapter(
    private val onAdd: () -> Unit,
) : RecyclerView.Adapter<AddControllerAdapter.VH>() {
    inner class VH(
        private val binding: ItemControllerAddBinding,
    ) : RecyclerView.ViewHolder(binding.root) {
        init {
            binding.root.setOnClickListener { onAdd() }
            binding.btnAddController.setOnClickListener { onAdd() }
        }

        fun bind() {
            val ctx = binding.root.context
            val metrics = cardMetricsFor(ctx.resources.configuration.fontScale)
            binding.cardAddController.minimumHeight = dpToPx(ctx, metrics.emptyHeightDp)
        }
    }

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): VH = VH(ItemControllerAddBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(
        holder: VH,
        position: Int,
    ) = holder.bind()

    override fun getItemCount(): Int = 1
}
