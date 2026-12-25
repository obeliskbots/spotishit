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

package com.music.spotui.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SettingsHome
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.update.AppNotice
import com.music.spotui.webengine.SiteCookies

/** Settings. The page itself is built by [SettingsHome]. */
@Composable
fun SettingsScreen(navController: NavController) {
    AndroidView(
        factory = { context ->
            val place = navController.getBackStackEntry(Routes.Settings.route).savedStateHandle
            SettingsHome.build(context, { logOut(context, navController) }, navController, place)
        },
        modifier = Modifier.fillMaxSize().padding(bottom = bottomChromeInset()),
    )
}

/** The sites that keep a Spotify sign-in in the app's web views. */
private val SPOTIFY_HOSTS = listOf("open.spotify.com", "accounts.spotify.com", "www.spotify.com")

/**
 * Logs the account out ([SpotifySession.logOut]) and opens the login page, leaving nothing to go
 * back to. The login's queued like changes, the saved session cookie, the account data in memory
 * and the login's offline catalog are removed. When the queued changes could not be removed, a
 * notice says so and nothing else happens. The login page signs in with any Spotify session it
 * finds in the web views, so those are removed too.
 */
private fun logOut(context: Context, nav: NavController) {
    if (SpotifySession.logOut(context) == null) {
        AppNotice.warning(Lang.t("Couldn't log out"))
        return
    }
    SongPlayer.pause()
    SiteCookies.forget(SPOTIFY_HOSTS)
    nav.navigate(Routes.Login.route) {
        popUpTo(nav.graph.id) { inclusive = true }
    }
}
