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
import android.content.ContextWrapper
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import com.music.spotui.MyApplication
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.screens.QueueSheetState
import com.music.spotui.ui.viewmodel.AlbumViewModel
import com.music.spotui.ui.viewmodel.ArtistViewModel
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** A tap on what "Playing from" names on Now Playing always opens something. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayingFromTapTest {
    private val state = CurrentSongState()
    private val nav = NavHostController(RuntimeEnvironment.getApplication()).apply {
        navigatorProvider.addNavigator(ComposeNavigator())
        graph = createGraph("start") {
            composable("start") { }
            composable(Routes.Liked.route) { }
            composable(Routes.Downloads.route) { }
            composable("${Routes.Artist.route}/{aString}?id={artistId}", listOf(navArgument("artistId") { defaultValue = "" })) { }
            composable("${Routes.Playlist.route}/{pId}?name={name}", listOf(navArgument("name") { defaultValue = "" })) { }
            composable(
                "${Routes.Album.route}/{alString}?artist={artist}&date={date}&id={id}",
                listOf("artist", "date", "id").map { navArgument(it) { defaultValue = "" } },
            ) { }
        }
    }
    private val songs = List(3) { SongsModel(it + 1, "Song $it", "Night", "Band", "", "", spotifyTrackId = "t$it") }
    private var uncovered = 0

    @Before
    fun setUp() {
        // The state is saved through MyApplication.instance; the test context stands behind it.
        val app = MyApplication()
        ContextWrapper::class.java.getDeclaredField("mBase").apply { isAccessible = true }.set(app, RuntimeEnvironment.getApplication())
        MyApplication::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        SongPlayer.bindState(state)
    }

    @After
    fun tearDown() {
        QueueSheetState.close()
        SongPlayer.unbindState(state)
        // A save that is still waiting would go into the storage of the next test.
        val writer = CurrentSongState::class.java.getDeclaredField("sessionWriter").apply { isAccessible = true }.get(state) as ExecutorService
        writer.submit {}.get(30, TimeUnit.SECONDS)
    }

    /** Taps the title while song [index] plays from a list called [name]; returns the page that is shown. */
    private fun tap(index: Int = 0, name: String = "Night"): String? {
        val song = songs[index]
        state.updateSongState("", song.title, song.singer, true, song.id, index, name)
        PlayerContextLink.open(nav, { uncovered++ }, name, song)
        return nav.currentDestination?.route?.substringBefore('/')
    }

    private fun assertQueueOpened() {
        assertTrue(QueueSheetState.visible)
        assertEquals("start", nav.currentDestination?.route)
        assertEquals("Now Playing stays behind the queue", 0, uncovered)
    }

    @Test
    fun aRecommendedSongLeadsToTheListItFollows() {
        state.replaceQueueByUser(songs, SpotifyPlaybackContext("playlist", "37i9dQZF1DXcBWIGoYBM5M"))
        state.noteRecommended(songs.takeLast(1))
        assertEquals(Routes.Playlist.route, tap(index = 2))
        assertEquals("37i9dQZF1DXcBWIGoYBM5M", nav.currentBackStackEntry?.arguments?.getString("pId"))
        assertFalse(QueueSheetState.visible)
    }

    @Test
    fun likedSongsAndListsOfThePhoneOpen() {
        state.replaceQueueByUser(songs, SpotifyPlaybackContext("collection", "tracks"))
        assertEquals(Routes.Liked.route, tap())
        state.replaceQueueByUser(songs)
        state.nameStartedList(PhoneList("Downloads", Routes.Downloads.route))
        assertEquals(Routes.Downloads.route, tap(name = "Downloads"))
    }

    @Test
    fun aSongWithoutAListLeadsToItsAlbum() {
        state.replaceQueueByUser(songs)
        assertEquals(Routes.Album.route, tap())
        assertEquals("Night", nav.currentBackStackEntry?.arguments?.getString("alString"))
    }

    @Test
    fun aSongRadioOpensTheQueue() {
        state.replaceQueueByUser(songs)
        state.noteStartedList(null, radio = "Song 0")
        tap()
        assertQueueOpened()
    }

    @Test
    fun aRecommendedSongAfterASingleSongOpensTheQueue() {
        state.replaceQueueByUser(songs)
        state.noteRecommended(songs.takeLast(1))
        tap(index = 2)
        assertQueueOpened()
    }

    /** Starts the queue from the page of the album Night. */
    private fun playAlbum() {
        val model = AlbumViewModel(AppRepository(Api(RuntimeEnvironment.getApplication())), state)
        model.loadAlbumSongs("Night", "Band", "a1")
        model.updateQueue(songs)
    }

    /** Only the first of these led to the album; the others opened the queue or another album. */
    @Test
    fun everySongOfAnAlbumQueueLeadsToTheAlbum() {
        playAlbum()
        state.noteRecommended(songs.takeLast(1))
        assertEquals("Recommended tracks", PlayerContextLink.title("Night", songs[2].id))
        for (index in songs.indices) {
            nav.popBackStack("start", inclusive = false)
            assertEquals(Routes.Album.route, tap(index, name = if (index == 1) "Another album" else "Night"))
            assertEquals("a1", nav.currentBackStackEntry?.arguments?.getString("id"))
        }
        assertEquals("a song added by hand", "Night", PlayerContextLink.title("Another album", songs[1].id))
        assertFalse(QueueSheetState.visible)
    }

    /** The first song had no name to show and opened the queue, the next ones their albums. */
    @Test
    fun theSongsOfAnArtistLeadToTheArtist() {
        val model = ArtistViewModel(AppRepository(Api(RuntimeEnvironment.getApplication())), state)
        val overview = ReflectionHelpers.getField<MutableStateFlow<Response<ArtistOverviewModel>>>(model, "_overview")
        overview.value = Response.Success(ArtistOverviewModel(id = "b1", name = "Band"))
        model.updateQueue(songs)
        assertEquals("Band", PlayerContextLink.title(""))
        assertEquals(Routes.Artist.route, tap(name = ""))
        assertEquals("b1", nav.currentBackStackEntry?.arguments?.getString("artistId"))
    }

    /** The playlist played next is no album, and a radio of a song none either. */
    @Test
    fun theNameOfAnAlbumEndsWithItsQueue() {
        playAlbum()
        state.replaceQueueByUser(songs.reversed(), SpotifyPlaybackContext("collection", "tracks"))
        assertEquals(Routes.Liked.route, tap())
        playAlbum()
        state.noteStartedList(null, radio = "Song 0")
        nav.popBackStack("start", inclusive = false)
        uncovered = 0
        tap()
        assertQueueOpened()
    }
}
