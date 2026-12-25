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

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.R
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel

/**
 * An episode among others, as Home and Search list them: cover, title and [subtitle]. A tap opens
 * its page and the button at the end runs [onPlay]. As on a song's row, a swipe to the right adds
 * it to the queue and a long press opens its menu.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EpisodeListRow(
    navController: NavController,
    vm: PlayerViewModel,
    episode: EpisodeInfo,
    subtitle: String,
    modifier: Modifier = Modifier,
    onOpen: () -> Unit = { EpisodePages.open(navController, episode) },
    onPlay: () -> Unit,
) {
    val active = episode.song.id == vm.currentSongId.value
    val playing = active && vm.currentSongPlayingState.value
    var menuOpen by remember(episode.id) { mutableStateOf(false) }
    SongSwipeRow({ vm.addToQueue(episode.song) }) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(onLongClick = { menuOpen = true }, onClick = onOpen)
                .then(modifier),
        ) {
            ResilientArtworkImage(
                url = episode.cover,
                modifier = Modifier.size(64.dp).clip(LookUi.round(8f)),
                highRes = false,
                compact = true,
                contentDescription = "",
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = Lang.name(episode.title),
                    color = ZiroTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = Lang.name(subtitle),
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(ZiroTextPrimary)
                    .clickable(role = Role.Button, onClick = onPlay),
            ) {
                Icon(
                    painter = painterResource(if (playing) R.drawable.wgt_ic_pause else R.drawable.wgt_ic_play),
                    contentDescription = Lang.t(if (playing) "Pause" else "Play"),
                    tint = AppBackground,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
    if (menuOpen) {
        SongOptionsSheet(episode.song, navController, LocalContext.current, onDismiss = { menuOpen = false })
    }
}
