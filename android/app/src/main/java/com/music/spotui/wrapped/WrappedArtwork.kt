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
package com.music.spotui.wrapped

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.AppTitle
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Shared palette for the Wrapped card, its travelling border and custom tile covers. */
internal object WrappedPalette {
    val CardBase = Color(0xFF17171B)
    val CardLavender = Color(0xFFA7A8F8)
    val CardSubtitle = Color(0xFFA6A7F8)
    val PillText = Color(0xFF121212)
    val Hairline = Color(0x16FFFFFF)

    /** Multi-hue sweep stops matching the luminous border light observed in the reference. */
    val BorderSweepColors = intArrayOf(
        0x00000000,
        0x554D3CD6,
        0xE67BC4EA.toInt(),
        0xFFD2EBE0.toInt(),
        0xCC82AA2E.toInt(),
        0x00000000,
        0x444839C8,
        0xE8F6C056.toInt(),
        0xFFFBE19E.toInt(),
        0xB87AA12B.toInt(),
        0x00000000,
    )
    val BorderSweepPositions = floatArrayOf(
        0.00f,
        0.09f,
        0.18f,
        0.25f,
        0.34f,
        0.46f,
        0.58f,
        0.69f,
        0.77f,
        0.86f,
        1.00f,
    )
}

/**
 * Tileable monochrome film grain bitmap, created once per process and tiled onto card surfaces
 * via a native [BitmapShader] so high-frequency grain adds no per-frame allocation.
 */
private object WrappedGrain {
    private const val TILE_SIZE = 256

    val shader: BitmapShader by lazy {
        val pixels = IntArray(TILE_SIZE * TILE_SIZE)
        val rng = Random(20261219)
        for (i in pixels.indices) {
            val roll = rng.nextInt(100)
            pixels[i] = when {
                roll < 38 -> {
                    val alpha = 10 + rng.nextInt(26)
                    (alpha shl 24) or 0x00FFFFFF
                }
                roll < 74 -> {
                    val alpha = 10 + rng.nextInt(26)
                    alpha shl 24
                }
                else -> 0
            }
        }
        val bitmap = Bitmap.createBitmap(TILE_SIZE, TILE_SIZE, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, TILE_SIZE, 0, 0, TILE_SIZE, TILE_SIZE)
        BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    fun newPaint(alphaFraction: Float = 1f): Paint = Paint().apply {
        shader = this@WrappedGrain.shader
        alpha = (alphaFraction.coerceIn(0f, 1f) * 255f).roundToInt()
    }
}

/**
 * Draws a tapered crescent wave band with a Gaussian [BlurMaskFilter]. Works identically on all
 * supported Android API levels (API 29+) because [BlurMaskFilter] runs in offscreen software
 * rendering when producing cached bitmaps.
 */
private fun drawBlurredCrescent(
    canvas: Canvas,
    cx: Float,
    apexY: Float,
    tipY: Float,
    halfSpanX: Float,
    thicknessY: Float,
    blurRadius: Float,
    color: Int,
) {
    if (halfSpanX <= 1f || thicknessY <= 0.5f) return
    val leftX = cx - halfSpanX
    val rightX = cx + halfSpanX
    val halfThick = thicknessY * 0.5f
    // Control points sit past the apex so the quadratic Bezier passes through apexY at cx.
    val ctrlBaseY = 2f * apexY - tipY
    val path = Path().apply {
        moveTo(leftX, tipY)
        quadTo(cx, ctrlBaseY - halfThick, rightX, tipY)
        quadTo(cx, ctrlBaseY + halfThick, leftX, tipY)
        close()
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
        if (blurRadius > 0.5f) {
            maskFilter = BlurMaskFilter(blurRadius, BlurMaskFilter.Blur.NORMAL)
        }
    }
    canvas.drawPath(path, paint)
}

/** Draws a soft radial glow pool onto an offscreen canvas. */
private fun drawRadialGlow(
    canvas: Canvas,
    cx: Float,
    cy: Float,
    radius: Float,
    centerColor: Int,
    midColor: Int,
) {
    if (radius <= 1f) return
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(
            cx,
            cy,
            radius,
            intArrayOf(centerColor, midColor, 0x00000000),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP,
        )
    }
    canvas.drawCircle(cx, cy, radius, paint)
}

