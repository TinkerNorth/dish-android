// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.ViewGroupCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.children
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.databinding.OverlayLowPowerBinding
import com.tinkernorth.dish.databinding.OverlayLowPowerChipBinding
import com.tinkernorth.dish.source.lowpower.LowPowerManager
import com.tinkernorth.dish.source.lowpower.LowPowerSignal
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import javax.inject.Inject
import kotlin.coroutines.resume

// What a screen needs to dim, gathered once so each screen asks for one thing.
class LowPowerDims
    @Inject
    constructor(
        private val signal: LowPowerSignal,
        private val play: PlayComposer,
        private val hub: ConnectionCoordinator,
        private val mic: MicIndicatorCoordinator,
    ) {
        fun attach(
            activity: AppCompatActivity,
            rootView: View,
            lowPowerChrome: StateFlow<LowPowerManager.ChromeState>,
        ): LowPowerDim =
            LowPowerDim(activity, rootView, lowPowerChrome, signal, play, hub, mic)
                .also { it.install() }
    }

/**
 * The dim: black over the whole window while a screen of Dish sits in low power, the strips the
 * system bars draw in included, with the clock and what streams where in a block that steps across
 * the screen. The bars go while it lasts and everything else the window's content holds stops
 * drawing, the screen and anything floated beside it; waking gives them back as they were.
 * Attached beside the gamepad host on every screen, over the screen's own layout, so no screen
 * carries it.
 */
