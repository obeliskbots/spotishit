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
package com.music.spotui.ui

import android.app.Application
import com.bumptech.glide.load.engine.cache.DiskLruCacheWrapper
import com.bumptech.glide.signature.ObjectKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Glide's key generator logs through android.util.Log, so the test runs under Robolectric. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ImageDiskCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun entriesSurviveClosingTheIndexAndMatchTheDefaultCache() {
        val directory = folder.newFolder("image_manager_disk_cache")
        // An entry stored by the image loader's default cache is found by this cache.
        DiskLruCacheWrapper.create(directory, 1L shl 20).put(ObjectKey("old")) { file ->
            file.writeText("before"); true
        }
        val cache = ImageDiskCache(directory, 1L shl 20)
        assertEquals("before", cache.get(ObjectKey("old"))!!.readText())

        cache.put(ObjectKey("cover")) { file -> file.writeText("pixels"); true }
        assertTrue(cache.closeIndex())
        // Closing an index that is not open does nothing.
        assertFalse(cache.closeIndex())

        // The next read opens the index again from its journal.
        val file = cache.get(ObjectKey("cover"))
        assertNotNull(file)
        assertEquals("pixels", file!!.readText())

        // A writer that reports failure leaves no entry; a second write of a stored key is skipped.
        cache.put(ObjectKey("broken")) { false }
        assertNull(cache.get(ObjectKey("broken")))
        cache.put(ObjectKey("cover")) { other -> other.writeText("replaced"); true }
        assertEquals("pixels", cache.get(ObjectKey("cover"))!!.readText())

        cache.delete(ObjectKey("cover"))
        assertNull(cache.get(ObjectKey("cover")))
        cache.clear()
        assertNull(cache.get(ObjectKey("old")))
    }

    @Test
    fun indexInUseIsNotClosedUntilTheWriteEnds() {
        val directory = folder.newFolder("image_manager_disk_cache")
        val cache = ImageDiskCache(directory, 1L shl 20)
        val writing = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        // A cover that is still being written holds the cache, as a slow download does.
        val writer = Thread {
            cache.put(ObjectKey("slow")) { file ->
                writing.countDown()
                finish.await()
                file.writeText("late"); true
            }
        }
        writer.start()
        assertTrue(writing.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(ImageDiskCache.CloseResult.BUSY, cache.tryCloseIndex())
        finish.countDown()
        writer.join(5_000L)
        assertEquals(ImageDiskCache.CloseResult.CLOSED, cache.tryCloseIndex())
        assertEquals(ImageDiskCache.CloseResult.NOT_CLOSED, cache.tryCloseIndex())
        assertEquals("late", cache.get(ObjectKey("slow"))!!.readText())
    }

    @Test
    fun clearOfAClosedIndexDeletesTheEntries() {
        val directory = folder.newFolder("image_manager_disk_cache")
        val cache = ImageDiskCache(directory, 1L shl 20)
        cache.put(ObjectKey("cover")) { file -> file.writeText("pixels"); true }
        assertTrue(cache.closeIndex())
        cache.clear()
        assertEquals(0, directory.listFiles()?.size ?: 0)
        assertNull(cache.get(ObjectKey("cover")))
    }

    @Test
    fun aReadThatReopensTheIndexRightAfterAParkKeepsItsRepark() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val cache = ImageDiskCache.create(app)!!
        cache.put(ObjectKey("cover")) { file -> file.writeText("pixels"); true }
        val tasks = ArrayList<Runnable>()
        val previous = ImageDiskCache.parkRunner
        ImageDiskCache.parkRunner = { tasks += it }
        try {
            ImageDiskCache.park("in a test")
            assertEquals(1, tasks.size)
            // A late cover load opens the index again after the close, and its re-park is planned
            // on the main thread before the park's own outcome arrives there.
            ImageDiskCache.afterCloseAttempt = {
                assertNotNull(cache.get(ObjectKey("cover")))
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            }
            tasks[0].run()
            ImageDiskCache.afterCloseAttempt = null
            val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            looper.idle()
            // The re-park is still pending: it closes the reopened index after its delay.
            looper.idleFor(31, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(2, tasks.size)
            tasks[1].run()
            looper.idle()
            assertEquals(ImageDiskCache.CloseResult.NOT_CLOSED, cache.tryCloseIndex())
        } finally {
            ImageDiskCache.afterCloseAttempt = null
            ImageDiskCache.unpark()
            ImageDiskCache.parkRunner = previous
        }
    }

    @Test
    fun aBusyParkThatEndsAfterAReturnToTheForegroundPlansNoRetry() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val cache = ImageDiskCache.create(app)!!
        val writing = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        val writer = Thread {
            cache.put(ObjectKey("slow")) { file ->
                writing.countDown()
                finish.await()
                file.writeText("late"); true
            }
        }
        writer.start()
        assertTrue(writing.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val tasks = ArrayList<Runnable>()
        val previous = ImageDiskCache.parkRunner
        ImageDiskCache.parkRunner = { tasks += it }
        try {
            ImageDiskCache.park("in a test")
            // The app returns to the foreground while the park finds the cache in use.
            ImageDiskCache.afterCloseAttempt = { ImageDiskCache.unpark() }
            tasks[0].run()
            ImageDiskCache.afterCloseAttempt = null
            val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            looper.idleFor(16, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(1, tasks.size)
        } finally {
            ImageDiskCache.afterCloseAttempt = null
            ImageDiskCache.unpark()
            ImageDiskCache.parkRunner = previous
            finish.countDown()
            writer.join(5_000L)
        }
        assertEquals("late", cache.get(ObjectKey("slow"))!!.readText())
    }

    @Test
    fun noCacheDirectoryMeansNoDiskCache() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val withoutCache = object : android.content.ContextWrapper(app) {
            override fun getCacheDir(): java.io.File? = null
        }
        assertNull(ImageDiskCache.create(withoutCache))
    }

    @Test
    fun sizeCapLimitsLargeBudgetsWhileKeepingSmallerLimits() {
        assertEquals(ImageDiskCache.MAX_DISK_CACHE_BYTES, ImageDiskCache.capSize(250_000_000L))
        assertEquals(32_000_000L, ImageDiskCache.capSize(32_000_000L))
        assertEquals(80_000_000L, ImageDiskCache.MAX_DISK_CACHE_BYTES)
    }
}
