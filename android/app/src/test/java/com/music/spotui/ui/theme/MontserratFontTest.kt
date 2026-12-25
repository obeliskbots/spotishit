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
package com.music.spotui.ui.theme

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.FontWeight
import com.music.spotui.lyrics.studio.StudioFont
import com.music.spotui.stream.Looks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies the weights of the Montserrat families. */
class MontserratFontTest {

    /** Checks that [family] offers the weights in [expected], each drawn as heavy as its value. */
    private fun assertWeights(family: FontFamily, expected: Map<FontWeight, Int>) {
        val faces = (family as FontListFontFamily).fonts.filterIsInstance<FaceFont>()
        assertEquals(expected, faces.associate { it.weight to it.drawnWeight })
        assertTrue(faces.all { it.font.id == AppFonts.DEFAULT })
    }

    @Test
    fun composeFamiliesInstanceVariableMontserratAcrossWeights() {
        assertWeights(
            AppSans,
            mapOf(
                FontWeight.Normal to 400,
                FontWeight.Medium to 500,
                FontWeight.SemiBold to 600,
                FontWeight.Bold to 700,
                FontWeight.ExtraBold to 800,
                FontWeight.Black to 900,
            ),
        )
        assertWeights(
            AppTitle,
            mapOf(
                FontWeight.Bold to 800,
                FontWeight.ExtraBold to 800,
                FontWeight.Black to 900,
            ),
        )
        assertWeights(
            StudioFont,
            mapOf(
                FontWeight.Normal to 400,
                FontWeight.Medium to 500,
                FontWeight.SemiBold to 600,
                FontWeight.Bold to 700,
                FontWeight.ExtraBold to 800,
                FontWeight.Black to 900,
            ),
        )
    }

    @Test
    fun interfaceStylesStillOfferMontserrat() {
        assertTrue(Looks.FONTS.contains("Montserrat"))
    }
}
