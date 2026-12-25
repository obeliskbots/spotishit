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

import android.os.Build
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroSurface

/** Whether the glass shows what lies behind it blurred, which Android can do since version 12. */
private val blurs = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/** How far the glass blurs what lies behind it. */
private val BlurRadius = 22.dp

/** The content that panes of glass float over, recorded by [glassBackdrop] while it is drawn. */
@Stable
internal class GlassBackdrop(val layer: GraphicsLayer) {
    /** The top left corner of the content in the window. */
    var origin by mutableStateOf(Offset.Zero)
}

@Composable
internal fun rememberGlassBackdrop(): GlassBackdrop {
    val layer = rememberGraphicsLayer()
    return remember(layer) { GlassBackdrop(layer) }
}

/** Draws the content through the layer of [backdrop], which the glass above it samples. */
internal fun Modifier.glassBackdrop(backdrop: GlassBackdrop): Modifier = this
    .onPlaced { backdrop.origin = it.positionInRoot() }
    .drawWithContent {
        backdrop.layer.record { this@drawWithContent.drawContent() }
        drawLayer(backdrop.layer)
    }

/**
 * The part of a [backdrop] below one or more panes of glass. It is blurred once for all of them
 * ([glassArea]), and each pane shows its own part of it ([glassPane]).
 */
@Stable
internal class GlassArea(val backdrop: GlassBackdrop, val blurred: GraphicsLayer) {
    /** The top left corner of the area in the window. */
    var origin by mutableStateOf(Offset.Zero)
}

@Composable
internal fun rememberGlassArea(backdrop: GlassBackdrop): GlassArea {
    val blurred = rememberGraphicsLayer()
    return remember(backdrop, blurred) { GlassArea(backdrop, blurred) }
}

/** Marks the element that spans [area]. Its panes are inside it, or it is the only pane itself. */
internal fun Modifier.glassArea(area: GlassArea): Modifier = if (!blurs) this else this
    .onPlaced { area.origin = it.positionInRoot() }
    .drawWithCache {
        val blur = BlurRadius.toPx()
        val pad = blur * 2f
        val page = AppBackground
        val picture = IntSize((size.width + pad * 2f).toInt(), (size.height + pad * 2f).toInt())
        area.blurred.renderEffect = BlurEffect(blur, blur, TileMode.Clamp)
        onDrawBehind {
            val shift = area.origin - area.backdrop.origin
            area.blurred.record(picture) {
                // The backdrop has no background of its own, so the page colour is laid first.
                drawRect(page)
                translate(pad - shift.x, pad - shift.y) { drawLayer(area.backdrop.layer) }
            }
        }
    }

/** The colour that [glassPane] lays over the glass. */
internal fun glassTint(): Color = ZiroSurface.copy(alpha = if (blurs) 0.36f else 0.94f)

/**
 * Draws a pane of frosted glass in [shape] behind the element: a blurred view of what lies behind
 * it, [tint] over that ([glassTint]), a soft sheen, and a light rim that is brighter along the top.
 * Versions before Android 12 draw a nearly solid fill instead of the blurred view.
 */
@Composable
internal fun Modifier.glassPane(area: GlassArea, shape: CornerBasedShape, elevation: Dp, tint: () -> Color): Modifier {
    var origin by remember { mutableStateOf(Offset.Zero) }
    return this
        .onGloballyPositioned { origin = it.positionInRoot() }
        .shadow(elevation, shape, clip = false, ambientColor = Color.Black, spotColor = Color.Black)
        .drawWithCache {
            val radius = shape.topStart.toPx(size, this)
            val stroke = 1.dp.toPx()
            val pad = BlurRadius.toPx() * 2f
            val page = AppBackground
            val outline = Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(radius))) }
            val sheen = Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.13f), Color.White.copy(alpha = 0.02f), Color.Transparent),
                endY = size.height * 0.7f,
            )
            val rim = Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.42f), Color.White.copy(alpha = 0.1f), Color.White.copy(alpha = 0.2f)),
            )
            onDrawBehind {
                clipPath(outline) {
                    if (blurs) {
                        val shift = origin - area.origin
                        translate(-pad - shift.x, -pad - shift.y) { drawLayer(area.blurred) }
                    } else {
                        drawRect(page)
                    }
                    drawRect(tint())
                    drawRect(sheen)
                }
                drawRoundRect(
                    rim,
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size(size.width - stroke, size.height - stroke),
                    cornerRadius = CornerRadius(radius - stroke / 2f),
                    style = Stroke(stroke),
                )
            }
        }
}
