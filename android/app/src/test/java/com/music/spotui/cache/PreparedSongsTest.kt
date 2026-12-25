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
package com.music.spotui.cache

import android.app.Application
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Verifies how many songs an extension is offered for the room its cache folder has ([PreparedSongs]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PreparedSongsTest {
    private val mb = 1024L * 1024L
    private val recent = 60_000L
    private val old = StorageBudget.WEB_IN_USE_MS + 1L

    private fun files(count: Int, megabytes: Long, ageMs: Long = recent) =
        List(count) { PreparedSongs.CachedFile(megabytes * mb, ageMs) }

    @Test
    fun anExtensionThatPreparesOpeningsHasNoLimit() {
        assertEquals(Int.MAX_VALUE, PreparedSongs.room(emptyList(), 50 * mb))
        assertEquals(Int.MAX_VALUE, PreparedSongs.room(files(40, 1), 50 * mb))
        assertEquals("songs that were played are whole", Int.MAX_VALUE, PreparedSongs.room(files(1, 2) + files(6, 40), 50 * mb))
    }

    @Test
    fun aSongThatIsStillArrivingIsNoOpening() {
        val arriving = PreparedSongs.CachedFile(3 * mb, 1_000L)
        val note = PreparedSongs.CachedFile(2_000L, recent)
        assertEquals(0, PreparedSongs.room(files(1, 40) + arriving + note, 50 * mb))
    }

    @Test
    fun wholeSongsAreOfferedOnlyWhileTheyCanBeKept() {
        assertEquals("the one prepared just now takes up the room", 0, PreparedSongs.room(files(1, 40), 50 * mb))
        assertEquals("older songs make way", 1, PreparedSongs.room(files(4, 40, old), 50 * mb))
        assertEquals(4, PreparedSongs.room(files(1, 40), 200 * mb))
        assertEquals("more than the share is held already", 0, PreparedSongs.room(files(6, 40), 200 * mb))
    }

    /** Openings are removed after a while, and then only songs that were played or play next are left. */
    @Test
    fun anExtensionStaysWithoutALimitAfterItsOpeningsAreGone() {
        val context = RuntimeEnvironment.getApplication()
        CacheSettings.setLimitBytes(context, CacheSettings.MIN_LIMIT_BYTES)
        val extension = File(context.filesDir, "extensions/opener")
        val now = System.currentTimeMillis()
        fun file(name: String, bytes: Long, at: Long) = File(extension, name).apply {
            parentFile!!.mkdirs()
            RandomAccessFile(this, "rw").use { it.setLength(bytes) }
            setLastModified(at)
        }
        file("current.json", 10L, now - 3_600_000L)
        file("data/cache/song", 40 * mb, now - recent)
        assertEquals("whole songs only", 0, PreparedSongs.room(context, "opener"))
        val opening = file("data/cache/opening", 2 * mb, now - recent)
        assertEquals(Int.MAX_VALUE, PreparedSongs.room(context, "opener"))
        opening.delete()
        assertEquals(Int.MAX_VALUE, PreparedSongs.room(context, "opener"))
        file("current.json", 11L, now - 2 * recent)
        assertEquals("another version may work in another way", 0, PreparedSongs.room(context, "opener"))
        extension.deleteRecursively()
    }
}
