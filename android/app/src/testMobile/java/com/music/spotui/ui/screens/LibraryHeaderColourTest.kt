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

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.music.spotui.PagePictures
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.stream.HomeGlow
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.window.WindowHost
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The title and the buttons of Your Library can be read on the glow behind them. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LibraryHeaderColourTest {
    private val context: Application = RuntimeEnvironment.getApplication()

    @Before
    fun light() {
        ThemeStore.apply(context, "Paper", "F6F7F9 FFFFFF EDEFF3 E2E6EC 15181C 5A626C 1F7A4D C4CAD3 D3304A 444B55")
    }

    @After
    fun tidy() {
        HomeGlow.prefs(context).edit().clear().commit()
        ThemeStore.apply(context, ThemeStore.DEFAULT_NAME, ThemeStore.DEFAULT_PALETTE)
    }

    private fun colour(): Color {
        var seen = Color.Unspecified
        WindowHost(400, 800) { seen = libraryHeaderColour() }
        return seen
    }

    @Test
    fun aLightPageHasAWhiteTitleOnTheDarkGlow() = assertEquals(Color.White, colour())

    @Test
    fun withoutTheGlowTheTitleHasTheColourOfText() {
        HomeGlow.prefs(context).edit().putInt(HomeGlow.KEY, HomeGlow.DARK).commit()
        assertEquals(ZiroTextPrimary, colour())
    }

    @Test
    fun onADarkPageTheTitleKeepsTheColourOfText() {
        ThemeStore.apply(context, ThemeStore.DEFAULT_NAME, ThemeStore.DEFAULT_PALETTE)
        assertEquals(ZiroTextPrimary, colour())
    }

    @Test
    fun pictures() = PagePictures.take(context, "library-header") {
        val host = WindowHost(400, 800) {
            Box(Modifier.fillMaxSize().background(AppBackground)) {
                LibraryAmbientBackdrop()
                Column(Modifier.padding(top = 32.dp)) {
                    LibraryHeader(AccountModel(name = "S", imageUrl = ""), false, "", {}, {}, {}, {}, {})
                }
            }
        }
        val view = host.activity.window.decorView
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }
}