class LowPowerDim internal constructor(
    private val activity: AppCompatActivity,
    rootView: View,
    private val lowPowerChrome: StateFlow<LowPowerManager.ChromeState>,
    private val signal: LowPowerSignal,
    private val play: PlayComposer,
    private val hub: ConnectionCoordinator,
    private val mic: MicIndicatorCoordinator,
) {
    private val content = activity.findViewById<ViewGroup>(android.R.id.content)
    private val dim = OverlayLowPowerBinding.inflate(activity.layoutInflater, content, true)
    private val chip = OverlayLowPowerChipBinding.bind(rootView)

    // Android shares one copy of the dot's shape between every status dot that has not asked for
    // its own, so a colour set on the shared one would follow into the dots drawn after it.
    private val dot = dim.vLowPowerDot.background.mutate() as GradientDrawable
    private val insetsController = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
    private val step = activity.resources.getDimensionPixelSize(R.dimen.low_power_drift_step)
    private val margin = activity.resources.getDimensionPixelSize(R.dimen.low_power_drift_margin)
    private val compactMargin = activity.resources.getDimensionPixelSize(R.dimen.spacing_md)

    internal fun install() {
        // Below API 30, sibling root views returning WindowInsetsCompat.CONSUMED abort parent
        // ViewGroup dispatch to later siblings (like this overlay); compat dispatch isolates each
        // sibling branch so both the host screen and the low-power dim always receive system insets.
        ViewGroupCompat.installCompatInsetsDispatch(content)
        ViewCompat.setOnApplyWindowInsetsListener(dim.root, ::keepClearOfTheEdges)
        ViewCompat.requestApplyInsets(dim.root)
        lowPowerChrome.onEach(::applyChrome).launchIn(activity.lifecycleScope)
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                lowPowerChrome.map { isDim(it.phase) }.distinctUntilChanged().collectLatest(::dimWhileOn)
            }
        }
    }

    private fun applyChrome(chrome: LowPowerManager.ChromeState) {
        signal.setActive(isDim(chrome.phase))
        val face = chipFaceFor(chrome)
        chip.llCountdownBanner.isVisible = face.secondsUntilDim != null
        if (face.secondsUntilDim != null) {
            chip.tvCountdownSeconds.text = String.format(Locale.getDefault(), "%d", face.secondsUntilDim)
        }
        chip.llStreamingHint.isVisible = face.showsPill
    }

    private suspend fun dimWhileOn(isOn: Boolean) {
        if (!isOn) return
        val bars = barsAsTheyAre()
        val beneath = whatIsBeneath()
        val savedBrightness = activity.window.attributes.screenBrightness
        hideTheScreen(beneath)
        try {
            coroutineScope {
                launch { faces().collect(::paint) }
                launch { drift() }
            }
        } finally {
            giveTheScreenBack(bars, beneath, savedBrightness)
        }
    }

    private fun whatIsBeneath(): List<Beneath> =
        content.children
            .filter { it !== dim.root }
            .map { Beneath(it, it.visibility) }
            .toList()

    // Read with the window's view, as a listener is handed them: below Android 11 the window's
    // insets alone keep the bars' room whether they show or not.
    private fun barsAsTheyAre(): Bars {
        val decor = activity.window.decorView
        val insets = decor.rootWindowInsets?.let { WindowInsetsCompat.toWindowInsetsCompat(it, decor) }
        val areShown = insets?.isVisible(WindowInsetsCompat.Type.statusBars()) == true
        return Bars(areShown, insetsController.systemBarsBehavior)
    }

    private fun hideTheScreen(beneath: List<Beneath>) {
        ViewCompat.getRootWindowInsets(dim.root)?.let { applyEdgeClearance(dim.root, it) }
        dim.root.visibility = View.VISIBLE
        beneath.forEach { it.view.visibility = View.INVISIBLE }
        activity.window.attributes = activity.window.attributes.apply { screenBrightness = MIN_BRIGHTNESS }
        insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
        ViewCompat.requestApplyInsets(dim.root)
    }

    private fun giveTheScreenBack(
        bars: Bars,
        beneath: List<Beneath>,
        savedBrightness: Float,
    ) {
        activity.window.attributes =
            activity.window.attributes.apply {
                screenBrightness = if (savedBrightness >= 0f) savedBrightness else -1f
            }
        insetsController.systemBarsBehavior = bars.behaviour
        if (bars.areShown) insetsController.show(WindowInsetsCompat.Type.systemBars())
        beneath.forEach { it.view.visibility = it.visibility }
        dim.root.visibility = View.GONE
        dim.llLowPowerBlock.translationX = 0f
        dim.llLowPowerBlock.translationY = 0f
    }

    private fun faces(): Flow<LowPowerFace> =
        combine(tilePaintsOf(play, hub, mic), play.state, hintsShownFor(HINTS_SHOWN_MS), ::lowPowerFaceFor)
            .distinctUntilChanged()

    private fun paint(face: LowPowerFace) {
        val tile = face.tile.face
        val status = tileStatusPaintFor(tile.status)
        dot.setColor(ContextCompat.getColor(activity, status.dotColorRes))
        dim.tvLowPowerStatus.setText(status.labelRes)
        showText(dim.tvLowPowerDetail, tileDetailFor(tile, activity.resources))
        showText(dim.tvLowPowerPaused, tilePausedFor(tile, activity.resources))
        paintMicGlyph(dim.ivLowPowerMic, micChipPaintFor(face.tile.mic))
        updateTapToWakeHint(face.showsTapToWake)
        val note = face.note?.let(::lowPowerNoteTextFor)?.let(activity::getString)
        showText(dim.tvLowPowerDimBody, note)
    }

    private fun updateTapToWakeHint(show: Boolean) {
        val hint = dim.tvLowPowerTapToWake
        hint.animate().cancel()
        if (show) {
            hint.alpha = 1f
            hint.isVisible = true
        } else if (hint.isVisible) {
            hint
                .animate()
                .alpha(0f)
                .setDuration(HINT_FADE_MS)
                .withEndAction(::hideTapToWakeHint)
                .start()
        }
    }

    private fun hideTapToWakeHint() {
        dim.tvLowPowerTapToWake.isVisible = false
    }

    private suspend fun drift() {
        awaitLayoutOf(dim.root)
        val start = driftStartIn(room(), firstLegAt(System.currentTimeMillis()))
        steps().scan(start) { drift, _ -> driftAfter(drift, room(), step) }.collect(::place)
    }

    private fun room(): DriftRoom {
        val frame = dim.root
        val block = dim.llLowPowerBlock
        val frameWidth = frame.width - frame.paddingLeft - frame.paddingRight
        val frameHeight = frame.height - frame.paddingTop - frame.paddingBottom
        return driftRoomFor(frameWidth, frameHeight, block.width, block.height)
    }

    private fun place(drift: Drift) {
        val room = room()
        dim.llLowPowerBlock.translationX = offsetFromTheMiddle(drift.at.x, room.width).toFloat()
        dim.llLowPowerBlock.translationY = offsetFromTheMiddle(drift.at.y, room.height).toFloat()
    }

    private fun keepClearOfTheEdges(
        view: View,
        insets: WindowInsetsCompat,
    ): WindowInsetsCompat {
        applyEdgeClearance(view, insets)
        return WindowInsetsCompat.CONSUMED
    }

    private fun applyEdgeClearance(
        view: View,
        insets: WindowInsetsCompat,
    ) {
        val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
        val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        val edges = Insets.max(bars, cutout)
        val verticalMargin =
            if (activity.resources.configuration.screenHeightDp < COMPACT_HEIGHT_DP) compactMargin else margin
        view.setPadding(
            edges.left + margin,
            edges.top + verticalMargin,
            edges.right + margin,
            edges.bottom + verticalMargin,
        )
    }

    private companion object {
        const val HINTS_SHOWN_MS = 10_000L
        const val HINT_FADE_MS = 300L
        const val COMPACT_HEIGHT_DP = 480
        const val MIN_BRIGHTNESS = 0.01f
    }
}

private data class Bars(
    val areShown: Boolean,
    val behaviour: Int,
)

private data class Beneath(
    val view: View,
    val visibility: Int,
)

private fun isDim(state: LowPowerManager.State): Boolean = state == LowPowerManager.State.ACTIVE

private fun steps(): Flow<Unit> =
    flow {
        while (true) {
            delay(DRIFT_STEP_MS)
            emit(Unit)
        }
    }

private suspend fun awaitLayoutOf(view: View) = suspendCancellableCoroutine { laidOut -> view.doOnLayout { laidOut.resume(Unit) } }
