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

package com.music.spotui.dj

import android.app.Application
import android.media.MediaPlayer
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.forgetEarlierSong
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource

/** The DJ's spoken line: how it ends, waits and follows the music under it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DjVoiceTest {
    private val app = RuntimeEnvironment.getApplication()
    private val music = ExoPlayer.Builder(app).build()
    private val state = CurrentSongState()

    /** What the app shows; the player of a test plays no song, so it is set here. */
    @Suppress("UNCHECKED_CAST")
    private val shown = CurrentSongState::class.java.getDeclaredField("_playingState").apply { isAccessible = true }.get(state) as MutableState<Boolean>
    private val engine = DjEngine.get(app)
    private val line = File(app.cacheDir, "line.wav").apply { writeBytes(ByteArray(64)) }

    @Before
    fun setUp() {
        forgetEarlierSong()
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(line.path), ShadowMediaPlayer.MediaInfo(20_000, 0))
        songPlayer("player", music)
        SongPlayer.appCtx = app
        SongPlayer.bindState(state)
        musicPlays(true)
    }

    @After
    fun tearDown() {
        songPlayer("isCrossfading", false)
        songPlayer("awaitingStart", false)
        engine.stop()
        idle(3_000)
        SongPlayer.unbindState(state)
        songPlayer("player", null)
        SongPlayer.appCtx = null
        music.release()
    }

    @Test
    fun aSkippedLineEndsTheTalk() {
        speak()
        assertTrue(engine.talking)
        assertNotEquals(ANY_COLOUR, DjUi.tint(ANY_COLOUR))

        engine.skipTalk()
        idle(2_000)

        assertNull(speaker())
        assertFalse(engine.talking)
        assertEquals(ANY_COLOUR, DjUi.tint(ANY_COLOUR))
    }

    @Test
    fun aListStartedWhileTheDjSpeaksTakesTheRedAwayFromNowPlaying() {
        speak()

        engine.stop()
        idle(2_000)

        assertFalse(engine.talking)
        assertEquals(ANY_COLOUR, DjUi.tint(ANY_COLOUR))
    }

    @Test
    fun aSkippedLineThatWaitedForABlendIsNotSpokenAfterIt() {
        songPlayer("isCrossfading", true)
        speak()
        assertNull(speaker())

        engine.skipTalk()
        songPlayer("isCrossfading", false)
        idle(3_000)

        assertNull(speaker())
        assertFalse(engine.talking)
    }

    @Test
    fun theDjWaitsWithTheMusicAndGoesOnWithIt() {
        speak()
        val voice = checkNotNull(speaker())
        assertTrue(voice.isPlaying)

        musicPlays(false)
        assertFalse(voice.isPlaying)
        idle(120_000)
        assertTrue(engine.talking)

        musicPlays(true)
        assertTrue(voice.isPlaying)
        assertEquals(voice, speaker())
    }

    @Test
    fun aLineThatIsReadyWhileTheMusicIsPausedWaitsForIt() {
        musicPlays(false)
        speak()
        assertFalse(speaker()!!.isPlaying)

        musicPlays(true)
        assertTrue(speaker()!!.isPlaying)
        idle(25_000)
        assertNull(speaker())
        assertFalse(engine.talking)
    }

    @Test
    fun theDjSpeaksOnWhileTheNextSongLoads() {
        speak()
        songPlayer("awaitingStart", true)
        shown.value = false
        DjHook.playbackChanged()
        idle(1_000)
        assertTrue(speaker()!!.isPlaying)
    }

    @Test
    fun playDuringABreakEndsTheDjsTalk() {
        val states = ArrayList<Boolean>()
        DjVoice.playBreak(line) { states += it }
        idle(1_000)
        assertFalse(music.playWhenReady)
        assertTrue(speaker()!!.isPlaying)

        musicPlays(true)

        assertNull(speaker())
        assertTrue(music.playWhenReady)
        assertEquals(listOf(true, false), states)
    }

    @Test
    fun aBreakThatIsReadyWhileTheMusicIsPausedWaitsForPlay() {
        val states = ArrayList<Boolean>()
        musicPlays(false)
        DjVoice.playBreak(line) { states += it }
        idle(5_000)
        assertNull("nobody speaks into the listener's pause", speaker())
        assertFalse(music.playWhenReady)

        musicPlays(true)
        idle(1_000)
        assertTrue(speaker()!!.isPlaying)
        idle(25_000)
        assertNull(speaker())
        assertEquals(listOf(true, false), states)
    }

    @Test
    fun aBreakThatWaitsIsCalledOffWithTheTalk() {
        musicPlays(false)
        DjVoice.playBreak(line) { }
        idle(1_000)
        assertTrue(DjVoice.waits())

        engine.skipTalk()
        musicPlays(true)
        idle(1_000)

        assertFalse(DjVoice.waits())
        assertNull(speaker())
        assertTrue(music.playWhenReady)
    }

    /** The music is lowered while the DJ looks for a new set, also when its first song has no spoken line. */
    @Test
    fun aNewSetWithoutASpokenLinePlaysAtFullVolume() {
        DjVoice.duck()
        idle(1_000)
        assertTrue(music.volume < 0.3f)

        val planned = planned()
        planned.voiceState = 3
        call("beginTalk", planned)
        idle(2_000)

        assertEquals(1f, music.volume, 0.01f)
    }

    @Test
    fun aSampleOfTheVoiceIsHeardWhileNoMusicPlays() {
        musicPlays(false)
        var ends = 0
        DjVoice.play(line) { ends++ }
        idle(1_000)
        assertTrue(speaker()!!.isPlaying)

        idle(25_000)
        assertEquals(1, ends)
        assertNull(speaker())
    }

    @Test
    fun aSecondSampleEndsTheFirst() {
        val ended = ArrayList<Int>()
        DjVoice.play(line) { ended += 1 }
        DjVoice.play(line) { ended += 2 }
        idle(1_000)
        assertEquals(listOf(1), ended)
        idle(25_000)
        assertEquals(listOf(1, 2), ended)
    }

    /** Lets the DJ speak [line] over the music, as it does at the start of a set. */
    private fun speak() {
        call("startTalk", planned().also { it.voice = line })
        idle(2_000)
    }

    /** The first song of a set. */
    private fun planned(): DjEngine.Planned {
        val track = DjTrack("1234567890123456789012", "Song", "Artist", "", "", 180_000, false)
        return DjEngine.Planned(DjPlanner.Pick(track, DjPlanner.MOOD, 1.0, ""), 1, true)
    }

    private fun call(name: String, planned: DjEngine.Planned) {
        DjEngine::class.java.getDeclaredMethod(name, DjEngine.Planned::class.java).apply { isAccessible = true }.invoke(engine, planned)
    }

    /** Play or pause, as the player reports it to the app. */
    private fun musicPlays(on: Boolean) {
        if (on) music.play() else music.pause()
        shown.value = on
        DjHook.playbackChanged()
        idle(50)
    }

    private fun speaker(): MediaPlayer? =
        DjVoice::class.java.getDeclaredField("speaking").apply { isAccessible = true }.get(null) as MediaPlayer?

    private fun songPlayer(name: String, value: Any?) =
        SongPlayer::class.java.getDeclaredField(name).apply { isAccessible = true }.set(null, value)

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private companion object {
        /** A blue as Compose packs it: the ARGB value in the upper half. */
        const val ANY_COLOUR = 0xff204060L shl 32
    }
}
