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

import com.music.spotui.ui.navigation.bottomChromeInset
import android.content.Context
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.navigation.NavController
import com.music.spotui.browser.ManagedTabPurpose
import com.music.spotui.browser.SpotUiFeature
import com.music.spotui.browser.SpotUiSurfaceCoordinator
import com.music.spotui.data.api.SpotifySession
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.di.SpotifyWebPlayer

/**
 * Settings. The screen content is produced by the settings host; this
 * composable only passes the navigation controller through.
 */
@Composable
fun SettingsScreen(navController: NavController) {
    AndroidView(
        factory = SettingsHook(SettingsHook.MODE_CREATE, navController, null, null) as (Context) -> View,
        modifier = Modifier.fillMaxSize().padding(bottom = bottomChromeInset()),
        update = SettingsHook(SettingsHook.MODE_UPDATE, navController, null, null) as (View) -> Unit,
    )
}

/**
 * Log-out action used by the settings host.
 *
 * Logs the account out ([SpotifySession.logOut]): the signed-out login's queued like
 * changes are removed, the saved session cookie is cleared, which also retires the
 * account data held in memory, and the login's offline catalog is removed. Then it runs
 * [callback] and navigates to the login route, popping back to it inclusively. When the
 * Log out could not be made (the queued changes could not be removed), a notice says so
 * and nothing else happens.
 */
internal fun logout(context: Context, callback: () -> Unit, nav: NavController) {
    if (SpotifySession.logOut(context) == null) {
        com.music.spotui.update.AppNotice.warning(com.music.spotui.stream.Lang.t("Couldn't log out. Try again."))
        return
    }
    callback()
    nav.navigate(Routes.Login.route) {
        popUpTo(Routes.Login.route) { inclusive = true }
    }
}

/**
 * Default log-out callback used when the settings host passes none. It does
 * nothing beyond the cache and navigation work in [logout].
 */
internal fun logoutDefault() = Unit

/** Opens the Spotify browser surface (or the fallback web player view). */
internal fun openBrowser() {
    val host = SpotUiFeature.browserHost()
    if (host != null) {
        host.setManagedTabPurpose(
            if (SpotifyWebPlayer.requiresLogin) {
                ManagedTabPurpose.LOGIN
            } else {
                ManagedTabPurpose.PLAYER
            },
        )
        if (host.ensureManagedSpotifyTab()) {
            SpotUiSurfaceCoordinator.showBrowserAtSpotify()
        }
    } else if (SpotifyWebPlayer.requiresLogin) {
        SpotifyWebPlayer.showSpotifyLogin()
    } else {
        SpotifyWebPlayer.showSpotifyPlayer()
    }
}
