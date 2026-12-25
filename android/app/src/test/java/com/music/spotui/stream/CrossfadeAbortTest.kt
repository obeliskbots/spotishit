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
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.audio.BeatVisualizerAudioProcessor
import com.music.spotui.audio.CrossfadeFilterAudioProcessor
import com.music.spotui.cache.PlaybackCache
import com.music.spotui.di.SongPlayer
import com.music.spotui.plugin.host.media.Media3StreamSource
import com.music.spotui.plugin.host.media.ProducerLease
import java.lang.reflect.Proxy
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
        static("pending", null)
        PlaybackCache.drop(standbyHold)
        PlaybackCache.drop(mainHold)
    }

    @Test
    fun cancellingABlendReleasesTheIncomingStandby() {
        val closes = AtomicInteger()
        val lease = ProducerLease(AutoCloseable { closes.incrementAndGet() })
        val incoming = player()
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
        val incoming = player()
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
        val incoming = player()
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
        val pending = pending(player(), null)
        val fade = fade(pending)
        static("fading", fade)
        // SongPlayer reports no blend in progress.
        (fade as Runnable).run()
        assertNull(static("fading"))
        assertFalse(CrossfadeStart.busy())
    }

    /** The end of a song starts nothing while a blend counts as running, so the music stopped. */
    @Test
    fun aBlendThatFailsToStartDoesNotCountAsRunning() {
        val incoming = player("stop", "release")
        static("pending", pending(incoming, null))
        SongPlayer.beginBlend(SongPlayer.NativePlayerBundle(incoming, CrossfadeFilterAudioProcessor(), BeatVisualizerAudioProcessor(1f)))
        assertTrue(SongPlayer.isCrossfadeActive())

        // What the watcher of a blend does when its start throws.
        CrossfadeStart.cancel()

        assertFalse(SongPlayer.isCrossfadeActive())
        assertNull(SongPlayer.standbyExoPlayer())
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

    /** A player that is only compared and asked for its position, never called otherwise except for the [allowed] calls. */
    private fun player(vararg allowed: String) = Proxy.newProxyInstance(
        ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
    ) { self, method, arguments ->
        when (method.name) {
            "equals" -> self === arguments[0]
            "hashCode" -> System.identityHashCode(self)
            "toString" -> "player"
            "getCurrentPosition" -> 0L
            in allowed -> null
            else -> throw UnsupportedOperationException(method.name)
        }
    } as ExoPlayer

    private fun pending(player: ExoPlayer, source: Media3StreamSource?): Any {
        val type = Class.forName("com.music.spotui.stream.CrossfadeStart\$Pending")
        val value = type.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        set(value, "player", player)
        set(value, "outgoing", player())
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
