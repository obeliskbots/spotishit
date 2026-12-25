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

import android.graphics.RenderNode
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/**
 * For a part of the screen that moves by itself, such as the playing bars or a progress line: when
 * it changes, only its own area is drawn again.
 *
 * Compose records such a part in a layer of its own, but gives that layer no bounds, so the system
 * has to assume that a change can show anywhere and draws the whole view (see [PartialComposeView]).
 * Here the layer is held by a node with bounds: the size of the part and [room] on every side of it,
 * for a glow or anything else drawn past its edges. What reaches further than that is cut off.
 * Android 9 and older draw as without it.
 */
fun Modifier.redrawnAlone(room: Dp = 0.dp): Modifier =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) this else then(BoundedElement(room)).graphicsLayer()

@RequiresApi(Build.VERSION_CODES.Q)
private data class BoundedElement(private val room: Dp) : ModifierNodeElement<BoundedNode>() {
    override fun create() = BoundedNode(room)
    override fun update(node: BoundedNode) {
        node.room = room
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "redrawnAlone"
        properties["room"] = room
    }
}

/** Draws the content through a node that ends [room] outside the bounds of the element. */
@RequiresApi(Build.VERSION_CODES.Q)
private class BoundedNode(var room: Dp) : Modifier.Node(), DrawModifierNode {
    private val bounds = RenderNode("bounds").apply { isForceDarkAllowed = false }

    override fun ContentDrawScope.draw() {
        val target = drawContext.canvas
        if (!target.nativeCanvas.isHardwareAccelerated) return drawContent()
        val edge = room.roundToPx()
        bounds.setPosition(-edge, -edge, ceil(size.width).toInt() + edge, ceil(size.height).toInt() + edge)
        val canvas = Canvas(bounds.beginRecording())
        canvas.translate(edge.toFloat(), edge.toFloat())
        drawContext.canvas = canvas
        try {
            drawContent()
        } finally {
            bounds.endRecording()
            drawContext.canvas = target
        }
        target.nativeCanvas.drawRenderNode(bounds)
    }

    override fun onDetach() = bounds.discardDisplayList()
}
