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
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * Checks that a file on the phone is read as it is now, also after it was played once and then
 * written again (as a saved song is when its lyrics are added), and that streams still use the cache.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SavedFileDataSourceTest {

    private lateinit var context: Context

    /** Answers every stream with [STREAM]; the playback cache is in front of it, as in the player. */
    private lateinit var streams: CacheDataSource.Factory

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        forgetCache()
        val cache = PlaybackCache.cache(context)
        streams = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory { ByteArrayDataSource(STREAM) }
            .setCacheWriteDataSinkFactory(PlaybackCache.sinkFactory(cache))
    }

    /** The cache of an earlier test lies in a folder and a database that ended with that test. */
    @After
    fun forgetCache() {
        for (name in listOf("facade", "instance")) ReflectionHelpers.setField(PlaybackCache, name, null)
    }

    @Test
    fun aRewrittenFileIsReadWithItsNewBytes() {
        val file = File(context.filesDir, "song.m4a")
        // Without a drive letter, so the address has the form of a path on the phone.
        val uri = Uri.parse(file.path.replace('\\', '/').substringAfter(':'))
        val factory = SavedFileDataSource.Factory(context, streams)
        val earlier = ByteArray(600_000) { 1 }
        val updated = ByteArray(620_000) { 2 }

        file.writeBytes(earlier)
        assertArrayEquals(earlier.copyOf(300_000), read(factory, uri, 300_000))
        file.writeBytes(updated)

        assertArrayEquals(updated, read(factory, uri, Int.MAX_VALUE))
    }

    @Test
    fun aStreamIsStillKeptInTheCache() {
        val uri = Uri.parse("https://example.com/saved-file-test.m4a")
        val factory = SavedFileDataSource.Factory(context, streams)

        assertArrayEquals(STREAM, read(factory, uri, Int.MAX_VALUE))

        assertEquals(STREAM.size.toLong(), PlaybackCache.cachedPrefixBytes(context, uri.toString()))
    }

    private fun read(factory: DataSource.Factory, uri: Uri, limit: Int): ByteArray {
        val source = factory.createDataSource()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(10_000)
        source.open(DataSpec(uri))
        while (out.size() < limit) {
            val count = source.read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) break
            out.write(buffer, 0, count)
        }
        source.close()
        return out.toByteArray()
    }

    private companion object {
        val STREAM = ByteArray(50_000) { 3 }
    }
}
