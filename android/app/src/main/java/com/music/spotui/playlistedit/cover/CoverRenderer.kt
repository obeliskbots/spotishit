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

package com.music.spotui.playlistedit.cover

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.music.spotui.ui.theme.AppFonts
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Draws a [CoverDesign] onto an Android canvas. The editor uses it for the on-screen cover and the
 * panel previews, and Save uses it to render the uploaded picture, so what the listener sees is
 * what is saved. Every size is derived from the side length it is asked to draw at.
 *
 * An instance keeps small caches and is meant for one thread; the export creates its own.
 */
internal class CoverRenderer(context: Context) {
    private val app = context.applicationContext
    private val faces = HashMap<CoverFont, Typeface>()
    private val layouts = object : LinkedHashMap<TextKey, StaticLayout>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TextKey, StaticLayout>?) = size > 48
    }
    private val shapes = HashMap<StickerShape, Path>()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val emojiPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val matrix = Matrix()
    private val bounds = Rect()
    private var grain: Bitmap? = null

    /** The cached text layout of one text layer at one size. */
    private data class TextKey(
        val text: String,
        val font: CoverFont,
        val color: Int,
        val align: CoverAlign,
        val shadow: Boolean,
        val boxed: Boolean,
        val quarterPx: Int,
        val widthPx: Int,
    )

    /** The measured parts of a label at one size. */
    private class LabelGeometry(
        val text: String,
        val textWidth: Float,
        val width: Float,
        val height: Float,
        val tail: Float,
        val baseline: Float,
    )

    // ── Fonts ─────────────────────────────────────────────────────────

    /** The Android typeface for [font]. Families the system lacks fall back to its default. */
    fun typeface(font: CoverFont): Typeface = faces.getOrPut(font) {
        when (font) {
            CoverFont.HEAVY -> AppFonts.montserrat(app, 900)
            CoverFont.BOLD -> AppFonts.montserrat(app, 700)
            CoverFont.CLEAN -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
            CoverFont.CLASSIC -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            CoverFont.NARROW -> Typeface.create("sans-serif-condensed", Typeface.BOLD)
            CoverFont.MONO -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            CoverFont.LIGHT -> Typeface.create("sans-serif-light", Typeface.NORMAL)
            CoverFont.SCRIPT -> Typeface.create("cursive", Typeface.BOLD)
        }
    }

    /** The typeface each label style uses. */
    fun labelFont(style: LabelStyle): CoverFont = when (style) {
        LabelStyle.PILL, LabelStyle.OUTLINE -> CoverFont.BOLD
        LabelStyle.STAMP, LabelStyle.RIBBON -> CoverFont.HEAVY
        LabelStyle.TAPE -> CoverFont.MONO
        LabelStyle.NEON -> CoverFont.SCRIPT
    }

    // ── Whole cover ───────────────────────────────────────────────────

    /** Draws [design] into the square from 0 to [side] on [canvas]. */
    fun draw(canvas: Canvas, side: Float, design: CoverDesign, assets: Map<String, Bitmap>) {
        drawBackground(canvas, side, design.background)
        for (layer in design.layers) drawLayer(canvas, side, layer, assets)
    }

    /** Renders [design] as a square bitmap of [px] pixels, for upload. */
    fun render(design: CoverDesign, assets: Map<String, Bitmap>, px: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        draw(Canvas(bitmap), px.toFloat(), design, assets)
        return bitmap
    }

    /**
     * [design] with every text layer's size fitted to its text, so a title of any length starts as
     * large as the cover allows.
     */
    fun fitTitles(design: CoverDesign): CoverDesign = design.copy(
        layers = design.layers.map { layer -> if (layer is TextLayer && layer.text.isNotBlank()) fitText(layer) else layer },
    )

    /** [layer] with the largest size at which its text fits within its width and 62 % of the cover's height. */
    fun fitText(layer: TextLayer): TextLayer {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = typeface(layer.font)
            textSize = 100f
        }
        val fitted = CoverMath.fitTextSize(
            text = layer.text,
            maxWidth = layer.width,
            maxHeight = 0.62f,
            lineHeight = paint.fontSpacing / 100f,
            measure = { paint.measureText(it) / 100f },
            largest = 0.22f,
            smallest = 0.06f,
        )
        return layer.copy(size = fitted)
    }

    /** [layer] made smaller when a word of its text no longer fits its width; never made larger. */
    fun shrinkToFit(layer: TextLayer): TextLayer {
        if (layer.text.isBlank()) return layer
        val fitted = fitText(layer)
        return if (fitted.size < layer.size) layer.copy(size = fitted.size) else layer
    }

    // ── Background ────────────────────────────────────────────────────

    /** Draws [bg] into the square from 0 to [side]. */
    fun drawBackground(canvas: Canvas, side: Float, bg: CoverBackground) {
        val colors = bg.colors.ifEmpty { listOf(CoverPresets.INK) }
        fill.shader = null
        fill.color = colors[0]
        if (colors.size == 1 || bg.kind == BackgroundKind.SOLID) {
            canvas.drawRect(0f, 0f, side, side, fill)
        } else {
            when (bg.kind) {
                BackgroundKind.LINEAR -> {
                    val rad = Math.toRadians(bg.angle.toDouble())
                    val dx = cos(rad).toFloat()
                    val dy = sin(rad).toFloat()
                    val half = side / 2f * (abs(dx) + abs(dy))
                    val c = side / 2f
                    fill.shader = LinearGradient(c - dx * half, c - dy * half, c + dx * half, c + dy * half, colors.toIntArray(), null, Shader.TileMode.CLAMP)
                    canvas.drawRect(0f, 0f, side, side, fill)
                }
                BackgroundKind.RADIAL -> {
                    fill.shader = RadialGradient(side * 0.5f, side * 0.4f, side * 0.86f, colors.toIntArray(), null, Shader.TileMode.CLAMP)
                    canvas.drawRect(0f, 0f, side, side, fill)
                }
                BackgroundKind.GLOW -> {
                    canvas.drawRect(0f, 0f, side, side, fill)
                    colors.drop(1).forEachIndexed { i, c ->
                        val spot = GLOW_SPOTS[i % GLOW_SPOTS.size]
                        val clear = c and 0x00FFFFFF
                        fill.shader = RadialGradient(
                            spot[0] * side,
                            spot[1] * side,
                            spot[2] * side,
                            intArrayOf(c, (c and 0x00FFFFFF) or (0x8C shl 24), clear),
                            floatArrayOf(0f, 0.45f, 1f),
                            Shader.TileMode.CLAMP,
                        )
                        canvas.drawRect(0f, 0f, side, side, fill)
                    }
                }
                BackgroundKind.SOLID -> Unit
            }
            fill.shader = null
        }
        if (bg.grain) drawGrain(canvas, side)
    }

    private fun drawGrain(canvas: Canvas, side: Float) {
        val tile = grain ?: Bitmap.createBitmap(GRAIN_TILE, GRAIN_TILE, Bitmap.Config.ARGB_8888).also { bitmap ->
            val random = java.util.Random(11)
            val pixels = IntArray(GRAIN_TILE * GRAIN_TILE) {
                val v = random.nextInt(256)
                val a = 12 + random.nextInt(30)
                (a shl 24) or (v shl 16) or (v shl 8) or v
            }
            bitmap.setPixels(pixels, 0, GRAIN_TILE, 0, 0, GRAIN_TILE, GRAIN_TILE)
            grain = bitmap
        }
        val shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        // The grain keeps the same size relative to the cover at every resolution.
        val k = side / EXPORT_REFERENCE
        matrix.setScale(k, k)
        shader.setLocalMatrix(matrix)
        fill.shader = shader
        canvas.drawRect(0f, 0f, side, side, fill)
        fill.shader = null
    }

    // ── Layers ────────────────────────────────────────────────────────

    /** Draws [layer] at its place on a cover of [side] pixels. */
    fun drawLayer(canvas: Canvas, side: Float, layer: CoverLayer, assets: Map<String, Bitmap>) {
        val t = layer.transform
        canvas.save()
        canvas.translate(t.x * side, t.y * side)
        canvas.rotate(t.rotation)
        // Content is drawn at its scaled size rather than through a canvas scale, so text, emoji and
        // shadows are rasterised sharply and look the same on screen and in the export.
        drawContent(canvas, side * t.scale, layer, assets)
        canvas.restore()
    }

    /** Draws [layer]'s content centred on the canvas origin, at the size it has on a cover of [side] pixels. */
    fun drawContent(canvas: Canvas, side: Float, layer: CoverLayer, assets: Map<String, Bitmap>) {
        if (side <= 0f) return
        when (layer) {
            is TextLayer -> drawText(canvas, side, layer)
            is ImageLayer -> drawImage(canvas, side, layer, assets)
            is StickerLayer -> if (layer.isEmoji) drawEmoji(canvas, side, layer) else drawShape(canvas, side, layer.shape, layer.color, layer.size)
            is LabelLayer -> drawLabel(canvas, side, layer)
        }
    }

    /**
     * Draws [layer]'s content centred in a [width] by [height] cell, as large as fits within
     * [fill] of the cell's height and 90 % of its width. Used for the panel previews.
     */
    fun drawFitted(canvas: Canvas, width: Float, height: Float, layer: CoverLayer, assets: Map<String, Bitmap>, fill: Float = 0.62f) {
        val (lw, lh) = size(layer)
        if (lw <= 0f || lh <= 0f) return
        val side = min(width * 0.9f / lw, height * fill / lh)
        canvas.save()
        canvas.translate(width / 2f, height / 2f)
        drawContent(canvas, side, layer, assets)
        canvas.restore()
    }

    /** A layer's natural width and height, at scale 1, as fractions of the cover's side. */
    fun size(layer: CoverLayer): Pair<Float, Float> = when (layer) {
        is TextLayer -> textBox(textLayout(layer, MEASURE_SIDE), layer, MEASURE_SIDE).let { it.width() / MEASURE_SIDE to it.height() / MEASURE_SIDE }
        is ImageLayer -> {
            val aspect = CoverMath.shapeAspect(layer.shape, layer.aspect)
            layer.width to layer.width / aspect
        }
        is StickerLayer -> if (layer.isEmoji) {
            setEmoji(layer, MEASURE_SIDE)
            val fm = emojiPaint.fontMetrics
            emojiPaint.measureText(layer.emoji) / MEASURE_SIDE to (fm.descent - fm.ascent) / MEASURE_SIDE
        } else {
            layer.size to layer.size
        }
        is LabelLayer -> labelGeometry(layer, MEASURE_SIDE).let { it.width / MEASURE_SIDE to it.height / MEASURE_SIDE }
    }

    // ── Text ──────────────────────────────────────────────────────────

    private fun textLayout(layer: TextLayer, side: Float): StaticLayout {
        val quarter = (layer.size * side * 4f).roundToInt().coerceAtLeast(4)
        val widthPx = (layer.width * side).roundToInt().coerceAtLeast(1)
        val key = TextKey(layer.text, layer.font, layer.color, layer.align, layer.shadow, layer.boxed, quarter, widthPx)
        layouts[key]?.let { return it }
        val sizePx = quarter / 4f
        // Each layout keeps its own paint, because a cached layout draws with the paint it was built with.
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = typeface(layer.font)
            textSize = sizePx
            color = if (layer.boxed) CoverColor.readableOn(layer.color) else layer.color
            if (layer.shadow && !layer.boxed) setShadowLayer(sizePx * 0.12f, 0f, sizePx * 0.045f, SHADOW)
        }
        val text = layer.text.ifEmpty { " " }
        val alignment = when (layer.align) {
            CoverAlign.LEFT -> Layout.Alignment.ALIGN_NORMAL
            CoverAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
            CoverAlign.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, widthPx)
            .setAlignment(alignment)
            .setIncludePad(false)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setLineSpacing(0f, 1f)
            .build()
        layouts[key] = layout
        return layout
    }

    /** The tight box around a text layout's lines, widened by the block padding when boxed. */
    private fun textBox(layout: StaticLayout, layer: TextLayer, side: Float): RectF {
        var left = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        for (i in 0 until layout.lineCount) {
            left = min(left, layout.getLineLeft(i))
            right = max(right, layout.getLineRight(i))
        }
        if (left > right) {
            left = 0f
            right = 0f
        }
        val sizePx = layer.size * side
        val padX = if (layer.boxed) sizePx * BOX_PAD_X else 0f
        val padY = if (layer.boxed) sizePx * BOX_PAD_Y else 0f
        return RectF(left - padX, -padY, right + padX, layout.height + padY)
    }

    private fun drawText(canvas: Canvas, side: Float, layer: TextLayer) {
        if (layer.text.isBlank()) return
        val layout = textLayout(layer, side)
        val box = textBox(layout, layer, side)
        canvas.save()
        canvas.translate(-box.centerX(), -box.centerY())
        if (layer.boxed) {
            val sizePx = layer.size * side
            val padX = sizePx * BOX_PAD_X
            val padY = sizePx * BOX_PAD_Y
            val radius = sizePx * 0.22f
            val blocks = Path()
            for (i in 0 until layout.lineCount) {
                val l = layout.getLineLeft(i)
                val r = layout.getLineRight(i)
                if (r - l < 1f) continue
                blocks.addRoundRect(
                    RectF(l - padX, layout.getLineTop(i) - padY, r + padX, layout.getLineBottom(i) + padY),
                    radius,
                    radius,
                    Path.Direction.CW,
                )
            }
            fill.color = layer.color
            if (layer.shadow) fill.setShadowLayer(sizePx * 0.14f, 0f, sizePx * 0.05f, SHADOW)
            canvas.drawPath(blocks, fill)
            fill.clearShadowLayer()
        }
        layout.draw(canvas)
        canvas.restore()
    }

    // ── Pictures ──────────────────────────────────────────────────────

    private fun drawImage(canvas: Canvas, side: Float, layer: ImageLayer, assets: Map<String, Bitmap>) {
        val aspect = CoverMath.shapeAspect(layer.shape, layer.aspect)
        val w = layer.width * side
        val h = w / aspect
        val rect = RectF(-w / 2f, -h / 2f, w / 2f, h / 2f)
        val outline = imagePath(layer.shape, rect)
        if (layer.shadow) {
            fill.color = Color.BLACK
            fill.setShadowLayer(side * 0.035f, 0f, side * 0.012f, 0x8C000000.toInt())
            canvas.drawPath(outline, fill)
            fill.clearShadowLayer()
        }
        val bitmap = assets[layer.asset]
        if (bitmap != null && !bitmap.isRecycled) {
            // A bitmap shader drawn through the shape keeps the cut edges smooth on every canvas,
            // where a clip would leave them jagged in the software-rendered export.
            val crop = CoverMath.cropRect(bitmap.width, bitmap.height, aspect)
            val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            matrix.setRectToRect(
                RectF(crop[0].toFloat(), crop[1].toFloat(), crop[2].toFloat(), crop[3].toFloat()),
                rect,
                Matrix.ScaleToFit.FILL,
            )
            shader.setLocalMatrix(matrix)
            picture.shader = shader
            canvas.drawPath(outline, picture)
            picture.shader = null
        } else {
            fill.color = 0x33FFFFFF
            canvas.drawPath(outline, fill)
        }
        if (layer.outline) {
            stroke.color = CoverPresets.WHITE
            stroke.strokeWidth = side * 0.012f
            canvas.drawPath(outline, stroke)
        }
    }

    /** The outline of a picture cut to [shape] inside [rect]. */
    fun imagePath(shape: ImageShape, rect: RectF): Path {
        val path = Path()
        when (shape) {
            ImageShape.ORIGINAL -> path.addRect(rect, Path.Direction.CW)
            ImageShape.ROUNDED -> {
                val r = min(rect.width(), rect.height()) * 0.12f
                path.addRoundRect(rect, r, r, Path.Direction.CW)
            }
            ImageShape.CIRCLE -> path.addOval(rect, Path.Direction.CW)
            ImageShape.ARCH -> {
                val w = rect.width()
                path.moveTo(rect.left, rect.bottom)
                path.lineTo(rect.left, rect.top + w / 2f)
                path.arcTo(RectF(rect.left, rect.top, rect.right, rect.top + w), 180f, 180f, false)
                path.lineTo(rect.right, rect.bottom)
                path.close()
            }
            ImageShape.HEART -> path.set(fitted(StickerShape.HEART, rect))
            ImageShape.STAR -> path.set(fitted(StickerShape.STAR, rect))
            ImageShape.BLOB -> path.set(fitted(StickerShape.BLOB, rect))
        }
        return path
    }

    private fun fitted(shape: StickerShape, rect: RectF): Path {
        val out = Path()
        val m = Matrix()
        m.setRectToRect(RectF(-UNIT / 2f, -UNIT / 2f, UNIT / 2f, UNIT / 2f), rect, Matrix.ScaleToFit.FILL)
        unitShape(shape).transform(m, out)
        return out
    }

    // ── Stickers ──────────────────────────────────────────────────────

    private fun setEmoji(layer: StickerLayer, side: Float) {
        emojiPaint.textSize = layer.size * side
        emojiPaint.color = Color.BLACK
    }

    private fun drawEmoji(canvas: Canvas, side: Float, layer: StickerLayer) {
        setEmoji(layer, side)
        val width = emojiPaint.measureText(layer.emoji)
        val fm = emojiPaint.fontMetrics
        canvas.drawText(layer.emoji, -width / 2f, -(fm.ascent + fm.descent) / 2f, emojiPaint)
    }

    /** Draws the vector [shape] filled with [color], [size] of [side] across, centred on the origin. */
    fun drawShape(canvas: Canvas, side: Float, shape: StickerShape, color: Int, size: Float) {
        val k = size * side / UNIT
        fill.color = color
        canvas.save()
        canvas.scale(k, k)
        canvas.drawPath(unitShape(shape), fill)
        canvas.restore()
    }

    private fun unitShape(shape: StickerShape): Path = shapes.getOrPut(shape) { StickerPaths.build(shape) }

    // ── Labels ────────────────────────────────────────────────────────

    private fun labelGeometry(layer: LabelLayer, side: Float): LabelGeometry {
        val fs = layer.size * side
        labelPaint.typeface = typeface(labelFont(layer.style))
        labelPaint.textSize = fs
        labelPaint.letterSpacing = when (layer.style) {
            LabelStyle.STAMP -> 0.16f
            LabelStyle.RIBBON -> 0.08f
            LabelStyle.TAPE -> 0.04f
            else -> 0.01f
        }
        labelPaint.clearShadowLayer()
        val text = when (layer.style) {
            LabelStyle.STAMP, LabelStyle.RIBBON, LabelStyle.TAPE -> layer.text.uppercase()
            else -> layer.text
        }.ifEmpty { " " }
        val textWidth = labelPaint.measureText(text)
        val padX = when (layer.style) {
            LabelStyle.STAMP -> 0.72f
            LabelStyle.TAPE -> 0.85f
            LabelStyle.NEON -> 0.8f
            LabelStyle.RIBBON -> 0.6f
            else -> 0.88f
        } * fs
        val padY = (if (layer.style == LabelStyle.STAMP) 0.55f else 0.44f) * fs
        val tail = if (layer.style == LabelStyle.RIBBON) 0.75f * fs else 0f
        labelPaint.getTextBounds("H", 0, 1, bounds)
        val capHeight = -bounds.top.toFloat()
        return LabelGeometry(text, textWidth, textWidth + 2f * padX + 2f * tail, fs + 2f * padY, tail, capHeight / 2f)
    }

    private fun drawLabel(canvas: Canvas, side: Float, layer: LabelLayer) {
        val g = labelGeometry(layer, side)
        val fs = layer.size * side
        val body = RectF(-g.width / 2f + g.tail, -g.height / 2f, g.width / 2f - g.tail, g.height / 2f)
        var textColor = CoverColor.readableOn(layer.color)
        when (layer.style) {
            LabelStyle.PILL -> {
                fill.color = layer.color
                canvas.drawRoundRect(body, g.height / 2f, g.height / 2f, fill)
            }
            LabelStyle.OUTLINE -> {
                stroke.color = layer.color
                stroke.strokeWidth = fs * 0.1f
                val inset = RectF(body).apply { inset(stroke.strokeWidth / 2f, stroke.strokeWidth / 2f) }
                canvas.drawRoundRect(inset, inset.height() / 2f, inset.height() / 2f, stroke)
                textColor = layer.color
            }
            LabelStyle.STAMP -> {
                stroke.color = layer.color
                stroke.strokeWidth = fs * 0.09f
                val outer = RectF(body).apply { inset(stroke.strokeWidth / 2f, stroke.strokeWidth / 2f) }
                canvas.drawRoundRect(outer, fs * 0.12f, fs * 0.12f, stroke)
                stroke.strokeWidth = fs * 0.045f
                val inner = RectF(body).apply { inset(fs * 0.22f, fs * 0.22f) }
                canvas.drawRoundRect(inner, fs * 0.06f, fs * 0.06f, stroke)
                textColor = layer.color
            }
            LabelStyle.TAPE -> {
                fill.color = (layer.color and 0x00FFFFFF) or (0xEB shl 24)
                canvas.drawPath(tapePath(body, fs), fill)
            }
            LabelStyle.NEON -> {
                val glow = layer.color
                stroke.color = CoverColor.lighter(glow, 0.35f)
                stroke.strokeWidth = fs * 0.07f
                stroke.setShadowLayer(fs * 0.45f, 0f, 0f, glow)
                val inset = RectF(body).apply { inset(fs * 0.1f, fs * 0.1f) }
                canvas.drawRoundRect(inset, fs * 0.3f, fs * 0.3f, stroke)
                stroke.clearShadowLayer()
                labelPaint.color = CoverColor.lighter(glow, 0.7f)
                labelPaint.setShadowLayer(fs * 0.5f, 0f, 0f, glow)
                canvas.drawText(g.text, -g.textWidth / 2f, g.baseline, labelPaint)
                labelPaint.setShadowLayer(fs * 0.18f, 0f, 0f, glow)
                canvas.drawText(g.text, -g.textWidth / 2f, g.baseline, labelPaint)
                labelPaint.clearShadowLayer()
                return
            }
            LabelStyle.RIBBON -> {
                fill.color = layer.color
                canvas.drawPath(ribbonPath(body, g.tail, fs), fill)
            }
        }
        labelPaint.color = textColor
        canvas.drawText(g.text, -g.textWidth / 2f, g.baseline, labelPaint)
    }

    /** A strip of tape: a rectangle with torn zigzag ends. */
    private fun tapePath(body: RectF, fs: Float): Path {
        val teeth = 4
        val depth = fs * 0.16f
        val step = body.height() / (teeth * 2)
        return Path().apply {
            moveTo(body.left, body.top)
            lineTo(body.right, body.top)
            for (i in 1..teeth * 2) lineTo(if (i % 2 == 1) body.right - depth else body.right, body.top + step * i)
            lineTo(body.left, body.bottom)
            for (i in 1..teeth * 2) lineTo(if (i % 2 == 1) body.left + depth else body.left, body.bottom - step * i)
            close()
        }
    }

    /** A banner with notched ends that reach [tail] beyond [body] on each side. */
    private fun ribbonPath(body: RectF, tail: Float, fs: Float): Path {
        val notch = fs * 0.5f
        val l = body.left - tail
        val r = body.right + tail
        return Path().apply {
            moveTo(l, body.top)
            lineTo(r, body.top)
            lineTo(r - notch, body.centerY())
            lineTo(r, body.bottom)
            lineTo(l, body.bottom)
            lineTo(l + notch, body.centerY())
            close()
        }
    }

    // ── Panel icons ───────────────────────────────────────────────────

    /** Draws the outline of [shape] as a small icon filling a [width] by [height] cell. */
    fun drawImageShapeIcon(canvas: Canvas, width: Float, height: Float, shape: ImageShape, color: Int) {
        val aspect = CoverMath.shapeAspect(shape, 1.3f)
        val h = height * 0.78f
        val w = min(width * 0.86f, h * aspect)
        val hh = w / aspect
        val rect = RectF((width - w) / 2f, (height - hh) / 2f, (width + w) / 2f, (height + hh) / 2f)
        stroke.color = color
        stroke.strokeWidth = max(1.5f, height * 0.07f)
        canvas.drawPath(imagePath(shape, rect), stroke)
    }

    companion object {
        /** The side at which layers are measured, in pixels. Measurements are divided back to cover units. */
        private const val MEASURE_SIDE = 1000f

        /** The side of the box sticker paths are drawn in. */
        const val UNIT = 100f

        /** The export size at which the grain is drawn one texel per pixel. */
        private const val EXPORT_REFERENCE = 640f

        private const val GRAIN_TILE = 128
        private const val BOX_PAD_X = 0.24f
        private const val BOX_PAD_Y = 0.05f
        private const val SHADOW = 0x73000000

        /** Centre and radius of each colour spot of a glow background, as fractions of the side. */
        private val GLOW_SPOTS = arrayOf(
            floatArrayOf(0.16f, 0.18f, 0.88f),
            floatArrayOf(0.9f, 0.86f, 0.82f),
            floatArrayOf(0.86f, 0.12f, 0.6f),
            floatArrayOf(0.14f, 0.92f, 0.6f),
        )
    }
}

