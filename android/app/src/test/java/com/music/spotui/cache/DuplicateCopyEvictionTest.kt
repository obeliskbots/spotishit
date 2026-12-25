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
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.music.spotui.di.ExtensionStreams
import com.music.spotui.di.SongPlayer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
 * Checks that removing duplicate cached copies of a song (see
 * [PlaybackCache.evictDuplicateProviders]) leaves the copies that a player reads (M33), that a
 * hold taken while a copy is being removed reports it at once instead of waiting (M6, M52), that
 * holds of other keys and the end of a hold do not wait for a removal (M41), and that releasing
 * the main player ends its hold on its cache entry (M33).
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DuplicateCopyEvictionTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val trackId = "4Do4JWdvKWwIAuR0e931Zb"
    private val keep = "extension|first|spotify:track:$trackId"
    private val held = "extension|second|spotify:track:$trackId"
    private val loose = "extension|third|spotify:track:$trackId"
    private val owner = Any()
    private val instanceField = PlaybackCache::class.java.getDeclaredField("facade").apply { isAccessible = true }
    private var previous: Any? = null
    private lateinit var cache: SimpleCache

    @Before
    fun setUp() {
        previous = instanceField.get(PlaybackCache)
        val folder = File(context.cacheDir, "duplicate-eviction-${System.nanoTime()}")
        cache = SimpleCache(folder, NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
        instanceField.set(PlaybackCache, cache)
    }

    @After
    fun tearDown() {
        PlaybackCache.beforeDuplicateRemoval = null
        PlaybackCache.drop(owner)
        instanceField.set(PlaybackCache, previous)
        cache.release()
    }

    /** A copy that a player holds (the playing song, a prepared standby) stays; others go. */
    @Test
    fun heldCopyOfAnotherProviderIsKept() {
        listOf(keep, held, loose).forEach(::write)
        PlaybackCache.hold(owner, held)

        PlaybackCache.evictDuplicateProviders(context, trackId, keep)

        assertEquals(4L, PlaybackCache.cachedPrefixBytes(context, keep))
        assertEquals(4L, PlaybackCache.cachedPrefixBytes(context, held))
        assertEquals(0L, PlaybackCache.cachedPrefixBytes(context, loose))
    }

    /**
     * M6 and M52: the removal is paused right after it found a copy removable, and a player takes
     * a hold on that copy. The hold does not wait (it is taken on the main thread): it is
     * registered at once and reports that the copy cannot be relied on, so the player does not
     * play from that copy alone. A hold taken after the removal reports the key as usual.
     */
    @Test
    fun holdTakenDuringARemovalReportsItWithoutWaiting() {
        write(loose)
        val checked = CountDownLatch(1)
        val resume = CountDownLatch(1)
        PlaybackCache.beforeDuplicateRemoval = {
            checked.countDown()
            resume.await(5, TimeUnit.SECONDS)
        }
        val eviction = Thread { PlaybackCache.evictDuplicateProviders(context, trackId, keep) }
        eviction.start()
        try {
            assertTrue(checked.await(5, TimeUnit.SECONDS))

            val started = System.nanoTime()
            assertFalse("the copy is being removed", PlaybackCache.hold(owner, loose))
            assertFalse(PlaybackCache.protect(loose))
            val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("the hold took $tookMs ms", tookMs < 1_000L)
            assertTrue(PlaybackCache.isHeld(loose))
            assertTrue("the removal is still paused", eviction.isAlive)
        } finally {
            PlaybackCache.release(loose)
            resume.countDown()
            eviction.join(5_000)
        }
        assertEquals(0L, PlaybackCache.cachedPrefixBytes(context, loose))
        assertTrue(PlaybackCache.hold(owner, loose))
    }

    /**
     * M41: while a removal is paused before it deletes its spans, a hold of another key, the end
     * of a hold and [PlaybackCache.drop] complete at once on the calling thread.
     */
    @Test
    fun otherHoldsDoNotWaitForARemoval() {
        write(loose)
        write(keep)
        val checked = CountDownLatch(1)
        val resume = CountDownLatch(1)
        PlaybackCache.beforeDuplicateRemoval = {
            checked.countDown()
            resume.await(5, TimeUnit.SECONDS)
        }
        val eviction = Thread { PlaybackCache.evictDuplicateProviders(context, trackId, keep) }
        eviction.start()
        try {
            assertTrue(checked.await(5, TimeUnit.SECONDS))
            val other = Any()
            val started = System.nanoTime()
            assertTrue(PlaybackCache.hold(other, keep))
            assertTrue(PlaybackCache.isHeld(keep))
            PlaybackCache.hold(other, null)
            assertFalse(PlaybackCache.isHeld(keep))
            PlaybackCache.hold(owner, keep)
            PlaybackCache.drop(owner)
            PlaybackCache.protect(keep)
            PlaybackCache.release(keep)
            val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("other keys took $tookMs ms", tookMs < 1_000L)
            assertTrue("the removal is still paused", eviction.isAlive)
        } finally {
            resume.countDown()
            eviction.join(5_000)
        }
        assertEquals(0L, PlaybackCache.cachedPrefixBytes(context, loose))
        assertEquals(4L, PlaybackCache.cachedPrefixBytes(context, keep))
    }

    /** Releasing the main player ends its hold, so its entry can be trimmed again. */
    @Test
    fun releasingThePlayerEndsItsCacheHold() {
        SongPlayer::class.java.getDeclaredMethod("setActiveCacheKey", String::class.java)
            .apply { isAccessible = true }
            .invoke(SongPlayer, held)
        assertTrue(PlaybackCache.isHeld(held))

        SongPlayer.release()

        assertFalse(PlaybackCache.isHeld(held))
    }

    /**
     * Astra review M40: a route found the copy complete, then a worker removed it before a player
     * adopted it. The hold is taken without a removal in progress, and the check made after the
     * hold reports that the copy cannot be played from alone.
     */
    @Test
    fun copyRemovedBeforeAdoptionIsNotPlayedFromAlone() {
        write(keep)
        val length = androidx.media3.datasource.cache.ContentMetadataMutations()
        androidx.media3.datasource.cache.ContentMetadataMutations.setContentLength(length, 4L)
        cache.applyContentMetadataMutations(keep, length)
        assertTrue("what the route found", ExtensionStreams.playsFromCacheAlone(context, keep, held = true))

        cache.removeResource(keep)
        assertTrue(PlaybackCache.hold(owner, keep))

        assertFalse(ExtensionStreams.playsFromCacheAlone(context, keep, held = true))
    }

    /**
     * Bytes written by a non-seekable pipe stream do not count as an instant start while the
     * copy is partial; a complete copy or a seekable stream's mark does.
     */
    @Test
    fun pipeOnlyCopyIsNotAnInstantStartUntilItIsCompleteOrSeekable() {
        write(loose)
        PlaybackCache.recordStreamMetadata(
            context = context,
            key = loose,
            length = -1L,
            mimeType = "audio/flac",
            pipeOnly = true,
        )
        assertTrue(PlaybackCache.isPipeOnly(context, loose))
        assertFalse(PlaybackCache.hasInstantStart(context, loose))
        // A seekable stream of the same file clears the mark and records its length.
        PlaybackCache.recordStreamMetadata(context, loose, length = 4L, container = "flac", pipeOnly = false)
        assertFalse(PlaybackCache.isPipeOnly(context, loose))
        assertTrue(PlaybackCache.hasInstantStart(context, loose))
    }

    private fun write(key: String) {
        val span = cache.startReadWrite(key, 0L, 4L)
        val file = cache.startFile(key, 0L, 4L)
        file.writeBytes(byteArrayOf(1, 2, 3, 4))
        cache.commitFile(file, 4L)
        cache.releaseHoleSpan(span)
    }
}
