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

import java.lang.Character.UnicodeScript
import java.text.BreakIterator
import java.util.EnumSet
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Geometry of the cover editor: how touch gestures move, scale and turn a layer, how layers snap to
 * the centre lines, which layer a touch lands on, and how pictures and text are fitted. All values
 * are in cover units, where the cover's side is 1.
 */
object CoverMath {
    /** The smallest scale a layer may be given. */
    const val MIN_SCALE = 0.15f

    /** The largest scale a layer may be given. */
    const val MAX_SCALE = 8f

    /** How close to a right angle a layer must be turned to snap to it, in degrees. */
    const val ANGLE_SNAP = 4f

    /** The result of [snap]: the transform to show and which guides to draw. */
    data class Snap(
        val transform: LayerTransform,
        val centreX: Boolean,
        val centreY: Boolean,
        val angle: Boolean,
    )

    /** An angle in degrees brought into the range above -180 and up to 180. */
    fun normalize(degrees: Float): Float {
        var d = degrees % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    /** [t] with its centre kept on the cover, so a layer can always be reached again. */
    fun clampPosition(t: LayerTransform): LayerTransform =
        t.copy(x = t.x.coerceIn(0f, 1f), y = t.y.coerceIn(0f, 1f))

    /**
     * One step of a touch gesture applied to [t]. The layer is turned by [rotation] degrees and
     * scaled by [zoom] around the gesture's previous centroid ([centroidX], [centroidY]), then moved
     * by [panX] and [panY]. Scale is kept between [MIN_SCALE] and [MAX_SCALE].
     */
    fun gesture(
        t: LayerTransform,
        centroidX: Float,
        centroidY: Float,
        panX: Float,
        panY: Float,
        zoom: Float,
        rotation: Float,
    ): LayerTransform {
        val scale = (t.scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
        val effective = if (t.scale == 0f) 1f else scale / t.scale
        val rad = Math.toRadians(rotation.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val dx = t.x - centroidX
        val dy = t.y - centroidY
        val rx = (dx * c - dy * s) * effective
        val ry = (dx * s + dy * c) * effective
        return clampPosition(
            LayerTransform(
                x = centroidX + rx + panX,
                y = centroidY + ry + panY,
                scale = scale,
                rotation = normalize(t.rotation + rotation),
            ),
        )
    }

    /**
     * Snaps [raw] to the cover's centre lines when its centre is within [threshold] of them, and to
     * the nearest right angle when its turn is within [angleThreshold] degrees of one. The editor
     * keeps the raw transform during a gesture, so a layer leaves a guide smoothly.
     */
    fun snap(raw: LayerTransform, threshold: Float, angleThreshold: Float = ANGLE_SNAP): Snap {
        val snapX = abs(raw.x - 0.5f) <= threshold
        val snapY = abs(raw.y - 0.5f) <= threshold
        val nearest = (raw.rotation / 90f).roundToInt() * 90f
        val snapAngle = abs(normalize(raw.rotation - nearest)) <= angleThreshold
        return Snap(
            transform = raw.copy(
                x = if (snapX) 0.5f else raw.x,
                y = if (snapY) 0.5f else raw.y,
                rotation = if (snapAngle) normalize(nearest) else raw.rotation,
            ),
            centreX = snapX,
            centreY = snapY,
            angle = snapAngle,
        )
    }

    /**
     * Whether the point ([px], [py]) falls on a layer at [t] whose natural size is [width] by
     * [height]. Each side counts as at least [minSide] long, so small layers stay easy to touch.
     */
    fun contains(t: LayerTransform, width: Float, height: Float, px: Float, py: Float, minSide: Float = 0f): Boolean {
        val rad = Math.toRadians(-t.rotation.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val dx = px - t.x
        val dy = py - t.y
        val lx = dx * c - dy * s
        val ly = dx * s + dy * c
        val halfW = max(width * t.scale, minSide) / 2f
        val halfH = max(height * t.scale, minSide) / 2f
        return abs(lx) <= halfW && abs(ly) <= halfH
    }

    /**
     * The id of the topmost layer under ([px], [py]), or null. [size] gives each layer's natural
     * width and height.
     */
    fun topmost(
        layers: List<CoverLayer>,
        size: (CoverLayer) -> Pair<Float, Float>,
        px: Float,
        py: Float,
        minSide: Float = 0f,
    ): Long? = layers.asReversed().firstOrNull { layer ->
        val (w, h) = size(layer)
        contains(layer.transform, w, h, px, py, minSide)
    }?.id

    /**
     * Where a corner of a layer lies on the cover. [sx] and [sy] pick the corner (-1 for left or
     * top, 1 for right or bottom); [pad] widens the box on every side.
     */
    fun corner(t: LayerTransform, width: Float, height: Float, sx: Int, sy: Int, pad: Float = 0f): Pair<Float, Float> {
        val hx = (width * t.scale / 2f + pad) * sx
        val hy = (height * t.scale / 2f + pad) * sy
        val rad = Math.toRadians(t.rotation.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return (t.x + hx * c - hy * s) to (t.y + hx * s + hy * c)
    }

    /** The corners tried for the handle, in order of preference: bottom right, top right, bottom left, top left. */
    private val HANDLE_CORNERS = listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)

    /**
     * Where the resize handle of a layer is drawn and touched. It sits on the first corner of the
     * layer's frame that lies at least [margin] inside the cover, so it can always be reached. When
     * every corner is outside, for example on a picture that fills the cover, the bottom right
     * corner is moved inside the cover, unless that would put it too close to the layer's centre to
     * be useful, in which case another corner is moved in instead.
     */
    fun handlePoint(t: LayerTransform, width: Float, height: Float, pad: Float, margin: Float): Pair<Float, Float> {
        val lo = margin
        val hi = 1f - margin
        val corners = HANDLE_CORNERS.map { (sx, sy) -> corner(t, width, height, sx, sy, pad) }
        corners.firstOrNull { (x, y) -> x in lo..hi && y in lo..hi }?.let { return it }
        val clamped = corners.map { (x, y) -> x.coerceIn(lo, hi) to y.coerceIn(lo, hi) }
        return clamped.firstOrNull { (x, y) -> hypot(x - t.x, y - t.y) >= MIN_HANDLE_REACH } ?: clamped.first()
    }

    /** How far from a layer's centre, as a share of the cover side, a moved-in handle must stay. */
    private const val MIN_HANDLE_REACH = 0.12f

    /**
     * The transform while the corner handle is dragged: the layer keeps its centre, scales with the
     * handle's distance from the centre and turns with the handle's angle around it. [start] is the
     * transform when the drag began, ([fromX], [fromY]) the touch then and ([toX], [toY]) the touch now.
     */
    fun handle(start: LayerTransform, fromX: Float, fromY: Float, toX: Float, toY: Float): LayerTransform {
        val d0 = hypot(fromX - start.x, fromY - start.y)
        val d1 = hypot(toX - start.x, toY - start.y)
        if (d0 < 1e-4f || d1 < 1e-4f) return start
        val a0 = atan2(fromY - start.y, fromX - start.x)
        val a1 = atan2(toY - start.y, toX - start.x)
        return start.copy(
            scale = (start.scale * d1 / d0).coerceIn(MIN_SCALE, MAX_SCALE),
            rotation = normalize(start.rotation + Math.toDegrees((a1 - a0).toDouble()).toFloat()),
        )
    }

    /** The scale at which a layer of natural size [width] by [height] covers the whole cover. */
    fun fillScale(width: Float, height: Float): Float {
        if (width <= 0f || height <= 0f) return 1f
        return max(1f / width, 1f / height).coerceIn(MIN_SCALE, MAX_SCALE)
    }

    /** The width-to-height ratio of a picture of ratio [imageAspect] once cut to [shape]. */
    fun shapeAspect(shape: ImageShape, imageAspect: Float): Float = when (shape) {
        ImageShape.ORIGINAL, ImageShape.ROUNDED -> if (imageAspect > 0f) imageAspect.coerceIn(0.25f, 4f) else 1f
        ImageShape.ARCH -> 0.78f
        else -> 1f
    }

    /**
     * The centred part of a [width] by [height] picture that has the ratio [aspect], as left, top,
     * right and bottom pixel edges.
     */
    fun cropRect(width: Int, height: Int, aspect: Float): IntArray {
        if (width <= 0 || height <= 0 || aspect <= 0f) return intArrayOf(0, 0, max(width, 0), max(height, 0))
        val source = width.toFloat() / height
        return if (source > aspect) {
            val w = (height * aspect).roundToInt().coerceIn(1, width)
            val left = (width - w) / 2
            intArrayOf(left, 0, left + w, height)
        } else {
            val h = (width / aspect).roundToInt().coerceIn(1, height)
            val top = (height - h) / 2
            intArrayOf(0, top, width, top + h)
        }
    }

    /** The power-of-two sample size that decodes a picture with its longer side near [maxSide]. */
    fun sampleFor(width: Int, height: Int, maxSide: Int): Int {
        var sample = 1
        val longer = max(width, height)
        while (longer / (sample * 2) >= maxSide) sample *= 2
        return sample
    }

    /** Scripts that are written without spaces between words, so that a line may end inside a run of them. */
    private val WITHOUT_SPACES = EnumSet.of(
        UnicodeScript.HAN, UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA,
        UnicodeScript.THAI, UnicodeScript.LAO, UnicodeScript.KHMER, UnicodeScript.MYANMAR,
    )

    /**
     * The parts of [line] after which a new line may start, each with the space that follows it: its
     * words, and for text written without spaces the pieces of a word that Android breaks it into.
     */
    fun parts(line: String): List<String> = line.split(' ').filter { it.isNotEmpty() }.flatMap { word ->
        val pieces = if (word.codePoints().anyMatch { UnicodeScript.of(it) in WITHOUT_SPACES }) pieces(word) else listOf(word)
        pieces.dropLast(1) + "${pieces.last()} "
    }

    private fun pieces(word: String): List<String> {
        val breaks = BreakIterator.getLineInstance().apply { setText(word) }
        val ends = generateSequence { breaks.next().takeIf { it != BreakIterator.DONE } }.toList()
        return ends.mapIndexed { index, end -> word.substring(if (index == 0) 0 else ends[index - 1], end) }
    }

    /**
     * Greedy wrap of [parts] (see [CoverMath.parts]) into lines no wider than [maxWidth], where
     * [measure] gives a string's width. A part wider than the limit gets a line of its own.
     */
    fun wrap(parts: List<String>, maxWidth: Float, measure: (String) -> Float): List<String> {
        val lines = ArrayList<String>()
        var line = ""
        for (part in parts) {
            val candidate = line + part
            if (line.isEmpty() || measure(candidate.trimEnd()) <= maxWidth) {
                line = candidate
            } else {
                lines += line.trimEnd()
                line = part
            }
        }
        if (line.isNotEmpty()) lines += line.trimEnd()
        return lines
    }

    /**
     * The largest font size, from [largest] down to [smallest] in steps of [step], at which [text]
     * fits a box of [maxWidth] by [maxHeight] with none of its [parts] broken. [measure] gives a string's width
     * at font size 1 and [lineHeight] the height of a line at font size 1. Returns [smallest] when
     * nothing larger fits.
     */
    fun fitTextSize(
        text: String,
        maxWidth: Float,
        maxHeight: Float,
        lineHeight: Float,
        measure: (String) -> Float,
        largest: Float = 0.24f,
        smallest: Float = 0.05f,
        step: Float = 0.005f,
    ): Float {
        val paragraphs = text.split('\n').map(::parts)
        if (paragraphs.all { it.isEmpty() }) return largest
        var size = largest
        while (size > smallest + 1e-6f) {
            val unitWidth = maxWidth / size
            val partsFit = paragraphs.all { parts -> parts.all { measure(it.trimEnd()) <= unitWidth } }
            if (partsFit) {
                val lineCount = paragraphs.sumOf { parts -> max(1, wrap(parts, unitWidth, measure).size) }
                if (lineCount * lineHeight * size <= maxHeight) return size
            }
            size -= step
        }
        return smallest
    }
}

/** Colour rules for the editor, on ARGB values. */
object CoverColor {
    private fun channel(c: Int, shift: Int) = (c shr shift) and 0xFF

    /** Opaque [r], [g], [b]. */
    fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    /** Relative luminance from 0 (black) to 1 (white), as defined by WCAG. */
    fun luminance(c: Int): Double {
        fun lin(v: Int): Double {
            val s = v / 255.0
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * lin(channel(c, 16)) + 0.7152 * lin(channel(c, 8)) + 0.0722 * lin(channel(c, 0))
    }

    /** White or near-black, whichever reads better on [c]. */
    fun readableOn(c: Int): Int {
        val l = luminance(c)
        val onWhite = (1.05) / (l + 0.05)
        val onInk = (l + 0.05) / (luminance(CoverPresets.INK) + 0.05)
        return if (onWhite >= onInk) CoverPresets.WHITE else CoverPresets.INK
    }

    /** [a] mixed towards [b] by [t], from 0 (all [a]) to 1 (all [b]). Alpha is kept opaque. */
    fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        fun m(shift: Int) = (channel(a, shift) + (channel(b, shift) - channel(a, shift)) * k).roundToInt()
        return rgb(m(16), m(8), m(0))
    }

    /** [c] darkened by [amount]. */
    fun darker(c: Int, amount: Float): Int = mix(c, rgb(0, 0, 0), amount)

    /** [c] lightened by [amount]. */
    fun lighter(c: Int, amount: Float): Int = mix(c, rgb(255, 255, 255), amount)

    /** A rough distance between two colours, weighted for how the eye sees red, green and blue. */
    fun distance(a: Int, b: Int): Double {
        val dr = (channel(a, 16) - channel(b, 16)).toDouble()
        val dg = (channel(a, 8) - channel(b, 8)).toDouble()
        val db = (channel(a, 0) - channel(b, 0)).toDouble()
        return sqrt(2 * dr * dr + 4 * dg * dg + 3 * db * db) / 3.0
    }

    /** [colors] without those closer than [minDistance] to one kept before, at most [limit] of them. */
    fun distinct(colors: List<Int>, minDistance: Double = 28.0, limit: Int = 8): List<Int> {
        val out = ArrayList<Int>()
        for (c in colors) {
            val opaque = c or (0xFF shl 24)
            if (out.none { distance(it, opaque) < minDistance }) out += opaque
            if (out.size >= limit) break
        }
        return out
    }

    /**
     * Backgrounds built from colours taken from the playlist's artwork: for each colour a linear
     * gradient into the next one or into its own shade, then a glow and a radial gradient when
     * there are enough colours.
     */
    fun backgroundsFrom(colors: List<Int>): List<CoverBackground> {
        if (colors.isEmpty()) return emptyList()
        val out = ArrayList<CoverBackground>()
        colors.forEachIndexed { i, c ->
            val next = colors.getOrNull(i + 1)
            val end = if (next != null && distance(c, next) > 30.0) next else darker(c, 0.6f)
            out += CoverBackground(BackgroundKind.LINEAR, listOf(c, end), angle = if (i % 2 == 0) 45f else 90f)
        }
        if (colors.size >= 2) {
            out.add(1, CoverBackground(BackgroundKind.GLOW, listOf(darker(colors[0], 0.72f), colors[0], colors[1])))
        }
        out += CoverBackground(BackgroundKind.RADIAL, listOf(lighter(colors[0], 0.15f), darker(colors[0], 0.7f)))
        return out.distinct()
    }

    /**
     * [bg] redrawn as [kind], keeping its colours. Gradients get a second colour, a shade of the
     * first, when there is only one; a glow gets a third.
     */
    fun restyle(bg: CoverBackground, kind: BackgroundKind): CoverBackground {
        val first = bg.colors.firstOrNull() ?: CoverPresets.INK
        val colors = when (kind) {
            BackgroundKind.SOLID -> listOf(first)
            BackgroundKind.LINEAR, BackgroundKind.RADIAL ->
                if (bg.colors.size >= 2) bg.colors else listOf(first, darker(first, 0.6f))
            BackgroundKind.GLOW -> when {
                bg.colors.size >= 3 -> bg.colors
                bg.colors.size == 2 -> listOf(darker(first, 0.7f), first, bg.colors[1])
                else -> listOf(darker(first, 0.7f), first, lighter(first, 0.35f))
            }
        }
        return bg.copy(kind = kind, colors = colors)
    }

    /** The solid colour shown for [bg] in a swatch: its first colour. */
    fun main(bg: CoverBackground): Int = bg.colors.firstOrNull() ?: CoverPresets.INK

    /** A colour midway through [bg], used to pick readable text on it. */
    fun average(bg: CoverBackground): Int {
        if (bg.colors.isEmpty()) return CoverPresets.INK
        var r = 0
        var g = 0
        var b = 0
        for (c in bg.colors) {
            r += channel(c, 16)
            g += channel(c, 8)
            b += channel(c, 0)
        }
        val n = bg.colors.size
        return rgb(r / n, g / n, b / n)
    }
}
