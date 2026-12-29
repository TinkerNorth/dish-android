// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Rational
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.OverlayLowPowerChipBinding
import com.tinkernorth.dish.databinding.OverlayStreamTileBinding
import com.tinkernorth.dish.runtime.streamingButtonIntent
import com.tinkernorth.dish.source.system.TileSupport
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.source.system.tileSupportFor
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal interface PipWindowCallbacks {
    fun onHostStarted(isInPip: Boolean)

    fun onPipModeChanged(isInPip: Boolean)

    fun onHostBoundsMoved()

    fun onFloatClicked()

    fun onBackgroundClicked()
}

internal sealed interface PipVisualUpdate {
    data class TileVisibility(
        val isTile: Boolean,
    ) : PipVisualUpdate

    data class TilePaintUpdate(
        val paint: TilePaint,
    ) : PipVisualUpdate

    data class PillUpdate(
        val pill: StreamingPill,
    ) : PipVisualUpdate

    data class PulseUpdate(
        val beat: Boolean,
    ) : PipVisualUpdate
}

/**
 * Narrow window/Activity host port for [StreamTileController], decoupling PiP state, pill rendering,
 * and refusal notifications from concrete [AppCompatActivity] / ViewBinding APIs for JVM testing.
 */
internal interface PipWindowHost {
    val isTelevision: Boolean
    val support: TileSupport
    val isStarted: Boolean

    fun hideForTelevision()

    fun install(callbacks: PipWindowCallbacks)

    fun launchWhileStarted(work: suspend () -> Unit)

    fun render(update: PipVisualUpdate)

    fun updatePipParams(plan: TilePlan)

    fun enterPip(plan: TilePlan): Boolean

    fun moveTaskToBack(): Boolean

    fun scheduleFloatOnceDrawn(onReady: () -> Unit)

    fun openTileSettings()

    fun stringOf(
        @StringRes resId: Int,
    ): String
}

