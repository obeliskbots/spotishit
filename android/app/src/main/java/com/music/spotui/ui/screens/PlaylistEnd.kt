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

import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.playlistedit.AddMark
import com.music.spotui.playlistedit.ArtistsLine
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.suggest.RecommendedSongs
import com.music.spotui.suggest.SimilarPlaylist
import com.music.spotui.suggest.SimilarPlaylists
import com.music.spotui.suggest.SongRanking
import com.music.spotui.suggest.SuggestionPhase
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.SongSwipeRow
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.update.NetworkNoticeStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/*
 * The end of a playlist page, laid out like the official app's: "Recommended Songs" under a
 * playlist the listener may add songs to, "You might also like" under one of somebody else.
 */

/** How many rows before the end of the list its last part is read. */
private const val READ_AHEAD_ROWS = 14

/**
 * Turns true, for good, once the end of the list [key] is no more than [READ_AHEAD_ROWS] rows away.
 * It is not looked for while the list is not [complete].
 */
@Composable
internal fun rememberEndNear(key: Any, listState: LazyListState, complete: Boolean): Boolean {
    var near by rememberSaveable(key) { mutableStateOf(false) }
    LaunchedEffect(key, listState, complete) {
        if (near || !complete) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()?.index ?: return@snapshotFlow false
            last >= layout.totalItemsCount - READ_AHEAD_ROWS
        }.first { it }
        near = true
    }
    return near
}

/** What stands at the end of a playlist page: [recommended] songs, or, without them, [similar] playlists. */
internal class PlaylistEnd(
    val recommended: RecommendedSongs?,
    val similar: List<SimilarPlaylist>,
    val offline: Boolean,
    val add: (AddCandidate) -> Unit,
    val refresh: () -> Unit,
)

/**
 * Reads the end of the page of the playlist [id], which holds [songs], once it is [near]: songs to
 * add when the listener [canAdd] some, otherwise playlists like it. [playlist] describes it.
 */
@Composable
internal fun rememberPlaylistEnd(
    id: String,
    songs: List<SongsModel>,
    canAdd: Boolean,
    playlist: () -> PlaylistEdit.Target,
    near: Boolean,
): PlaylistEnd {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val network by NetworkNoticeStore.state.collectAsState()
    val subject by rememberUpdatedState { RecommendedSongs.Subject(playlist().name, songs) }
    val recommended = remember(id, canAdd, HomeCache.generation()) { if (canAdd) RecommendedSongs.of(context, id) else null }
    var similar by remember(id) { mutableStateOf(SimilarPlaylists.held(id).orEmpty()) }
    LaunchedEffect(id, canAdd, near, network.offline, songs.size, recommended?.rows?.size) {
        if (!near || network.offline) return@LaunchedEffect
        if (recommended != null) recommended.fill(subject()) else similar = SimilarPlaylists.read(context, id)
    }
    return PlaylistEnd(
        recommended,
        similar,
        network.offline,
        add = { song ->
            if (recommended != null && song.id !in recommended.added) {
                scope.launch { recommended.taken(song) }
                PlaylistEdit.addRecommended(context, playlist(), song) { recommended.restore(song) }
            }
        },
        refresh = { scope.launch { recommended?.refresh(subject()) } },
    )
}

/** Lists the [end] of a playlist page under its songs. */
internal fun LazyListScope.playlistEnd(
    end: PlaylistEnd,
    isCurrent: (SongsModel) -> Boolean,
    playing: () -> Boolean,
    onPlay: (SongsModel, List<SongsModel>) -> Unit,
    onQueue: (SongsModel) -> Unit,
    onMenu: (SongsModel) -> Unit,
    onOpen: (SimilarPlaylist) -> Unit,
) {
    val songs = end.recommended ?: return similarPlaylists(end.similar, onOpen)
    recommendedSongs(songs, end.offline, end.refresh) { song ->
        val row = remember(song) { with(PlaylistEdit) { song.toSong() } }
        RecommendedRow(
            song = song,
            row = row,
            added = song.id in songs.added,
            current = isCurrent(row),
            playing = playing(),
            onPlay = {
                val list = songs.upNext().map { next -> if (next.id == song.id) row else with(PlaylistEdit) { next.toSong() } }
                onPlay(row, list)
            },
            onQueue = { onQueue(row) },
            onMenu = { onMenu(row) },
            onAdd = { end.add(song) },
        )
    }
}