/**
 * Renders the hero Wrapped card's blurred atmospheric background and glowing upper and lower
 * soundwave stacks into an offscreen bitmap sized at roughly half the display dimensions.
 * Scaling the bitmap smoothly to the card bounds yields soft optical blur at zero per-frame cost.
 */
internal fun renderHeroBackdropBitmap(targetWidth: Int, targetHeight: Int): ImageBitmap {
    val scale = min(0.5f, 520f / max(1, targetWidth).toFloat())
    val w = max(64, (targetWidth * scale).roundToInt())
    val h = max(40, (targetHeight * scale).roundToInt())
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val wf = w.toFloat()
    val hf = h.toFloat()
    val cx = wf * 0.5f

    // Base deep charcoal-obsidian tone keeping the center band dark and high-contrast.
    canvas.drawColor(0xFF17171B.toInt())

    // Focused midnight-indigo corner and axis glows that keep the horizontal center quiet.
    drawRadialGlow(canvas, wf * 0.08f, hf * 0.98f, wf * 0.34f, 0x803C2E8E.toInt(), 0x22221C4E)
    drawRadialGlow(canvas, wf * 0.92f, hf * 0.98f, wf * 0.34f, 0x803C2E8E.toInt(), 0x22221C4E)
    drawRadialGlow(canvas, wf * 0.12f, hf * 0.02f, wf * 0.24f, 0x442B2264, 0x101A1734)
    drawRadialGlow(canvas, wf * 0.88f, hf * 0.02f, wf * 0.24f, 0x442B2264, 0x101A1734)
    drawRadialGlow(canvas, cx, hf * 0.99f, wf * 0.44f, 0xB84A36CC.toInt(), 0x3C2A227A)
    drawRadialGlow(canvas, cx, hf * 0.00f, wf * 0.28f, 0x884432B8.toInt(), 0x24221C62)

    // Upper wave stack: crisp luminous arches curving downward from the top center.
    // Arc T1 along the top edge.
    drawBlurredCrescent(canvas, cx, hf * 0.002f, hf * 0.095f, wf * 0.235f, hf * 0.096f, hf * 0.044f, 0xF5523EF2.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.002f, hf * 0.072f, wf * 0.185f, hf * 0.068f, hf * 0.024f, 0xFF7CD0FF.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.002f, hf * 0.044f, wf * 0.130f, hf * 0.046f, hf * 0.014f, 0xFF88B420.toInt())

    // Arc T2 below the top edge, tight arch with vivid cyan halo and olive-lime center.
    drawBlurredCrescent(canvas, cx, hf * 0.112f, hf * 0.188f, wf * 0.150f, hf * 0.074f, hf * 0.036f, 0xF05540F0.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.110f, hf * 0.170f, wf * 0.114f, hf * 0.050f, hf * 0.018f, 0xFF82D2FF.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.112f, hf * 0.146f, wf * 0.072f, hf * 0.032f, hf * 0.011f, 0xFA8AB624.toInt())

    // Arc T3: quiet faint indigo echo above the headline.
    drawBlurredCrescent(canvas, cx, hf * 0.214f, hf * 0.248f, wf * 0.074f, hf * 0.030f, hf * 0.024f, 0x6A4E44B8)

    // Lower wave stack: four lush concentric bowls rising behind and beneath "Let's go".
    // Arc B1: luminous periwinkle crescent just beneath the subtitle.
    drawBlurredCrescent(canvas, cx, hf * 0.598f, hf * 0.546f, wf * 0.100f, hf * 0.052f, hf * 0.028f, 0xE65240EE.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.596f, hf * 0.556f, wf * 0.072f, hf * 0.034f, hf * 0.015f, 0xFA88CAFF.toInt())

    // Arc B2: vivid bowl cradling the top of the "Let's go" pill.
    drawBlurredCrescent(canvas, cx, hf * 0.706f, hf * 0.614f, wf * 0.198f, hf * 0.084f, hf * 0.038f, 0xF55942F5.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.702f, hf * 0.630f, wf * 0.152f, hf * 0.058f, hf * 0.020f, 0xFF84D4FF.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.706f, hf * 0.662f, wf * 0.106f, hf * 0.042f, hf * 0.012f, 0xFF8AB81E.toInt())

    // Arc B3: wide electric-violet wings and bright cyan-lime ring passing behind the pill.
    drawBlurredCrescent(canvas, cx, hf * 0.824f, hf * 0.692f, wf * 0.318f, hf * 0.114f, hf * 0.048f, 0xFA5E46FC.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.818f, hf * 0.716f, wf * 0.252f, hf * 0.080f, hf * 0.024f, 0xFF88DCFF.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.822f, hf * 0.758f, wf * 0.180f, hf * 0.058f, hf * 0.015f, 0xFF8EBC1E.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.826f, hf * 0.790f, wf * 0.108f, hf * 0.040f, hf * 0.011f, 0xF5E6F0A8.toInt())

    // Arc B4: radiant base bowl shining directly underneath "Let's go" with warm cream-mint center.
    drawBlurredCrescent(canvas, cx, hf * 0.958f, hf * 0.788f, wf * 0.415f, hf * 0.150f, hf * 0.056f, 0xFA5642FA.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.946f, hf * 0.824f, wf * 0.332f, hf * 0.110f, hf * 0.030f, 0xFF88DEFA.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.946f, hf * 0.866f, wf * 0.246f, hf * 0.084f, hf * 0.018f, 0xFF88B41C.toInt())
    drawBlurredCrescent(canvas, cx, hf * 0.922f, hf * 0.878f, wf * 0.148f, hf * 0.062f, hf * 0.014f, 0xFFF2F6C8.toInt())

    return bitmap.asImageBitmap()
}

