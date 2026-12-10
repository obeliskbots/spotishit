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
package com.music.spotui.extensions

import com.music.spotui.plugin.host.bundle.BundleUiHomeCard
import com.music.spotui.plugin.host.bundle.BundleUiStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for declarative Orpheon look validation and overlay/extension helpers.
 */
class ExtensionOverlaysTest {

    @Test
    fun sunsetUiStyleColorsNavOrderAndScaleValidateAndSerialize() {
        val sunset = BundleUiStyle(
            accentHex = "#FF9E3D",
            backgroundHex = "#140C08",
            surfaceHex = "#2A1A12",
            hide = listOf("home.dj"),
            navOrder = listOf("library", "home", "search"),
            textScale = 1.05f,
            homeCards = listOf(
                BundleUiHomeCard(
                    type = "card",
                    title = "Sunset mix",
                    subtitle = "Your evening playlist",
                    openUri = "spotify:playlist:37i9dQZF1DX6R7QUWePReA",
                ),
            ),
        )
        assertTrue(sunset.validate().isEmpty())
        val bgArgb = BundleUiStyle.parseArgb(sunset.backgroundHex)!!
        assertTrue(BundleUiStyle.relativeLuminance(bgArgb) <= BundleUiStyle.MAX_BACKGROUND_LUMINANCE)

        val badNav = sunset.copy(navOrder = listOf("home", "home", "search"))
        assertFalse(badNav.validate().isEmpty())
        val badScale = sunset.copy(textScale = 2.0f)
        assertFalse(badScale.validate().isEmpty())
    }

    @Test
    fun defaultOverlaySnapshotLeavesHostDefaultsUntouched() {
        assertFalse(ExtensionOverlays.isHidden("home.dj"))
        assertTrue(ExtensionOverlays.navTabOrder().isEmpty())
        assertEquals(1.0f, ExtensionOverlays.textScale(), 0.0001f)
        assertNull(ExtensionOverlays.creditLineFor("spotify:track:abc"))
    }
}
