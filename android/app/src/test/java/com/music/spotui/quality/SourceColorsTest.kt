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
}
