/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.spotui.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.os.Build
import android.view.Gravity
import android.view.SurfaceControl
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.window.SurfaceSyncGroup
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import com.music.spotui.lyrics.ResourceMedia
import kotlin.math.abs

/**
 * A player's picture without controls. It fills the view in the proportions of the video, so it may
 * extend past two opposite edges by the same length.
 *
 * The system compositor shows the decoder's frames directly on [surface], which lies below the
 * window; the view itself draws nothing.
 */
@SuppressLint("ViewConstructor")
@OptIn(UnstableApi::class)
internal class CanvasView(context: Context) : FrameLayout(context) {
    val surface = SurfaceView(context)
    private var player: Player? = null

    /** Whether a page with a window of its own hides this one; the video rests meanwhile, see [ResourceMedia]. */
    var covered = false
        set(value) {
            if (field == value) return
            field = value
            player?.let(ResourceMedia::look)
        }

    /** Told whether this view is hidden with its page or window, as the pane is under Settings. */
    var onHidden: ((Boolean) -> Unit)? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Android tells of the visibility below only when it changes or the view is seen from the start.
        onHidden?.invoke(!isShown)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        onHidden?.invoke(!isVisible)
    }

    /** The width of the video divided by its height, or 0 while it is unknown. */
    private var proportions = 0f
    private val resize = if (Build.VERSION.SDK_INT == Build.VERSION_CODES.UPSIDE_DOWN_CAKE) SurfaceResize() else null

    private val listener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) = fit(videoSize)

        override fun onSurfaceSizeChanged(width: Int, height: Int) {
            // There is a SurfaceResize on Android 14 only.
            //noinspection NewApi
            if (resize != null) post { resize.begin(surface, ::invalidate) }
        }
    }

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // Keeps the surface, and so the last frame, while the view is hidden but still attached.
            surface.setSurfaceLifecycle(SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT)
        }
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        addView(surface, LayoutParams(match, match, Gravity.CENTER))
    }

    /** Shows the picture of [next], or none for null. */
    fun setPlayer(next: Player?) {
        if (next === player) return
        player?.removeListener(listener)
        player?.clearVideoSurfaceView(surface)
        player = next
        if (next == null) return
        next.setVideoSurfaceView(surface)
        fit(next.videoSize)
        next.addListener(listener)
    }

    private fun fit(video: VideoSize) {
        if (video.width == 0 || video.height == 0) return
        proportions = video.width * video.pixelWidthHeightRatio / video.height
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val width = measuredWidth
        val height = measuredHeight
        val filled = height * proportions
        // Below a difference of 1 % the picture takes the shape of the view.
        if (width == 0 || filled == 0f || abs(filled / width - 1f) <= 0.01f) return
        val wide = filled > width
        surface.measure(
            MeasureSpec.makeMeasureSpec(if (wide) filled.toInt() else width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(if (wide) height else (width / proportions).toInt(), MeasureSpec.EXACTLY),
        )
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.UPSIDE_DOWN_CAKE) resize?.drawn()
    }
}

/**
 * Presents a surface's new size together with the frame of the window that belongs to it. Inside
 * Compose, Android 14 shows the surface first, and the picture looks stretched for a moment.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private class SurfaceResize {
    private var group: SurfaceSyncGroup? = null

    fun begin(surface: SurfaceView, redraw: () -> Unit) {
        val window = surface.rootSurfaceControl ?: return
        group = SurfaceSyncGroup("canvas-resize").apply { add(window) {} }
        redraw()
        window.applyTransactionOnDraw(SurfaceControl.Transaction())
    }

    fun drawn() {
        group?.markSyncReady()
        group = null
    }
}
