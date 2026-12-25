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
package com.music.spotui.ui

import android.app.Application
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.music.spotui.MyApplication
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.ui.components.InWindowSheetHost
import com.music.spotui.ui.components.LocalSheetCover
import com.music.spotui.ui.components.SettingsSwitchRow
import com.music.spotui.ui.components.SheetCover
import com.music.spotui.ui.screens.ArtistMenuSheet
import com.music.spotui.ui.screens.PlaylistFindBar
import com.music.spotui.ui.screens.PlaylistSort
import com.music.spotui.ui.screens.PlaylistSortField
import com.music.spotui.ui.screens.queueMoves
import com.music.spotui.ui.window.WindowHost
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What a screen reader finds: one control for a row with a switch, and a name for every option. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SpokenControlsTest {
    private val phone = PhoneWindow(400, 800)

    @Before
    fun start() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, RuntimeEnvironment.getApplication())
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
    }

    @Test
    fun aRowWithASwitchIsOneSwitch() = phone.open({ SettingsSwitchRow("Gapless", checked = true, onChange = {}) }) {
        assertEquals(listOf("Gapless" to true), controls().map { it.name to it.on })
    }

    @Test
    fun theDotsOfAnArtistOfferTheirMenu() {
        fun options(following: Boolean) = WindowHost(400, 800) {
            val cover = remember { SheetCover() }
            cover.hostView = LocalView.current
            CompositionLocalProvider(LocalSheetCover provides cover) {
                ArtistMenuSheet(ArtistsModel("Somebody", "", "4gzpq5DPGxSnKTe4SA8HAU"), following) {}
                InWindowSheetHost(cover)
            }
        }.nodes().flatMap { node -> node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } }.filter { it in OPTIONS }
        assertEquals(listOf("Share", "Show Spotify Code"), options(following = false))
        assertEquals(OPTIONS, options(following = true))
    }

    @Test
    fun aSongOfTheQueueIsMovedWithoutDragging() {
        val places = mutableListOf<Int>()
        fun moves(at: Int) = queueMoves(at, size = 3, places::add)
        assertEquals(listOf("Move down"), moves(0).map { it.label })
        assertEquals(listOf("Move up", "Move down"), moves(1).map { it.label })
        assertEquals(listOf("Move up"), moves(2).map { it.label })
        moves(1).forEach { it.action() }
        assertEquals(listOf(0, 2), places)
    }

    @Test
    fun theChosenOneOfSeveralChipsIsKnown() {
        val chosen = WindowHost(800, 800) {
            PlaylistFindBar("", {}, PlaylistSort(PlaylistSortField.TITLE, descending = false), {})
        }.nodes().filter { it.config.getOrNull(SemanticsProperties.Selected) == true }.flatMap { it.children }
        assertEquals(listOf("Title ↑"), chosen.flatMap { text -> text.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } })
    }

    private companion object {
        val OPTIONS = listOf("Share", "Pin artist", "Show Spotify Code")
    }
}
