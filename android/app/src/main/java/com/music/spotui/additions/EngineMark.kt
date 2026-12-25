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

package com.music.spotui.additions

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.metrolist.spotify.SpotifyLocalFile
import com.music.spotui.R
import com.music.spotui.extensions.ExtensionIcons
import com.music.spotui.plugin.host.registry.ProviderDefaults
import com.music.spotui.ui.components.LineIcon
import com.music.spotui.ui.extensions.ExtensionIcon
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * The small mark before the artists of a song the listener added to a playlist: the engine that
 * plays the song with the queue address [address].
 */
@Composable
internal fun EngineMark(address: String, modifier: Modifier = Modifier, size: Dp = 13.dp) {
    val engine = remember(address) {
        when {
            SpotifyLocalFile.isAddress(address) -> PhoneMusic.ID
            EngineSongs.isVideo(address) -> SongEngines.YOUTUBE
            else -> EngineSongs.engineOf(address)
        }
    }
    EngineIcon(engine, size, ZiroTextSecondary, modifier)
}

/**
 * The mark of [engine], or of Spotify without one. A mark that names the service is drawn in
 * [tint], the colour of the text beside it; an extension shows its own icon, or without one the
 * first letter of its [name].
 */
@Composable
internal fun EngineIcon(engine: String?, size: Dp, tint: Color, modifier: Modifier = Modifier, name: String = engine.orEmpty()) {
    when (engine) {
        null, SongEngines.SPOTIFY -> Icon(painterResource(R.drawable.ic_spotify_mark), "Spotify", modifier.size(size), tint = tint)
        ProviderDefaults.YOUTUBE_ID ->
            Icon(painterResource(R.drawable.ic_youtube_music_mark), "YouTube Music", modifier.size(size), tint = tint)
        SongEngines.YOUTUBE -> Icon(painterResource(R.drawable.ic_youtube_mark), "YouTube", modifier.size(size), tint = tint)
        EngineSongs.APPLE_MUSIC -> Icon(painterResource(R.drawable.ic_apple_music_mark), "Apple Music", modifier.size(size), tint = tint)
        PhoneMusic.ID -> LineIcon("device", tint, size, modifier.semantics { contentDescription = PhoneMusic.NAME })
        else -> {
            val context = LocalContext.current
            val icon = remember(engine) { ExtensionIcons.address(context, engine) }
            ExtensionIcon(name = name, iconUrl = icon, brandColor = null, size = size, modifier = modifier, id = engine)
        }
    }
}