/**
 * Renders the bespoke square cover for the "2026 Replay" feature card in the Made for you row:
 * charcoal base with warm coral, chartreuse-lime and violet blurred ripples at the top and bottom.
 */
internal fun renderReplayCardBitmap(sizePx: Int): ImageBitmap {
    val dim = max(64, min(260, (sizePx * 0.65f).roundToInt()))
    val bitmap = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val s = dim.toFloat()
    val cx = s * 0.5f

    canvas.drawColor(0xFF1B1B1D.toInt())
    drawRadialGlow(canvas, cx, s * 0.05f, s * 0.62f, 0x7A4B7A22, 0x20352818)
    drawRadialGlow(canvas, cx, s * 0.95f, s * 0.62f, 0x7A4B7A22, 0x20352818)

    // Top warm lime-coral arches.
    drawBlurredCrescent(canvas, cx, s * 0.02f, s * 0.18f, s * 0.48f, s * 0.13f, s * 0.065f, 0xEA6CB628.toInt())
    drawBlurredCrescent(canvas, cx, s * 0.03f, s * 0.14f, s * 0.35f, s * 0.085f, s * 0.042f, 0xF2F07D64.toInt())
    drawBlurredCrescent(canvas, cx, s * 0.17f, s * 0.28f, s * 0.32f, s * 0.095f, s * 0.052f, 0xE078C434.toInt())
    drawBlurredCrescent(canvas, cx, s * 0.18f, s * 0.26f, s * 0.22f, s * 0.064f, s * 0.030f, 0xEEF48B70.toInt())
    drawBlurredCrescent(canvas, cx, s * 0.29f, s * 0.35f, s * 0.17f, s * 0.052f, s * 0.036f, 0xB27FC43C.toInt())

    // Bottom warm lime-coral bowls.
    drawBlurredCrescent(canvas, cx, s * 0.71f, s * 0.65f, s * 0.17f, s * 0.052f, s * 0.036f, 0xB27FC43C.toInt())
    drawBlurredCrescent(canvas, cx, s * 0.83f, s * 0.72f, s * 0.32f, s * 0.095f, s * 0.052f, 0xE078C434.toInt())
    drawBlurredCrescent(canvas, cx, s * 0.82f, s * 0.74f, s * 0.22f, s * 0.064f, s * 0.030f, 0xEEF48B70.toInt())
    drawBlurredCrescent(canvas, cx, s * 0.98f, s * 0.82f, s * 0.48f, s * 0.13f, s * 0.065f, 0xEA6CB628.toInt())
    drawBlurredCrescent(canvas, cx, s * 0.97f, s * 0.86f, s * 0.35f, s * 0.085f, s * 0.042f, 0xF2F07D64.toInt())

    return bitmap.asImageBitmap()
}

