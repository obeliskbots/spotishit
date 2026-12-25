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

package com.music.spotui.ui.notification

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The car's radio button is on as long as the station it started plays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CarRadioButtonTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val state = CurrentSongState()
    private val songs = List(3) { n -> SongsModel(id = n + 1, title = "Song $n", album = "", singer = "", coverUri = "", url = "", spotifyTrackId = "track$n") }

    /** Without a connection no station is found. */
    @Before
    fun setUp() = shadowOf(context.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(null)

    /** Gives [use] the library of a car whose radio button started the station that plays. */
    private fun station(use: suspend (CarLibrary, waitForWork: suspend () -> Unit) -> Unit) = runBlocking {
        val work = Job()
        val car = CarLibrary(context, AppRepository(Api(context)), state, CoroutineScope(coroutineContext + work)) {}
        state.replaceQueueByUser(songs)
        CarLibrary::class.java.getDeclaredField("radioChoice").apply { isAccessible = true }.setLong(car, state.latestUserChoice())
        assertTrue(car.radioOn)
        use(car) { work.children.toList().joinAll() }
        work.cancel()
    }

    @Test
    fun aPressThatFindsNoStationLeavesTheButtonOn() = station { car, waitForWork ->
        car.startSongRadio(songs[0]) { throw AssertionError("nothing changed") }
        assertTrue("while it is looked for", car.radioOn)
        waitForWork()
        assertEquals(songs, state.queue.value)
        assertTrue(car.radioOn)
    }

    @Test
    fun anotherListTurnsTheButtonOff() = station { car, waitForWork ->
        car.startSongRadio(songs[0]) {}
        state.replaceQueueByUser(songs.reversed())
        assertFalse(car.radioOn)
        waitForWork()
        assertFalse(car.radioOn)
    }

    @Test
    fun aPressWithoutAStationLeavesTheButtonOff() = station { car, waitForWork ->
        state.replaceQueueByUser(songs.reversed())
        car.startSongRadio(songs[0]) {}
        waitForWork()
        assertFalse(car.radioOn)
    }
}
