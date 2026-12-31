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

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumArtist
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.di.Palette
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.stream.PlaybackPlaylistTop
import com.music.spotui.stream.PlaybackPlaylistUi
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.ArtworkSkeleton
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.LikedSongsScreen
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.LocalQueueAllSongs
import com.music.spotui.ui.components.SeenCovers
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.artworkSkeleton
import com.music.spotui.ui.components.rememberDownloadedTrackIds
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIdsState
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.viewmodel.AlbumViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pagePadding

/**
 * Album page, laid out like a playlist page ([SumUpAlbumScreen]). The "Liked Songs" entry is handed to
 * [LikedSongsScreen] instead of the album layout.
 *
 * Backgrounds and corner shapes go through [LookUi] so the selected Look applies.
 * Every track the page shows or starts is offered to [NativePrefetch.row].
 */
@Composable
fun AlbumScreen(navController: NavController, albumName: String, artist: String = "", releaseDate: String = "", albumId: String = "") {


    val albumViewModel : AlbumViewModel = hiltViewModel()
    val songs by albumViewModel.songs.collectAsState()
    val albums by albumViewModel.albums.collectAsState()

    // Load this album's actual tracks from Spotify (by its id, else by name, disambiguated by artist).
    LaunchedEffect(albumName, artist, albumId) {
        albumViewModel.loadAlbumSongs(albumName, artist, albumId)
    }

    val context = LocalContext.current

    // The surface paints nothing itself: the Look background drawn by LookUi.bgd
    // is what shows behind the page.
    Surface(
        modifier = Modifier.fillMaxSize().themedBackground(AppBackground),
        color = Color.Transparent,
        contentColor = Color.Transparent,
    ) {
        val albumsResponse = (albums as? Response.Success)?.data.orEmpty()
        val songsResponse = (songs as? Response.Success)?.data.orEmpty()

        when {
            albums is Response.Loading && songs is Response.Loading -> {
                Loader()
            }
            // The release list usually arrives first; the page waits for the album's own tracks
            // rather than drawing an empty track list.
            albumName != "Liked Songs" && songs is Response.Loading -> Loader()
            albumName != "Liked Songs" && songs is Response.Error -> {
                com.music.spotui.update.RefreshCatalogOnConnectionChange(albumViewModel::reloadAlbumSongs)
                com.music.spotui.update.CatalogUnavailable(Lang.t("Couldn't load this album"), Modifier.fillMaxSize()) {
                    albumViewModel.reloadAlbumSongs()
                }
            }

            else -> {
                if (albumName == "Liked Songs"){
                    LikedSongsScreen(albumsResponse, songsResponse, navController, context)
                }
                else{
                    SumUpAlbumScreen(navController = navController,albumViewModel, albumsResponse, songsResponse, albumName, context, releaseDate)
                }
            }
        }
    }

}

/**
 * The page of one album, in the official app's album layout with the tools of a playlist page: the
 * same collapsing top bar and options control, find bar, control row with the previews card, Sort
 * and Select chips, swipe-to-queue and download marks. The header shows the artists with their
 * pictures and the kind and date of the release, the rows leave out the cover they share, and the
 * release's details and other releases of the artist follow the songs. [albums] is the cached
 * new-releases list and [songs] is this album's track list. When the album is missing from
 * [albums] (for example when it was opened from search), a model is built from the first track.
 */
