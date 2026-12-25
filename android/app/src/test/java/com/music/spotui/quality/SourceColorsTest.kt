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

package com.music.spotui.quality

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The colour of each source in Now Playing's quality badge. */
class SourceColorsTest {
    private val sources = mapOf(
        "ak1ra" to SourceColors.Source("bundle.ak1ra", null),
        "monochrome" to SourceColors.Source("com.music.spotui.plugin.monochrome", 0xFF14B8A6L),
    )

    @Test
    fun spotifyAndSavedSongsAreSpotifyGreen() {
        for (label in listOf("Spotify", "Spotify web", "Firefox", "Downloaded", "Cached", "Local")) {
            assertEquals(label, SourceColors.SPOTIFY_GREEN, SourceColors.forSource(label, emptyMap(), sources))
        }
    }

    @Test
    fun anExtensionUsesThePickedColourThenItsBrandThenTheDefault() {
        assertEquals(SourceColors.EXTENSION_DEFAULT, SourceColors.forSource("Ak1ra", emptyMap(), sources))
        assertEquals(0xFF14B8A6L, SourceColors.forSource("Monochrome", emptyMap(), sources))
        val picked = mapOf("com.music.spotui.plugin.monochrome" to 0xFFF472B6L)
        assertEquals(0xFFF472B6L, SourceColors.forSource(" monochrome ", picked, sources))
    }

    @Test
    fun aDarkBrandColourIsLightenedToReadOnTheDarkPlayer() {
        val navy = 0xFF0A1A3AL
        val shown = SourceColors.defaultFor(navy)
        assertNotEquals(navy, shown)
        val luminance = 0.2126 * (shown shr 16 and 0xFF) + 0.7152 * (shown shr 8 and 0xFF) + 0.0722 * (shown and 0xFF)
        assert(luminance / 255 > 0.25) { "still dark: ${luminance / 255}" }
        assertEquals(0xFFFFD43BL, SourceColors.defaultFor(0xFFFFD43BL))
    }

    /** Small text needs a contrast of 4.5 to 1, and the player behind it is nearly black. */
    @Test
    fun darkBrandColoursReadOnTheDarkPlayer() {
        for (brand in listOf(0xFF5B4FD6L, 0xFF2B2F3AL, 0xFF1F3A73L, 0xFF3A165CL, 0xFF19344AL, 0xFF6366F1L)) {
            val contrast = (light(SourceColors.defaultFor(brand)) + 0.05) / (light(0xFF101010L) + 0.05)
            assertTrue("${brand.toString(16)}: $contrast", contrast >= 4.5)
        }
    }

    @Test
    fun brightBrandColoursStayAsTheyAre() {
        for (brand in listOf(0xFFFF4040L, 0xFF1CA08CL, 0xFF0E9BB8L, 0xFF1DB954L)) {
            assertEquals(brand, SourceColors.defaultFor(brand))
        }
    }

    /** The relative luminance of [argb] as the contrast rule of the WCAG defines it. */
    private fun light(argb: Long): Double {
        fun channel(shift: Int): Double {
            val value = (argb shr shift and 0xFF) / 255.0
            return if (value <= 0.04045) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}
