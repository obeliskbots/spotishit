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

package com.music.spotui.ui.widget

import android.app.Application
import android.content.Context
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.entity.LibraryEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The widget rows that come from the signed-in account (Home feed rows and Library shortcuts)
 * are written only for the account and generation they were loaded under, are stored with that
 * account, are shown only while it is signed in, and are removed after an account change
 * unless the account signed in now wrote them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WidgetAccountRowsTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    private fun widgetPrefs() = context.getSharedPreferences("spotishit_widget", Context.MODE_PRIVATE)

    private val feed = HomeFeedModel(
        sections = listOf(HomeSection("Jump back in", listOf(HomeItem.Playlist("Mix", "", "", id = "pl-1")))),
    )

    private val library = listOf(LibraryEntry("pl-2", "Saved", "Playlist", "", true, ""))

    @Before
    fun setUp() {
        widgetPrefs().edit().clear().commit()
        SpotifySession.replaceSession(context, "")
        HomeCache.clear(context)
        SpotifySession.replaceSession(context, "cookie-widget-a")
        // The removal started by the switch above runs on its own thread; let it finish first.
        Thread.sleep(200)
        widgetPrefs().edit().clear().commit()
    }

    @After
    fun tearDown() {
        SpotifySession.replaceSession(context, "")
        HomeCache.clear(context)
    }

    @Test
    fun rowsLoadedForAnEarlierGenerationAreNotWritten() {
        val key = HomeCache.accountCacheKey(context)
        val generation = HomeCache.generation()
        WidgetFeed.homeLoaded(context, feed, key, generation - 1)
        WidgetFeed.homeLoaded(context, feed, "another-account", generation)
        WidgetFeed.libraryLoaded(context, library, emptyList(), key, generation - 1)
        WidgetFeed.libraryLoaded(context, library, emptyList(), "another-account", generation)
        WidgetFeed.awaitWritesForTest()
        assertFalse(widgetPrefs().contains("homeSections"))
        assertFalse(widgetPrefs().contains("shortcuts"))

        WidgetFeed.homeLoaded(context, feed, key, generation)
        WidgetFeed.libraryLoaded(context, library, emptyList(), key, generation)
        WidgetFeed.awaitWritesForTest()
        assertEquals(1, WidgetState.homeSections(context).size)
        assertEquals(1, WidgetState.shortcuts(context).size)
    }

    @Test
    fun removalKeepsTheRowsOfTheAccountSignedInNow() {
        val key = HomeCache.accountCacheKey(context)
        WidgetFeed.homeLoaded(context, feed, key, HomeCache.generation())
        WidgetFeed.libraryLoaded(context, library, emptyList(), key, HomeCache.generation())
        WidgetFeed.awaitWritesForTest()

        // A removal that runs after the signed-in account wrote its rows keeps them.
        WidgetFeed.forgetAccount(context)
        assertEquals(1, WidgetState.homeSections(context).size)
        assertEquals(1, WidgetState.shortcuts(context).size)
    }

    @Test
    fun rowsOfTheNewAccountOutlastTheSwitchCleanupAndTheOldShortcutsDoNot() {
        val keyA = HomeCache.accountCacheKey(context)
        WidgetFeed.libraryLoaded(context, library, emptyList(), keyA, HomeCache.generation())
        WidgetFeed.awaitWritesForTest()

        // Account B signs in and writes its Home rows; the removal started by the switch runs on
        // its own thread and may already have run. Either way A's shortcuts are not shown (the
        // read guard alone is checked by rowsOfAnotherAccountFoundAtStartAreNotShown).
        SpotifySession.replaceSession(context, "cookie-widget-b")
        val keyB = HomeCache.accountCacheKey(context)
        WidgetFeed.homeLoaded(context, feed, keyB, HomeCache.generation())
        WidgetFeed.awaitWritesForTest()
        assertTrue("account A's shortcuts are not shown for account B", WidgetState.shortcuts(context).isEmpty())
        assertEquals(1, WidgetState.homeSections(context).size)

        WidgetFeed.forgetAccount(context)
        assertFalse("account A's shortcuts are removed", widgetPrefs().contains("shortcuts"))
        assertEquals("account B's Home rows stay", 1, WidgetState.homeSections(context).size)
    }

    @Test
    fun rowsOfAnotherAccountFoundAtStartAreNotShown() {
        val key = HomeCache.accountCacheKey(context)
        WidgetFeed.homeLoaded(context, feed, key, HomeCache.generation())
        WidgetFeed.awaitWritesForTest()
        // Stored by another account before a restart, without a removal in between.
        widgetPrefs().edit().putString("homeSectionsAccount", "another-account").commit()
        assertTrue(WidgetState.homeSections(context).isEmpty())
    }

    @Test
    fun accountChangeDeletesTheStoredWidgetCovers() {
        val cover = WidgetArt.file(context, "https://covers.example/a.jpg", WidgetArt.TILE_PX)
        cover.writeBytes(byteArrayOf(1, 2, 3))
        val other = java.io.File(WidgetArt.dir(context), "notes.txt").apply { writeText("kept") }
        WidgetFeed.forgetAccount(context)
        assertFalse("the cover of the previous account is deleted", cover.exists())
        assertTrue("other files of the folder are left", other.exists())
        other.delete()
    }

    @Test
    fun renderReadBeforeAnAccountChangeIsNotSent() {
        val generation = HomeCache.generation()
        assertTrue(SpotishitWidgets.renderStillCurrent(generation))
        // Account B signs in while a render that read account A's rows is being built.
        SpotifySession.replaceSession(context, "cookie-widget-b")
        Thread.sleep(200)
        assertFalse("the render is dropped and drawn again", SpotishitWidgets.renderStillCurrent(generation))
        assertTrue(SpotishitWidgets.renderStillCurrent(HomeCache.generation()))
    }
}
