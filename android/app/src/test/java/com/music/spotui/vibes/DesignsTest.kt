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

package com.music.spotui.vibes

import android.content.Context
import com.music.spotui.home.HomeModules
import com.music.spotui.stream.HomeGlow
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.SeekStudio
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.theme.AppFonts
import com.music.spotui.ui.theme.FontChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks the premade designs and that every change of the Customize editor can be taken back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DesignsTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before
    fun load() {
        ThemeStore.init(context)
        LookUi.init(context)
        Vibes.load(context)
        AppFonts.load(context)
        PageStyles.load(context)
        HomeModules.init(context)
    }

    @Test
    fun everyDesignIsComplete() {
        assertEquals(Design.ALL.size, Design.ALL.map { it.name }.distinct().size)
        for (design in Design.ALL) {
            assertEquals(design.name, ThemeStore.DEFAULT.size, ThemeStore.palette(design.palette).size)
            assertEquals("${design.name} text font", design.fonts.text, AppFonts.font(design.fonts.text).id)
            if (design.fonts.titles.isNotEmpty()) assertEquals("${design.name} title font", design.fonts.titles, AppFonts.font(design.fonts.titles).id)
            assertEquals("${design.name} pages", design.pages, PageStyle.decode(design.pages.encode()))
        }
    }

    @Test
    fun wordsAreReadableInEveryDesign() {
        for (design in Design.ALL) {
            val p = ThemeStore.palette(design.palette)
            fun contrast(role: Int, behind: Int) = androidx.core.graphics.ColorUtils.calculateContrast(p[role], p[behind])
            for (behind in intArrayOf(0, 1, 2)) {
                assertTrue("${design.name}: text on $behind ${contrast(4, behind)}", contrast(4, behind) >= 7.0)
                assertTrue("${design.name}: small text on $behind ${contrast(5, behind)}", contrast(5, behind) >= 3.5)
            }
            assertTrue("${design.name}: accent ${contrast(6, 0)}", contrast(6, 0) >= 4.0)
        }
    }

    @Test
    fun nothingFallsInADesign() {
        for (design in Design.ALL) assertEquals(design.name, Particles.OFF, design.vibes.particles)
    }

    @Test
    fun aDesignShowsAsChosenAndUndoTakesItBack() {
        val before = Appearance.capture(context)
        for (design in Design.ALL) {
            design.apply(context)
            val now = Appearance.capture(context)
            assertTrue("${design.name} is not shown as chosen", design.inUse(now))
            assertEquals("Only ${design.name} is chosen", 1, Design.ALL.count { it.inUse(now) })
            Appearance.restore(context, before)
            assertEquals("${design.name} was taken back", before, Appearance.capture(context))
        }
    }

    @Test
    fun designsUseSeekBarsThatExist() {
        val names = (0 until SeekStudio.presetCount()).map { SeekStudio.presetName(it) }.toSet()
        val field = Design::class.java.getDeclaredField("seek").apply { isAccessible = true }
        for (design in Design.ALL) (field.get(design) as String?)?.let { assertTrue("${design.name}: no seek bar $it", it in names) }
    }

    @Test
    fun theFormerCapsuleSeekBarIsReadAsFineLine() {
        val names = (0 until SeekStudio.presetCount()).map { SeekStudio.presetName(it) }
        assertTrue("Capsule is still offered", "Capsule" !in names)
        for (colour in intArrayOf(0, 3)) {
            SeekStudio.restore(context, "{\"name\":\"Capsule\",\"mode\":0,\"height\":14,\"density\":30,\"opacity\":34,\"handle\":1,\"size\":20,\"color\":$colour,\"end\":0,\"dot\":0}")
            assertEquals("Fine line", names[SeekStudio.presetInUse()])
        }
        // A style of the listener's own that only shares the name is kept.
        SeekStudio.restore(context, "{\"name\":\"Capsule\",\"mode\":0,\"height\":9,\"density\":30,\"opacity\":34,\"handle\":2,\"size\":20,\"color\":0,\"end\":0,\"dot\":0}")
        assertEquals("Capsule", SeekStudio.styleName())
        assertEquals(9, SeekStudio.value(SeekStudio.HEIGHT))
    }

    @Test
    fun coloursChangeNothingElse() {
        Design.ALL.first { it.name == "Sakura" }.apply(context)
        val before = Appearance.capture(context)
        Appearance.applyPalette(context, "Midnight Iris", ThemeStore.paletteNamed("Midnight Iris"))
        val after = Appearance.capture(context)
        assertNotEquals(before.palette, after.palette)
        assertEquals(before.look, after.look)
        assertEquals(before.vibes, after.vibes)
        assertEquals(before.fonts, after.fonts)
        assertEquals(before.pages, after.pages)
        assertEquals(before.glow, after.glow)
    }

    @Test
    fun startOverAndUndo() {
        val standard = Appearance.capture(context).also { Appearance.resetAll(context) }.let { Appearance.capture(context) }
        Design.ALL.first { it.name == "Arcade" }.apply(context)
        PageStyles.setGrid(context, !PageStyles.grid)
        HomeGlow.set(context, 0xFF224466.toInt())
        val custom = Appearance.capture(context)
        Appearance.resetAll(context)
        // The grid or list of Your Library is the listener's own choice.
        assertEquals(standard.copy(grid = custom.grid, home = custom.home), Appearance.capture(context))
        Appearance.restore(context, custom)
        assertEquals(custom, Appearance.capture(context))
    }

    @Test
    fun fontsKeepWithinTheirLimits() {
        AppFonts.save(context, FontChoice("no such font", "lora", 9f))
        assertEquals(FontChoice(AppFonts.DEFAULT, "lora", AppFonts.LARGEST), AppFonts.choice)
        // Titles in the same font as the text are stored as "same".
        AppFonts.save(context, FontChoice("lora", "lora", Float.NaN))
        assertEquals(FontChoice("lora", "", 1f), AppFonts.choice)
    }

    @Test
    fun barStylesAreRecognised() {
        val order = Looks.PRESETS.indices + Looks.PRESETS.indices.reversed()
        for (i in order) {
            val style = Looks.preset(i)
            Appearance.applyBars(context, style)
            assertTrue("${Looks.PRESETS[i]} is not shown as chosen", Appearance.hasBars(Appearance.look(context), style))
        }
        // With square corners and solid cards, the classic bars come back exactly.
        Looks.save(context, Looks.preset(0))
        Appearance.applyBars(context, Looks.preset(2))
        Appearance.applyBars(context, Looks.preset(0))
        assertTrue(Appearance.look(context).classic())
    }
}
