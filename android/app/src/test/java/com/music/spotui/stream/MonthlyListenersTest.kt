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

import android.app.Application
import android.content.Context
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The number of monthly listeners on Now Playing, in English and in another language. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MonthlyListenersTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val bundledTable = Lang.bundledTable
    private val defaultLocale = Locale.getDefault()

    @After
    fun tearDown() {
        Lang.load(context, Lang.DEFAULT)
        Lang.bundledTable = bundledTable
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun largeNumbersAreShortened() {
        assertEquals("", PlaybackTrackInfo.listeners(-1))
        assertEquals("1 monthly listener", PlaybackTrackInfo.listeners(1))
        assertEquals("42.5M monthly listeners", PlaybackTrackInfo.listeners(42_590_000L))
    }

    @Test
    fun theNumberFollowsTheLanguage() {
        Lang.bundledTable = Lang.TableReader { _, _ ->
            SourceLanguageTables.of(mapOf("{} monthly listeners" to "Слушателей в месяц: {}"))
        }
        Lang.load(context, "ru")
        Locale.setDefault(Locale.forLanguageTag("ru"))
        assertEquals("Слушателей в месяц: 37,6\u00A0млн", PlaybackTrackInfo.listeners(37_640_000L))
    }
}
