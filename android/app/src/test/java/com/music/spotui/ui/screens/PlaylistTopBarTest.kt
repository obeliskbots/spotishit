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
package com.music.spotui.ui.screens

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.music.spotui.di.CoverPaletteColors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests the scroll-linked values of the playlist top bar: how the cover pins, shrinks and fades,
 * when the bar's backdrop and title come in, and where the play control docks. Positions use a
 * density of 1, a 100 px status bar and the bar's lower edge at 158 px.
 */
class PlaylistTopBarTest {
    private fun collapse(style: CollapseStyle) = PlaylistCollapse(LazyListState(), "header", style).apply {
        statusBottom = 100f
        barBottom = 158f
        density = 1f
        // A 248 px cover under the 58 px back row and an 8 px gap.
        leadBottom = 414f
        leadHeight = 248f
        titleCenter = 452f
        playCenter = Offset(330f, 600f)
        playRadius = 29f
    }

    @After
    fun clearFind() = PlaylistFindState.set(false)

    @Test
    fun aPinnedCoverShrinksBetweenThePinLineAndTheContentThenStopsAtItsSmallestSize() {
        val pin = collapse(CollapseStyle.PIN)
        assertEquals(1f, pin.leadScale(0f), 0.001f)
        // Its lower edge at 314 px leaves 191 px under the pin line at 123 px.
        assertEquals(191f / 248f, pin.leadScale(-100f), 0.001f)
        assertEquals(96f / 248f, pin.leadScale(-200f), 0.001f)
        assertEquals(96f / 248f, pin.leadScale(Float.NEGATIVE_INFINITY), 0.001f)
    }

    @Test
    fun aPinnedCoverFadesOnlyOverItsLastStretchToTheBar() {
        val pin = collapse(CollapseStyle.PIN)
        assertEquals(1f, pin.leadAlpha(-100f), 0.001f)
        // At its smallest size its lower edge is 61 px above the bar's edge when the fade starts.
        assertEquals((214f - 158f) / 61f, pin.leadAlpha(-200f), 0.001f)
        assertEquals(0f, pin.leadAlpha(-256f), 0.001f)
    }

    @Test
    fun aScrollingCoverFadesEvenlyFromRestUntilItMeetsTheBar() {
        val scroll = collapse(CollapseStyle.SCROLL)
        assertEquals(1f, scroll.leadScale(-200f), 0.001f)
        assertEquals(1f, scroll.leadAlpha(0f), 0.001f)
        assertEquals(0.5f, scroll.leadAlpha(-128f), 0.001f)
        assertEquals(0f, scroll.leadAlpha(-256f), 0.001f)
        // The find bar above the header pushes it down; the cover stays whole.
        assertEquals(1f, scroll.leadAlpha(40f), 0.001f)
    }

    @Test
    fun theBackdropFadesInAfterTheCoverHasGone() {
        val bar = collapse(CollapseStyle.PIN)
        assertEquals(0f, bar.backdrop(-200f), 0.001f)
        assertEquals(0f, bar.backdrop(-256f), 0.001f)
        assertEquals(0.75f, bar.backdrop(-276f), 0.001f)
        assertEquals(1f, bar.backdrop(-296f), 0.001f)
        assertEquals(1f, bar.backdrop(Float.NEGATIVE_INFINITY), 0.001f)
    }

    @Test
    fun theTitleFadesInFromTheBackdropToTheActionRow() {
        val bar = collapse(CollapseStyle.SCROLL)
        // The backdrop is in at 296 px of scrolling; the action row is 119 px below the title.
        assertEquals(0f, bar.titleAlpha(-296f), 0.001f)
        assertEquals(0.5f, bar.titleAlpha(-355.5f), 0.001f)
        assertEquals(1f, bar.titleAlpha(-415f), 0.001f)
        assertEquals(0f, bar.shade(-415f), 0.001f)
        assertEquals(1f, bar.shade(0f), 0.001f)
    }

    @Test
    fun thePlayControlDocksOnTheBarsLowerEdge() {
        val bar = collapse(CollapseStyle.PIN)
        assertNull(bar.playY(0f))
        assertNull(bar.playY(-400f))
        assertEquals(180f, bar.playY(-420f)!!, 0.001f)
        assertEquals(158f, bar.playY(-500f)!!, 0.001f)
        assertEquals(158f, bar.playY(Float.NEGATIVE_INFINITY)!!, 0.001f)
    }

    @Test
    fun theFindFieldHoldsTheBarBack() {
        val bar = collapse(CollapseStyle.PIN)
        PlaylistFindState.set(true)
        assertEquals(0f, bar.backdrop(-400f), 0.001f)
        assertEquals(0f, bar.titleAlpha(-500f), 0.001f)
        assertNull(bar.playY(-500f))
    }

    @Test
    fun theBarTakesADarkerGradientOfTheHeadersColour() {
        val grey = Color(0.5f, 0.5f, 0.5f)
        val palette = CoverPaletteColors(grey, grey, grey)
        val tone = ambienceTone(palette, 1080f, 1240f, Color.Black)
        assertEquals(tone.red, tone.green, 0.001f)
        assertTrue(tone.red > 0.1f && tone.red < 0.5f)
        val (upper, lower) = barColors(palette, 1080f, Color.Black)
        assertTrue(upper.red > lower.red && upper.red < tone.red)
    }

    @Test
    fun theToolChipsPinUnderTheBarOnceTheyReachIt() {
        val bar = collapse(CollapseStyle.PIN)
        // Not reported yet: nothing is pinned.
        assertTrue(!bar.toolsPinned(-600f))
        bar.toolsTop = 700f
        bar.toolsHeight = 32f
        // The row's top edge reaches 12 px under the bar's lower edge (158 px) at -530 px.
        assertTrue(!bar.toolsPinned(-529f))
        assertTrue(bar.toolsPinned(-530f))
        assertTrue(bar.toolsPinned(Float.NEGATIVE_INFINITY))
        // With the find row open, or the find field in use, the chips stay in the header.
        assertTrue(!bar.toolsPinned(40f))
        PlaylistFindState.set(true)
        assertTrue(!bar.toolsPinned(-600f))
    }

    @Test
    fun thePlaylistSortSheetOffersFiveChoicesAndKeepsAChosenDuration() {
        val custom = PlaylistSort(PlaylistSortField.CUSTOM)
        assertEquals(
            listOf(PlaylistSortField.CUSTOM, PlaylistSortField.ADDED, PlaylistSortField.TITLE, PlaylistSortField.ARTIST, PlaylistSortField.ALBUM),
            sortSheetFields(album = false, current = custom),
        )
        assertTrue(PlaylistSortField.DURATION in sortSheetFields(album = false, current = PlaylistSort(PlaylistSortField.DURATION)))
        assertEquals(playlistSortFields(true), sortSheetFields(album = true, current = custom))
    }
}
