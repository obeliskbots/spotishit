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
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.music.spotui.stream.Lang
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.music.spotui.R
import com.music.spotui.additions.rememberAdditions
import com.music.spotui.additions.rememberPlaylistRows
import com.music.spotui.data.api.AlbumPageCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.tvsync.PhoneDownloadCatalog
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.ui.screens.songCount
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.AlbumViewModel
import com.music.spotui.ui.viewmodel.ArtistViewModel
import com.music.spotui.ui.viewmodel.LikedSongsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.PlaylistViewModel
import java.text.NumberFormat

/**
 * Split 2-column TV detail screens modeled on Screenshot 3 for Liked Songs, Playlists, Albums, and
 * Artists:
 * - Left pane (~34% width): Large artwork, title, owner/meta line, circular Shuffle and Accent Play buttons.
 * - Right pane (~66% width): Spacious focusable track list with white focus border on art, `[E]`
 *   badge, `Phone` badge for tracks downloaded on the paired phone, saved checkmark, and `...` menu.
 */

/** Shared TV top-bar state and navigation callbacks passed into the collection detail screens. */
@androidx.compose.runtime.Immutable
internal class TvDetailChrome(
    val playerViewModel: PlayerViewModel,
    val account: AccountModel,
    val nowPlayingTitle: String,
    val nowPlayingArtist: String,
    val nowPlayingCover: String,
    val isPlaying: Boolean,
    val phoneOnline: Boolean,
    val onOpenNowPlaying: () -> Unit,
    val onSelectHome: () -> Unit,
    val onSelectSearch: () -> Unit,
    val onSelectLibrary: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onOpenArtist: (name: String, id: String) -> Unit,
    val onOpenAlbum: (name: String, artist: String, id: String) -> Unit,
    val onOpenShow: (id: String, name: String) -> Unit,
)

@Composable
internal fun TvLikedSongsScreen(
    likedSongsViewModel: LikedSongsViewModel,
    chrome: TvDetailChrome,
) {
    val context = LocalContext.current
    val songsResp by likedSongsViewModel.songs.collectAsState()

    LaunchedEffect(Unit) {
        likedSongsViewModel.refresh()
    }

    val songs = remember(songsResp) {
        PlaybackTransitionGuard.withoutBlankRows((songsResp as? Response.Success)?.data.orEmpty())
    }

    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) {
            SongPlayer.prefetchSongs(songs, context, count = 12)
        }
    }

    TvCollectionDetailScaffold(
        title = "Liked Songs",
        ownerName = chrome.account.name.ifBlank { Lang.t("Your Library") },
        ownerAvatar = chrome.account.imageUrl,
        subtitle = "Playlist • ${songCount(songs.size)}",
        coverUri = "",
        backdropKey = TvBackdropKey.Liked,
        isLikedTile = true,
        isCircularArt = false,
        loading = songsResp is Response.Loading && songs.isEmpty(),
        songs = songs,
        chrome = chrome,
        onPlayAll = {
            likedSongsViewModel.startOrdered(songs)?.let { startTvTrack(context, it, 0, likedSongsViewModel::updateSongState) }
        },
        onShuffleAll = {
            likedSongsViewModel.startShuffled(songs)?.let { startTvTrack(context, it, 0, likedSongsViewModel::updateSongState) }
        },
        onPlayIndex = { index ->
            songs.getOrNull(index)?.let {
                likedSongsViewModel.updateQueue(songs)
                startTvTrack(context, it, index, likedSongsViewModel::updateSongState)
            }
        },
    )
}

