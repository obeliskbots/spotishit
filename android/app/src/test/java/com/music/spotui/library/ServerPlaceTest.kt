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

package com.music.spotui.library

import android.app.Application
import android.content.ContextWrapper
import com.music.spotui.MyApplication
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.plugin.api.v1.LibraryItem
import com.music.spotui.ui.navigation.serverRoute
import java.lang.reflect.Proxy
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Music from a folder on the listener's server names that folder, and its page can be opened again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ServerPlaceTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val song = LibraryItem(id = "/Night/1.flac", title = "Song")

    @Before
    fun setUp() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
    }

    @After
    fun tearDown() {
        // A save that is still waiting would go into the storage of the next test.
        val writer = CurrentSongState::class.java.getDeclaredField("sessionWriter").apply { isAccessible = true }.get(state) as ExecutorService
        writer.submit {}.get(30, TimeUnit.SECONDS)
    }

    private fun page(): ServersViewModel {
        val store = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(ExtensionStore::class.java)) { _, _, _ -> null } as ExtensionStore
        return ServersViewModel(state, store)
    }

    @Test
    fun theFolderThatPlaysCanBeOpenedAgain() {
        val first = page()
        assertEquals("", first.place())
        first.open("dav", "Home")
        first.openFolder(LibraryItem(id = "/Night/", title = "Night", artworkId = "c1"))
        first.play(context, listOf(song), song)
        assertEquals(PhoneList("Night", serverRoute(first.place())), state.phoneList)

        val again = page()
        again.openAt(first.place())
        assertEquals("dav", again.browsing.value)
        assertEquals(first.path.value, again.path.value)
        // The page was closed since; showing it again after a turn of the phone does not reopen the folder.
        while (again.back()) Unit
        again.openAt(first.place())
        assertNull(again.browsing.value)
    }

    @Test
    fun aSearchResultBelongsToNoFolder() {
        val page = page()
        page.open("dav", "Home")
        page.search("song")
        page.play(context, listOf(song), song)
        assertNull(state.phoneList)
    }
}
