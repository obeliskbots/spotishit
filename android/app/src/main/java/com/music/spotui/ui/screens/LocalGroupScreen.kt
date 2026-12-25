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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.entity.AlbumArtist
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Palette
import com.music.spotui.di.PhoneList
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.library.FindText
import com.music.spotui.local.LocalAlbum
import com.music.spotui.local.LocalGroup
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackPlaylistTop
import com.music.spotui.stream.PlaybackPlaylistUi
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.navigation.localArtistRoute
import com.music.spotui.ui.navigation.localGroupRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.pagePadding

/**
 * The page of an album, artist or folder of the phone's own music, named by [kind] and [key]
 * ([LocalGroup]). It is laid out like the album page: the collapsing top bar, the find bar, the
 * control row and the songs. An artist's albums stand above the songs, and an album is followed by
 * the artist's other albums. The page closes when its last song is no longer on the phone.
 */
@Composable
fun LocalGroupScreen(navController: NavController, kind: LocalGroup.Kind, key: String) {
    val context = LocalContext.current
    val library by LocalLibraryStore.snapshot.collectAsState()
    LaunchedEffect(Unit) { LocalLibraryStore.ensureStarted(context) }
    val group = remember(library, kind, key) { LocalGroup.find(library, kind, key) }
    if (group != null) {
        LocalGroupPage(navController, group, "local:$kind:$key", localGroupRoute(kind, key))
        return
    }
    Box(Modifier.fillMaxSize().themedBackground(AppBackground)) { Loader() }
    // The page waits for the first read of the library, which there is none of without the permission.
    val read = library.songs.isNotEmpty() || (library.hasPermission && !library.loading) || !LocalLibraryStore.hasAudioPermission(context)
    if (read) LaunchedEffect(Unit) { navController.navigateUp() }
}

