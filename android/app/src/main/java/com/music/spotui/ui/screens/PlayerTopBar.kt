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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.music.spotui.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlayerContextLink
import com.music.spotui.ui.nowplaying.ResizeButton

/** The top line of Now Playing: close, the list or show the song plays from, and the menu. */
@Composable
fun PlayerTopBar(
    navController: NavController,
    onMenuClick: () -> Unit,
    onClose: () -> Unit,
    /** Shows the page beneath, before the page that the song plays from is opened. */
    onUncover: () -> Unit = onClose,
    /** Whether the row begins with the button that enlarges the pane. */
    resizable: Boolean = false,
    contextName: String = "",
    /** The current song; without a list to name, the title shows its album and leads there. */
    track: SongsModel? = null,
    compact: Boolean = false,
    /** The least space above the row, see [com.music.spotui.vibes.roomUnderDecor]. */
    topRoom: androidx.compose.ui.unit.Dp = 0.dp,
    podcastShow: com.music.spotui.podcast.ShowInfo? = null,
    podcast: Boolean = false,
    audiobook: com.music.spotui.audiobook.BookRef? = null,
) {
    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = if (compact) 2.dp else 16.dp)
            .padding(top = (topRoom - if (compact) 2.dp else 16.dp).coerceAtLeast(0.dp))
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (resizable) ResizeButton(Modifier.padding(end = 14.dp))
            Icon(modifier = Modifier
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    onClose()
                },
                painter = painterResource(id = R.drawable.ic_down),
                tint = Color.White,
                contentDescription = "Close")
        }

        // Spotify shows the source context here (album/playlist), not a generic label. It leaves
        // the two buttons their room when large text or a long translation makes it wide.
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f, fill = false)) {
            Text(
                text = Lang.t(when {
                    podcast -> "PLAYING FROM PODCAST"
                    audiobook != null -> "PLAYING FROM AUDIOBOOK"
                    else -> "PLAYING FROM"
                }),
                color = Color(0xFFB3B3B3),
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            val (titleText, titleModifier) = when {
                audiobook != null -> audiobook.title.ifBlank { Lang.t("Audiobook") } to Modifier
                    .widthIn(max = 200.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        navController.navigate(
                            com.music.spotui.ui.navigation.audiobookRoute(audiobook.id, audiobook.title, audiobook.author, audiobook.cover),
                        )
                    }
                podcast -> (podcastShow?.name?.ifBlank { null } ?: contextName.ifBlank { Lang.t("Podcast") }) to Modifier
                    .widthIn(max = 200.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        podcastShow?.let { navController.navigate(com.music.spotui.ui.navigation.showRoute(it.id, it.name)) } ?: QueueSheetState.open()
                    }
                else -> PlayerContextLink.title(contextName).ifBlank { "Now Playing" } to Modifier
                    .widthIn(max = 200.dp)
                    .clickable { PlayerContextLink.open(navController, onUncover, contextName, track) }
            }
            Text(
                text = Lang.name(titleText),
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = titleModifier,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                tint = Color.White,
                modifier = Modifier
                    .size(23.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onMenuClick() },
                contentDescription = "More options")
        }
    }
}
