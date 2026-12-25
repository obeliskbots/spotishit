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
package com.music.spotui.stream

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The packed list of headphone corrections, its search, and a correction on an equalizer profile. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HeadphoneProfilesTest {
    private fun first(query: String) = list.search(query, 1).map(list::name).singleOrNull()

    @Test
    fun valuesAreThoseOfAutoEq() {
        assertTrue(list.size > 6000)
        // Every model has a name and values that the equalizer's sliders can show.
        for (index in 0 until list.size) {
            assertTrue(list.name(index).isNotBlank())
            assertTrue(list.bands(index).all { it in -12f..12f && it * 2 == Math.round(it * 2).toFloat() })
            assertTrue(list.level(index) in -12f..0f)
        }
        val sony = list.search("Sony WH-1000XM4", 1).single()
        assertEquals("Sony WH-1000XM4", list.name(sony))
        assertArrayEquals(SONY_BANDS, list.bands(sony), 0f)
        assertEquals(SONY_LEVEL, list.level(sony), 0f)
    }

    @Test
    fun theSearchForgivesSpacesCaseAndOrder() {
        for (query in listOf("sony wh-1000xm4", "wh1000xm4", "WH 1000 xm4", "xm4 sony wh")) assertEquals(query, "Sony WH-1000XM4", first(query))
        assertTrue(list.search("no such headphones", 5).isEmpty())
        assertEquals(40, list.search("", 40).size)
        assertEquals("the name that begins with the words comes first", "Sennheiser HD 600", first("sennheiser hd 600"))
    }

    @Test
    fun aConnectedDeviceFindsItsModel() {
        fun models(device: String) = list.forDevice(device, 4).map(list::name)
        assertEquals("Sony WH-1000XM4", models("WH-1000XM4").first())
        assertTrue("Sony WH-1000XM4" in models("LE_WH-1000XM4"))
        assertTrue(models("TV").isEmpty())
        assertTrue(models("Kitchen speaker").isEmpty())
    }

    @Test
    fun aCorrectionIsKeptAndTakenOffAgain() {
        val profile = EqualizerProfile().apply { preamp = -1f }
        val sony = list.search("Sony WH-1000XM4", 1).single()
        profile.correct(list.name(sony), list.bands(sony), list.level(sony))
        val saved = EqualizerProfile.parse(profile.json().toString())
        assertTrue(saved.on && saved.corrected())
        assertEquals("Sony WH-1000XM4", saved.preset)
        assertArrayEquals(SONY_BANDS, saved.bands, 0f)
        assertEquals("the listener's own level is kept under it", SONY_LEVEL - 1f, saved.preamp, 0f)

        // Other headphones replace the first ones and do not add up.
        val other = list.search("Sennheiser HD 600", 1).single()
        saved.correct(list.name(other), list.bands(other), list.level(other))
        assertEquals(list.level(other) - 1f, saved.preamp, 0f)

        // A band moved by hand is the listener's own curve.
        saved.preset = "Custom"
        assertFalse(saved.corrected())
        saved.endCorrection()
        assertEquals(-1f, saved.preamp, 0f)
        assertFalse(EqualizerProfile.parse(saved.json().toString()).corrected())
    }

    private companion object {
        val list = File("src/main/assets/headphones.xz").inputStream().use(HeadphoneProfiles::read)

        /**
         * AutoEq's fixed-band values for this model (-4.3, -1.8, -5.8, -1.4, 0.5, -0.6, 6.0, -0.8,
         * 1.0 and -2.2 dB, preamp -5.8 dB), rounded to half decibels.
         */
        val SONY_BANDS = floatArrayOf(-4.5f, -2f, -6f, -1.5f, 0.5f, -0.5f, 6f, -1f, 1f, -2f)
        const val SONY_LEVEL = -6f
    }
}
