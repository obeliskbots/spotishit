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

@file:OptIn(com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi::class)

package com.music.spotui.ui.tv

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.tvsync.PhoneDownloadCatalog
import com.music.spotui.tvsync.RemoteDownloadEntry
import com.music.spotui.ui.screens.songCount
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.LibraryViewModel
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel

/** The filter for the songs on the paired phone. Its pill also says how many there are, which can change while it is chosen. */
private const val ON_PHONE = "On Phone"

private data class TvLibraryCardItem(
    val key: String,
    val title: String,
    val subtitle: String,
    val imageUrl: String,
    val circular: Boolean = false,
    val pinned: Boolean = false,
    val isLikedSongs: Boolean = false,
    val category: String,
    val onOpen: () -> Unit,
)

/**
 * Spotishit TV "Your Library" screen modeled on Screenshot 2:
 * - Persistent top bar with `Your Library` active.
 * - Filter chips (`All`, `Playlists`, `Albums`, `Artists`, plus `On Phone` when paired phone has downloads).
 * - Clean responsive multi-column grid with rounded square covers, circular artists, pinned Liked
 *   Songs card, and crisp outer focus frame.
 */
@Composable
fun TvLibraryScreen(
    libraryViewModel: LibraryViewModel,
    likedSongsViewModel: LikedSongsViewModel,
    playerViewModel: PlayerViewModel,
    account: AccountModel,
    nowPlayingTitle: String,
    nowPlayingArtist: String,
    nowPlayingCover: String,
    isPlaying: Boolean,
    phoneOnline: Boolean,
    onOpenNowPlaying: () -> Unit,
    onSelectHome: () -> Unit,
    onSelectSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLikedSongs: () -> Unit,
    onOpenPlaylist: (id: String, name: String) -> Unit,
    onOpenAlbum: (name: String, artist: String, id: String) -> Unit,
    onOpenArtist: (name: String, id: String) -> Unit,
) {
    val context = LocalContext.current
    val entriesResp by libraryViewModel.entries.collectAsState()
    val artists by libraryViewModel.followedArtists.collectAsState()
    val likedResp by likedSongsViewModel.songs.collectAsState()
    val phoneDownloads by PhoneDownloadCatalog.entries.collectAsState()

    LaunchedEffect(Unit) {
        libraryViewModel.refreshIfStale()
        PhoneDownloadCatalog.hydrate(context)
    }

    var chosenFilter by rememberSaveable { mutableStateOf("All") }
    val selectedFilter = if (chosenFilter == ON_PHONE && phoneDownloads.isEmpty()) "All" else chosenFilter
    // Your Library opens with the first card focused.
    val firstFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val pageFocus = LocalTvPageFocus.current
    LaunchedEffect(libraryReady(entriesResp)) {
        kotlinx.coroutines.delay(60L)
        pageFocus?.open { firstFocus.requestFocus() }
    }
    val onPhoneLabel = "$ON_PHONE (${phoneDownloads.size})"
    val filters = remember(phoneDownloads.size) {
        buildList {
            add("All")
            add("Playlists")
            add("Albums")
            add("Artists")
            if (phoneDownloads.isNotEmpty()) add(onPhoneLabel)
        }
    }
    val onPhoneSelected = selectedFilter == ON_PHONE

    val likedCount = (likedResp as? Response.Success)?.data?.size
    val entries = (entriesResp as? Response.Success)?.data.orEmpty().tvCollections()

    val gridItems = remember(entries, artists, likedCount, selectedFilter) {
        val list = mutableListOf<TvLibraryCardItem>()
        if (selectedFilter == "All" || selectedFilter == "Playlists") {
            list += TvLibraryCardItem(
                key = "liked_songs",
                title = "Liked Songs",
                subtitle = if (likedCount != null) "Playlist • ${songCount(likedCount)}" else "Playlist",
                imageUrl = "",
                pinned = true,
                isLikedSongs = true,
                category = "Playlists",
                onOpen = onOpenLikedSongs,
            )
        }
        for (entry in entries) {
            val cat = if (entry.isPlaylist) "Playlists" else "Albums"
            if (selectedFilter != "All" && selectedFilter != cat) continue
            list += TvLibraryCardItem(
                key = "entry:${entry.isPlaylist}:${entry.spotifyId}:${entry.name}",
                title = entry.name,
                subtitle = entry.subtitle.ifBlank { if (entry.isPlaylist) "Playlist" else "Album • ${Lang.name(entry.artists)}" },
                imageUrl = entry.coverUri,
                circular = false,
                category = cat,
                onOpen = {
                    if (entry.isPlaylist) onOpenPlaylist(entry.spotifyId, entry.name)
                    else onOpenAlbum(entry.name, entry.artists, entry.spotifyId)
                },
            )
        }
        if (selectedFilter == "All" || selectedFilter == "Artists") {
            for (artist in artists) {
                list += TvLibraryCardItem(
                    key = "artist:${artist.id.ifBlank { artist.name }}",
                    title = artist.name,
                    subtitle = "Artist",
                    imageUrl = artist.coverUri,
                    circular = true,
                    category = "Artists",
                    onOpen = { onOpenArtist(artist.name, artist.id) },
                )
            }
        }
        // One card per key: lazy grids refuse a repeated key, and the library can hold an entry twice.
        list.distinctBy { it.key }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(ZiroBackground),
    ) {
        TvTopBar(
            activeTab = TvTopTab.LIBRARY,
            nowPlayingTitle = nowPlayingTitle,
            nowPlayingArtist = nowPlayingArtist,
            nowPlayingCover = nowPlayingCover,
            isPlaying = isPlaying,
            account = account,
            phoneOnline = phoneOnline,
            onOpenNowPlaying = onOpenNowPlaying,
            onSelectHome = onSelectHome,
            onSelectSearch = onSelectSearch,
            onSelectLibrary = {},
            onOpenSettings = onOpenSettings,
        )

        TvFilterPills(
            labels = filters,
            selected = if (onPhoneSelected) onPhoneLabel else selectedFilter,
            onSelect = { chosenFilter = if (it == onPhoneLabel) ON_PHONE else it },
            modifier = Modifier.padding(horizontal = TvDimens.screenPadding, vertical = 6.dp),
        )

        Spacer(Modifier.height(10.dp))

        if (onPhoneSelected) {
            PhoneDownloadsTvList(
                downloads = phoneDownloads,
                currentSongId = playerViewModel.currentSongId.value,
                isPlaying = isPlaying,
                onPlayTrack = { index ->
                    val songs = phoneDownloads.map { it.toSongsModel() }
                    val picked = songs.getOrNull(index) ?: return@PhoneDownloadsTvList
                    playerViewModel.updateQueue(songs)
                    playerViewModel.updateSongState(
                        picked.coverUri,
                        picked.title,
                        picked.singer,
                        true,
                        picked.id,
                        index,
                        picked.album,
                    )
                    SongPlayer.markNextPlayOrigin("user")
                    SongPlayer.playSong(picked.url, context)
                },
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 148.dp),
                contentPadding = PaddingValues(horizontal = TvDimens.screenPadding, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(gridItems, key = { it.key }) { item ->
                    TvLibraryGridCard(
                        item,
                        modifier = if (item.key == gridItems.firstOrNull()?.key) Modifier.focusRequester(firstFocus) else Modifier,
                    )
                }
            }
        }
    }
}