/**
 * Renders the bespoke square cover for the "Your 2026 Story" feature card: charcoal base framed
 * by electric indigo, cyan and warm gold corner ripples.
 */
internal fun renderStoryCardBitmap(sizePx: Int): ImageBitmap {
    val dim = max(64, min(260, (sizePx * 0.65f).roundToInt()))
    val bitmap = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val s = dim.toFloat()

    canvas.drawColor(0xFF17171C.toInt())
    // Edge-hugging corner auroras keep the center quiet behind icons or titles.
    drawRadialGlow(canvas, s * 0.96f, s * 0.04f, s * 0.56f, 0xDC5543E8.toInt(), 0x483B7AC8)
    drawRadialGlow(canvas, s * 0.94f, s * 0.04f, s * 0.28f, 0xE87CD4FC.toInt(), 0x4A85B630)
    drawRadialGlow(canvas, s * 0.04f, s * 0.96f, s * 0.58f, 0xDC5240E2.toInt(), 0x443D7AC8)
    drawRadialGlow(canvas, s * 0.06f, s * 0.94f, s * 0.30f, 0xEEF4C258.toInt(), 0x557AC8E8)

    return bitmap.asImageBitmap()
}

/**
 * Draws the hero card's cached backdrop bitmap, subtle entrance reveal transform, full-resolution
 * film grain overlay, static resting hairline, and the one-shot travelling gradient border light.
 */
internal fun Modifier.wrappedHeroSurface(
    waveProgress: () -> Float,
): Modifier = drawWithCache {
    val w = size.width.roundToInt().coerceAtLeast(1)
    val h = size.height.roundToInt().coerceAtLeast(1)
    val backdrop = renderHeroBackdropBitmap(w, h)
    val grainPaint = WrappedGrain.newPaint(alphaFraction = 0.95f)
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val fullRect = RectF(0f, 0f, size.width, size.height)

    onDrawBehind {
        val wave = waveProgress().coerceIn(0f, 1f)
        // Subtle scale bloom on first appearance; settled state draws 1:1 with zero transform cost.
        val zoom = 0.94f + 0.06f * wave
        val alpha = 0.45f + 0.55f * wave
        drawRect(WrappedPalette.CardBase)
        scale(scaleX = zoom, scaleY = zoom, pivot = Offset(cx, cy)) {
            drawImage(
                image = backdrop,
                dstSize = IntSize(w, h),
                alpha = alpha,
            )
        }
        drawIntoCanvas { canvas ->
            canvas.nativeCanvas.drawRect(fullRect, grainPaint)
        }
    }
}

/**
 * Draws the thin resting hairline and, during the one-shot entrance flourish, the travelling
 * multi-hue gradient light around the rounded card perimeter.
 */
