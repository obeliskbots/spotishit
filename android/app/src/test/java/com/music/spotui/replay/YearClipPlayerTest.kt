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
package com.music.spotui.replay

import android.app.Application
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.SilenceMediaSource
import com.music.spotui.replay.ui.year.YearClipPlayer
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The music of the year story. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class YearClipPlayerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val player = YearClipPlayer(RuntimeEnvironment.getApplication(), scope)
    private val clip = YearClipPlayer.Clip("song@0", 0) { SilenceMediaSource(60_000_000) }

    @After
    fun tearDown() {
        player.release()
        scope.cancel()
    }

    /** Back from a card without music, before the clip of the card before had faded out. */
    @Test
    fun aClipThatIsFadingOutComesBack() {
        player.play(clip)
        idle(1_000)
        player.play(null)
        idle(100)
        player.play(clip)
        idle(2_000)
        assertTrue(heard().playWhenReady)
        assertEquals(1f, heard().volume, 0.001f)
    }

    /** The player whose turn it is. */
    private fun heard(): ExoPlayer {
        fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)!!
        val deck = (field(player, "decks") as Array<*>)[field(player, "live") as Int]!!
        return field(deck, "player") as ExoPlayer
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
}
