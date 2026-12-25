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

package com.music.spotui.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.PlaybackArtists

private val CATALOG_ID = Regex("[A-Za-z0-9]{22}")

/**
 * Opens the sheet with the artists and the release of [song] on a tap. Podcast episodes and songs
 * without a catalog track id have no such sheet and stay as they are.
 */
fun Modifier.opensArtistsOf(song: SongsModel): Modifier {
    if (song.url.startsWith("episode:") || !CATALOG_ID.matches(song.spotifyTrackId)) return this
    return clickable(onClickLabel = "Choose artist") {
        PlaybackArtists.show(song.spotifyTrackId, song.singer, null)
    }
}