@Composable
private fun TvLibraryGridCard(item: TvLibraryCardItem, modifier: Modifier = Modifier) {
    val artShape = if (item.circular) CircleShape else RoundedCornerShape(10.dp)
    Column(
        horizontalAlignment = if (item.circular) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        TvFocusableSurface(
            onClick = item.onOpen,
            shape = artShape,
            containerColor = ZiroSurfaceRaised,
            focusedContainerColor = ZiroSurfaceRaised,
            focusedBorderColor = Color.White,
            unfocusedBorderColor = Color.Transparent,
            focusedScale = 1.05f,
            modifier = modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            if (item.isLikedSongs) {
                TvLikedTile(
                    modifier = Modifier.fillMaxSize().padding(2.dp),
                    iconSize = 48.dp,
                    shape = RoundedCornerShape(8.dp),
                )
            } else {
                TvImage(model = item.imageUrl, size = 160.dp, shape = artShape, contentDescription = item.title, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = Lang.name(item.title),
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (item.circular) TextAlign.Center else TextAlign.Start,
            modifier = Modifier.fillMaxWidth(),
        )
        if (!item.circular) {
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.pinned) {
                    Icon(
                        imageVector = TvIcons.Pin,
                        contentDescription = null,
                        tint = AppPalette,
                        modifier = Modifier.size(12.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = item.subtitle,
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PhoneDownloadsTvList(
    downloads: List<RemoteDownloadEntry>,
    currentSongId: Int,
    isPlaying: Boolean,
    onPlayTrack: (Int) -> Unit,
) {
    val keys = remember(downloads) { downloads.rowKeys { "ph:${it.spotifyTrackId}:${it.title}" } }
    LazyColumn(
        contentPadding = PaddingValues(horizontal = 36.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(downloads, key = { idx, _ -> keys[idx] }) { idx, entry ->
            val active = entry.songId != 0 && entry.songId == currentSongId
            TvFocusableSurface(
                onClick = { onPlayTrack(idx) },
                shape = RoundedCornerShape(12.dp),
                containerColor = if (active) AppPalette.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.06f),
                focusedContainerColor = Color.White.copy(alpha = 0.18f),
                focusedBorderColor = Color.White,
                focusedScale = 1.01f,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val context = LocalContext.current
                    // A cover the phone could not send as a web address is looked up by track.
                    val cover by androidx.compose.runtime.produceState(
                        initialValue = entry.coverUri.takeIf { it.startsWith("http", ignoreCase = true) }.orEmpty(),
                        entry.spotifyTrackId,
                        entry.coverUri,
                    ) {
                        if (value.isBlank() && entry.spotifyTrackId.isNotBlank()) {
                            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.music.spotui.di.ArtworkBackfill.webCover(context, entry.spotifyTrackId)
                            }.orEmpty()
                        }
                    }
                    TvImage(model = cover, size = 48.dp, shape = RoundedCornerShape(6.dp), modifier = Modifier.size(48.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = Lang.name(entry.title),
                            color = if (active) AppPalette else Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = Lang.name(entry.singer),
                            color = ZiroTextSecondary,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TvPhoneStreamBadge(entry.qualityLabel)
                    if (active) {
                        Spacer(Modifier.width(12.dp))
                        TvAnimatedEqualizer(playing = isPlaying, color = AppPalette)
                    }
                }
            }
        }
    }
}

private fun RemoteDownloadEntry.toSongsModel(): SongsModel {
    val computedId = if (songId != 0) songId else ("phone:$spotifyTrackId:$title:$singer").hashCode().let {
        if (it == 0) 1 else if (it < 0) -it else it
    }
    val resolvedUrl = url.ifBlank {
        if (spotifyTrackId.isNotBlank()) "https://open.spotify.com/track/$spotifyTrackId"
        else "phone://$computedId"
    }
    return SongsModel(
        id = computedId,
        title = title,
        album = album,
        singer = singer,
        coverUri = coverUri,
        url = resolvedUrl,
        spotifyTrackId = spotifyTrackId,
        durationMs = durationMs,
        spotifyPlayable = true,
    )
}

/** True once the library response has arrived, so the first card exists to take focus. */
private fun libraryReady(resp: Any?): Boolean = resp is Response.Success<*>