internal fun Modifier.wrappedHeroBorderOverlay(
    cornerRadiusDp: Float,
    borderProgress: () -> Float,
): Modifier = drawWithCache {
    val cornerPx = cornerRadiusDp.dp.toPx()
    val borderStrokePx = 2.5.dp.toPx()
    val hairlinePx = 0.8.dp.toPx()
    val glowStrokePx = 5.4.dp.toPx()
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f

    val sweepShader = SweepGradient(
        cx,
        cy,
        WrappedPalette.BorderSweepColors,
        WrappedPalette.BorderSweepPositions,
    )
    val shaderMatrix = Matrix()
    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = borderStrokePx
        shader = sweepShader
    }
    val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = glowStrokePx
        shader = sweepShader
    }
    val borderRect = RectF(
        borderStrokePx * 0.5f,
        borderStrokePx * 0.5f,
        size.width - borderStrokePx * 0.5f,
        size.height - borderStrokePx * 0.5f,
    )
    val innerCorner = (cornerPx - borderStrokePx * 0.5f).coerceAtLeast(0f)

    onDrawWithContent {
        drawContent()
        // Subtle resting hairline defines the dark card edge cleanly once the sweep finishes.
        drawRoundRect(
            color = WrappedPalette.Hairline,
            topLeft = Offset(hairlinePx * 0.5f, hairlinePx * 0.5f),
            size = Size(size.width - hairlinePx, size.height - hairlinePx),
            cornerRadius = CornerRadius(cornerPx, cornerPx),
            style = Stroke(width = hairlinePx),
        )
        val p = borderProgress()
        val envelope = borderSweepEnvelope(p)
        if (envelope > 0.004f) {
            // Sweeps ~330 degrees clockwise across the 3.4s flourish, matching the video motion.
            val angleDeg = -125f + 335f * p
            shaderMatrix.setRotate(angleDeg, cx, cy)
            sweepShader.setLocalMatrix(shaderMatrix)
            glowPaint.alpha = (envelope * 0.32f * 255f).roundToInt()
            borderPaint.alpha = (envelope * 255f).roundToInt()
            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                native.drawRoundRect(borderRect, innerCorner, innerCorner, glowPaint)
                native.drawRoundRect(borderRect, innerCorner, innerCorner, borderPaint)
            }
        }
    }
}

/**
 * Smooth amplitude envelope for the one-shot card border light sweep: fades in over the first
 * 14%, holds luminous through 78%, and eases smoothly down to zero by 100%.
 */
internal fun borderSweepEnvelope(progress: Float): Float {
    val p = progress.coerceIn(0f, 1f)
    if (p <= 0f || p >= 1f) return 0f
    return when {
        p < 0.14f -> {
            val t = p / 0.14f
            sin(t * PI * 0.5).toFloat()
        }
        p > 0.78f -> {
            val t = (1f - p) / 0.22f
            sin(t * PI * 0.5).toFloat()
        }
        else -> 1f
    }
}

/** Square 48 dp shortcut cover for "Your Wrapped": dark rippled backdrop with metallic year type. */
@Composable
internal fun YourWrappedTileCover(year: Int) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val dim = max(48, size.width.roundToInt())
                val backdrop = renderHeroBackdropBitmap(dim * 2, dim * 2)
                val grainPaint = WrappedGrain.newPaint(alphaFraction = 0.85f)
                val fullRect = RectF(0f, 0f, size.width, size.height)
                onDrawBehind {
                    drawImage(backdrop, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
                    drawIntoCanvas { it.nativeCanvas.drawRect(fullRect, grainPaint) }
                }
            },
    ) {
        Text(
            text = year.toString(),
            style = TextStyle(
                fontFamily = AppTitle,
                fontWeight = FontWeight.Black,
                fontSize = 15.sp,
                letterSpacing = (-0.9).sp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFFF6DF88),
                        Color(0xFF9EE0FF),
                        Color(0xFFACA7FF),
                    ),
                ),
            ),
            maxLines = 1,
        )
    }
}

/**
 * Square 48 dp shortcut cover for "Your Replay": dark iridescent corner wisps and a clean
 * rising-bars listening emblem drawn in Compose.
 */
