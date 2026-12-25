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
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.SongsModel
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Checks that a language change while the process runs (here through TV sync) drops the catalog
 * data loaded in the previous language at once, through the production language path, instead
 * of waiting for the next catalog request (round 3, M5).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LanguageScopeTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val bundledTable = Lang.bundledTable
    private val defaultLocale = Locale.getDefault()

    @Before
    fun setUp() {
        Lang.bundledTable = Lang.TableReader { _, tag -> SourceLanguageTables.of(SourceLanguageTables.read(tag)) }
        HomeCache.forgetCatalogForTest()
        SpotifySession.changeSession(context, "cookie-language", "")
        TvSyncStreamBridge.applyLanguageTag(context, Lang.DEFAULT)
    }

    @After
    fun tearDown() {
        TvSyncStreamBridge.applyLanguageTag(context, Lang.DEFAULT)
        Lang.bundledTable = bundledTable
        Locale.setDefault(defaultLocale)
        SpotifySession.changeSession(context, "", "")
        HomeCache.clear(context)
    }

    /** "{} songs" stands for a number of songs; another text that ends in "songs" stays whole. */
    @Test
    fun onlyANumberOfSongsUsesTheCountedText() {
        TvSyncStreamBridge.applyLanguageTag(context, "ar")
        assertEquals("24 أغنية", Lang.view("24 songs"))
        assertEquals("\u200E1.2K\u200E أغنية", Lang.view("1.2K songs"))
        assertEquals("Quite another kind of songs", Lang.view("Quite another kind of songs"))
        assertEquals("\u200E1.2 GB\u200E من \u200E5 GB\u200E", Lang.view("1.2 GB of 5 GB"))
        assertEquals("3 س", Lang.view("3h"))
        assertEquals("Deutsch", Lang.view("Deutsch"))
    }

    @Test
    fun languageChangeDropsTheDataOfThePreviousLanguageAtOnce() {
        val key = HomeCache.accountCacheKey(context)
        val generation = HomeCache.generation()
        assertTrue(HomeCache.publish(context, key, generation) { HomeCache.likedSongs = songs(3) })
        assertNotNull(HomeCache.likedSongs)

        TvSyncStreamBridge.applyLanguageTag(context, "de")
        assertEquals("de", Lang.tag())
        // No catalog request ran in between; the language change alone dropped the data.
        assertNull(HomeCache.likedSongs)
        assertTrue(HomeCache.generation() > generation)
        assertEquals("$key-de", HomeCache.accountCacheKey(context))
    }

    private fun songs(count: Int) = (0 until count).map { i ->
        SongsModel(i, "Song $i", "Album", "Artist", "", "spotify:track:$i")
    }
}
