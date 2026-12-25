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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.viewmodel.CategoryViewModel
import kotlinx.coroutines.delay

/**
 * A "Browse all" category from Search: the playlists the catalogue lists for that genre, as a
 * grid of cards. Selecting one opens the playlist page.
 */
@Composable
fun TvCategoryScreen(
    genre: String,
    title: String,
    categoryViewModel: CategoryViewModel,
    account: AccountModel,
    nowPlayingTitle: String,
    nowPlayingArtist: String,
    nowPlayingCover: String,
    isPlaying: Boolean,
    phoneOnline: Boolean,
    onOpenNowPlaying: () -> Unit,
    onSelectHome: () -> Unit,
    onSelectSearch: () -> Unit,
    onSelectLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPlaylist: (id: String, name: String) -> Unit,
) {
    LaunchedEffect(genre) { categoryViewModel.load(genre) }
    val response by categoryViewModel.playlists.collectAsState()
    // One entry per list key: lazy lists refuse a repeated key, and a category can list the same
    // playlist twice.
    val playlists = (response as? Response.Success)?.data.orEmpty().distinctBy { it.spotifyId.ifBlank { it.name } }
    val firstFocus = remember { FocusRequester() }
    val pageFocus = LocalTvPageFocus.current
    LaunchedEffect(playlists.isNotEmpty()) {
        if (playlists.isNotEmpty()) {
            delay(60L)
            pageFocus?.open { firstFocus.requestFocus() }
        }
    }

    TvBackdropLayer(url = "") {
        Column(modifier = Modifier.fillMaxSize()) {
            TvTopBar(
                activeTab = TvTopTab.SEARCH,
                nowPlayingTitle = nowPlayingTitle,
                nowPlayingArtist = nowPlayingArtist,
                nowPlayingCover = nowPlayingCover,
                isPlaying = isPlaying,
                account = account,
                phoneOnline = phoneOnline,
                onOpenNowPlaying = onOpenNowPlaying,
                onSelectHome = onSelectHome,
                onSelectSearch = onSelectSearch,
                onSelectLibrary = onSelectLibrary,
                onOpenSettings = onOpenSettings,
            )
            when {
                response is Response.Loading && playlists.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = TvColors.accent())
                }
                playlists.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(Lang.format("Nothing to show in {} right now.", title), color = Color.White.copy(alpha = 0.7f), fontFamily = AppSans, fontSize = 16.sp)
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 150.dp),
                    contentPadding = PaddingValues(start = TvDimens.screenPadding, end = TvDimens.screenPadding, bottom = 40.dp),
                    horizontalArrangement = Arrangement.spacedBy(TvDimens.rowSpacing),
                    verticalArrangement = Arrangement.spacedBy(22.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }, key = "title") {
                        Text(
                            text = title,
                            color = Color.White,
                            fontFamily = AppTitle,
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Black,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                        )
                    }
                    items(playlists, key = { it.spotifyId.ifBlank { it.name } }) { entry ->
                        Box(
                            modifier = if (entry == playlists.first()) Modifier.focusRequester(firstFocus) else Modifier,
                        ) {
                            TvHomeCarouselCard(
                                title = entry.name,
                                subtitle = entry.subtitle.ifBlank { "Playlist" },
                                imageUrl = entry.coverUri,
                                circular = false,
                                onFocused = {},
                                onClick = { onOpenPlaylist(entry.spotifyId, entry.name) },
                            )
                        }
                    }
                }
            }
        }
    }
}
