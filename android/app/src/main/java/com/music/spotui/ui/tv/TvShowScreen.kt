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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.ui.screens.episodeMeta
import com.music.spotui.ui.viewmodel.ShowViewModel

/** The page of a podcast show: its episodes with their date and length, newest first. */
@Composable
internal fun TvShowScreen(showId: String, showName: String, showViewModel: ShowViewModel, chrome: TvDetailChrome) {
    val context = LocalContext.current
    LaunchedEffect(showId) { showViewModel.loadShow(context, showId) }

    val show by showViewModel.show.collectAsState()
    val listed by showViewModel.episodes.collectAsState()
    val loading by showViewModel.loading.collectAsState()
    val progressRevision by PodcastProgress.revision.collectAsState()
    val episodes = remember(listed) { listed.filter { it.playable } }
    val details = remember(episodes, progressRevision) {
        episodes.map { episodeMeta(it, PodcastProgress.entry(context, it.id)) }
    }

    fun play(index: Int) {
        val queue = episodes.drop(index).map { it.song }
        val first = queue.firstOrNull() ?: return
        showViewModel.updateQueue(queue)
        startTvTrack(context, first, 0, showViewModel::updateSongState)
    }

    TvCollectionDetailScaffold(
        title = show?.name.orEmpty().ifBlank { showName },
        ownerName = show?.publisher.orEmpty(),
        ownerAvatar = "",
        subtitle = "Podcast",
        coverUri = show?.cover.orEmpty().ifBlank { episodes.firstOrNull()?.cover.orEmpty() },
        isLikedTile = false,
        isCircularArt = false,
        loading = loading && episodes.isEmpty(),
        songs = remember(episodes) { episodes.map { it.song } },
        chrome = chrome,
        onPlayAll = { play(0) },
        onShuffleAll = null,
        onPlayIndex = ::play,
        songRows = false,
        rowDetail = { details[it] },
        emptyText = "Couldn't load this show",
        onNearEnd = { showViewModel.loadMore(context) },
    )
}
