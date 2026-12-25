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
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.di.SongPlayer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks that the uncompressed copy of a song stays while a player may still open it again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DirectCacheTranscoderTest {

    private val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
    private val wav = File.createTempFile("capture", ".wav").apply { writeBytes(silence(seconds = 2)) }

    /** On Windows a virus scanner may hold a new file for a moment, in which it can neither be renamed nor deleted. */
    @Before
    fun awaitOwnFile() {
        val other = File(wav.path + ".free")
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (!wav.renameTo(other) && System.nanoTime() < deadline) Thread.sleep(20)
        while (!other.renameTo(wav) && System.nanoTime() < deadline) Thread.sleep(20)
    }

    @After
    fun tearDown() {
        player.release()
        wav.delete()
    }

    @Test
    fun aCopyNoPlayerUsesIsRemovedAtOnce() {
        DirectCacheTranscoder.deleteWhenClosed(wav)
        assertFalse(wav.exists())
    }

    @Test
    fun aCopyThatPlaysIsRemovedAfterThePlayerClosedIt() {
        SongPlayer.markPlayerLocality(player, isLocal = true)
        player.setMediaItem(MediaItem.fromUri(Uri.Builder().path(wav.path).build()))
        player.prepare()

        DirectCacheTranscoder.deleteWhenClosed(wav)
        shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.SECONDS)
        assertTrue(wav.exists())

        // The player closes the file on its own thread, so a check may still find it open and wait
        // for the next one; the looper's clock moves on until a check finds it closed.
        player.stop()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (wav.exists() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            Thread.sleep(5)
        }
        assertFalse(wav.exists())
    }

    /** A 16-bit mono WAV file of silence. */
    private fun silence(seconds: Int): ByteArray {
        val rate = 8_000
        val data = rate * 2 * seconds
        return ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(data)
            .array()
    }
}
