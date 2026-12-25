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
package com.music.spotui.di

import android.app.Application
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Checks [SongPlayer.isReadingFile], which keeps a saved file from being written over while it plays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FileInUseTest {

    private val player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()

    @After
    fun tearDown() = player.release()

    @Test
    fun onlyTheFileAPlayerHasOpenIsInUse() {
        assertFalse(SongPlayer.isReadingFile(SONG))

        SongPlayer.markPlayerLocality(player, isLocal = true)
        player.setMediaItem(MediaItem.fromUri(SONG))
        player.prepare()
        assertTrue(SongPlayer.isReadingFile(SONG))
        assertFalse(SongPlayer.isReadingFile("/storage/emulated/0/Music/Spotishit/other.m4a"))

        player.stop()
        assertFalse(SongPlayer.isReadingFile(SONG))
    }

    @Test
    fun aWorkerThreadGetsTheSameAnswer() {
        SongPlayer.markPlayerLocality(player, isLocal = true)
        player.setMediaItem(MediaItem.fromUri(SONG))
        player.prepare()

        val answer = CompletableFuture.supplyAsync { SongPlayer.isReadingFile(SONG) }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!answer.isDone && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue(answer.get(1, TimeUnit.SECONDS))
    }

    private companion object {
        const val SONG = "/storage/emulated/0/Music/Spotishit/Song - Artist [1].m4a"
    }
}
