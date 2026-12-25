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

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/** Checks the cover editor's geometry: gestures, snapping, touch targets and picture fitting. */
class CoverMathTest {
    private val eps = 1e-4f

    @Test fun anglesAreNormalized() {
        assertEquals(-170f, CoverMath.normalize(190f), eps)
        assertEquals(170f, CoverMath.normalize(-190f), eps)
        assertEquals(180f, CoverMath.normalize(-180f), eps)
        assertEquals(0f, CoverMath.normalize(360f), eps)
        assertEquals(45f, CoverMath.normalize(45f + 720f), eps)
    }

    @Test fun panMovesTheLayer() {
        val t = CoverMath.gesture(LayerTransform(0.5f, 0.5f), 0.5f, 0.5f, 0.1f, -0.1f, 1f, 0f)
        assertEquals(0.6f, t.x, eps)
        assertEquals(0.4f, t.y, eps)
        assertEquals(1f, t.scale, eps)
    }

    @Test fun pinchScalesAroundTheCentroid() {
        val onCentre = CoverMath.gesture(LayerTransform(0.5f, 0.5f, scale = 1f), 0.5f, 0.5f, 0f, 0f, 2f, 0f)
        assertEquals(0.5f, onCentre.x, eps)
        assertEquals(2f, onCentre.scale, eps)
        val offCentre = CoverMath.gesture(LayerTransform(0.6f, 0.5f), 0.5f, 0.5f, 0f, 0f, 2f, 0f)
        assertEquals(0.7f, offCentre.x, eps)
        assertEquals(0.5f, offCentre.y, eps)
    }

    @Test fun twistTurnsAroundTheCentroid() {
        // Clockwise on a screen whose y axis points down: a point to the right moves below.
        val t = CoverMath.gesture(LayerTransform(0.6f, 0.5f, rotation = 10f), 0.5f, 0.5f, 0f, 0f, 1f, 90f)
        assertEquals(0.5f, t.x, eps)
        assertEquals(0.6f, t.y, eps)
        assertEquals(100f, t.rotation, eps)
    }

    @Test fun gestureKeepsScaleAndPositionInBounds() {
        val big = CoverMath.gesture(LayerTransform(), 0.5f, 0.5f, 0f, 0f, 100f, 0f)
        assertEquals(CoverMath.MAX_SCALE, big.scale, eps)
        val small = CoverMath.gesture(LayerTransform(), 0.5f, 0.5f, 0f, 0f, 0.001f, 0f)
        assertEquals(CoverMath.MIN_SCALE, small.scale, eps)
        val away = CoverMath.gesture(LayerTransform(), 0.5f, 0.5f, 3f, -3f, 1f, 0f)
        assertEquals(1f, away.x, eps)
        assertEquals(0f, away.y, eps)
    }

    @Test fun snapsToCentreLinesAndRightAngles() {
        val near = CoverMath.snap(LayerTransform(0.51f, 0.47f, rotation = 3f), threshold = 0.02f)
        assertTrue(near.centreX)
        assertFalse(near.centreY)
        assertTrue(near.angle)
        assertEquals(0.5f, near.transform.x, eps)
        assertEquals(0.47f, near.transform.y, eps)
        assertEquals(0f, near.transform.rotation, eps)

        val tilted = CoverMath.snap(LayerTransform(rotation = 87f), threshold = 0.02f)
        assertEquals(90f, tilted.transform.rotation, eps)
        val loose = CoverMath.snap(LayerTransform(rotation = 46f), threshold = 0.02f)
        assertFalse(loose.angle)
        assertEquals(46f, loose.transform.rotation, eps)
        val around = CoverMath.snap(LayerTransform(rotation = -178f), threshold = 0.02f)
        assertEquals(180f, around.transform.rotation, eps)
    }

    @Test fun snappingCanBeTurnedOff() {
        val s = CoverMath.snap(LayerTransform(0.5f, 0.5f, rotation = 3f), threshold = -1f, angleThreshold = 0f)
        assertFalse(s.centreX)
        assertFalse(s.angle)
        assertEquals(3f, s.transform.rotation, eps)
    }

