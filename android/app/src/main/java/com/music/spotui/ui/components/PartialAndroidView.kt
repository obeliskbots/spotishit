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

package com.music.spotui.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.RenderNode
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.isVisible

/**
 * An [AndroidView] for a view that moves by itself, such as the lyrics: only the parts that change
 * are drawn again.
 *
 * For every change inside an embedded view Compose records the layer around it again. That layer
 * has no bounds, so the system then draws the whole window, however small the change is.
 */
@Composable
fun <T : View> PartialAndroidView(factory: (Context) -> T, modifier: Modifier = Modifier, update: (T) -> Unit = {}) {
    AndroidView(
        factory = { context -> PartialViewHost(context, factory(context)) },
        modifier = modifier,
        update = { host -> update(host.content) },
    )
}

/**
 * Holds [content] inside a [PartialComposeView] and keeps changes in it from Compose. It asks for a
 * frame and brings the recordings inside [content] up to date itself. The recordings around them
 * stay as they are, so the frame draws only the area of the view that changed. Before Android 10
 * the view behaves as in a plain [AndroidView].
 */
internal class PartialViewHost<T : View>(context: Context, val content: T) : FrameLayout(context) {
    /** Never shown. Drawing [content] into it updates every recording inside [content] that is out of date. */
    private val unseen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) RenderNode("unseen") else null

    /** The Compose view that shows this one. Its own recording is not shown, so a change of it adds no area to a frame. */
    private var compose: View? = null
    private var isRecorded = false
    private var isOutOfDate = false
    private val beforeFrame = ViewTreeObserver.OnPreDrawListener {
        bringUpToDate()
        true
    }

    init {
        // As the holder that Compose puts around an embedded view.
        clipChildren = false
        content.layoutParams?.let { layoutParams = it }
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (unseen == null) return
        compose = generateSequence(parent as? View) { it.parent as? View }.firstOrNull { it.parent is PartialComposeView }
        viewTreeObserver.addOnPreDrawListener(beforeFrame)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(beforeFrame)
        compose = null
        isRecorded = false
        isOutOfDate = false
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (canvas.isHardwareAccelerated) isRecorded = true
    }

    override fun onDescendantInvalidated(child: View, target: View) {
        val shownIn = compose
        if (shownIn == null || !isRecorded) return super.onDescendantInvalidated(child, target)
        isOutOfDate = true
        shownIn.invalidate()
    }

    private fun bringUpToDate() {
        if (!isOutOfDate || unseen == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        isOutOfDate = false
        if (!content.isVisible) return
        unseen.setPosition(0, 0, width, height)
        try {
            drawChild(unseen.beginRecording(), content, drawingTime)
        } finally {
            unseen.endRecording()
            unseen.discardDisplayList()
        }
    }
}
