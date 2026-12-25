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

package com.music.spotui.dj

import android.app.Application
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks that the lists the DJ stores for songs, artists and playlists do not pile up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DjOldListsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val folder = File(context.filesDir, "dj")

    /** The engine is made once in a process; each test starts with a new one. */
    @Before
    @After
    fun forgetEngine() {
        DjEngine::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }

    @Test
    fun onlyListsThatAreNoLongerUsedAreRemoved() {
        folder.mkdirs()
        for (name in listOf("radio_old.tsv", "artist_old.tsv", "playlist_old.tsv", "playlists.tsv", "thumbs.tsv", "pool.tsv")) {
            stored(name, days = 15)
        }
        stored("radio_new.tsv", days = 13)

        DjReelTaste.load(context, 10_000L)

        val left = folder.listFiles().orEmpty().filter { it.isFile }.map { it.name }.sorted()
        assertEquals(listOf("playlists.tsv", "pool.tsv", "radio_new.tsv", "thumbs.tsv"), left)
    }

    private fun stored(name: String, days: Long) {
        File(folder, name).apply {
            writeText("")
            setLastModified(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days))
        }
    }
}