@Composable
internal fun TvPlaylistScreen(
    playlistId: String,
    initialName: String,
    playlistViewModel: PlaylistViewModel,
    chrome: TvDetailChrome,
) {
    val context = LocalContext.current
    val playlistResp by playlistViewModel.playlist.collectAsState()
    val songsResp by playlistViewModel.songs.collectAsState()

    LaunchedEffect(playlistId) {
        playlistViewModel.preparePlaylist(playlistId)
        playlistViewModel.loadPlaylist(playlistId)
    }

    val header = (playlistResp as? Response.Success)?.data
    val readingSongs by playlistViewModel.readingSongs.collectAsState()
    val listed = (songsResp as? Response.Success)?.data.orEmpty()
    val whole = !readingSongs || listed.size >= (header?.trackCount ?: Int.MAX_VALUE)
    val rows = rememberPlaylistRows(listed, rememberAdditions(playlistId), whole)
    val songs = remember(rows) { PlaybackTransitionGuard.withoutBlankRows(rows) }

    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) {
            SongPlayer.prefetchSongs(songs, context, count = 12)
        }
    }

    TvCollectionDetailScaffold(
        title = header?.name?.ifBlank { initialName } ?: initialName.ifBlank { "Playlist" },
        ownerName = header?.artists.orEmpty().ifBlank { Lang.t("Playlist") },
        ownerAvatar = header?.ownerImageUri.orEmpty(),
        subtitle = "Playlist • ${songCount(songs.size)}",
        coverUri = header?.coverUri.orEmpty().ifBlank { songs.firstOrNull()?.coverUri.orEmpty() },
        backdropKey = TvBackdropKey.Playlist(playlistId),
        isLikedTile = false,
        isCircularArt = false,
        loading = songsResp is Response.Loading && songs.isEmpty(),
        songs = songs,
        chrome = chrome,
        onPlayAll = {
            playlistViewModel.startOrdered(songs)?.let { startTvTrack(context, it, 0, playlistViewModel::updateSongState) }
        },
        onShuffleAll = {
            playlistViewModel.startShuffled(songs)?.let { startTvTrack(context, it, 0, playlistViewModel::updateSongState) }
        },
        onPlayIndex = { index ->
            songs.getOrNull(index)?.let {
                playlistViewModel.updateQueue(songs)
                startTvTrack(context, it, index, playlistViewModel::updateSongState)
            }
        },
    )
}

@Composable
internal fun TvAlbumScreen(
    albumName: String,
    artistName: String,
    albumId: String,
    albumViewModel: AlbumViewModel,
    chrome: TvDetailChrome,
) {
    val context = LocalContext.current
    val songsResp by albumViewModel.songs.collectAsState()
    val details by albumViewModel.details.collectAsState()

    LaunchedEffect(albumName, artistName, albumId) {
        albumViewModel.loadAlbumSongs(albumName, artistName, albumId)
    }

    val songs = remember(songsResp) {
        PlaybackTransitionGuard.withoutBlankRows((songsResp as? Response.Success)?.data.orEmpty())
    }

    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) {
            SongPlayer.prefetchSongs(songs, context, count = 12)
        }
    }

    TvCollectionDetailScaffold(
        title = albumName,
        ownerName = artistName.ifBlank { songs.firstOrNull()?.singer.orEmpty() },
        ownerAvatar = "",
        // The kind of release and its year once the album's details load, as on the phone.
        subtitle = listOfNotNull(
            com.music.spotui.data.entity.AlbumDetails.kindLabel(details?.type.orEmpty()),
            details?.year?.takeIf { it.isNotEmpty() },
            songCount(songs.size),
        ).joinToString(" • "),
        coverUri = songs.firstOrNull()?.coverUri.orEmpty(),
        backdropKey = TvBackdropKey.forArtistLine(artistName.ifBlank { songs.firstOrNull()?.singer.orEmpty() }),
        isLikedTile = false,
        isCircularArt = false,
        loading = songsResp is Response.Loading && songs.isEmpty(),
        songs = songs,
        chrome = chrome,
        onPlayAll = {
            songs.firstOrNull()?.let {
                albumViewModel.updateQueue(songs)
                startTvTrack(context, it, 0, albumViewModel::updateSongState)
            }
        },
        onShuffleAll = {
            albumViewModel.startShuffled(songs)?.let { startTvTrack(context, it, 0, albumViewModel::updateSongState) }
        },
        onPlayIndex = { index ->
            songs.getOrNull(index)?.let {
                albumViewModel.updateQueue(songs)
                startTvTrack(context, it, index, albumViewModel::updateSongState)
            }
        },
    )
}

