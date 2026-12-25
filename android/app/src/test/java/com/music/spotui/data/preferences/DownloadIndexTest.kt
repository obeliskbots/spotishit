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

package com.music.spotui.data.preferences

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.robolectric.util.ReflectionHelpers

/** The list of the downloads and its file. */
class DownloadIndexTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun entry(id: Int): DownloadEntry {
        val file = File(folder.root, "$id.m4a").apply { writeBytes(ByteArray(8)) }
        val song = IndexedSong(id, "Song $id", "Album", "Artist", "", "spotify:track:$id")
        return DownloadEntry(song, file.path, file.length(), addedAt = id.toLong())
    }

    @Test
    fun readsFollowEveryChange() {
        val index = DownloadIndex(folder.root)
        index.add("1", entry(1))
        index.addAll(mapOf("2" to entry(2), "3" to entry(3)))
        assertEquals(listOf(1, 2, 3), index.all().map { it.song.id })
        assertEquals(24L, index.totalBytes())
        index.remove("2")
        assertNull(index.get("2"))
        assertEquals(2, index.size())
        index.clear()
        assertEquals(0, index.size())
    }

    @Test
    fun onlyASongOfTheCatalogIsKnownFromMemory() {
        assertTrue(isCatalogSong("spotify:track:4uLU6hMCjMI75M1A2tKUQC"))
        assertTrue(isCatalogSong("https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC"))
        assertFalse("its file is looked for in the phone's library", isCatalogSong("spotify:local:a:b:c:1"))
        assertFalse(isCatalogSong("https://open.spotify.com/episode/4uLU6hMCjMI75M1A2tKUQC"))
    }

    @Test
    fun aReadDoesNotWaitForASave() {
        val index = DownloadIndex(folder.root)
        index.add("1", entry(1))
        val lock: Any = ReflectionHelpers.getField(index, "lock")
        val held = CountDownLatch(1)
        val done = CountDownLatch(1)
        val saving = thread { synchronized(lock) { held.countDown(); done.await(10, TimeUnit.SECONDS) } }
        assertTrue(held.await(5, TimeUnit.SECONDS))
        val read = CountDownLatch(1)
        thread { if (index.get("1") != null && index.all().size == 1) read.countDown() }
        assertTrue("the list is there while the file is written", read.await(5, TimeUnit.SECONDS))
        done.countDown()
        saving.join()
    }
}