/** The vector stickers, each built once in a 100 by 100 box centred on the origin. */
internal object StickerPaths {
    /** Builds the path of [shape]. */
    fun build(shape: StickerShape): Path = when (shape) {
        StickerShape.CIRCLE -> Path().apply { addCircle(0f, 0f, 50f, Path.Direction.CW) }
        StickerShape.RING -> Path().apply {
            addCircle(0f, 0f, 50f, Path.Direction.CW)
            addCircle(0f, 0f, 33f, Path.Direction.CCW)
        }
        StickerShape.HEART -> Path().apply {
            moveTo(0f, 45f)
            cubicTo(-30f, 25f, -50f, 5f, -50f, -15f)
            cubicTo(-50f, -33f, -36f, -45f, -20f, -45f)
            cubicTo(-10f, -45f, -3f, -39f, 0f, -31f)
            cubicTo(3f, -39f, 10f, -45f, 20f, -45f)
            cubicTo(36f, -45f, 50f, -33f, 50f, -15f)
            cubicTo(50f, 5f, 30f, 25f, 0f, 45f)
            close()
        }
        StickerShape.STAR -> star(5, 50f, 21f, 5f)
        StickerShape.BURST -> star(16, 50f, 41f, 0f)
        StickerShape.SPARKLE -> Path().apply {
            val p = 9f
            moveTo(0f, -50f)
            quadTo(p, -p, 50f, 0f)
            quadTo(p, p, 0f, 50f)
            quadTo(-p, p, -50f, 0f)
            quadTo(-p, -p, 0f, -50f)
            close()
        }
        StickerShape.BOLT -> polygon(8f, -50f, -28f, 6f, -2f, 6f, -10f, 50f, 28f, -10f, 2f, -10f, 18f, -50f)
        StickerShape.MOON -> Path().apply {
            addCircle(0f, 0f, 46f, Path.Direction.CW)
            op(Path().apply { addCircle(20f, -14f, 40f, Path.Direction.CW) }, Path.Op.DIFFERENCE)
        }
        StickerShape.SUN -> Path().apply {
            addCircle(0f, 0f, 23f, Path.Direction.CW)
            val ray = Path().apply { addRoundRect(RectF(-4.5f, -50f, 4.5f, -31f), 4.5f, 4.5f, Path.Direction.CW) }
            val m = Matrix()
            for (i in 0 until 12) {
                m.setRotate(i * 30f)
                val turned = Path()
                ray.transform(m, turned)
                op(turned, Path.Op.UNION)
            }
        }
        StickerShape.FLOWER -> Path().apply {
            val petal = Path().apply { addOval(RectF(-14f, -50f, 14f, -6f), Path.Direction.CW) }
            val m = Matrix()
            for (i in 0 until 6) {
                m.setRotate(i * 60f)
                val turned = Path()
                petal.transform(m, turned)
                op(turned, Path.Op.UNION)
            }
            op(Path().apply { addCircle(0f, 0f, 9f, Path.Direction.CW) }, Path.Op.DIFFERENCE)
        }
        StickerShape.NOTE -> Path().apply {
            val m = Matrix()
            fun head(cx: Float, cy: Float) {
                val oval = Path().apply { addOval(RectF(cx - 15f, cy - 11f, cx + 15f, cy + 11f), Path.Direction.CW) }
                m.setRotate(-22f, cx, cy)
                val turned = Path()
                oval.transform(m, turned)
                op(turned, Path.Op.UNION)
            }
            head(-24f, 32f)
            head(24f, 22f)
            op(Path().apply { addRect(RectF(-12f, -34f, -5f, 30f), Path.Direction.CW) }, Path.Op.UNION)
            op(Path().apply { addRect(RectF(36f, -46f, 43f, 20f), Path.Direction.CW) }, Path.Op.UNION)
            op(polygon(-12f, -34f, 43f, -46f, 43f, -32f, -12f, -20f), Path.Op.UNION)
        }
        StickerShape.BARS -> Path().apply {
            val heights = floatArrayOf(46f, 78f, 100f, 60f, 84f)
            val width = 13f
            val gap = 5f
            var x = -(heights.size * width + (heights.size - 1) * gap) / 2f
            for (h in heights) {
                addRoundRect(RectF(x, 50f - h, x + width, 50f), 4f, 4f, Path.Direction.CW)
                x += width + gap
            }
        }
        StickerShape.WAVE -> stroked(12f) {
            moveTo(-44f, 0f)
            quadTo(-33f, -34f, -22f, 0f)
            quadTo(-11f, 34f, 0f, 0f)
            quadTo(11f, -34f, 22f, 0f)
            quadTo(33f, 34f, 44f, 0f)
        }
        StickerShape.ARROW -> {
            val shaft = stroked(10f) {
                moveTo(-44f, 32f)
                quadTo(-10f, -38f, 26f, -20f)
            }
            // The head points along the curve's direction at its end.
            val dx = 26f - (-10f)
            val dy = -20f - (-38f)
            val len = hypot(dx, dy)
            val ux = dx / len
            val uy = dy / len
            val tipX = 26f + ux * 18f
            val tipY = -20f + uy * 18f
            val head = polygon(tipX, tipY, 26f - uy * 15f, -20f + ux * 15f, 26f + uy * 15f, -20f - ux * 15f)
            shaft.apply { op(head, Path.Op.UNION) }
        }
        StickerShape.BLOB -> {
            val radii = floatArrayOf(48f, 40f, 46f, 37f, 47f, 41f, 44f, 39f)
            val points = radii.mapIndexed { i, r ->
                val a = Math.toRadians((i * 45f - 90f).toDouble())
                floatArrayOf((r * cos(a)).toFloat(), (r * sin(a)).toFloat())
            }
            Path().apply {
                val n = points.size
                moveTo(points[0][0], points[0][1])
                for (i in 0 until n) {
                    val p0 = points[(i - 1 + n) % n]
                    val p1 = points[i]
                    val p2 = points[(i + 1) % n]
                    val p3 = points[(i + 2) % n]
                    cubicTo(
                        p1[0] + (p2[0] - p0[0]) / 6f, p1[1] + (p2[1] - p0[1]) / 6f,
                        p2[0] - (p3[0] - p1[0]) / 6f, p2[1] - (p3[1] - p1[1]) / 6f,
                        p2[0], p2[1],
                    )
                }
                close()
            }
        }
        StickerShape.DOTS -> Path().apply {
            val spots = floatArrayOf(-39f, -13f, 13f, 39f)
            for (x in spots) for (y in spots) addCircle(x, y, 7.5f, Path.Direction.CW)
        }
    }

    private fun star(points: Int, outer: Float, inner: Float, offsetY: Float): Path = Path().apply {
        for (i in 0 until points * 2) {
            val r = if (i % 2 == 0) outer else inner
            val a = Math.toRadians((-90.0 + i * 180.0 / points))
            val x = (r * cos(a)).toFloat()
            val y = (r * sin(a)).toFloat() + offsetY
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    private fun polygon(vararg xy: Float): Path = Path().apply {
        moveTo(xy[0], xy[1])
        var i = 2
        while (i + 1 < xy.size) {
            lineTo(xy[i], xy[i + 1])
            i += 2
        }
        close()
    }

    /** The filled outline of a line drawn with round ends at [width]. */
    private fun stroked(width: Float, draw: Path.() -> Unit): Path {
        val line = Path().apply(draw)
        val paint = Paint().apply {
            style = Paint.Style.STROKE
            strokeWidth = width
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val out = Path()
        paint.getFillPath(line, out)
        return out
    }
}
