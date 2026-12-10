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
import android.view.View

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import com.music.spotui.desk.Desk
import com.music.spotui.stream.PlaybackTrackInfo
import com.music.spotui.stream.SpeedCard

/**
 * Full-screen lyrics page. The lyrics are rendered by the Spicy lyrics view
 * ([SpicyHook] and [com.music.spotui.lyrics.SpicyLyrics]); the view's own close action
 * calls [onClose]. [accentColor] is accepted for call-site compatibility and is not used
 * by the shipped layout.
 */
@Composable
fun LyricsScreen(
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onClose: () -> Unit,
) {
    AndroidView(
        factory = SpicyHook.create(SpicyHook.MODE_CREATE, false, title, artist, album, onClose) as (Context) -> View,
        modifier = Modifier.fillMaxSize(),
        update = SpicyHook.create(SpicyHook.MODE_BIND, false, title, artist, album, onClose) as (View) -> Unit,
    )
}

/**
 * Inline lyrics card for the Now Playing scroll. The Spicy lyrics view is wrapped by the
 * track-info and speed card helpers, and the Desk lyrics card decorates the result. Tapping
 * the card calls [onExpand].
 */
@Composable
fun InlineLyrics(
    title: String,
    artist: String,
    album: String,
    accentColor: Color,
    onExpand: () -> Unit,
) {
    AndroidView(
        factory = Desk.lyricsCard(
            SpeedCard.factory(
                PlaybackTrackInfo.factory(
                    SpicyHook.create(SpicyHook.MODE_CREATE, true, title, artist, album, onExpand),
                ),
            ),
        ) as (Context) -> View,
        modifier = Modifier.fillMaxWidth(),
        update = SpeedCard.update(
            PlaybackTrackInfo.update(
                SpicyHook.create(SpicyHook.MODE_BIND, true, title, artist, album, onExpand),
            ),
        ) as (View) -> Unit,
    )
}
