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
import com.music.spotui.plugin.api.v1.TrackDescriptor
import java.io.File
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Checks when a cached opening is long enough that its extension is not asked to prepare the song. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CachedOpeningTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val instanceField = PlaybackCache::class.java.getDeclaredField("facade").apply { isAccessible = true }
    private var previous: Any? = null
    private lateinit var cache: SimpleCache

    @Before
    fun setUp() {
        previous = instanceField.get(PlaybackCache)
        cache = SimpleCache(File(context.cacheDir, "opening-${System.nanoTime()}"), NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
        instanceField.set(PlaybackCache, cache)
    }

    @After
    fun tearDown() {
        instanceField.set(PlaybackCache, previous)
        cache.release()
    }

    @Test
    fun anOpeningOfFiveSecondsIsEnough() {
        // 256 KB of a song with 256 kbit/s last eight seconds, those of a lossless one two.
        assertTrue(holds("a", cached = 256 * 1024, length = 5_760_000))
        assertFalse(holds("b", cached = 256 * 1024, length = 23_000_000))
        assertTrue(holds("c", cached = 1024 * 1024, length = 23_000_000))
        assertFalse("too little to start from", holds("d", cached = 100 * 1024, length = 2_000_000))
        assertTrue("the whole song", holds("e", cached = 60_000, length = 60_000, durationMs = 3_000))
        assertFalse("nothing cached", holds("f", cached = 0, length = 5_760_000))
        assertFalse("unknown length", holds("g", cached = 256 * 1024, length = 5_760_000, durationMs = 0))
    }

    private fun holds(name: String, cached: Int, length: Long, durationMs: Long = 180_000): Boolean {
        val id = name.padEnd(22, 'x')
        val key = PlaybackCache.extensionKey("source", "320", "spotify:track:$id", PlaybackCache.externalAssetKey("source", "320", id))
        if (cached > 0) {
            val hole = cache.startReadWrite(key, 0L, cached.toLong())
            val file = cache.startFile(key, 0L, cached.toLong())
            file.writeBytes(ByteArray(cached))
            cache.commitFile(file, cached.toLong())
            cache.releaseHoleSpan(hole)
        }
        PlaybackCache.recordContentLength(context, key, length)
        val track = TrackDescriptor("spotify:track:$id", spotifyTrackId = id, durationMs = durationMs, preferredQuality = "320")
        assertFalse("another source", PlaybackCache.holdsOpening(context, "other", track))
        return PlaybackCache.holdsOpening(context, "source", track)
    }
}
