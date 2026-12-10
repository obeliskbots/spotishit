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

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.play.LikeBus
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroTextPrimary

/**
 * Heart toggle shown on a track row. Tapping it opens [SavedInSheet] for the
 * song. The icon is filled and tinted with the palette accent while the song
 * is in the liked set; the liked state is kept in sync with the sheet.
 */
@Composable
fun SavedInTrackControl(song: SongsModel, context: Context) {
    val likedState = remember(song.id) {
        mutableStateOf(LikeBus.expect(context, song.id.toString())).also { LikeBus.bind(it) }
    }
    val sheetOpen = remember { mutableStateOf(false) }
    val liked = likedState.value

    Icon(
        imageVector = if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
        contentDescription = if (liked) "Remove from Liked Songs" else "Add to Liked Songs",
        modifier = Modifier
            .size(40.dp)
            .animatedHeartModifier(liked)
            .clickable(
                interactionSource = MutableInteractionSource(),
                indication = null,
                onClick = { sheetOpen.value = true },
            )
            .padding(10.dp),
        tint = if (liked) AppPalette else ZiroTextPrimary,
    )

    if (sheetOpen.value) {
        SavedInSheet(
            song = song,
            context = context,
            onDismiss = { sheetOpen.value = false },
            onLikedChanged = { likedState.value = it },
        )
    }
}

/** Scales the heart up slightly while the song is liked, animating between the two sizes. */
@Composable
private fun Modifier.animatedHeartModifier(liked: Boolean): Modifier {
    val scale = animateFloatAsState(
        targetValue = if (liked) 1.18f else 1.0f,
        label = "playlist-heart-scale",
    ).value
    return this.scale(scale)
}