/** Production [PipWindowHost] backed by an [AppCompatActivity] and its tile/pill ViewBindings. */
internal class ActivityPipWindowHost(
    private val activity: AppCompatActivity,
    private val root: View,
) : PipWindowHost,
    DefaultLifecycleObserver {
    override val isTelevision: Boolean = activity.isTelevision()
    override val support: TileSupport =
        tileSupportFor(Build.VERSION.SDK_INT, activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
    override val isStarted: Boolean get() = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private val tile = OverlayStreamTileBinding.bind(root)
    private val pill = OverlayLowPowerChipBinding.bind(root)
    private val mainShell: View? = root.findViewById(R.id.composeMainShell)
    private val dot = tile.vTileDot.background.mutate() as GradientDrawable
    private var callbacks: PipWindowCallbacks? = null
    private val tileChanges = Consumer(::onTileChanged)
    private val rootResized: View.OnLayoutChangeListener = RootLayoutWatcher()

    override fun hideForTelevision() {
        tile.llStreamTile.visibility = View.GONE
        pill.llPillActions.visibility = View.GONE
    }

    override fun install(callbacks: PipWindowCallbacks) {
        this.callbacks = callbacks
        activity.lifecycle.addObserver(this)
        activity.addOnPictureInPictureModeChangedListener(tileChanges)
        root.addOnLayoutChangeListener(rootResized)
        pill.btnPillFloat.setOnClickListener { callbacks.onFloatClicked() }
        pill.btnPillBackground.setOnClickListener { callbacks.onBackgroundClicked() }
    }

    override fun launchWhileStarted(work: suspend () -> Unit) {
        activity.lifecycleScope.launch { activity.repeatOnLifecycle(Lifecycle.State.STARTED) { work() } }
    }

    override fun onStart(owner: LifecycleOwner) {
        callbacks?.onHostStarted(activity.isInPictureInPictureMode)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        activity.removeOnPictureInPictureModeChangedListener(tileChanges)
        root.removeOnLayoutChangeListener(rootResized)
        callbacks = null
    }

    private fun onTileChanged(info: PictureInPictureModeChangedInfo) {
        callbacks?.onPipModeChanged(info.isInPictureInPictureMode)
    }

    override fun render(update: PipVisualUpdate) {
        when (update) {
            is PipVisualUpdate.TileVisibility -> renderTileVisibility(update.isTile)
            is PipVisualUpdate.TilePaintUpdate -> renderTilePaint(update.paint)
            is PipVisualUpdate.PillUpdate -> renderPill(update.pill)
            is PipVisualUpdate.PulseUpdate -> renderPulse(update.beat)
        }
    }

    private fun renderTileVisibility(isTile: Boolean) {
        tile.llStreamTile.visibility = if (isTile) View.VISIBLE else View.GONE
        mainShell?.visibility = if (isTile) View.INVISIBLE else View.VISIBLE
    }

    private fun renderTilePaint(paint: TilePaint) {
        val face = paint.face
        val status = tileStatusPaintFor(face.status)
        dot.setColor(ContextCompat.getColor(activity, status.dotColorRes))
        tile.tvTileStatus.setText(status.labelRes)
        showText(tile.tvTileDetail, tileDetailFor(face, activity.resources))
        showText(tile.tvTilePaused, tilePausedFor(face, activity.resources))
        paintMicGlyph(tile.ivTileMic, micChipPaintFor(paint.mic))
    }

    private fun renderPill(pill: StreamingPill) {
        this.pill.tvStreamingHint.setText(streamingHintTextFor(pill.hint))
        this.pill.btnPillFloat.isVisible = pill.offersTheTile
        this.pill.btnPillBackground.isVisible = pill.offersBackground
        this.pill.llPillActions.isVisible = pill.offersTheTile || pill.offersBackground
    }

    private fun renderPulse(beat: Boolean) {
        tile.vTilePulse.visibility = if (beat) View.VISIBLE else View.INVISIBLE
    }

    override fun updatePipParams(plan: TilePlan) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !support.canFloat) return
        activity.setPictureInPictureParams(paramsFor(plan))
    }

    override fun enterPip(plan: TilePlan): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !support.canFloat) return false
        return activity.enterPictureInPictureMode(paramsFor(plan))
    }

    override fun moveTaskToBack(): Boolean = activity.moveTaskToBack(true)

    override fun scheduleFloatOnceDrawn(onReady: () -> Unit) {
        FloatOnceDrawn(onReady).install()
    }

    override fun openTileSettings() {
        val forDish = Uri.fromParts("package", activity.packageName, null)
        activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, forDish))
    }

    override fun stringOf(
        @StringRes resId: Int,
    ): String = activity.getString(resId)

    @RequiresApi(Build.VERSION_CODES.O)
    private fun paramsFor(shown: TilePlan): PictureInPictureParams {
        val builder =
            PictureInPictureParams
                .Builder()
                .setAspectRatio(Rational(TILE_WIDTH, TILE_HEIGHT))
                .setActions(shown.actions.map(::remoteActionFor))
        val screen = theScreenInFront()
        if (screen != null) builder.setSourceRectHint(screen)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(shown.floatsOnLeave)
            builder.setSeamlessResizeEnabled(false)
        }
        return builder.build()
    }

    private fun theScreenInFront(): Rect? {
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return null
        val seen = Rect()
        return seen.takeIf { root.getGlobalVisibleRect(seen) }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun remoteActionFor(action: TileAction): RemoteAction {
        val look = tileActionLookFor(action)
        val title = activity.getString(look.titleRes)
        val tapped = streamingButtonIntent(activity, look.action, look.requestCode)
        return RemoteAction(Icon.createWithResource(activity, look.iconRes), title, title, tapped)
    }

    private inner class RootLayoutWatcher : View.OnLayoutChangeListener {
        override fun onLayoutChange(
            view: View,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            oldLeft: Int,
            oldTop: Int,
            oldRight: Int,
            oldBottom: Int,
        ) {
            if (hasMoved(left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom)) {
                callbacks?.onHostBoundsMoved()
            }
        }
    }

    private inner class FloatOnceDrawn(
        private val onReady: () -> Unit,
    ) : ViewTreeObserver.OnDrawListener,
        DefaultLifecycleObserver {
        private val answered = AtomicBoolean(false)

        fun install() {
            root.viewTreeObserver.addOnDrawListener(this)
            activity.lifecycle.addObserver(this)
        }

        override fun onDraw() {
            if (answered.compareAndSet(false, true)) root.post(::stopWaitingAndFloat)
        }

        override fun onStop(owner: LifecycleOwner) {
            if (answered.compareAndSet(false, true)) stopWaiting()
        }

        private fun stopWaitingAndFloat() {
            stopWaiting()
            onReady()
        }

        private fun stopWaiting() {
            root.viewTreeObserver.removeOnDrawListener(this)
            activity.lifecycle.removeObserver(this)
        }
    }

    private companion object {
        const val TILE_WIDTH = 239
        const val TILE_HEIGHT = 100
    }
}
