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
import android.os.Build
import android.view.View
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Velocity
import androidx.core.graphics.withTranslation
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * A view with Compose content of which only the parts that change are drawn again.
 *
 * Compose keeps the content in layers and records again only the layers that changed. The view that
 * shows them is itself recorded again for every change, though, and the system then draws
 * everything inside that view: a progress line that moves by a pixel costs a whole window.
 *
 * This view shows the layers directly instead of the Compose view that they belong to. For a change
 * the system records only the view that changed, never the ones above it, so the recording of this
 * view stays as it is and the Compose view brings its layers up to date as always. The Compose
 * view's own recording is not shown, so only the area of the changed layers is drawn.
 */
class PartialComposeView(context: Context, private val content: @Composable () -> Unit) : AbstractComposeView(context) {
    init {
        // The Compose view that this one stands in for has the same setting.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isForceDarkAllowed = false
    }

    /** The list that was last pulled past its end. */
    private var pulled: OverscrollEffect? = null

    /**
     * The content below one root of its own. This view shows the layer of that root, which lives
     * exactly as long as the root is attached.
     */
    @Composable
    override fun Content() {
        val overscroll = LocalOverscrollFactory.current?.let { PullNoticing(it) { effect -> pulled = effect } }
        CompositionLocalProvider(LocalOverscrollFactory provides overscroll) {
            Box(RootLayerElement(this), propagateMinConstraints = true) { content() }
        }
    }

    /**
     * A list pulled past its end is shown stretched. The system does not take the stretching into
     * account when it works out which area a change inside the list covers, so everything is drawn
     * again for a change until the list is back in shape.
     */
    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        if (pulled?.isInProgress == true) invalidate() else pulled = null
    }

    override fun dispatchDraw(canvas: Canvas) {
        val compose = getChildAt(0)
        if (compose == null || !canvas.isHardwareAccelerated) return super.dispatchDraw(canvas)
        canvas.withTranslation(compose.left.toFloat(), compose.top.toFloat()) { compose.draw(this) }
    }
}

/** Has [view] recorded again when the root of the content, and with it the root layer, comes or goes. */
private data class RootLayerElement(private val view: View) : ModifierNodeElement<RootLayerNode>() {
    override fun create() = RootLayerNode(view)
    override fun update(node: RootLayerNode) = Unit
    override fun InspectorInfo.inspectableProperties() {
        name = "rootLayer"
    }
}

private class RootLayerNode(private val view: View) : Modifier.Node() {
    override fun onAttach() = view.invalidate()
    override fun onDetach() = view.invalidate()
}

/** Makes the effects of [factory] and tells [onPull] which one of them is pulled. */
private data class PullNoticing(
    private val factory: OverscrollFactory,
    private val onPull: (OverscrollEffect) -> Unit,
) : OverscrollFactory {
    override fun createOverscrollEffect(): OverscrollEffect {
        val effect = factory.createOverscrollEffect()
        val settling = SettlingNode(effect)
        return object : OverscrollEffect by effect {
            override val node: DelegatableNode get() = settling

            override fun applyToScroll(delta: Offset, source: NestedScrollSource, performScroll: (Offset) -> Offset): Offset =
                effect.applyToScroll(delta, source, performScroll).also {
                    if (effect.isInProgress) {
                        onPull(effect)
                        settling.settle()
                    }
                }

            override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
                effect.applyToFling(velocity, performFling)
                settling.settle()
            }
        }
    }
}

/**
 * Has a list drawn again in every frame until its edge effect [effect] is back in shape.
 *
 * The effect advances only when it is drawn, and it asks for its next frame by changing a state
 * during the drawing. When the list holds an Android view with Compose content of its own, such as
 * the lyrics card on Now Playing, that view reports the state changes made so far while it is
 * drawn. The layer of the list is still being recorded at that moment and does not take the
 * request, so the list stays slightly stretched. A stretched list counts as moving and takes the
 * next touch to stop itself, which left everything on it without a reaction to taps.
 */
private class SettlingNode(private val effect: OverscrollEffect) : DelegatingNode() {
    private val drawing = delegate(effect.node) as? DrawModifierNode
    private var frames: Job? = null

    fun settle() {
        if (drawing == null || !isAttached || frames?.isActive == true) return
        frames = coroutineScope.launch {
            // An effect that takes over the speed of a fling is in progress from its first drawing on.
            repeat(2) { drawInNextFrame(drawing) }
            while (effect.isInProgress) drawInNextFrame(drawing)
        }
    }

    private suspend fun drawInNextFrame(node: DrawModifierNode) {
        withFrameNanos { }
        node.invalidateDraw()
    }
}