@Composable
private fun LocalGroupPage(navController: NavController, group: LocalGroup, id: String, route: String) {
    val context = LocalContext.current
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val isAlbum = group.kind == LocalGroup.Kind.ALBUM

    var sortKey by remember(id) { mutableStateOf(PlaylistSortStore.load(context, id).key()) }
    val sort = PlaylistSort.fromKey(sortKey)
    val songs: List<SongsModel> = remember(group.songs, sort) {
        sortPlaylistSongs(group.songs.map { it.toSongsModel() }, sort)
    }
    var sortOpen by rememberSaveable { mutableStateOf(false) }
    if (sortOpen) {
        PlaylistSortSheet(
            current = sort,
            onSelect = {
                sortOpen = sortSheetStays(sort, it)
                sortKey = it.key()
                PlaylistSortStore.save(context, id, it)
            },
            onDismiss = { sortOpen = false },
            album = isAlbum,
        )
    }

    val queryState = rememberSaveable { mutableStateOf("") }
    val query = queryState.value.trim()
    val shown = remember(songs, query) {
        val find = FindText(query)
        songs.filter { find.isIn(it.title, it.singer) }
    }
    val rowKeys = remember(shown, sortKey, query) { songRowKeys(shown, "$sortKey/$query") }

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { song ->
        SongOptionsSheet(song = song, navController = navController, context = context, onDismiss = { menuSong = null })
    }

    val cover = group.artUri?.toString().orEmpty()
    val paletteState = remember(cover) { mutableStateOf(Palette.openingColors(cover)) }
    LaunchedEffect(cover) {
        if (cover.isNotEmpty()) Palette().extractCoverPalette(context, cover) { paletteState.value = it }
    }

    val shuffleState = remember {
        mutableStateOf(SpotifyWebPlayer.spotifyShuffleMode.takeUnless { it == SpotifyShuffleMode.UNKNOWN } ?: SpotifyShuffleMode.OFF)
    }
    val currentId = playerViewModel.currentSongId.value
    val playing = playerViewModel.currentSongPlayingState.value && songs.any { PlaybackTransitionGuard.isCurrent(it, currentId) }
    val list = PhoneList(group.title, route)
    val play: () -> Unit = { playOrToggleCollection(playerViewModel, songs, list, context) }
    val openArtist: () -> Unit = { navController.navigate(localArtistRoute(group.artist)) }
    val length = remember(songs) { listOf(songCount(songs.size), spotifyDurationText(songs)).filter { it.isNotBlank() }.joinToString(" • ") }

    val listState = PlaybackPlaylistTop.rememberListState(id)
    val findReveal = rememberFindBarReveal(listState, queryState)
    val collapse = rememberPlaylistCollapse(listState, "playlist-header")
    val toolScroll = rememberScrollState()
    val tools = listOf(PlaylistTool(sort.label(), PlaylistGlyphs.Sort) { sortOpen = true })
    // The artist's own albums stand above the songs, where they are found without passing all of these.
    val albumsAbove = group.kind == LocalGroup.Kind.ARTIST && group.albums.isNotEmpty() && query.isEmpty()
    if (!isAlbum) PreloadTrackRowArtwork(listState, shown, headerRows = if (albumsAbove) 3 else 2)
    var optionsOpen by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().themedBackground(AppBackground)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(findReveal.connection),
            state = listState,
            contentPadding = pagePadding(bottom = bottomChromeInset()),
        ) {
            PlaybackPlaylistUi.enter(queryState, paletteState.value)
            playlistFindBarItem(reveal = findReveal, queryState = queryState, paletteState = paletteState, album = isAlbum)
            item(key = "playlist-header") {
                AlbumHeader(
                    title = group.title,
                    coverUri = cover,
                    artists = if (isAlbum) listOf(AlbumArtist(group.artist, image = cover)) else emptyList(),
                    facts = if (isAlbum) Lang.t("Album") else length,
                    palette = paletteState.value,
                    collapse = collapse,
                    onArtists = openArtist,
                ) {
                    PlaylistControlRow(
                        songs = songs,
                        downloaded = false,
                        playing = playing,
                        shuffleMode = shuffleState.value,
                        onShuffleModeChange = { mode ->
                            SpotifyWebPlayer.setSpotifyShuffleMode(mode)
                            shuffleState.value = mode
                        },
                        onDownload = {},
                        onShare = {},
                        onPlay = play,
                        collapse = collapse,
                        showShare = false,
                        showDownload = false,
                    )
                    PlaylistToolChips(tools, Modifier.padding(top = 14.dp, bottom = 10.dp).collapseTools(collapse), scroll = toolScroll)
                }
            }
            if (albumsAbove) item(key = "local-albums") { LocalAlbumRow(Lang.t("Albums"), group.albums, navController, Modifier.padding(bottom = 18.dp)) }
            if (shown.isEmpty()) {
                item(key = "no-results") {
                    Text(
                        text = Lang.format("No songs match ‘{}’", query),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
                        color = ZiroTextSecondary,
                        fontSize = 14.sp,
                    )
                }
            }
            items(count = shown.size, key = { rowKeys[it] }) { index ->
                val song = shown[index]
                TrackListRow(
                    index = index,
                    song = song,
                    isCurrent = PlaybackTransitionGuard.isCurrent(song, currentId),
                    playing = playerViewModel.currentSongPlayingState.value,
                    onPlay = { playCollectionFrom(playerViewModel, shown, index, list, context) },
                    onQueue = { playerViewModel.addToQueue(song) },
                    onMenu = { menuSong = song },
                    isDownloaded = false,
                    prefetch = false,
                    showCover = !isAlbum,
                )
            }
            if (isAlbum && query.isEmpty()) {
                item(key = "album-footer") { AlbumFooter(null, songs) }
                if (group.albums.isNotEmpty()) {
                    item(key = "local-albums") {
                        LocalAlbumRow(Lang.format("More by {}", group.artist), group.albums, navController, Modifier.padding(top = 30.dp))
                    }
                }
            }
            item(key = "local-end") { Spacer(Modifier.height(40.dp)) }
        }
        PinnedToolChips(collapse, tools, toolScroll)
        PlaylistTopBar(
            collapse = collapse,
            title = group.title,
            palette = paletteState.value,
            playing = playing,
            onBack = { navController.navigateUp() },
            onPlay = play,
            onMore = { optionsOpen = true },
        )
        ListFastScroller(
            listState = listState,
            rows = shown.size,
            leadItems = if (albumsAbove) 3 else 2,
            top = PLAYLIST_BAR_CLEARANCE,
            bottom = bottomChromeInset(),
        )
    }

    if (optionsOpen) {
        PlaylistOptionsSheet(
            cover = cover,
            title = group.title,
            subtitle = if (isAlbum) group.artist else Lang.t(group.kind.label),
            options = buildList {
                add(PlaylistOption(PlaylistGlyphs.Queue, Lang.t("Add to queue")) { playerViewModel.addAllToQueue(songs) })
                if (isAlbum) add(PlaylistOption(MenuGlyphs.Artist, Lang.t("Go to artist"), onClick = openArtist))
                add(PlaylistOption(PlaylistGlyphs.Sort, Lang.t("Sort")) { sortOpen = true })
            },
            extensionUri = "",
            onDismiss = { optionsOpen = false },
            kind = "local",
        )
    }
}

/** Albums of the phone's own music in the sideways row of the album page; each opens its own page. */
@Composable
private fun LocalAlbumRow(title: String, albums: List<LocalAlbum>, navController: NavController, modifier: Modifier) {
    val covers = remember(albums) {
        albums.mapIndexed { index, album ->
            AlbumsModel(
                id = index,
                artists = album.artist,
                coverUri = album.artUri?.toString().orEmpty(),
                name = album.name,
                time = "",
                trackCount = album.songs.size,
            )
        }
    }
    ReleaseRow(
        title = title,
        releases = covers,
        modifier = modifier,
        detail = { songCount(it.trackCount) },
        onOpen = { release -> albums[release.id].let { navController.navigate(localAlbumRoute(it.id, it.name)) } },
    )
}
