// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.core.view.WindowCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.databinding.ActivityPadArrangeBinding
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.GamepadTouchView
import com.tinkernorth.dish.ui.common.installFoldAwareContent
import com.tinkernorth.dish.ui.common.installImmersiveFrame
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setupDishToolbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.text.NumberFormat
import java.util.Locale

// The on-screen pad's arranger (#225): the pad as it plays, where a finger moves a control and the
// toolbar sizes, hides and shows the picked one.
@AndroidEntryPoint
class PadArrangeActivity : BaseGamepadHostActivity() {
    private val viewModel: PadArrangeViewModel by viewModels()

    private var binding: ActivityPadArrangeBinding? = null
    private var cachedPercentLocale: Locale? = null
    private var cachedPercentFormat: NumberFormat? = null
    private var activeDialog: AlertDialog? = null

    // Floating mic and streaming pills would sit over live controls being positioned in the arranger.
    override val showsMicChip: Boolean get() = false

    override val showsStreamingPill: Boolean get() = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // D-73: arranger follows the same upright + landscape orientation support as play surfaces.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        val views = ActivityPadArrangeBinding.inflate(layoutInflater)
        binding = views
        setContentView(views.root)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        installGamepadHost(views.root)
        installImmersiveFrame(views.root)
        installFoldAwareContent(views.root)
        setupDishToolbar(views.arrangeToolbar)
        views.arrangeToolbar.setTitle(R.string.pad_arrange_title)
        bindPad(views.gamepadTouchView)
        observeWhileStarted(viewModel.uiState, ::render)
        observeWhileStarted(viewModel.uiState.map { it.actions }.distinctUntilChanged()) { invalidateOptionsMenu() }
    }

    // The arranger shows the trackpad of every style that has one, so it can be placed too: the same
    // layout the view model picks controls from.
    private fun bindPad(pad: GamepadTouchView) {
        pad.arranging = true
        pad.trackpadMode = GamepadTouchView.TrackpadMode.TOUCH
        pad.onArrangeTouch = viewModel::onArrangeTouch
        pad.onPadFrame = viewModel::onPadFrame
    }

    private fun render(state: PadArrangeUiState) {
        val views = binding ?: return
        val pad = views.gamepadTouchView
        pad.skin = state.skin
        pad.arrangement = state.arrangement
        pad.selected = state.selection?.control
        views.arrangeToolbar.subtitle = subtitleText(state.subtitle)
    }

    private fun subtitleText(subtitle: PadArrangeSubtitle): String =
        when (subtitle) {
            is PadArrangeSubtitle.Pick -> getString(R.string.pad_arrange_subtitle_pick, getString(padSkinNameRes(subtitle.skin)))
            is PadArrangeSubtitle.Hidden -> getString(R.string.pad_arrange_subtitle_hidden, getString(padControlNameRes(subtitle.control)))
            is PadArrangeSubtitle.Sized -> sizedText(subtitle)
        }

    private fun sizedText(subtitle: PadArrangeSubtitle.Sized): String {
        val name = getString(padControlNameRes(subtitle.control))
        return getString(R.string.pad_arrange_subtitle_size, name, percentText(subtitle.sizePercent))
    }

    // 110 %, 110%: the locale's own way of writing a percentage.
    private fun percentText(percent: Int): String {
        val locale = resources.configuration.locales[0]
        val existing = cachedPercentFormat
        val format =
            if (existing != null && cachedPercentLocale == locale) {
                existing
            } else {
                NumberFormat.getPercentInstance(locale).also {
                    cachedPercentLocale = locale
                    cachedPercentFormat = it
                }
            }
        return format.format(percent / PERCENT)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_pad_arrange, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        paintActions(menu, viewModel.uiState.value.actions)
        return super.onPrepareOptionsMenu(menu)
    }

    private fun paintActions(
        menu: Menu,
        actions: PadArrangeActions,
    ) {
        menu.findItem(R.id.action_smaller)?.apply {
            isVisible = actions.shown
            isEnabled = actions.canShrink
        }
        menu.findItem(R.id.action_larger)?.apply {
            isVisible = actions.shown
            isEnabled = actions.canGrow
        }
        menu.findItem(R.id.action_toggle_hidden)?.apply {
            isVisible = actions.shown
            setTitle(if (actions.showsAgain) R.string.pad_arrange_action_show else R.string.pad_arrange_action_hide)
            setIcon(if (actions.showsAgain) R.drawable.ic_visibility else R.drawable.ic_visibility_off)
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_smaller -> consumed(viewModel::shrink)
            R.id.action_larger -> consumed(viewModel::grow)
            R.id.action_toggle_hidden -> consumed(viewModel::toggleHidden)
            R.id.action_style -> consumed(::chooseStyle)
            R.id.action_reset -> consumed(::confirmReset)
            else -> super.onOptionsItemSelected(item)
        }

    private fun consumed(action: () -> Unit): Boolean {
        action()
        return true
    }

    override fun onDestroy() {
        activeDialog?.dismiss()
        activeDialog = null
        binding = null
        super.onDestroy()
    }

    private fun chooseStyle() {
        val styles = GamepadSkin.entries
        val names = styles.map { getString(padSkinNameRes(it)) }.toTypedArray()
        val current = styles.indexOf(viewModel.uiState.value.skin)
        activeDialog?.dismiss()
        activeDialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.pad_arrange_action_style)
                .setSingleChoiceItems(names, current) { dialog, which ->
                    viewModel.chooseSkin(styles[which])
                    dialog.dismiss()
                }.setNegativeButton(R.string.action_cancel, null)
                .setOnDismissListener { activeDialog = null }
                .show()
    }

    private fun confirmReset() {
        val style = getString(padSkinNameRes(viewModel.uiState.value.skin))
        activeDialog?.dismiss()
        activeDialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.pad_arrange_reset_title, style))
                .setMessage(R.string.pad_arrange_reset_body)
                .setPositiveButton(R.string.pad_arrange_reset_confirm) { _, _ -> viewModel.reset() }
                .setNegativeButton(R.string.action_cancel, null)
                .setOnDismissListener { activeDialog = null }
                .show()
    }

    private companion object {
        const val PERCENT = 100.0
    }
}