/** "Recommended Songs": a few songs to play or add, and the button that brings others. */
private fun LazyListScope.recommendedSongs(
    songs: RecommendedSongs,
    offline: Boolean,
    refresh: () -> Unit,
    songRow: @Composable (AddCandidate) -> Unit,
) {
    val rows = songs.rows
    item(key = "recommended-title", contentType = "section-title") {
        // Every part moves the same way when a song is added above, so none passes over another.
        Column(Modifier.animateItem().padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp)) {
            SectionTitle("Recommended Songs")
            Text(
                Lang.t("Based on the songs in this playlist"),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
    when {
        rows.isNotEmpty() -> {
            items(rows.size, key = { "recommended:" + rows[it].id }, contentType = { "recommended" }) { index ->
                val song = rows[index]
                Box(Modifier.animateItem(fadeInSpec = tween(180), fadeOutSpec = tween(90))) {
                    songRow(song)
                }
            }
            refreshButton(songs.refreshing, refresh)
        }
        offline -> suggestionNote("Go online to see recommended songs.")
        songs.phase == SuggestionPhase.EMPTY -> suggestionNote("To help us recommend songs, try adding some music to your playlist.")
        songs.phase == SuggestionPhase.FAILED -> {
            suggestionNote("An error occurred.")
            refreshButton(songs.refreshing, refresh)
        }
        else -> items(SongRanking.SHOWN, key = { "recommended-blank$it" }, contentType = { "recommended-blank" }) { BlankRow() }
    }
}

private fun LazyListScope.refreshButton(refreshing: Boolean, refresh: () -> Unit) = item(key = "recommended-refresh") {
    Box(Modifier.animateItem().fillMaxWidth().padding(top = 24.dp), contentAlignment = Alignment.Center) { RefreshPill(refreshing, refresh) }
}

private fun LazyListScope.suggestionNote(text: String) = item(key = "recommended-note") {
    Text(
        Lang.t(text),
        color = ZiroTextSecondary,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** "You might also like": the [playlists] in two columns. */
private fun LazyListScope.similarPlaylists(playlists: List<SimilarPlaylist>, onOpen: (SimilarPlaylist) -> Unit) {
    if (playlists.isEmpty()) return
    item(key = "similar-title", contentType = "section-title") {
        SectionTitle("You might also like", Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp))
    }
    val pairs = playlists.chunked(2)
    items(pairs.size, key = { "similar:" + pairs[it].first().id }, contentType = { "similar" }) { index ->
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = if (index == 0) 0.dp else 24.dp),
            horizontalArrangement = Arrangement.spacedBy(30.dp),
        ) {
            for (playlist in pairs[index]) PlaylistCard(playlist, Modifier.weight(1f)) { onOpen(playlist) }
            if (pairs[index].size == 1) Box(Modifier.weight(1f))
        }
    }
}

@Composable
private fun SectionTitle(text: String, modifier: Modifier = Modifier) = Text(
    Lang.t(text),
    color = ZiroTextPrimary,
    fontSize = 20.sp,
    lineHeight = 24.sp,
    fontWeight = FontWeight.Bold,
    modifier = modifier.semantics { heading() },
)

@Composable
private fun PlaylistCard(playlist: SimilarPlaylist, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)) {
        ResilientArtworkImage(playlist.cover, Modifier.fillMaxWidth().aspectRatio(1f).clip(LookUi.round(4f)))
        Text(
            Lang.name(playlist.name),
            color = ZiroTextPrimary,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        if (playlist.description.isNotBlank()) {
            Text(
                Lang.name(playlist.description),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** One recommended song: a tap plays it, the mark at the end adds it to the playlist. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecommendedRow(
    song: AddCandidate,
    row: SongsModel,
    added: Boolean,
    current: Boolean,
    playing: Boolean,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onMenu: () -> Unit,
    onAdd: () -> Unit,
) {
    LaunchedEffect(row) { NativePrefetch.row(row) }
    SongSwipeRow(onQueue) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ROW_HEIGHT)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onLongClick = onMenu,
                    onClick = onPlay,
                )
                .padding(start = 16.dp, end = 16.dp),
        ) {
            ResilientArtworkImage(song.cover, Modifier.size(48.dp).clip(LookUi.round(4f)), compact = true)
            Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BeatReactiveTrackTitle(
                    text = song.title,
                    songId = row.id,
                    subtitle = song.id,
                    isCurrent = current,
                    isPlaying = playing,
                    color = ZiroTextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                )
                ArtistsLine(song, song.artists)
            }
            AddMark(
                added,
                Lang.format("Add {} to playlist", song.title),
                plus = 18.dp,
                check = 16.dp,
                Modifier
                    .size(48.dp)
                    .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onAdd),
            )
        }
    }
}

/** The shape of a song row while the songs are read. */
@Composable
private fun BlankRow() {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().height(ROW_HEIGHT).padding(horizontal = 16.dp)) {
        Box(Modifier.size(48.dp).clip(LookUi.round(4f)).background(ZiroSurface))
        Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth(0.6f).height(12.dp).clip(RoundedCornerShape(6.dp)).background(ZiroSurface))
            Box(Modifier.fillMaxWidth(0.35f).height(10.dp).clip(RoundedCornerShape(5.dp)).background(ZiroSurface))
        }
    }
}

@Composable
private fun RefreshPill(refreshing: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = 32.dp)
            .defaultMinSize(minWidth = 79.dp)
            .clip(RoundedCornerShape(50))
            .background(ZiroTextPrimary)
            .clickable(enabled = !refreshing, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
    ) {
        Text(
            Lang.t(if (refreshing) "Refreshing" else "Refresh"),
            color = AppBackground,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

private val ROW_HEIGHT = 64.dp
