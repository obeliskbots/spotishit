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

package com.music.spotui.tvsync

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.music.spotui.cache.PlaybackCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** The addresses the phone keeps for the songs it hands to a TV, a speaker or the watch. */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneStreamRelayTest {
    private val context = RuntimeEnvironment.getApplication()
    private val id = "4uLU6hMCjMI75M1A2tKUQC"
    private var released = 0

    @Suppress("UNCHECKED_CAST")
    private val sessions = PhoneStreamRelay::class.java.getDeclaredField("sessions").apply { isAccessible = true }
        .get(PhoneStreamRelay) as ConcurrentHashMap<String, Any>

    // A cache of its own: the app's one keeps the database of the test before.
    private val cache = SimpleCache(File(context.cacheDir, "relay-${System.nanoTime()}"), NoOpCacheEvictor(), StandaloneDatabaseProvider(context))
    private val cacheField = PlaybackCache::class.java.getDeclaredField("facade").apply { isAccessible = true }
    private val appCache = cacheField.get(PlaybackCache)

    @Before
    fun useOwnCache() = cacheField.set(PlaybackCache, cache)

    @After
    fun forget() {
        PhoneStreamRelay.clear()
        cacheField.set(PlaybackCache, appCache)
        cache.release()
    }

    @Test
    fun anAddressTheSourceRefusesIsNotUsedAgain() {
        keep(refuses = true)
        runCatching { ask() }
        assertTrue("the refused address is still kept", sessions.isEmpty())
        assertEquals(1, released)
    }

    @Test
    fun anAddressFromLongAgoIsAskedForAgain() {
        keep(refuses = false)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(9))
        // No source is installed here, so asking again finds nothing.
        assertTrue(ask().startsWith("HTTP/1.1 404"))
        assertEquals(1, released)
    }

    @Test
    fun anAddressInUseIsKept() {
        keep(refuses = false)
        assertTrue(ask().endsWith("12345678"))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        assertTrue(ask().endsWith("12345678"))
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        assertTrue(ask().endsWith("12345678"))
        assertEquals(0, released)
    }

    private fun ask(): String {
        val out = ByteArrayOutputStream()
        PhoneStreamRelay.serve(context, mapOf("spotifyId" to id), "bytes=0-7", headOnly = false, output = out, tvName = "test")
        return out.toString(Charsets.ISO_8859_1.name())
    }

    /** Keeps a resolved stream of eight bytes for the song. */
    private fun keep(refuses: Boolean) {
        val source = DataSource.Factory { if (refuses) Refusing() else Eight() }
        val session = Class.forName(PhoneStreamRelay::class.java.name + "\$Session").declaredConstructors.single { it.parameterCount == 8 }
        session.isAccessible = true
        sessions[id] = session.newInstance(id, "test|$id|${SystemClock.elapsedRealtime()}|$refuses", Uri.parse("https://example.invalid/a"), source, 8L, "audio/mpeg", "Test", { released++; Unit })
    }

    private class Refusing : BaseDataSource(true) {
        override fun open(dataSpec: DataSpec): Long = throw IOException("403")
        override fun getUri(): Uri? = null
        override fun close() = Unit
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
    }

    private class Eight : BaseDataSource(true) {
        private var at = 0
        override fun open(dataSpec: DataSpec): Long {
            at = dataSpec.position.toInt()
            return 8L - at
        }
        override fun getUri(): Uri = Uri.parse("https://example.invalid/a")
        override fun close() = Unit
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (at >= 8) return -1
            buffer[offset] = ('1'.code + at++).toByte()
            return 1
        }
    }
}
