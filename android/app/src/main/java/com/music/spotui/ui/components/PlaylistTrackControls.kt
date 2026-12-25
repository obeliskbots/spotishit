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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.play.LikeBus
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroTextPrimary

/**
 * The save control of a track row, drawn as a heart. A tap saves the song to Liked Songs and shows
 * where it is saved, as every save button does ([SaveSheet]). The heart is filled in the accent
 * colour while the song is liked. What cannot be a liked song has no heart ([SaveSheet.canSave]).
 */
@Composable
fun SavedInTrackControl(song: SongsModel, context: Context) {
    if (!SaveSheet.canSave(song.url)) return
    val likedState = remember(song.id) {
        mutableStateOf(LikeBus.expect(context, song.id.toString())).also { LikeBus.bind(it) }
    }
    val liked = likedState.value
    val view = LocalView.current

    Icon(
        painter = rowIcon(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder),
        contentDescription = if (liked) "Saved" else "Add to Liked Songs",
        modifier = Modifier
            .size(40.dp)
            .animatedHeartModifier(liked)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { SaveSheet.tap(context, view, song) },
            )
            .padding(10.dp),
        tint = if (liked) AppPalette else ZiroTextPrimary,
    )
}

/** Scales the heart up slightly while the song is liked, animating between the two sizes. */
@Composable
private fun Modifier.animatedHeartModifier(liked: Boolean): Modifier {
    // Nearly every heart rests as it was first shown, so the motion is built at its first change.
    val first = remember { liked }
    val moved = remember { booleanArrayOf(false) }
    if (liked != first) moved[0] = true
    if (!moved[0]) return scale(heartScale(liked))
    val size = remember { Animatable(heartScale(first)) }
    LaunchedEffect(liked) { size.animateTo(heartScale(liked), spring(visibilityThreshold = 0.01f)) }
    return graphicsLayer {
        scaleX = size.value
        scaleY = size.value
    }
}

private fun heartScale(liked: Boolean): Float = if (liked) 1.18f else 1f
