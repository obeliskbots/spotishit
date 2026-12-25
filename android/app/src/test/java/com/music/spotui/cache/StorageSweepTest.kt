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
import com.music.spotui.cache.StorageBudget.Group
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration

/**
 * Checks that a sweep shortly after a full measure takes only the managed song folders anew, and
 * that a full measure is made when it is asked for or when the limit falls.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StorageSweepTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val mb = CacheSettings.MB
    private val limit = 4 * CacheSettings.GB
    private val settings = File(app.filesDir, "sweep-test-settings.bin")

    @After
    fun tearDown() {
        settings.delete()
    }

    @Test
    fun aSweepSoonAfterAFullMeasureReusesTheOtherFolders() {
        settings.writeBytes(ByteArray(1000))
        val first = StorageBudget.enforce(app, limit, managedSongBytes = 10 * mb, full = true)
        val appData = first[Group.APP_DATA]

        settings.writeBytes(ByteArray(5000))
        val second = StorageBudget.enforce(app, limit, managedSongBytes = 12 * mb)

        assertEquals("the other folders keep their measured size", appData, second[Group.APP_DATA])
        assertEquals("the song folders are taken anew", first[Group.SONGS] + 2 * mb, second[Group.SONGS])
        assertEquals(second, StorageBudget.last)

        val full = StorageBudget.enforce(app, limit, managedSongBytes = 12 * mb, full = true)
        assertEquals(appData + 4000, full[Group.APP_DATA])
    }

    /** The hours after a pause: the folders are not walked again while Android counts the same as before. */
    @Test
    fun anUntouchedPhoneIsMeasuredAgainOnlyAfterHours() {
        val count = StorageBudget.systemCount
        try {
            var system = 2 * mb
            StorageBudget.systemCount = { system }
            settings.writeBytes(ByteArray(1000))
            val first = StorageBudget.enforce(app, limit, managedSongBytes = 0L, full = true)

            // The file grows beyond Android's count, which stays the same here, so a walk would be seen.
            settings.writeBytes(ByteArray(3 * mb.toInt()))
            ShadowSystemClock.advanceBy(Duration.ofMinutes(90))
            assertEquals(first, StorageBudget.enforce(app, limit, managedSongBytes = 0L))

            ShadowSystemClock.advanceBy(Duration.ofHours(5))
            val later = StorageBudget.enforce(app, limit, managedSongBytes = 0L)
            assertNotEquals("a full measure after six hours", first, later)

            settings.writeBytes(ByteArray(1000))
            system += 5 * mb
            ShadowSystemClock.advanceBy(Duration.ofMinutes(30))
            assertNotEquals("a full measure once Android counts more", later, StorageBudget.enforce(app, limit, managedSongBytes = 0L))
        } finally {
            StorageBudget.systemCount = count
        }
    }

    /** Android can end the app while a song is prepared; its copies, whole songs, stayed for ever. */
    @Test
    fun theWorkspaceOfADownloadThatWasCutOffIsRemovedOnceItIsOld() {
        val old = System.currentTimeMillis() - StorageBudget.TEMPORARY_AGE_MS - 60_000L
        val left = listOf("direct-download-1b9d6bcd", "drmare-1b9d6bcd", "direct-save").map { File(app.cacheDir, it) }
        for (workspace in left) {
            workspace.mkdirs()
            File(workspace, "song.wav").run { writeBytes(ByteArray(5000)); setLastModified(old) }
            workspace.setLastModified(old)
        }
        val running = File(app.cacheDir, "direct-download-running").apply { mkdirs() }
        File(running, "song.wav").writeBytes(ByteArray(7000))

        // A folder counts as changed when the file in it is removed, so it goes with the next full measure.
        val sizes = StorageBudget.enforce(app, limit, managedSongBytes = 0L, full = true)
        assertEquals(emptyList<File>(), left.flatMap { it.listFiles().orEmpty().toList() })
        assertEquals(7000L, sizes[Group.TEMPORARY])
        running.deleteRecursively()
    }

    @Test
    fun aLowerLimitMeasuresEverythingAgain() {
        settings.writeBytes(ByteArray(1000))
        val first = StorageBudget.enforce(app, limit, managedSongBytes = 0L, full = true)

        settings.writeBytes(ByteArray(3000))
        val lower = StorageBudget.enforce(app, limit / 2, managedSongBytes = 0L)

        assertEquals(first[Group.APP_DATA] + 2000, lower[Group.APP_DATA])
    }

    @Test
    fun everyFolderCountsOnceInItsGroup() {
        val before = StorageBudget.measure(app)
        val extension = File(app.filesDir, "extensions/sweep-test")
        val files = mapOf(
            File(app.filesDir, "downloads/sweep/song.flac") to 7000,
            File(app.cacheDir, "image_manager_disk_cache/sweep.0") to 300,
            File(extension, "code.jar") to 40,
            File(extension, "data/cache/song.part") to 5000,
            File(app.dataDir, "sweep-folder/a/b/c.bin") to 90,
        )
        try {
            files.forEach { (file, bytes) -> file.apply { parentFile?.mkdirs() }.writeBytes(ByteArray(bytes)) }
            val after = StorageBudget.measure(app)
            val grown = Group.values().associateWith { after[it] - before[it] }.filterValues { it != 0L }
            assertEquals(
                mapOf(
                    Group.IMAGES to 300L, Group.EXTENSION_CACHE to 5000L, Group.DOWNLOADS to 7000L,
                    Group.ADD_ONS to 40L, Group.APP_DATA to 90L,
                ),
                grown,
            )
            // The first measure of a process also adds up the folders for its log line.
            val enforced = StorageBudget.enforce(app, limit, managedSongBytes = after[Group.SONGS], full = true)
            Group.values().forEach { assertEquals(it.name, after[it], enforced[it]) }
        } finally {
            files.keys.forEach { it.delete() }
            extension.deleteRecursively()
            File(app.dataDir, "sweep-folder").deleteRecursively()
            File(app.filesDir, "downloads/sweep").deleteRecursively()
        }
    }
}