@Composable
internal fun YourReplayTileCover() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithCache {
                val dim = max(48, size.width.roundToInt())
                val backdrop = renderStoryCardBitmap(dim * 2)
                val grainPaint = WrappedGrain.newPaint(alphaFraction = 0.85f)
                val fullRect = RectF(0f, 0f, size.width, size.height)
                onDrawBehind {
                    drawImage(backdrop, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
                    drawIntoCanvas { it.nativeCanvas.drawRect(fullRect, grainPaint) }
                    drawReplayBarsGlyph(Color(0xFFABA9FF))
                }
            },
    )
}

/** Draws a crisp three-bar listening chart emblem centered inside a shortcut tile cover. */
private fun DrawScope.drawReplayBarsGlyph(color: Color) {
    val barWidth = size.width * 0.115f
    val gap = size.width * 0.085f
    val totalWidth = barWidth * 3f + gap * 2f
    val startX = (size.width - totalWidth) * 0.5f
    val baselineY = size.height * 0.70f
    val heights = floatArrayOf(size.height * 0.24f, size.height * 0.42f, size.height * 0.32f)
    val radius = CornerRadius(barWidth * 0.45f, barWidth * 0.45f)
    for (i in heights.indices) {
        val x = startX + i * (barWidth + gap)
        val h = heights[i]
        drawRoundRect(
            color = color,
            topLeft = Offset(x, baselineY - h),
            size = Size(barWidth, h),
            cornerRadius = radius,
        )
    }
}

/** Bespoke square feature cover for "2026 Replay" in the Made for you carousel. */
@Composable
internal fun ReplayFeatureCover(year: Int, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.drawWithCache {
            val dim = max(96, size.width.roundToInt())
            val backdrop = renderReplayCardBitmap(dim)
            val grainPaint = WrappedGrain.newPaint(alphaFraction = 0.9f)
            val fullRect = RectF(0f, 0f, size.width, size.height)
            onDrawBehind {
                drawImage(backdrop, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
                drawIntoCanvas { it.nativeCanvas.drawRect(fullRect, grainPaint) }
            }
        },
    ) {
        Text(
            text = Lang.t("{}\nReplay").replace("{}", year.toString()),
            color = Color(0xFFD5EE74),
            fontFamily = AppTitle,
            fontWeight = FontWeight.Black,
            fontSize = 23.sp,
            lineHeight = 25.5.sp,
            letterSpacing = (-0.5).sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

/** Bespoke square feature cover for "Your 2026 Story" in the Made for you carousel. */
@Composable
internal fun StoryFeatureCover(year: Int, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.drawWithCache {
            val dim = max(96, size.width.roundToInt())
            val backdrop = renderStoryCardBitmap(dim)
            val grainPaint = WrappedGrain.newPaint(alphaFraction = 0.9f)
            val fullRect = RectF(0f, 0f, size.width, size.height)
            onDrawBehind {
                drawImage(backdrop, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
                drawIntoCanvas { it.nativeCanvas.drawRect(fullRect, grainPaint) }
            }
        },
    ) {
        Text(
            text = Lang.t("Your {}\nStory").replace("{}", year.toString()),
            color = WrappedPalette.CardLavender,
            fontFamily = AppTitle,
            fontWeight = FontWeight.Black,
            fontSize = 21.sp,
            lineHeight = 24.sp,
            letterSpacing = (-0.5).sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

/** Fallback portrait artwork for a top artist without a cached photo. */
@Composable
internal fun ArtistPortraitFallback(name: String, modifier: Modifier = Modifier) {
    val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString().orEmpty()
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.drawWithCache {
            val dim = max(96, size.width.roundToInt())
            val backdrop = renderStoryCardBitmap(dim)
            val grainPaint = WrappedGrain.newPaint(alphaFraction = 0.85f)
            val fullRect = RectF(0f, 0f, size.width, size.height)
            onDrawBehind {
                drawImage(backdrop, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
                drawIntoCanvas { it.nativeCanvas.drawRect(fullRect, grainPaint) }
            }
        },
    ) {
        Text(
            text = initial,
            color = WrappedPalette.CardLavender.copy(alpha = 0.85f),
            fontFamily = AppTitle,
            fontWeight = FontWeight.Black,
            fontSize = 42.sp,
        )
    }
}