    @Test fun touchesFollowRotationAndMinimumSize() {
        val turned = LayerTransform(0.5f, 0.5f, rotation = 90f)
        // A wide, flat layer turned a quarter stands upright.
        assertTrue(CoverMath.contains(turned, 0.4f, 0.1f, 0.5f, 0.68f))
        assertFalse(CoverMath.contains(turned, 0.4f, 0.1f, 0.68f, 0.5f))
        val tiny = LayerTransform(0.5f, 0.5f)
        assertFalse(CoverMath.contains(tiny, 0.02f, 0.02f, 0.53f, 0.5f))
        assertTrue(CoverMath.contains(tiny, 0.02f, 0.02f, 0.53f, 0.5f, minSide = 0.1f))
        val scaled = LayerTransform(0.5f, 0.5f, scale = 2f)
        assertTrue(CoverMath.contains(scaled, 0.2f, 0.2f, 0.68f, 0.5f))
    }

    @Test fun topmostLayerWins() {
        val below = StickerLayer(id = 1, transform = LayerTransform(0.5f, 0.5f), size = 0.4f)
        val above = StickerLayer(id = 2, transform = LayerTransform(0.6f, 0.5f), size = 0.4f)
        val size: (CoverLayer) -> Pair<Float, Float> = { (it as StickerLayer).size to it.size }
        assertEquals(2L, CoverMath.topmost(listOf(below, above), size, 0.55f, 0.5f))
        assertEquals(1L, CoverMath.topmost(listOf(below, above), size, 0.32f, 0.5f))
        assertNull(CoverMath.topmost(listOf(below, above), size, 0.05f, 0.05f))
    }

    @Test fun cornersAndHandleDrags() {
        val t = LayerTransform(0.5f, 0.5f)
        val (x, y) = CoverMath.corner(t, 0.2f, 0.1f, 1, 1)
        assertEquals(0.6f, x, eps)
        assertEquals(0.55f, y, eps)
        val (px, py) = CoverMath.corner(t, 0.2f, 0.1f, 1, 1, pad = 0.01f)
        assertEquals(0.61f, px, eps)
        assertEquals(0.56f, py, eps)
        val (rx, ry) = CoverMath.corner(t.copy(rotation = 90f), 0.2f, 0.1f, 1, 1)
        assertEquals(0.45f, rx, eps)
        assertEquals(0.6f, ry, eps)

        // Dragging the handle twice as far from the centre doubles the size.
        val grown = CoverMath.handle(t, 0.6f, 0.5f, 0.7f, 0.5f)
        assertEquals(2f, grown.scale, eps)
        assertEquals(0f, grown.rotation, eps)
        // Dragging it a quarter turn around the centre turns the layer a quarter.
        val turned = CoverMath.handle(t, 0.6f, 0.5f, 0.5f, 0.6f)
        assertEquals(1f, turned.scale, eps)
        assertEquals(90f, turned.rotation, eps)
        assertEquals(0.5f, turned.x, eps)
    }

    @Test fun handleStaysInsideTheCover() {
        // A layer in the middle keeps its handle on the bottom right corner.
        val middle = CoverMath.handlePoint(LayerTransform(0.5f, 0.5f), 0.2f, 0.1f, 0f, 0.02f)
        assertEquals(0.6f, middle.first, eps)
        assertEquals(0.55f, middle.second, eps)
        // A layer hanging over the bottom edge moves the handle to the top right corner.
        val low = CoverMath.handlePoint(LayerTransform(0.5f, 0.98f), 0.2f, 0.1f, 0f, 0.02f)
        assertEquals(0.6f, low.first, eps)
        assertEquals(0.93f, low.second, eps)
        // A layer over the bottom right corner of the cover uses its top left corner.
        val corner = CoverMath.handlePoint(LayerTransform(0.95f, 0.97f), 0.2f, 0.1f, 0f, 0.02f)
        assertEquals(0.85f, corner.first, eps)
        assertEquals(0.92f, corner.second, eps)
        // A layer larger than the cover gets a handle moved inside it, away from its centre.
        val big = LayerTransform(0.5f, 0.5f, scale = 3f)
        val inside = CoverMath.handlePoint(big, 1f, 1f, 0f, 0.02f)
        assertEquals(0.98f, inside.first, eps)
        assertEquals(0.98f, inside.second, eps)
        val offCentre = CoverMath.handlePoint(big.copy(x = 0.95f, y = 0.95f), 1f, 1f, 0f, 0.02f)
        assertTrue(hypot(offCentre.first - 0.95f, offCentre.second - 0.95f) >= 0.12f)
    }

