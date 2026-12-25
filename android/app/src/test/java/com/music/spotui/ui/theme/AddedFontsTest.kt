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

import android.app.Application
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Font files that the listener adds in Customize. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddedFontsTest {
    private val sources = listOf("src/main", "app/src/main").map(::File).first { it.isDirectory }
    private val caveat = File(sources, "packed/fonts/caveat.ttf")

    /** The class that checks a font file came with Android 10, and its absence closed the app. */
    @Test
    @Config(sdk = [28])
    fun aFontIsCheckedOnAndroid9() {
        assertTrue(AppFonts.drawable(caveat))
    }

    @Test
    fun aFontIsChecked() {
        assertTrue(AppFonts.drawable(caveat))
    }

    /** Both files were called "Font", so the second font took the place of the first. */
    @Test
    fun fontsNamedInOtherScriptsHaveFilesOfTheirOwn() {
        assertNotEquals(AppFonts.fileBase("手書き文字体"), AppFonts.fileBase("筆文字の書体"))
        assertEquals("Open Sans", AppFonts.fileBase("Open/ Sans"))
        assertEquals("Font", AppFonts.fileBase("../"))
    }
}
