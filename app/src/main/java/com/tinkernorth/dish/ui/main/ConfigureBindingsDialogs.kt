// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.app.Activity
import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.core.net.DishProtocolCompat
import com.tinkernorth.dish.core.net.moonlight.AUTO
import com.tinkernorth.dish.databinding.ActivityConfigureBindingsBinding
import com.tinkernorth.dish.databinding.DialogCardListBinding
import com.tinkernorth.dish.databinding.SetupReviewCardBinding
import com.tinkernorth.dish.databinding.SetupTypeCardBinding
import com.tinkernorth.dish.ui.common.moonlightTypeLabelRes
import com.tinkernorth.dish.ui.common.setLeadingIcon
import com.tinkernorth.dish.ui.common.tierPillSpec
import com.tinkernorth.dish.ui.setup.bindCapabilityRows
import com.tinkernorth.dish.ui.setup.bindReviewFlows
import com.tinkernorth.dish.ui.setup.capabilityRows
import com.tinkernorth.dish.ui.setup.destinationGetFlows
import com.tinkernorth.dish.ui.setup.destinationSendFlows

@DrawableRes
internal fun destinationGlyphFor(kind: ConnectionKind?): Int =
    when (kind) {
        ConnectionKind.BLUETOOTH -> R.drawable.ic_bluetooth
        ConnectionKind.MOONLIGHT -> R.drawable.ic_pc_monitor
        else -> R.drawable.ic_satellite
    }

internal fun destinationSublabelFor(
    activity: Activity,
    viewModel: ConfigureBindingsViewModel,
    host: BindingHost,
): String =
    when (host.kind) {
        ConnectionKind.BLUETOOTH -> activity.getString(R.string.setup_cfg_dest_bluetooth)
        ConnectionKind.MOONLIGHT -> activity.getString(R.string.ml_dest_sublabel, viewModel.moonlightEndpoint(host.id))
        ConnectionKind.SATELLITE -> activity.getString(R.string.setup_cfg_dest_satellite)
    }

/** Renders the blocker overlay and apply-error toast for ConfigureBindingsActivity. */
internal class ConfigureBindingsBlockerRenderer(
    private val activity: Activity,
    private val binding: ActivityConfigureBindingsBinding,
    private val viewModel: ConfigureBindingsViewModel,
) {
    fun renderBlocker(state: ConfigUiState) {
        val blocker = state.blocker
        binding.blockerOverlay.visibility = if (blocker == null) View.GONE else View.VISIBLE
        if (blocker == null) return
        binding.btnBlockerCancel.setOnClickListener { activity.finish() }
        when (blocker) {
            is BindingBlocker.InputLost -> renderInputLostBlocker(state)
            is BindingBlocker.HostLost -> renderHostLostBlocker(blocker)
            is BindingBlocker.HostUnsteady -> renderUnsteadyBlocker()
        }
    }

    fun renderErrorToast(state: ApplyState.Finished) {
        binding.toast.visibility = View.VISIBLE
        binding.ivToastIcon.setImageResource(R.drawable.ic_error)
        binding.ivToastIcon.imageTintList = ColorStateList.valueOf(activity.getColor(R.color.colorError))
        binding.tvToastTitle.text = activity.getString(R.string.binding_apply_error_title)
        binding.tvToastDetail.visibility = View.VISIBLE
        binding.tvToastDetail.text = state.errorMessage
        binding.btnToastAction.text = activity.getString(R.string.binding_apply_action_retry)
        binding.btnToastAction.setOnClickListener { viewModel.apply() }
    }

    private fun renderInputLostBlocker(state: ConfigUiState) {
        val overBluetooth = state.snapshot?.link == BindingLink.BLUETOOTH
        bindBlockerMessage(
            if (overBluetooth) R.drawable.ic_bluetooth else R.drawable.ic_usb,
            R.color.colorWarning,
            R.string.binding_edge_input_lost_title,
            activity.getString(R.string.binding_blocker_input_lost_body),
        )
        bindBlockerPrimary(null, busy = false) {}
    }

    private fun renderHostLostBlocker(blocker: BindingBlocker.HostLost) {
        val label = blocker.hostLabel.ifBlank { activity.getString(R.string.satellite_fallback_name) }
        bindBlockerMessage(
            R.drawable.ic_error,
            R.color.colorError,
            R.string.binding_edge_host_lost_title,
            activity.getString(R.string.binding_edge_host_lost_detail, label),
        )
        bindBlockerPrimary(R.string.binding_edge_action_reconnect, blocker.reconnecting, viewModel::reconnectHost)
    }

    private fun renderUnsteadyBlocker() {
        bindBlockerMessage(
            R.drawable.ic_warning,
            R.color.colorWarning,
            R.string.binding_edge_unsteady_title,
            activity.getString(R.string.binding_edge_unsteady_detail),
        )
        bindBlockerPrimary(R.string.binding_edge_action_dismiss, busy = false, viewModel::dismissUnsteady)
    }

    private fun bindBlockerMessage(
        @DrawableRes icon: Int,
        @ColorRes tint: Int,
        @StringRes title: Int,
        body: String,
    ) {
        binding.tvBlockerTitle.setLeadingIcon(icon, R.dimen.icon_battery, activity.getColor(tint))
        binding.tvBlockerTitle.setText(title)
        binding.tvBlockerBody.text = body
    }

    private fun bindBlockerPrimary(
        @StringRes label: Int?,
        busy: Boolean,
        onClick: () -> Unit,
    ) {
        binding.blockerPrimarySlot.visibility = if (label == null) View.GONE else View.VISIBLE
        binding.btnBlockerPrimary.visibility = if (busy) View.INVISIBLE else View.VISIBLE
        binding.pbBlockerBusy.visibility = if (busy) View.VISIBLE else View.GONE
        if (label != null) {
            binding.btnBlockerPrimary.setText(label)
            binding.btnBlockerPrimary.setOnClickListener { onClick() }
        }
    }
}