    @Test fun picturesFillAndCrop() {
        assertEquals(2.5f, CoverMath.fillScale(0.6f, 0.4f), eps)
        assertEquals(1f, CoverMath.fillScale(1f, 1f), eps)
        assertArrayEquals(intArrayOf(100, 0, 300, 200), CoverMath.cropRect(400, 200, 1f))
        assertArrayEquals(intArrayOf(0, 100, 200, 300), CoverMath.cropRect(200, 400, 1f))
        assertArrayEquals(intArrayOf(0, 0, 640, 640), CoverMath.cropRect(640, 640, 1f))
        val arch = CoverMath.cropRect(1000, 1000, 0.78f)
        assertEquals(780, arch[2] - arch[0])
        assertEquals(1000, arch[3] - arch[1])
        assertEquals(1.5f, CoverMath.shapeAspect(ImageShape.ORIGINAL, 1.5f), eps)
        assertEquals(1f, CoverMath.shapeAspect(ImageShape.CIRCLE, 1.5f), eps)
        assertEquals(0.78f, CoverMath.shapeAspect(ImageShape.ARCH, 1.5f), eps)
        assertEquals(4f, CoverMath.shapeAspect(ImageShape.ROUNDED, 12f), eps)
        assertEquals(2, CoverMath.sampleFor(4000, 3000, 1400))
        assertEquals(1, CoverMath.sampleFor(1200, 900, 1400))
        assertEquals(4, CoverMath.sampleFor(8000, 6000, 1400))
    }

    @Test fun wrapsWordsGreedily() {
        val measure: (String) -> Float = { it.length.toFloat() }
        assertEquals(listOf("a bb", "ccc"), CoverMath.wrap(CoverMath.parts("a bb  ccc"), 4f, measure))
        assertEquals(listOf("toolongword"), CoverMath.wrap(CoverMath.parts("toolongword"), 4f, measure))
        assertEquals(emptyList<String>(), CoverMath.wrap(emptyList(), 4f, measure))
    }

    @Test fun titlesFitTheirBox() {
        // Each character is 0.6 of the font size wide; a line is 1.2 of it tall.
        val measure: (String) -> Float = { it.length * 0.6f }
        val short = CoverMath.fitTextSize("Hi", 0.84f, 0.62f, 1.2f, measure)
        assertEquals(0.24f, short, eps)
        val long = CoverMath.fitTextSize("Songs for a long drive home at night", 0.84f, 0.62f, 1.2f, measure)
        assertTrue(long < 0.2f)
        // The longest word must fit on one line at the chosen size.
        val word = CoverMath.fitTextSize("Supercalifragilistic", 0.84f, 0.62f, 1.2f, measure)
        assertTrue(20 * 0.6f * word <= 0.84f + 1e-4f)
        assertEquals(0.05f, CoverMath.fitTextSize("x".repeat(200), 0.84f, 0.62f, 1.2f, measure), eps)
    }

    @Test fun titlesWithoutSpacesTakeSeveralLines() {
        // Each character is as wide as the font size, as in Japanese and Chinese.
        val measure: (String) -> Float = { it.length.toFloat() }
        val title = "夏の夜に聴きたい曲をあつめた"
        val size = CoverMath.fitTextSize(title, 0.84f, 0.62f, 1.2f, measure)
        assertTrue("$size", size > 0.15f)
        val lines = CoverMath.wrap(CoverMath.parts(title), 0.84f / size, measure)
        assertEquals(title, lines.joinToString(""))
        assertTrue(lines.all { it.length * size <= 0.84f + eps })
        assertTrue(lines.size * 1.2f * size <= 0.62f + eps)
        // Words of other scripts stay whole, also those with a hyphen.
        assertEquals(listOf("lo-fi ", "beats "), CoverMath.parts("lo-fi beats"))
    }
}
