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
import androidx.lifecycle.ViewModelStore
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.local.LocalGroup
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.folderRoute
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.navigation.localArtistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.serverRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** "Playing from" on Now Playing leads to the page of the list, which is not opened twice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayingFromPageTest {
    private val nav = NavHostController(RuntimeEnvironment.getApplication()).apply {
        navigatorProvider.addNavigator(ComposeNavigator())
        setViewModelStore(ViewModelStore())
        graph = createGraph("start") {
            composable("start") { }
            composable(Routes.Liked.route) { }
            composable(Routes.Player.route) { }
            composable("${Routes.Playlist.route}/{pId}?name={name}", listOf(navArgument("name") { defaultValue = "" })) { }
            composable(
                "${Routes.Album.route}/{alString}?artist={artist}&date={date}&id={id}",
                listOf("artist", "date", "id").map { navArgument(it) { defaultValue = "" } },
            ) { }
            composable(Routes.Downloads.route) { }
            composable("${Routes.Folder.route}/{folderId}") { }
            composable("${Routes.Replay.route}?year={year}", listOf(navArgument("year") { type = NavType.IntType; defaultValue = -1 })) { }
            composable("${Routes.Servers.route}?place={place}", listOf(navArgument("place") { defaultValue = "" })) { }
            composable("${Routes.LocalMusic.route}/{kind}?key={key}", listOf(navArgument("key") { defaultValue = "" })) { }
            composable("${Routes.Artist.route}/{aString}?id={artistId}", listOf(navArgument("artistId") { defaultValue = "" })) { }
        }
    }

    /** Opens Now Playing over [page] and from there the list [kind] [id]; returns how many pages lie above the first. */
    private fun opened(page: String, kind: String, id: String, route: String): Int = opened(page, arrayOf(kind, id), route)

    private fun opened(page: String, target: Array<String>, route: String): Int {
        nav.navigate(page)
        nav.navigate(Routes.Player.route)
        PlayerContextLink.openAfter({ nav.navigateUp() }, nav, target, route)
        var pages = 0
        while (nav.currentDestination?.route != "start") {
            pages++
            nav.popBackStack()
        }
        return pages
    }

    @Test
    fun thePageThatIsOpenIsShownAgain() {
        assertEquals(1, opened(playlistRoute("p1", "Hits"), "playlist", "p1", playlistRoute("p1", "Playlist")))
        assertEquals(1, opened(albumRoute("Night", "Band", "", "a1"), "album", "a1", albumRoute("Night", "Band", "", "a1")))
        assertEquals(1, opened(artistRoute("Band", "b1"), "artist", "b1", artistRoute("Artist", "b1")))
        assertEquals(1, opened(Routes.Liked.route, "liked", "", Routes.Liked.route))
    }

    @Test
    fun aSongWithoutAListLeadsToTheAlbumItsTitleNames() {
        val song = SongsModel(1, "Song", "Night", "Band", "", "", spotifyTrackId = "t1")
        assertEquals(listOf("album", "", "Night"), PlayerContextLink.albumNamed(song, "Night")?.toList())
        assertNull(PlayerContextLink.albumNamed(song, "Recommended tracks"))
        assertNull(PlayerContextLink.albumNamed(song.copy(spotifyTrackId = ""), "Night"))
        assertNull(PlayerContextLink.albumNamed(null, "Night"))
    }

    @Test
    fun anAlbumKnownByNameIsNotOpenedTwice() {
        val named = albumRoute("Night", "Band")
        assertEquals(1, opened(named, arrayOf("album", "", "Night"), named))
        assertEquals(2, opened(albumRoute("Day", "Band"), arrayOf("album", "", "Night"), named))
    }

    @Test
    fun anAlbumOfThePhoneIsNotOpenedTwice() {
        val route = localAlbumRoute(7L, "Night & Day")
        val target = arrayOf("local", LocalGroup.albumKey(7L, "Night & Day"))
        assertEquals(1, opened(route, target, route))
        assertEquals(2, opened(localAlbumRoute(8L, "Night & Day"), target, route))
    }

    @Test
    fun aListKeptOnThePhoneLeadsToItsPageOnce() {
        val catalogue = listOf(albumRoute("Night & Day", "Band", id = "a1"), albumRoute("Night/Day", "Band"), artistRoute("Band & Co", "b1"))
        for (route in listOf(Routes.Downloads.route, Routes.Replay.route, folderRoute("f 1"), localArtistRoute("Band & Co")) + catalogue) {
            assertEquals(route, 1, opened(route, PlayerContextLink.phonePage(route), route))
            assertEquals(route, 2, opened(folderRoute("f2"), PlayerContextLink.phonePage(route), route))
        }
    }

    /** The page of the servers shows many folders and tells which one it is at. */
    @Test
    fun aFolderOfAServerIsNotOpenedTwice() {
        val place = """{"server":"dav","path":[["","Home",""],["/Night & Day/","Night & Day","c1"]]}"""
        val route = serverRoute(place)
        val target = PlayerContextLink.phonePage(route)
        assertEquals(listOf("servers", place), target.toList())
        nav.navigate(Routes.Servers.route)
        PlayerContextLink.openAfter({ }, nav, target, route)
        assertEquals("the folder opens above another one", place, nav.currentBackStackEntry?.arguments?.getString("place"))
        val page = nav.currentBackStackEntry
        page?.savedStateHandle?.set("place", place)
        PlayerContextLink.openAfter({ }, nav, target, route)
        assertEquals(page, nav.currentBackStackEntry)
    }

    @Test
    fun anotherPageIsOpenedAboveTheOneBeneath() {
        assertEquals(2, opened(playlistRoute("p2"), "playlist", "p1", playlistRoute("p1", "Playlist")))
        assertEquals(2, opened(playlistRoute("p1"), "album", "p1", albumRoute("Night", "Band", "", "p1")))
    }
}
