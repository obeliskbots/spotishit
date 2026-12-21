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

import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.ResourceFont
import com.music.spotui.R
import com.music.spotui.lyrics.studio.StudioFont
import com.music.spotui.stream.Looks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Verifies the variable Montserrat font resource, Compose families and XML weight aliases. */
class MontserratFontTest {

    @OptIn(ExperimentalTextApi::class)
    private fun assertVariableWeights(family: FontListFontFamily, expected: Map<FontWeight, Int>) {
        val fonts = family.fonts.filterIsInstance<ResourceFont>()
        assertEquals(expected.size, fonts.size)
        for (font in fonts) {
            assertEquals(R.font.montserrat_variable, font.resId)
            val axisWeight = expected[font.weight]
            assertNotNull("Unexpected weight ${font.weight}", axisWeight)
            val wghtSetting = font.variationSettings.settings.firstOrNull { it.axisName == "wght" }
            assertNotNull("Missing wght variation setting for ${font.weight}", wghtSetting)
            assertEquals(axisWeight!!.toFloat(), wghtSetting!!.toVariationValue(null), 0.01f)
        }
    }

    @Test
    fun composeFamiliesInstanceVariableMontserratAcrossWeights() {
        assertVariableWeights(
            AppSans as FontListFontFamily,
            mapOf(
                FontWeight.Normal to 400,
                FontWeight.Medium to 500,
                FontWeight.SemiBold to 600,
                FontWeight.Bold to 700,
                FontWeight.ExtraBold to 800,
                FontWeight.Black to 900,
            ),
        )
        assertVariableWeights(
            AppTitle as FontListFontFamily,
            mapOf(
                FontWeight.Bold to 800,
                FontWeight.ExtraBold to 800,
                FontWeight.Black to 900,
            ),
        )
        assertVariableWeights(
            StudioFont as FontListFontFamily,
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
    fun fontResourcesAndXmlWeightAliasesMatchVariableFont() {
        val ids = setOf(
            R.font.montserrat_variable,
            R.font.montserrat_regular,
            R.font.montserrat_bold,
            R.font.montserrat_extrabold,
            R.font.montserrat_black,
        )
        assertEquals(5, ids.size)
        assertTrue(ids.all { it != 0 })
        assertTrue("Look font choices must retain Montserrat", Looks.FONTS.contains("Montserrat"))

        val fontDir = listOf(
            File("src/main/res/font"),
            File("app/src/main/res/font"),
            File("android/app/src/main/res/font"),
        ).firstOrNull { it.isDirectory }
        assertNotNull("Could not locate res/font directory", fontDir)
        val variable = File(fontDir, "montserrat_variable.ttf")
        assertTrue("montserrat_variable.ttf must exist", variable.isFile && variable.length() > 100_000L)

        val expectedAliases = mapOf(
            "montserrat_regular" to 400,
            "montserrat_bold" to 700,
            "montserrat_extrabold" to 800,
            "montserrat_black" to 900,
        )
        for ((name, weight) in expectedAliases) {
            assertEquals("Static $name.ttf should be removed", false, File(fontDir, "$name.ttf").exists())
            val xml = File(fontDir, "$name.xml")
            assertTrue("$name.xml alias must exist", xml.isFile)
            val text = xml.readText()
            assertTrue("$name.xml must reference @font/montserrat_variable", text.contains("@font/montserrat_variable"))
            assertTrue("$name.xml must set fontWeight=$weight", text.contains("android:fontWeight=\"$weight\""))
            assertTrue("$name.xml must set wght $weight", text.contains("'wght' $weight"))
            assertNotEquals(0, R.font::class.java.getField(name).getInt(null))
        }
    }
}