@Composable
fun SumUpAlbumScreen(
    navController: NavController,
    albumViewModel: AlbumViewModel,
    albums: List<AlbumsModel>,
    songs: List<SongsModel>,
    albumName: String,
    context: Context,
    releaseDate: String = "",
) {
    val player: PlayerViewModel = hiltViewModel()
    val details by albumViewModel.details.collectAsState()
    // The album's own order is the default; a sort chosen here is kept for this album.
    val sortId = "album:" + (details?.id?.takeIf { it.isNotBlank() } ?: albumName)
    var sort by remember(sortId) { mutableStateOf(PlaylistSortStore.load(context, sortId)) }
    var sorting by rememberSaveable { mutableStateOf(false) }
    val rows = remember(songs, sort) { sortPlaylistSongs(PlaybackTransitionGuard.withoutBlankRows(songs), sort) }
    val skipUnavailable = remember(context) { PlaybackTransitionGuard.refresh(context) }
    if (sorting) {
        PlaylistSortSheet(
            current = sort,
            onSelect = {
                sorting = sortSheetStays(sort, it)
                sort = it
                PlaylistSortStore.save(context, sortId, it)
            },
            onDismiss = { sorting = false },
            album = true,
        )
    }

    val savedIds = rememberDownloadedTrackIds(rows)
    val offlineUnavailable = rememberOfflineUnavailableTrackIdsState(rows, savedIds)
    val downloaded = remember(rows, savedIds) { rows.isNotEmpty() && rows.all { savedIds?.contains(it.id) == true } }

    // Warm the stream cache for the first few tracks so the first tap plays quickly.
    LaunchedEffect(rows) {
        if (rows.isNotEmpty()) {
            SongPlayer.prefetchSongs(rows, context, contextId = "album:$albumName")
        }
    }

    val album = rememberShownAlbum(albumName, albums, songs, rows, details, releaseDate)
    val library = rememberAlbumInLibrary(album.id)
    val actions = remember { AlbumActions(context, navController, albumViewModel, player) }
    actions.shows(album, library, savedIds, skipUnavailable)
    val menuSong = remember { mutableStateOf<SongsModel?>(null) }
    menuSong.value?.let { song ->
        SongOptionsSheet(song = song, navController = navController, context = context, onDismiss = { menuSong.value = null })
    }

    val palette = rememberAlbumPalette(album.cover)
    val query = rememberSaveable { mutableStateOf("") }
    val list = rememberFilteredRows(rows, sort.key(), query.value)
    // Only the play controls read it, so the page itself does not run again when playback starts or pauses.
    val playing = remember(rows) {
        derivedStateOf {
            rows.any { PlaybackTransitionGuard.isCurrent(it, albumViewModel.currentSongId.value) } && albumViewModel.currentSongPlayingState.value
        }
    }
    val listState = PlaybackPlaylistTop.rememberListState(sortId)
    val findReveal = rememberFindBarReveal(listState, query)
    val shuffleMode = remember {
        mutableStateOf(SpotifyWebPlayer.spotifyShuffleMode.takeUnless { it == SpotifyShuffleMode.UNKNOWN } ?: SpotifyShuffleMode.OFF)
    }
    val sheets = remember { AlbumSheets() }

    val selection = rememberSongSelection(sortId)
    val toolScroll = rememberScrollState()
    val tools = buildList {
        add(PlaylistTool(sort.label(), PlaylistGlyphs.Sort) { sorting = true })
        if (rows.isNotEmpty()) {
            add(PlaylistTool(Lang.t("Select"), PlaylistGlyphs.Select, on = selection.on) { selection.switch() })
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(ThemeStore.map(AppBackground.toArgb())),
        contentColor = Color.Transparent,
    ) {
        val collapse = rememberPlaylistCollapse(listState, "playlist-header")
        PrefetchPlaylistRows(listState, list.songs, headerRows = 2)

        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().nestedScroll(findReveal.connection),
                state = listState,
                contentPadding = pagePadding(bottom = bottomChromeInset()),
            ) {
                PlaybackPlaylistUi.enter(query, palette.value)
                playlistFindBarItem(reveal = findReveal, queryState = query, paletteState = palette, album = true)
                // The same key as a playlist header, which the top bar follows.
                item(key = "playlist-header") {
                    CompositionLocalProvider(LocalQueueAllSongs provides { rows }) {
                        AlbumHeader(
                            title = albumName,
                            coverUri = album.cover,
                            artists = album.artists,
                            facts = album.facts,
                            palette = palette.value,
                            collapse = collapse,
                            onArtists = { sheets.openArtists(album, actions) },
                        ) {
                            AlbumControls(album, library, actions, palette.value, playing, downloaded, shuffleMode, sort, collapse)
                            PlaylistToolChips(
                                tools,
                                Modifier.padding(top = 14.dp, bottom = 10.dp).collapseTools(collapse),
                                scroll = toolScroll,
                            )
                        }
                    }
                }
                if (list.songs.isEmpty() && query.value.isNotBlank()) noMatches(query.value, key = "no-album-results")
                items(count = list.songs.size, key = { index -> list.keys[index] }) { index ->
                    AlbumSongRow(index, list, savedIds, offlineUnavailable, selection, albumViewModel, actions, menuSong)
                }
                if (rows.isNotEmpty() && query.value.isBlank()) albumEnd(album, actions)
            }
            PinnedToolChips(collapse, tools, toolScroll)
            PlaylistTopBar(
                collapse = collapse,
                title = albumName,
                palette = palette,
                playing = playing,
                onBack = actions::back,
                onPlay = actions::play.takeIf { rows.isNotEmpty() },
                onMore = { sheets.options = true },
            )
            ListFastScroller(
                listState = listState,
                rows = list.songs.size,
                leadItems = 2,
                top = PLAYLIST_BAR_CLEARANCE,
                bottom = bottomChromeInset(),
            )
            PlaylistSelectionBar(
                visible = selection.hasSongs,
                canRemove = false,
                onClose = { selection.end() },
                onAddToPlaylist = { sheets.add(selection.chosen(rows)) },
                onAddToQueue = {
                    actions.queueAll(selection.chosen(rows))
                    selection.end()
                },
                onRemove = {},
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomChromeInset()),
            )
        }
    }
    OpenAlbumSheets(sheets, album, library, actions, downloaded, onSort = { sorting = true }, onAdded = selection::end)
}

/** The colours of the album's [cover]: the known ones at first, and those of the picture once it was analysed. */
@Composable
private fun rememberAlbumPalette(cover: String): State<CoverPaletteColors> {
    val context = LocalContext.current
    val palette = remember(cover) { mutableStateOf(Palette.openingColors(cover)) }
    val shownCover = remember(cover) { SeenCovers.other(cover) }
    LaunchedEffect(cover) {
        if (cover.isNotBlank()) {
            Palette().extractCoverPalette(context, cover, shownCover) { colors -> palette.value = colors }
        }
    }
    return palette
}

