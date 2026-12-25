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
import com.music.spotui.stream.PlaybackArtists
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The album page receives the album's name as the caller knows it, whatever characters it has. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AlbumRouteTest {

    private val nav = NavHostController(RuntimeEnvironment.getApplication()).apply {
        navigatorProvider.addNavigator(ComposeNavigator())
        graph = createGraph(startDestination = "home") {
            composable("home") {}
            composable(
                "${Routes.Album.route}/{uString}?artist={artist}&date={date}&id={id}",
                arguments = listOf(
                    navArgument("artist") { defaultValue = "" },
                    navArgument("date") { defaultValue = "" },
                    navArgument("id") { defaultValue = "" },
                ),
            ) {}
        }
    }

    private fun shownAlbum() = nav.currentBackStackEntry?.arguments?.getString("uString")

    /** Selects the album [name] in the sheet that lists a song's artists and its release. */
    private fun openFromArtistsSheet(name: String) {
        val type = Class.forName("com.music.spotui.stream.PlaybackArtistsData\$Entry")
        val entry = type.declaredConstructors.single { it.parameterCount == 5 }.apply { isAccessible = true }
            .newInstance("0123456789012345678901", name, "Album", "", "An artist")
        PlaybackArtists::class.java.getDeclaredMethod("navigate", Function1::class.java, type)
            .apply { isAccessible = true }
            .invoke(null, { route: String -> nav.navigate(route) }, entry)
    }

    @Test
    fun theNameArrivesUnchanged() {
        for (name in listOf("Random Access Memories", "Either/Or", "100% Hits", "What's Going On?", "#1's", "A+B & C")) {
            nav.navigate(albumRoute(name, "An artist"))
            assertEquals(name, shownAlbum())
        }
    }

    @Test
    fun theArtistsSheetOpensTheAlbumByItsName() {
        for (name in listOf("Random Access Memories", "Either/Or", "100% Hits", "What's Going On?")) {
            openFromArtistsSheet(name)
            assertEquals(name, shownAlbum())
            assertEquals("0123456789012345678901", nav.currentBackStackEntry?.arguments?.getString("id"))
        }
    }
}
