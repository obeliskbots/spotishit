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

package com.music.spotui.stream

import android.app.Application
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DataSource
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.plugin.host.media.Media3StreamSource
import com.music.spotui.plugin.host.media.ProducerLease
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Checks what a blend leaves behind when it is cancelled halfway: the incoming standby's stream
 * source is closed (which ends its hold on the extension), its own hold on the cache entry
 * ends, and the fade record ends so the crossfade no longer reports itself busy. A blend whose
 * source was handed to the main player keeps that source, and an outgoing player that plays the
 * same song keeps its own hold on the shared entry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CrossfadeAbortTest {

    private val key = "crossfade-abort-test"
    private val standbyHold = Any()
    private val mainHold = Any()

    @After
    fun tearDown() {
        static("adopted", null)
        static("fading", null)
        PlaybackCache.drop(standbyHold)
        PlaybackCache.drop(mainHold)
    }

    @Test
    fun cancellingABlendReleasesTheIncomingStandby() {
        val closes = AtomicInteger()
        val lease = ProducerLease(AutoCloseable { closes.incrementAndGet() })
        val incoming = Any()
        val pending = pending(incoming, source(lease))
        PlaybackCache.hold(standbyHold, key)
        static("adopted", pending)
        static("fading", fade(pending))
        assertTrue(CrossfadeStart.busy())

        // SongPlayer.cancelCrossfade releases the secondary player through this call.
        PlaybackStart.forgetPlayer(incoming)

        assertTrue(lease.isReleased)
        assertEquals(1, closes.get())
        assertFalse(PlaybackCache.isHeld(key))
        assertNull(static("adopted"))
        assertNull(static("fading"))
        assertFalse(CrossfadeStart.busy())
        // A second release of the same player changes nothing.
        PlaybackStart.forgetPlayer(incoming)
        assertEquals(1, closes.get())
    }

    @Test
    fun promotedBlendKeepsTheSourceItHandedOver() {
        val lease = ProducerLease(AutoCloseable { })
        val incoming = Any()
        val pending = pending(incoming, source(lease))
        set(pending, "transferred", true)
        // After the swap the main player holds the key and the standby's own hold has ended.
        set(pending, "cacheHold", null)
        PlaybackCache.hold(mainHold, key)
        static("adopted", pending)

        PlaybackStart.forgetPlayer(incoming)

        assertFalse(lease.isReleased)
        assertTrue(PlaybackCache.isHeld(key))
        assertNull(static("adopted"))
    }

    /** M22: the outgoing player plays the same song; aborting the incoming blend keeps its entry. */
    @Test
    fun abortingAnIncomingBlendKeepsTheOutgoingHoldOnASharedKey() {
        val incoming = Any()
        val pending = pending(incoming, source(ProducerLease(AutoCloseable { })))
        PlaybackCache.hold(mainHold, key)
        PlaybackCache.hold(standbyHold, key)
        static("adopted", pending)
        static("fading", fade(pending))

        PlaybackStart.forgetPlayer(incoming)

        assertTrue(PlaybackCache.isHeld(key))
        PlaybackCache.drop(mainHold)
        assertFalse(PlaybackCache.isHeld(key))
    }

    @Test
    fun fadeWhoseBlendEndedElsewhereClearsItself() {
        val pending = pending(Any(), null)
        val fade = fade(pending)
        static("fading", fade)
        // SongPlayer reports no blend in progress.
        (fade as Runnable).run()
        assertNull(static("fading"))
        assertFalse(CrossfadeStart.busy())
    }

    private fun source(lease: ProducerLease) = Media3StreamSource(
        mediaItem = MediaItem.EMPTY,
        dataSourceFactory = DataSource.Factory { throw UnsupportedOperationException() },
        audioMetadata = null,
        nowPlayingLabel = null,
        expiresAtEpochMs = 0L,
        seekable = true,
        producerLease = lease,
    )

    private fun pending(player: Any, source: Media3StreamSource?): Any {
        val type = Class.forName("com.music.spotui.stream.CrossfadeStart\$Pending")
        val value = type.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        set(value, "player", player)
        set(value, "outgoing", Any())
        set(value, "streamSource", source)
        set(value, "cacheKey", key)
        set(value, "cacheHold", standbyHold)
        return value
    }

    private fun fade(pending: Any): Any {
        val type = Class.forName("com.music.spotui.stream.CrossfadeStart\$Fade")
        val pendingType = Class.forName("com.music.spotui.stream.CrossfadeStart\$Pending")
        val constructor = type.getDeclaredConstructor(
            pendingType, Int::class.javaPrimitiveType, com.music.spotui.automix.TransitionStyle::class.java,
            Float::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Double::class.javaPrimitiveType,
            Float::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        return constructor.newInstance(pending, 4_000, com.music.spotui.automix.TransitionStyle.FADE, 0f, true, 0.0, 1f)
    }

    private fun set(target: Any, name: String, value: Any?) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }

    private fun static(name: String): Any? =
        CrossfadeStart::class.java.getDeclaredField(name).apply { isAccessible = true }.get(null)

    private fun static(name: String, value: Any?) {
        CrossfadeStart::class.java.getDeclaredField(name).apply { isAccessible = true }.set(null, value)
    }
}