@Composable
internal fun TvArtistScreen(
    artistName: String,
    artistId: String,
    artistViewModel: ArtistViewModel,
    chrome: TvDetailChrome,
) {
    val context = LocalContext.current
    val overviewResp by artistViewModel.overview.collectAsState()
    val songsResp by artistViewModel.songs.collectAsState()

    LaunchedEffect(artistName, artistId) {
        artistViewModel.loadArtistOverview(artistName, artistId)
    }

    val overview = (overviewResp as? Response.Success)?.data
    val songs = remember(overview, songsResp) {
        val raw = overview?.topTracks?.map { it.song }
            ?.takeIf { it.isNotEmpty() }
            ?: (songsResp as? Response.Success)?.data.orEmpty()
        PlaybackTransitionGuard.withoutBlankRows(raw)
    }
    val releases: List<AlbumsModel> = overview?.popularReleases.orEmpty()
    val listenersText = overview?.monthlyListeners?.let { count ->
        Lang.format("{} monthly listeners", NumberFormat.getIntegerInstance().format(count))
    } ?: Lang.t("Artist")

    TvCollectionDetailScaffold(
        title = overview?.name?.ifBlank { artistName } ?: artistName,
        ownerName = listenersText,
        ownerAvatar = "",
        subtitle = if (songs.isNotEmpty()) "Popular • ${songCount(songs.size)}" else "Artist",
        coverUri = overview?.avatarImage.orEmpty().ifBlank { overview?.headerImage.orEmpty() },
        backdropOverride = overview?.headerImage.orEmpty().ifBlank { overview?.avatarImage.orEmpty() },
        backdropKey = TvBackdropKey.Artist(overview?.id.orEmpty().ifBlank { artistId }, artistName),
        isLikedTile = false,
        isCircularArt = true,
        loading = overviewResp is Response.Loading && songs.isEmpty(),
        songs = songs,
        extraReleases = releases,
        chrome = chrome,
        onPlayAll = {
            songs.firstOrNull()?.let {
                artistViewModel.updateQueue(songs)
                startTvTrack(context, it, 0, artistViewModel::updateSongState)
            }
        },
        onShuffleAll = {
            if (songs.isEmpty()) return@TvCollectionDetailScaffold
            val shuffled = songs.shuffled()
            artistViewModel.updateQueue(shuffled)
            startTvTrack(context, shuffled.first(), 0, artistViewModel::updateSongState)
        },
        onPlayIndex = { index ->
            songs.getOrNull(index)?.let {
                artistViewModel.updateQueue(songs)
                startTvTrack(context, it, index, artistViewModel::updateSongState)
            }
        },
    )
}

/** Starts [song], which is at [index] of the queue the caller has just set. */
internal fun startTvTrack(
    context: android.content.Context,
    song: SongsModel,
    index: Int,
    updateSongState: (String, String, String, Boolean, Int, Int, String) -> Unit,
) {
    updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, song.album)
    SongPlayer.markNextPlayOrigin("user")
    SongPlayer.playSong(song.url, context)
}

/**
 * The page of a playlist, album, artist or podcast show: cover, name and buttons on the left, its
 * rows on the right. [songRows] is false when the rows are podcast episodes, which have no song
 * menu and are not prepared ahead. Without [onShuffleAll] there is no Shuffle button.
 */
