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

package com.music.spotui.ui.tv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.music.spotui.extensions.ExtensionEvent
import com.music.spotui.extensions.ExtensionEvents
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice

/** Tells the listener on the TV why a song does not play, as the phone's shell does. */
@Composable
internal fun TvPlaybackNotices() {
    LaunchedEffect(Unit) { ExtensionEvents.events.collect { event -> tvNotice(event)?.let(AppNotice::error) } }
}

/**
 * The message for [event], or null when the TV shows none. It has no button, unlike the phone's: the
 * TV gets its extensions and their sign-ins from the phone.
 */
internal fun tvNotice(event: ExtensionEvent): String? = when (event) {
    ExtensionEvent.PlaybackUnavailable, ExtensionEvent.NoSourceOnDevice, ExtensionEvent.NoSource ->
        Lang.t("Couldn't play this track")
    is ExtensionEvent.PlaybackSignInPrompt -> Lang.format("{} needs you to sign in", event.extensionName)
    is ExtensionEvent.MoreAccountsSuggested -> Lang.format("{} hit its limit", event.extensionName)
    is ExtensionEvent.SignInNeeded, is ExtensionEvent.DirectRateLimited -> null
}
