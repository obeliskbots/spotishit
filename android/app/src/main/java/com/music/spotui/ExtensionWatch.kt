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

package com.music.spotui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import com.music.spotui.accounts.SpotifyAccountsActivity
import com.music.spotui.extensions.AutomaticChecks
import com.music.spotui.extensions.ExtensionEvent
import com.music.spotui.extensions.ExtensionEvents
import com.music.spotui.extensions.ExtensionIssues
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.quality.SourceColors
import com.music.spotui.stream.Lang
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.openExtensionPage
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter

/** Follows what the installed extensions need and says what stops the music that comes from them. */
@Composable
internal fun WatchExtensions(store: ExtensionStore, navController: NavHostController) {
    val context = LocalContext.current
    // Extensions that need the listener (a key, a sign-in, a check) mark the Home avatar and the
    // Extensions entry; the list follows the store's installed extensions. A browser check an
    // extension waits for is first run out of sight, so it is shown only if it needs the listener.
    // The same listings name the sources in Now Playing's quality badge (SourceColors).
    LaunchedEffect(store) {
        ExtensionIssues.load(context)
        SourceColors.load(context)
        store.state.collect {
            AutomaticChecks.runDue(context, it.installed)
            ExtensionIssues.update(it.installed)
            SourceColors.updateInstalled(it.installed)
        }
    }
    LaunchedEffect(store) {
        ExtensionEvents.events.filter {
            it !is ExtensionEvent.SignInNeeded && it !is ExtensionEvent.DirectRateLimited
        }.collectLatest { event ->
            when (event) {
                is ExtensionEvent.SignInNeeded, is ExtensionEvent.DirectRateLimited -> Unit
                // Brief playback messages use the shared notice pill; a button on the pill
                // starts the sign-in or opens the accounts screen.
                is ExtensionEvent.PlaybackSignInPrompt -> AppNotice.show(
                    Lang.format("{} needs you to sign in", event.extensionName),
                    AppNoticeKind.WARNING,
                    AppNotice.LONG_MS,
                    Lang.t("Sign in"),
                ) {
                    if (!store.startSignIn(event.extensionId)) {
                        navController.openExtensionPage(event.extensionId)
                    }
                }

                ExtensionEvent.PlaybackUnavailable -> AppNotice.error(
                    Lang.t("Couldn't play this track"),
                )

                ExtensionEvent.NoSource -> AppNotice.show(
                    Lang.t("Couldn't play this track"),
                    AppNoticeKind.WARNING,
                    8_000L,
                    Lang.t("Extensions"),
                ) {
                    navController.navigate(Routes.Extensions.route)
                }

                ExtensionEvent.NoSourceOnDevice -> AppNotice.show(
                    Lang.t("Direct can't play on this phone"),
                    AppNoticeKind.WARNING,
                    8_000L,
                    Lang.t("Extensions"),
                ) {
                    navController.navigate(Routes.Extensions.route)
                }

                is ExtensionEvent.MoreAccountsSuggested -> AppNotice.show(
                    Lang.format("{} hit its limit", event.extensionName),
                    AppNoticeKind.WARNING,
                    6_000L,
                    Lang.t("Add account"),
                ) {
                    SpotifyAccountsActivity.open(context)
                }

            }
        }
    }
}