@Composable
internal fun TvCollectionDetailScaffold(
    title: String,
    ownerName: String,
    ownerAvatar: String,
    subtitle: String,
    coverUri: String,
    backdropOverride: String = "",
    backdropKey: TvBackdropKey? = null,
    isLikedTile: Boolean,
    isCircularArt: Boolean,
    loading: Boolean,
    songs: List<SongsModel>,
    extraReleases: List<AlbumsModel> = emptyList(),
    chrome: TvDetailChrome,
    onPlayAll: () -> Unit,
    onShuffleAll: (() -> Unit)?,
    onPlayIndex: (Int) -> Unit,
    songRows: Boolean = true,
    rowDetail: (Int) -> String = { songs[it].singer },
    emptyText: String = "No tracks to show yet",
    onNearEnd: () -> Unit = {},
) {
    val context = LocalContext.current
    val currentSongId = chrome.playerViewModel.currentSongId.value
    val isPlaying = chrome.isPlaying
    val listState = rememberLazyListState()
    // The page is tinted with its own artwork's colours (as Now Playing and the lyrics are)
    // rather than showing a photo, so the list stays readable and nothing loads while scrolling.
    // Liked Songs, which has no artwork, uses its first track's cover.
    val ambienceCover = coverUri.ifBlank { backdropOverride }.ifBlank { songs.firstOrNull()?.coverUri.orEmpty() }
    var optionsSong by remember { mutableStateOf<SongsModel?>(null) }
    // Detail pages open with the Play button focused.
    val playFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val pageFocus = LocalTvPageFocus.current
    // Right from the Play button goes to the track that had the focus last (the first track the
    // first time), and Left from any track returns to the Play button. In a mirrored layout the
    // tracks are on the left.
    val towardsTracks = if (LocalLayoutDirection.current == LayoutDirection.Rtl) Key.DirectionLeft else Key.DirectionRight
    val trackFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var lastTrackIndex by rememberSaveable { mutableIntStateOf(0) }
    // When the focus rests on a track, the paired phone gets that track ready (its source resolved
    // and its start read) and caches the starts of the rows below, so pressing play starts at once.
    LaunchedEffect(songs) {
        if (songs.isEmpty() || !songRows) return@LaunchedEffect
        snapshotFlow { lastTrackIndex }.collectLatest { index ->
            kotlinx.coroutines.delay(700L)
            com.music.spotui.tvsync.PhoneStreamClient.prepareNext(context, songs.getOrNull(index))
            com.music.spotui.tvsync.PhoneStreamClient.hint(context, "visible", songs.drop(index).take(8))
        }
    }
    // Long lists that are read in parts get the next part before the focus reaches the last row.
    val currentOnNearEnd by rememberUpdatedState(onNearEnd)
    LaunchedEffect(songs.size) {
        snapshotFlow { lastTrackIndex }.collect { if (it >= songs.size - 6) currentOnNearEnd() }
    }
    val focusScope = androidx.compose.runtime.rememberCoroutineScope()
    fun focusLastTrack() {
        focusScope.launch {
            val target = lastTrackIndex.coerceIn(0, (songs.size - 1).coerceAtLeast(0))
            val visible = listState.layoutInfo.visibleItemsInfo.any { it.index == target }
            if (!visible) listState.scrollToItem((target - 2).coerceAtLeast(0))
            androidx.compose.runtime.withFrameNanos { }
            runCatching { trackFocus.requestFocus() }
        }
    }
    LaunchedEffect(Unit) { pageFocus?.open { playFocus.requestFocus() } }
    // A song taken out of the list, such as one no longer liked, takes the focus with it. The song
    // that is now in its place gets the focus then, or the Play button when none is left.
    var onTracks by remember { mutableStateOf(false) }
    val wereOnTracks = onTracks
    LaunchedEffect(songs) {
        if (!wereOnTracks) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        if (onTracks) return@LaunchedEffect
        if (songs.isEmpty()) runCatching { playFocus.requestFocus() } else focusLastTrack()
    }
    var likeRevision by remember { mutableIntStateOf(0) }
    // Every change of the liked state is read again, so a heart that was put back after a
    // refusal or an account change shows at once (M52).
    val likeChanges by com.music.spotui.play.LikeBus.REVISION.collectAsState()
    val phoneDownloads by PhoneDownloadCatalog.entries.collectAsState()

    val holdsCurrentSong = remember(songs, currentSongId) { songs.any { it.id == currentSongId } }
    val isActiveCollectionPlaying = isPlaying && holdsCurrentSong

    TvCoverAmbience(coverUri = ambienceCover) {
        Column(modifier = Modifier.fillMaxSize()) {
            TvTopBar(
                activeTab = TvTopTab.NONE,
                nowPlayingTitle = chrome.nowPlayingTitle,
                nowPlayingArtist = chrome.nowPlayingArtist,
                nowPlayingCover = chrome.nowPlayingCover,
                isPlaying = isPlaying,
                account = chrome.account,
                phoneOnline = chrome.phoneOnline,
                onOpenNowPlaying = chrome.onOpenNowPlaying,
                onSelectHome = chrome.onSelectHome,
                onSelectSearch = chrome.onSelectSearch,
                onSelectLibrary = chrome.onSelectLibrary,
                onOpenSettings = chrome.onOpenSettings,
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 36.dp),
            ) {
                // Left fixed hero pane (matching Screenshot 3)
                Column(
                    modifier = Modifier
                        .weight(0.34f)
                        .fillMaxHeight()
                        .padding(end = 28.dp, top = 20.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    val artShape = if (isCircularArt) CircleShape else RoundedCornerShape(14.dp)
                    // A title on two lines takes its room from the cover, never from the buttons below.
                    Box(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .heightIn(max = 196.dp)
                            .aspectRatio(1f, matchHeightConstraintsFirst = true)
                            .align(Alignment.CenterHorizontally),
                    ) {
                        if (isLikedTile) {
                            TvLikedTile(modifier = Modifier.fillMaxSize(), iconSize = 72.dp, shape = artShape)
                        } else {
                            TvImage(model = coverUri, size = 196.dp, shape = artShape, contentDescription = title, modifier = Modifier.fillMaxSize())
                        }
                    }

                    Spacer(Modifier.height(22.dp))
                    // Long names get a smaller size and at most two lines instead of overflowing.
                    val titleSize = when {
                        title.length <= 18 -> 30.sp
                        title.length <= 32 -> 25.sp
                        else -> 21.sp
                    }
                    Text(
                        text = Lang.name(title),
                        fontFamily = AppTitle,
                        color = Color.White,
                        fontSize = titleSize,
                        fontWeight = FontWeight.Black,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = titleSize * 1.1f,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (ownerAvatar.isNotBlank()) {
                            TvImage(model = ownerAvatar, size = 22.dp, shape = CircleShape, modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            text = Lang.name(ownerName),
                            color = Color.White.copy(alpha = 0.90f),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.70f),
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(Modifier.height(24.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onShuffleAll != null) {
                            TvFocusCircleButton(
                                onClick = onShuffleAll,
                                size = 48.dp,
                                containerColor = Color.White.copy(alpha = 0.16f),
                                focusedContainerColor = Color.White,
                            ) { tint, _ ->
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_player_shuffle),
                                    contentDescription = "Shuffle",
                                    tint = tint,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                        TvFocusCircleButton(
                            modifier = Modifier
                                .focusRequester(playFocus)
                                .onPreviewKeyEvent { event ->
                                    if (songs.isNotEmpty() &&
                                        event.type == androidx.compose.ui.input.key.KeyEventType.KeyDown &&
                                        event.key == towardsTracks
                                    ) {
                                        focusLastTrack()
                                        true
                                    } else {
                                        false
                                    }
                                },
                            onClick = {
                                when {
                                    isActiveCollectionPlaying -> SongPlayer.pause()
                                    // A paused track from this list resumes where it stopped.
                                    holdsCurrentSong -> SongPlayer.play()
                                    else -> onPlayAll()
                                }
                            },
                            size = 62.dp,
                            containerColor = AppPalette,
                            // Focus shows as a brighter, larger button, without a separate ring.
                            focusedContainerColor = androidx.compose.ui.graphics.lerp(AppPalette, Color.White, 0.22f),
                            contentColor = ZiroBackground,
                            focusedContentColor = ZiroBackground,
                            ringColor = Color.Transparent,
                        ) { tint, _ ->
                            Icon(
                                imageVector = if (isActiveCollectionPlaying) TvIcons.Pause else TvIcons.Play,
                                contentDescription = if (isActiveCollectionPlaying) "Pause" else "Play",
                                tint = tint,
                                modifier = Modifier.size(32.dp),
                            )
                        }
                    }
                }

                // Right scrollable track list (matching Screenshot 3)
                Box(
                    modifier = Modifier
                        .weight(0.66f)
                        .fillMaxHeight()
                        .padding(top = 6.dp),
                ) {
                    if (loading) {
                        CircularProgressIndicator(
                            color = AppPalette,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    } else if (songs.isEmpty()) {
                        Text(
                            text = emptyText,
                            color = ZiroTextSecondary,
                            fontSize = 16.sp,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    } else {
                        LazyColumn(
                            state = listState,
                            contentPadding = PaddingValues(top = 6.dp, bottom = 42.dp, end = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxSize().onFocusChanged { onTracks = it.hasFocus },
                        ) {
                            itemsIndexed(songs, key = { idx, s -> "tr:$idx:${s.id}:${s.url}" }) { index, song ->
                                val isCurrent = song.id == currentSongId
                                val isLiked = remember(song.id, likeRevision, likeChanges) {
                                    tvIsLiked(context, song)
                                }
                                val onPhone = remember(song.id, phoneDownloads) {
                                    PhoneDownloadCatalog.hasTrack(song)
                                }
                                // Read here, each step would build every row on the screen again.
                                val hadFocus by remember(index, songs.size) { derivedStateOf { index == lastTrackIndex.coerceAtMost(songs.lastIndex) } }
                                TvTrackRow(
                                    song = song,
                                    detail = rowDetail(index),
                                    isCurrent = isCurrent,
                                    isPlaying = isPlaying,
                                    isLiked = isLiked,
                                    availableOnPhone = onPhone,
                                    focusRequester = if (hadFocus) trackFocus else null,
                                    startTarget = playFocus,
                                    onFocused = { lastTrackIndex = index },
                                    onPlay = { onPlayIndex(index) },
                                    onOptions = if (songRows) ({ optionsSong = song }) else null,
                                )
                            }

                            if (extraReleases.isNotEmpty()) {
                                item(key = "artist_discography") {
                                    Column(modifier = Modifier.padding(top = 24.dp)) {
                                        Text(
                                            text = "Discography",
                                            color = Color.White,
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(bottom = 12.dp),
                                        )
                                        LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                            // One card per key: lazy lists refuse a repeated key, and a
                                            // release can be listed twice with the same name and cover.
                                            items(extraReleases.distinctBy { "${it.name}:${it.coverUri}" }, key = { "${it.name}:${it.coverUri}" }) { rel ->
                                                TvHomeCarouselCard(
                                                    title = rel.name,
                                                    subtitle = rel.artists.ifBlank { "Release" },
                                                    imageUrl = rel.coverUri,
                                                    circular = false,
                                                    onFocused = {},
                                                    onClick = { chrome.onOpenAlbum(rel.name, rel.artists.ifBlank { title }, rel.spotifyId) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                    }
                }
            }
        }
    }

    optionsSong?.let { song ->
        val liked = tvIsLiked(context, song)
        TvTrackOptionsDialog(
            song = song,
            liked = liked,
            onDismiss = { optionsSong = null },
            onPlayNext = {
                chrome.playerViewModel.playNext(song)
                optionsSong = null
            },
            onAddToQueue = {
                chrome.playerViewModel.addToQueue(song)
                optionsSong = null
            },
            onToggleLike = {
                SpotifySync.setLiked(context, song.id, song.spotifyTrackId, !liked, song) { ok ->
                    if (ok) likeRevision++
                }
                optionsSong = null
            },
            onGoToArtist = {
                optionsSong = null
                chrome.playerViewModel.mainArtist(song.spotifyTrackId, song.singer, chrome.onOpenArtist)
            },
            onGoToAlbum = {
                optionsSong = null
                if (song.album.isNotBlank()) chrome.onOpenAlbum(song.album, song.singer, AlbumPageCache.ofSong(song.spotifyTrackId))
            },
            onGoToShow = {
                optionsSong = null
                EpisodeNow.episodeId(song.url)?.let { chrome.playerViewModel.showOf(it, chrome.onOpenShow) }
            },
        )
    }
}

@Composable
private fun TvTrackRow(
    song: SongsModel,
    detail: String,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isLiked: Boolean,
    availableOnPhone: Boolean,
    onFocused: () -> Unit,
    onPlay: () -> Unit,
    onOptions: (() -> Unit)?,
    focusRequester: androidx.compose.ui.focus.FocusRequester? = null,
    startTarget: androidx.compose.ui.focus.FocusRequester? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TvFocusableSurface(
            onClick = onPlay,
            shape = RoundedCornerShape(12.dp),
            containerColor = if (isCurrent) AppPalette.copy(alpha = 0.14f) else Color.Transparent,
            focusedContainerColor = Color.White.copy(alpha = 0.20f),
            focusedBorderColor = Color.White.copy(alpha = 0.55f),
            unfocusedBorderColor = Color.Transparent,
            focusedScale = 1.012f,
            onFocused = onFocused,
            modifier = Modifier
                .weight(1f)
                // Large text needs more; a fixed height would cut off the artist.
                .heightIn(min = 68.dp)
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .then(if (startTarget != null) Modifier.arrowTo(startTarget, atEnd = false) else Modifier),
        ) { focused ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvImage(
                    model = song.coverUri,
                    size = 52.dp,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier.size(52.dp),
                )
                Spacer(Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = Lang.name(song.title),
                        color = if (isCurrent) AppPalette else Color.White,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (song.explicit) {
                            TvExplicitBadge()
                        }
                        Text(
                            text = Lang.name(detail),
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (availableOnPhone) {
                    Spacer(Modifier.width(10.dp))
                    TvPhoneStreamBadge("Phone")
                }
                if (isCurrent) {
                    Spacer(Modifier.width(12.dp))
                    TvAnimatedEqualizer(playing = isPlaying, color = AppPalette)
                }
                if (isLiked) {
                    Spacer(Modifier.width(14.dp))
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(AppPalette),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = TvIcons.Check,
                            contentDescription = "Saved",
                            tint = ZiroBackground,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
        }

        if (onOptions == null) return@Row
        Spacer(Modifier.width(6.dp))
        TvFocusCircleButton(
            onClick = onOptions,
            size = 38.dp,
            containerColor = Color.Transparent,
            focusedContainerColor = Color.White.copy(alpha = 0.22f),
            contentColor = Color.White.copy(alpha = 0.7f),
            focusedContentColor = Color.White,
        ) { tint, _ ->
            Icon(TvIcons.More, contentDescription = "Track options", tint = tint, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun TvTrackOptionsDialog(
    song: SongsModel,
    liked: Boolean,
    onDismiss: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onToggleLike: () -> Unit,
    onGoToArtist: () -> Unit,
    onGoToAlbum: () -> Unit,
    onGoToShow: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        // The page behind the menu keeps the track as the control to return to.
        CompositionLocalProvider(LocalTvPageFocus provides null) {
            Column(
                modifier = Modifier
                    .width(420.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(ZiroSurface)
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(20.dp))
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TvImage(model = song.coverUri, size = 52.dp, shape = RoundedCornerShape(8.dp), modifier = Modifier.size(52.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(Lang.name(song.title), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Lang.name(song.singer), color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Spacer(Modifier.height(4.dp))
                if (com.music.spotui.ui.components.SaveSheet.canSave(song.url)) {
                    TvDialogActionRow(if (liked) "Remove from Liked Songs" else "Save to Liked Songs", onToggleLike)
                }
                TvDialogActionRow("Play next", onPlayNext)
                TvDialogActionRow("Add to queue", onAddToQueue)
                TvPagesOfSong(song.url, song.album, Modifier, onGoToArtist, onGoToAlbum, onGoToShow)
                TvDialogActionRow("Close", onDismiss)
            }
        }
    }
}

/** The rows that open the pages of a song: its artist and album, or the show of an episode. [first] is for the first row. */
@Composable
internal fun TvPagesOfSong(
    url: String?,
    album: String,
    first: Modifier,
    onGoToArtist: () -> Unit,
    onGoToAlbum: () -> Unit,
    onGoToShow: () -> Unit,
) {
    if (EpisodeNow.episodeId(url) != null) {
        Box(first) { TvDialogActionRow("Go to podcast", onGoToShow) }
        return
    }
    Box(first) { TvDialogActionRow("Go to artist", onGoToArtist) }
    if (album.isNotBlank()) TvDialogActionRow("Go to album", onGoToAlbum)
}

@Composable
internal fun TvDialogActionRow(label: String, onClick: () -> Unit) {
    TvFocusableSurface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        containerColor = ZiroSurfaceRaised.copy(alpha = 0.65f),
        focusedContainerColor = AppPalette,
        focusedBorderColor = Color.White,
        focusedScale = 1.02f,
        modifier = Modifier.fillMaxWidth(),
    ) { focused ->
        Text(
            text = label,
            color = if (focused) ZiroBackground else ZiroTextPrimary,
            fontSize = 15.sp,
            fontWeight = if (focused) FontWeight.Bold else FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

/**
 * Whether [song] is in Liked Songs, as the TV shows it. The local like record is keyed by a
 * numeric song id and can keep a song that was unliked on another device until the next full
 * library refresh; the TV therefore also requires the track to be in the loaded Liked Songs list,
 * or to have been liked here recently (confirmed by Spotify) or to wait to be sent as liked,
 * before it shows the check mark. It reads the same stored changes as the phone's Liked Songs
 * list (SpotifySync.likeChanges), so a waiting like keeps its check mark however long it waits.
 */
internal fun tvIsLiked(context: android.content.Context, song: SongsModel?): Boolean {
    if (song == null || song.id <= 0) return false
    if (!isSongLiked(context, song.id.toString())) return false
    val trackId = song.spotifyTrackId.trim()
    if (trackId.isEmpty()) return true
    val liked = com.music.spotui.data.api.HomeCache.likedSongs ?: return true
    if (liked.any { it.spotifyTrackId == trackId }) return true
    val account = runCatching { com.music.spotui.data.api.HomeCache.accountCacheKey(context) }.getOrDefault("")
    if (account.isBlank()) return false
    val recent = com.music.spotui.data.api.SpotifySync.likeChanges(context, account)
    return recent.values.any { it.trackId == trackId && it.saved }
}
