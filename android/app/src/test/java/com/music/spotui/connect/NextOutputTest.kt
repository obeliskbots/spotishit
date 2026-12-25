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

package com.music.spotui.connect

import android.app.Application
import android.content.ContextWrapper
import android.os.Looper
import com.music.spotui.MyApplication
import com.music.spotui.cast.CastDevice
import com.music.spotui.cast.SpeakerCast
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.PageRendererGoneTest
import java.io.IOException
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** What a Connect device does that takes the music after the listener chose the next output. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NextOutputTest {
    private val context = RuntimeEnvironment.getApplication()
    private val rig = ConnectTestRig()
    private val state = CurrentSongState()
    private val laptop = ConnectDevice(rig.desktopId, "Laptop", "Computer")
    private val speaker = CastDevice("kitchen", "Kitchen", "Test", "127.0.0.1", 1, video = false)
    private val connectorBefore = SpeakerCast.connector
    private val sheet = Robolectric.buildActivity(PageRendererGoneTest.PictureActivity::class.java).setup()
    private val picker = ConnectPicker(sheet.get()) {}

    @Before
    fun aSongIsChosen() {
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, context)
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        ReflectionHelpers.setField(ConnectManager, "coordinator", rig.coordinator)
        SpeakerCast.connector = { _, _ -> throw IOException("no speaker") }
        val song = SongsModel(1, "Song", "Album", "Artist", "", "spotify:track:${rig.oldTrack}", rig.oldTrack)
        SongPlayer.bindState(state)
        state.updateQueue(listOf(song))
        state.updateSongState("", song.title, song.singer, false, song.id, 0, song.album)
        picker.show(listOf(laptop))
        rig.holdPosts = CountDownLatch(1)
    }

    @After
    fun restore() {
        rig.holdPosts?.countDown()
        ConnectState.clearRemote(false)
        ReflectionHelpers.setField(ConnectManager, "coordinator", null)
        SpeakerCast.connector = connectorBefore
        SongPlayer.unbindState(state)
        rig.executor.shutdownNow()
        sheet.pause().stop().destroy()
    }

    @Test
    fun aDeviceThatAnswersInTimeIsTheOutput() {
        choose("Laptop")
        rig.holdPosts?.countDown()
        waitFor { ConnectState.remote() != null }
        assertEquals(laptop.deviceId, ConnectState.remote()?.id)
        assertEquals(listOf("play"), endpoints())
    }

    @Test
    fun aDeviceThatAnswersAfterTheNextChoiceIsPaused() {
        choose("Laptop")
        choose("Kitchen")
        rig.holdPosts?.countDown()
        waitFor { "pause" in endpoints() }
        assertEquals(listOf("play", "pause"), endpoints())
        assertNull(ConnectState.remote())
    }

    private fun choose(name: String) {
        picker.choices(listOf(speaker)).single { it.name == name }.choose()
        if (name == "Laptop") waitFor { rig.posts.isNotEmpty() }
    }

    /** What the laptop was told to do. */
    private fun endpoints(): List<String> = rig.posts.filter { laptop.deviceId in it.first }
        .map { (_, body) -> Regex(""""endpoint":"([a-z_]+)"""").find(body)?.groupValues?.get(1).orEmpty() }

    private fun waitFor(reached: () -> Boolean) {
        val end = System.nanoTime() + 15_000_000_000L
        while (!reached() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("sent ${rig.posts}", reached())
    }
}
