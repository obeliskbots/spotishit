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

package com.music.spotui.ui.navigation

import android.app.Application
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import com.music.spotui.local.LocalGroup
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Every page that is opened by a name opens for every name a catalogue can hold. The navigation
 * library throws for an address without a page, so a name that changes the address ends the app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PageRouteTest {

    private val nav = NavHostController(RuntimeEnvironment.getApplication()).apply {
        navigatorProvider.addNavigator(ComposeNavigator())
        graph = createGraph(startDestination = "home") {
            composable("home") {}
            for (pattern in PATTERNS) {
                val optional = Regex("\\{(\\w+)\\}").findAll(pattern.substringAfter('?', "")).map { it.groupValues[1] }
                composable(pattern, arguments = optional.map { navArgument(it) { defaultValue = "" } }.toList()) {}
            }
        }
    }

    private fun shown(argument: String) = nav.currentBackStackEntry?.arguments?.getString(argument)

    private fun opens(route: String, page: Routes, argument: String, value: String) {
        nav.navigate(route)
        assertEquals(route, page.route, nav.currentDestination?.route?.substringBefore('/'))
        assertEquals(route, value, shown(argument))
    }

    @Test
    fun aNameWithAnyCharacterOpensItsPage() {
        for (name in NAMES) {
            opens(albumRoute(name, name, "2024", "a1"), Routes.Album, "uString", name)
            assertEquals(name, shown("artist"))
            assertEquals("a1", shown("id"))
            opens(albumRoute(name), Routes.Album, "uString", name)
            opens(artistRoute(name, "b1"), Routes.Artist, "aString", name)
            assertEquals("b1", shown("artistId"))
            opens(artistRoute(name), Routes.Artist, "aString", name)
            opens(artistReleasesRoute(name, "b1"), Routes.ArtistReleases, "aString", name)
            opens(playlistRoute("c1", name), Routes.Playlist, "name", name)
            opens(showRoute("d1", name), Routes.Show, "name", name)
            opens(episodeRoute("e1", name, 5L), Routes.Episode, "name", name)
            opens(audiobookRoute("f1", name, name, "https://a/b?c=d&e#f"), Routes.Audiobook, "name", name)
            assertEquals("https://a/b?c=d&e#f", shown("cover"))
            opens(categoryRoute(name, name), Routes.Category, "genre", name)
            opens(localArtistRoute(name), Routes.LocalMusic, "key", name)
            opens(localAlbumRoute(7L, name), Routes.LocalMusic, "key", LocalGroup.albumKey(7L, name))
            opens(folderRoute(name), Routes.Folder, "folderId", name)
        }
    }

    @Test
    fun aMissingNameStillOpensThePage() {
        for (name in listOf("", " ")) {
            for (route in listOf(albumRoute(name, "", "", "a1"), artistRoute(name, "b1"), artistReleasesRoute(name, "b1"), albumRoute(name), artistRoute(name))) {
                nav.navigate(route)
                assertEquals(route, route.substringBefore('/'), nav.currentDestination?.route?.substringBefore('/'))
            }
        }
    }

    private companion object {
        val NAMES = listOf(
            "Spaceman / Faces", "Either/Or", "/", "//", "100% Hits", "%2F", "%", "What's Going On?", "?", "#1's", "A+B & C",
            "a=b", "{uString}", "\"Heroes\"", "...", "..", "\\", "Привет / мир", "性交波", "🚀 / 🛸", "line\nbreak", "ok:colon;semi",
        )

        /** The addresses registered in [MyNavHost]. */
        val PATTERNS = listOf(
            "${Routes.Album.route}/{uString}?artist={artist}&date={date}&id={id}",
            "${Routes.Artist.route}/{aString}?id={artistId}",
            "${Routes.ArtistReleases.route}/{aString}?id={artistId}",
            "${Routes.Playlist.route}/{pId}?name={name}",
            "${Routes.Show.route}/{sId}?name={name}",
            "${Routes.Episode.route}/{eId}?name={name}&start={start}",
            "${Routes.Audiobook.route}/{bId}?name={name}&author={author}&cover={cover}",
            "${Routes.Category.route}/{genre}?title={title}",
            "${Routes.LocalMusic.route}/{kind}?key={key}",
            "${Routes.Folder.route}/{folderId}",
        )
    }
}
