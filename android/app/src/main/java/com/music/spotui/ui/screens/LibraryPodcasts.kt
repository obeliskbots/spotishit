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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * The Podcasts filter of Your Library: the shows the listener follows, as a list or a grid like
 * the other Library rows. [query] filters by show name and publisher.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun LibraryPodcastSection(
    shows: List<ShowInfo>?,
    query: String,
    grid: Boolean,
    onOpen: (ShowInfo) -> Unit,
) {
    val trimmed = query.trim()
    val visible = shows.orEmpty().filter {
        trimmed.isBlank() || it.name.contains(trimmed, ignoreCase = true) ||
            it.publisher.contains(trimmed, ignoreCase = true)
    }
    if (visible.isEmpty()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                when {
                    shows == null -> Lang.t("Loading your shows")
                    trimmed.isNotBlank() -> Lang.t("Nothing matches yet")
                    else -> Lang.t("Shows you follow appear here")
                },
                color = ZiroTextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Black,
                textAlign = TextAlign.Center,
            )
            if (shows != null && trimmed.isBlank()) {
                Spacer(Modifier.height(7.dp))
                Text(
                    Lang.t("Find a podcast in Search and tap Follow on its page."),
                    color = ZiroTextSecondary,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    lineHeight = 21.sp,
                )
            }
        }
        return
    }
    val side = if (grid) 15.dp else 13.dp
    LazyVerticalGrid(
        columns = GridCells.Fixed(if (grid) 3 else 1),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = side, top = 4.dp, end = side, bottom = bottomChromeInset()),
        verticalArrangement = Arrangement.spacedBy(if (grid) 16.dp else 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(visible, key = { "show:" + it.id }) { show ->
            val subtitle = listOf(Lang.t("Podcast"), show.publisher).filter { it.isNotBlank() }.joinToString(" • ")
            if (grid) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClickLabel = Lang.t("Open")) { onOpen(show) },
                ) {
                    GlideImage(
                        model = show.cover,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                        failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                        loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(LookUi.round(8f)),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        show.name,
                        color = ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 18.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(subtitle, color = ZiroTextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(LookUi.round(16f))
                        .clickable(role = Role.Button, onClickLabel = Lang.t("Open")) { onOpen(show) }
                        .padding(start = 4.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlideImage(
                        model = show.cover,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                        failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                        loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                        modifier = Modifier.size(56.dp).clip(LookUi.round(8f)),
                    )
                    Column(Modifier.weight(1f).padding(start = 11.dp, end = 6.dp)) {
                        Text(
                            show.name,
                            color = ZiroTextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 20.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            subtitle,
                            color = ZiroTextSecondary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 16.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
