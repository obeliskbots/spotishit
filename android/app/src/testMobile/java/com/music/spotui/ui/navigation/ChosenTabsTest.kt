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

package com.music.spotui.ui.navigation

import android.app.Application
import com.music.spotui.extensions.ExtensionOverlays
import com.music.spotui.extensions.ExtensionOverlays.OverlaySnapshot
import com.music.spotui.stream.Controls
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.Restyle
import com.music.spotui.stream.SoundFx
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** Checks whose order the tabs of the bottom bar have: the listener's, an extension's or the usual one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ChosenTabsTest {
    private val app = RuntimeEnvironment.getApplication()
    private val saved = app.getSharedPreferences("spotishit_controls", 0)
    private val look = ReflectionHelpers.getField<MutableStateFlow<OverlaySnapshot>>(ExtensionOverlays, "_state")

    /** The Classic look, whose bar leaves the order alone: a split bar shows Search by itself at the end. */
    @Before
    fun oneRowOfTabs() {
        SoundFx.init(app)
        Looks.save(app, Looks.preset(0))
        LookUi.init(app)
    }

    @After
    fun nothingChosen() {
        Looks.prefs(app).edit().clear().commit()
        LookUi.init(app)
        look.value = OverlaySnapshot()
        saved.edit().clear().commit()
    }

    private fun shown(): List<String> =
        LookUi.tabs(Controls.tabs(listOf(Routes.Home, Routes.Search, Routes.Library))).map { it.route }

    private fun choose(vararg tabs: String) {
        ReflectionHelpers.callStaticMethod<Unit>(
            Controls::class.java, "setTabs",
            ReflectionHelpers.ClassParameter.from(android.content.Context::class.java, app),
            ReflectionHelpers.ClassParameter.from(List::class.java, tabs.toList()),
        )
    }

    /** The listener's order was lost to that of an extension with a look of its own, whatever Settings showed. */
    @Test
    fun theChosenOrderComesBeforeThatOfAnExtension() {
        look.value = OverlaySnapshot(navOrder = listOf("library", "home", "search"))
        assertEquals(listOf("library", "home", "search"), shown())
        choose("home", "search", "library", "liked", "history")
        assertEquals(listOf(Routes.Home, Routes.Search, Routes.Library, Routes.Liked, Routes.History).map { it.route }, shown())
        choose("home", "search", "library")
        assertEquals(listOf("home", "search", "library"), shown())
    }

    @Test
    fun theBarFollowsAChangeAtOnce() {
        val before = Restyle.count()
        choose("search", "home")
        assertNotEquals(before, Restyle.count())
        assertEquals(listOf("search", "home"), shown())
        assertEquals(JSONArray(listOf("search", "home")).toString(), saved.getString("tabs", ""))
    }
}