/** The control row under an album's title: library, download, share, previews, shuffle and play. */
@Composable
private fun AlbumControls(
    album: ShownAlbum,
    library: AlbumInLibrary,
    actions: AlbumActions,
    palette: CoverPaletteColors,
    playing: State<Boolean>,
    downloaded: Boolean,
    shuffleMode: MutableState<SpotifyShuffleMode>,
    sort: PlaylistSort,
    collapse: PlaylistCollapse,
) {
    PlaylistControlRow(
        songs = album.songs,
        downloaded = downloaded,
        playing = playing.value,
        shuffleMode = shuffleMode.value,
        onShuffleModeChange = {
            SpotifyWebPlayer.setSpotifyShuffleMode(it)
            shuffleMode.value = it
        },
        onDownload = actions::download,
        onShare = actions::share,
        onPlay = actions::play,
        collapse = collapse,
        downloadDescription = "Download album",
        preview = rememberPreviewLook(album.songs, palette.primary),
        onPreview = { actions.preview(ordered = sort.field == PlaylistSortField.CUSTOM) },
        showShare = album.id.isNotBlank(),
        leading = { AlbumSaveControl(library.saved, library.changing, actions::toggleSaved) },
    )
}

@Composable
private fun LazyItemScope.AlbumSongRow(
    index: Int,
    list: FilteredRows,
    savedIds: Set<Int>?,
    offlineUnavailable: State<Set<Int>>,
    selection: SongSelection,
    model: AlbumViewModel,
    actions: AlbumActions,
    menuSong: MutableState<SongsModel?>,
) {
    val song = list.songs[index]
    Box(trackRowMotion(list.glide).then(selection.card(list.songs, index))) {
        TrackListRow(
            index = index,
            song = song,
            isCurrent = PlaybackTransitionGuard.isCurrent(song, model.currentSongId.value),
            playing = model.currentSongPlayingState.value,
            showSavedIn = true,
            showCover = false,
            isDownloaded = savedIds?.contains(song.id) == true,
            offlineUnavailable = song.id in offlineUnavailable.value,
            onPlay = { actions.playRow(list.songs, index) },
            onQueue = { actions.queue(song) },
            onMenu = { menuSong.value = song },
            selected = selection.mark(song),
            selectReveal = selection::reveal,
            onSelect = { selection.toggle(song) },
        )
    }
}

/** The end of an album page: what is known of the release, and other releases of the artist. */
private fun LazyListScope.albumEnd(album: ShownAlbum, actions: AlbumActions) {
    item(key = "album-footer") { AlbumFooter(album.details, album.songs) }
    val more = album.details?.moreBy.orEmpty()
    if (more.isNotEmpty()) {
        item(key = "album-more") {
            val by = album.artists.firstOrNull() ?: return@item
            MoreByArtist(
                artist = by.name,
                releases = more,
                onShowAll = { actions.openReleasesOf(by) },
                onOpen = actions::openRelease,
            )
        }
    }
    item(key = "album-end") { Spacer(Modifier.height(40.dp)) }
}

/**
 * The top of an album page: the cover, the title, the artists and the release line, then the
 * [controls]. The cover's colours run down behind everything.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun AlbumHeader(
    title: String,
    coverUri: String,
    artists: List<AlbumArtist>,
    facts: String,
    palette: CoverPaletteColors,
    collapse: PlaylistCollapse,
    onArtists: () -> Unit,
    controls: @Composable () -> Unit,
) {
    Column(
        modifier = PlaybackPlaylistUi.hero(Modifier.acrossPage().fillMaxWidth().themedBackground(AppBackground), palette)
            .collapseHeader(collapse),
    ) {
        Box(Modifier.fillMaxWidth()) {
            PlaylistAmbience(palette = palette)
            Column(Modifier.fillMaxWidth().insidePage().statusBarsPadding()) {
                Spacer(Modifier.height(23.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    GlideImage(
                        model = coverUri,
                        contentDescription = null,
                        modifier = Modifier.size(PLAYLIST_COVER).collapsingCover(collapse).clip(LookUi.round(4f)),
                        contentScale = ContentScale.Crop,
                        loading = placeholder(artworkSkeleton()),
                        failure = placeholder(ArtworkSkeleton.failed),
                        requestBuilderTransform = remember(coverUri) { LeanArtwork.forPage(coverUri) },
                    )
                }
                Text(
                    text = Lang.name(title),
                    modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp).collapsingTitle(collapse),
                    color = ZiroTextPrimary,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                    lineHeight = 28.sp,
                )
                AlbumArtistLine(artists, Modifier.padding(start = 16.dp, top = 10.dp, end = 16.dp), onArtists)
                PlaylistMetaLine(PlaylistReach.NONE, facts, Modifier.padding(start = 16.dp, top = 9.dp, end = 16.dp))
                Spacer(Modifier.height(12.dp))
                controls()
            }
        }
    }
}