/** Shows the rich destination-host and emulated-type picker dialogs for ConfigureBindingsActivity. */
internal class ConfigureBindingsPickerDialogs(
    private val activity: AppCompatActivity,
    private val viewModel: ConfigureBindingsViewModel,
) {
    fun showHostMenu() {
        val state = viewModel.ui.value
        val snapshot = state.snapshot ?: return
        val list = DialogCardListBinding.inflate(activity.layoutInflater)
        val container = list.dialogCardList
        val dialog =
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.binding_label_destination)
                .setView(list.root)
                .setNegativeButton(android.R.string.cancel, null)
                .create()
        state.hosts.forEach { host ->
            container.addView(hostCardFor(host, state, snapshot, container, dialog))
        }
        dialog.show()
    }

    fun showTypeMenu() {
        val state = viewModel.ui.value
        val snapshot = state.snapshot ?: return
        val host = state.selectedHost ?: return
        val list = DialogCardListBinding.inflate(activity.layoutInflater)
        val container = list.dialogCardList
        val dialog =
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.binding_label_emulate)
                .setView(list.root)
                .setNegativeButton(android.R.string.cancel, null)
                .create()
        state.typeOptions.forEach { option ->
            container.addView(typeCardFor(option, state, snapshot, host, container, dialog))
        }
        dialog.show()
    }

    private fun hostCardFor(
        host: BindingHost,
        state: ConfigUiState,
        snapshot: BindingSnapshot,
        container: ViewGroup,
        dialog: AlertDialog,
    ): View {
        val potential = viewModel.destinationPotential(snapshot.slotId, host.kind, host.id)
        val card = SetupReviewCardBinding.inflate(activity.layoutInflater, container, false)
        card.reviewIcon.setImageResource(destinationGlyphFor(host.kind))
        card.reviewKind.setText(R.string.binding_label_destination)
        card.reviewName.text = host.label
        card.reviewSublabel.text = destinationSublabelFor(activity, viewModel, host)
        card.reviewTierPill.bindPill(activity.tierPillSpec(host.kind))
        card.reviewTierPill.root.visibility = View.VISIBLE
        card.reviewCompatPill.bindCompat(state.hostCompat[host.id] ?: DishProtocolCompat.UNKNOWN)
        activity.bindReviewFlows(card.reviewSendsRow, card.reviewSendsChips, destinationSendFlows(potential))
        activity.bindReviewFlows(card.reviewGetsRow, card.reviewGetsChips, destinationGetFlows(potential))
        card.reviewCard.isClickable = true
        card.reviewCard.setOnClickListener { pickHost(host.id, dialog) }
        return card.root
    }

    private fun pickHost(
        hostId: String,
        dialog: AlertDialog,
    ) {
        viewModel.setHost(hostId)
        dialog.dismiss()
    }

    private fun typeCardFor(
        option: TypeOption,
        state: ConfigUiState,
        snapshot: BindingSnapshot,
        host: BindingHost,
        container: ViewGroup,
        dialog: AlertDialog,
    ): View {
        val card = SetupTypeCardBinding.inflate(activity.layoutInflater, container, false)
        val isMoonlight = host.kind == ConnectionKind.MOONLIGHT
        val candidate = if (isMoonlight) viewModel.moonlightResolvedType(option.id) else option.id

        card.typeTitle.text = option.label
        card.typeChevron.visibility = View.GONE
        card.typeCard.isChecked = option.id == state.draft?.type
        bindAutoBadge(card, isMoonlight && option.id == AUTO, candidate)
        card.capabilityContainer.bindCapabilityRows(
            capabilityRows(
                viewModel.capabilityForCandidate(snapshot.slotId, candidate, host.kind, host.id),
                inputUnknown = state.inputUnknown,
            ),
        )
        card.typeCard.setOnClickListener { pickType(option.id, dialog) }
        return card.root
    }

    private fun pickType(
        typeId: Int,
        dialog: AlertDialog,
    ) {
        viewModel.setType(typeId)
        dialog.dismiss()
    }

    private fun bindAutoBadge(
        card: SetupTypeCardBinding,
        isAuto: Boolean,
        candidate: Int,
    ) {
        card.typeBadge.visibility = if (isAuto) View.VISIBLE else View.GONE
        card.typeCaption.visibility = if (isAuto) View.VISIBLE else View.GONE
        if (!isAuto) return
        card.typeBadge.setText(R.string.ml_type_auto_badge)
        card.typeCaption.text =
            activity.getString(R.string.ml_type_auto_resolved, activity.getString(moonlightTypeLabelRes(candidate)))
    }
}
