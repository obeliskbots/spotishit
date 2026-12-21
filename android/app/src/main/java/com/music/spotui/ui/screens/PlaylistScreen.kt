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

@file:OptIn(ExperimentalGlideComposeApi::class)

package com.music.spotui.ui.screens

import com.music.spotui.update.CatalogUnavailable
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.drawBehind
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistVisibility
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.launch
import com.music.spotui.update.RefreshCatalogOnConnectionChange

import com.music.spotui.ui.navigation.bottomChromeInset
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.style.URLSpan
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.HtmlCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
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
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.rememberDownloadedTrackIds
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIdsState
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.SpotifyShuffleModeMenu
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlaylistViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import java.util.Locale

/**
 * Playlist page, laid out after the official app's: a header with the cover, the owner line, the
 * length, the control row (download, share, shuffle mode, play) and the tool chips (Add, Edit,
 * Name & details, Sort, Select), then the track list. The top bar's options control opens the
 * playlist's option sheet, the owner line opens the People sheet, and Select mode checks songs to
 * add to another playlist, queue or remove. The header switches to the Discover Weekly layout
 * when the playlist name contains that phrase. The list filters by title or artist through the
 * search row, and it keeps its scroll position through [PlaybackPlaylistTop].
 *
 * The page background, the corner shapes and the sticky bar go through [LookUi],
 * [PlaybackPlaylistBar] and [PlaybackPlaylistUi]. Track rows share [TrackListRow] with
 * the Liked Songs page. Each track shown is offered to [NativePrefetch.row], and the
 * download action opens the shared confirmation panel.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun PlaylistScreen(navController: NavController, playlistId: String, playlistName: String = "") {

    val playlistViewModel: PlaylistViewModel = hiltViewModel()
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val openStartMs = remember(playlistId) {
        val t0 = android.os.SystemClock.elapsedRealtime()
        playlistViewModel.preparePlaylist(playlistId)
        t0
    }
    val songsResp by playlistViewModel.songs.collectAsState()
    val playlistResp by playlistViewModel.playlist.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(playlistId) {
        playlistViewModel.loadPlaylist(playlistId)
    }
    RefreshCatalogOnConnectionChange { playlistViewModel.loadPlaylist(playlistId) }
    // Songs added or details changed from the playlist editing pages reload the playlist.
    val editRevision = com.music.spotui.playlistedit.PlaylistEdit.revision(playlistId)
    LaunchedEffect(playlistId, editRevision) {
        if (editRevision > 0) playlistViewModel.loadPlaylist(playlistId)
    }
    // Songs moved, removed or added on the editing pages show at once, before the playlist
    // service confirms the change.
    LaunchedEffect(playlistId) {
        com.music.spotui.playlistedit.PlaylistEdit.songsChanges.collect { change ->
            if (change.playlistId == playlistId) playlistViewModel.applyLocalEdit(playlistId, change.reset, change.edit)
        }
    }

    val rawSongs = (songsResp as? Response.Success)?.data.orEmpty()
    LaunchedEffect(playlistId, rawSongs.isNotEmpty()) {
        if (rawSongs.isNotEmpty()) {
            val elapsed = (android.os.SystemClock.elapsedRealtime() - openStartMs).coerceAtLeast(0L)
            android.util.Log.i("SpotishitCache", "PlaylistScreen($playlistId) rows visible: count=${rawSongs.size} openToRowsMs=$elapsed")
        }
    }
    // The sort choice belongs to this playlist. The rows, the queue and playback all use
    // the sorted order, so the list on screen is the order that plays. The stored choice
    // is read from the per-playlist store each time the playlist is entered, rather than
    // restored from saved instance state, so one playlist's choice cannot leak into another.
    var sortKey by remember(playlistId) {
        mutableStateOf(PlaylistSortStore.load(context, playlistId).key())
    }
    var sortSheetOpen by rememberSaveable { mutableStateOf(false) }
    val sort = PlaylistSort.fromKey(sortKey)
    // Rows with no metadata (no title, singer or artwork) are dropped before sorting, so the list,
    // the header count and the queue built from it all use the same rows. The "Skip unavailable
    // tracks" switch is read each time this page is composed, so a change in Settings applies here.
    val songs = remember(rawSongs, sort) {
        sortPlaylistSongs(PlaybackTransitionGuard.withoutBlankRows(rawSongs), sort)
    }
    val skipUnavailable = remember(context) { PlaybackTransitionGuard.refresh(context) }
    if (sortSheetOpen) {
        PlaylistSortSheet(
            current = sort,
            onSelect = {
                sortKey = it.key()
                PlaylistSortStore.save(context, playlistId, it)
                sortSheetOpen = false
            },
            onDismiss = { sortSheetOpen = false },
        )
    }
    // Fallback card while the playlist response is missing. The shipped build labels it
    // as a playlist and reports the tracks it already has.
    val fallbackCover = Api.playlistCover(playlistId).ifBlank {
        remember(rawSongs) { rawSongs.firstOrNull { it.coverUri.isNotBlank() }?.coverUri.orEmpty() }
    }
    val readPlaylist = (playlistResp as? Response.Success)?.data?.let {
        it.copy(coverUri = it.coverUri.ifBlank { fallbackCover })
    }
        ?: AlbumsModel(
            id = playlistId.hashCode() and 0x7fffffff,
            artists = "",
            coverUri = fallbackCover,
            name = playlistName,
            time = "",
            type = "playlist",
            trackCount = songs.size,
        )
    // A name, description or picture saved on the Name & details sheet shows at once, before the
    // playlist service reports it.
    val editedPlaylist = com.music.spotui.playlistedit.PlaylistEdit.withHeaderEdits(playlistId, readPlaylist)
    // A picture made from the songs follows them, as in the official app: after songs are moved,
    // removed or added, the first four different album pictures (in playlist order) make it. The
    // app draws such a cover itself (MosaicArtwork), since the image service orders the pictures
    // differently.
    remember { com.music.spotui.ui.components.MosaicArtwork.install(context) }
    // While the songs are read again (after an edit) the last drawn cover stays, so the picture
    // does not change back and forth.
    val lastCover = remember(playlistId) { arrayOfNulls<String>(1) }
    val computedCover = remember(editedPlaylist.coverUri, rawSongs) {
        com.music.spotui.playlistedit.PlaylistEditLogic.followingCover(editedPlaylist.coverUri, rawSongs.map { it.coverUri })
    }
    val followingCover = when {
        rawSongs.isNotEmpty() -> computedCover.also { lastCover[0] = it }
        com.music.spotui.playlistedit.PlaylistEditLogic.isAutomaticCover(editedPlaylist.coverUri) -> lastCover[0]
        else -> null
    }
    val playlist = if (followingCover != null) editedPlaylist.copy(coverUri = followingCover) else editedPlaylist
    // Where the address is stored or handed on (downloads, the Library, Spotify Codes), a cover the
    // app draws is given as the plain address of the same pictures.
    val storedCover = com.music.spotui.playlistedit.PlaylistEditLogic.serviceCover(playlist.coverUri)
    LaunchedEffect(playlistId, followingCover) {
        if (followingCover != null) com.music.spotui.playlistedit.PlaylistEdit.coverShown(context, playlistId, followingCover)
    }

    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) {
            SongPlayer.prefetchSongs(songs, context, contextId = "playlist:$playlistId")
        }
    }
    // A long playlist loads in pages. When playback was started from the rows loaded so far,
    // the rows that arrive later join the queue (mixed into the songs still to come while
    // shuffle is on), so the whole playlist plays instead of its first page.
    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) playlistViewModel.followLoadedRows(songs)
    }

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(ThemeStore.map(AppBackground.toArgb())),
        contentColor = Color.Transparent,
    ) {
        if (songsResp is Response.Loading) {
            Loader()
            return@Surface
        }
        if (songsResp is Response.Error) {
            CatalogUnavailable("Couldn't load this playlist", Modifier.fillMaxSize()) {
                playlistViewModel.loadPlaylist(playlistId)
            }
            return@Surface
        }

        // Palette colours start from the theme tokens and are replaced when the cover
        // has been analysed. The state object itself is handed to the bar and the
        // playlist UI helpers, which read its value.
        // The colours belong to the page: when the picture changes (after an edit) the previous
        // colours stay until the new picture has been analysed, so the page does not flash.
        val paletteState = remember(playlistId) {
            mutableStateOf(CoverPaletteColors(AppBackground, ZiroSurfaceSoft, ZiroRed))
        }
        // The colours are read from the plain picture address, as before covers were drawn here.
        LaunchedEffect(storedCover) {
            if (storedCover.isNotBlank()) {
                Palette().extractCoverPalette(context, storedCover) { colors ->
                    paletteState.value = colors
                }
            }
        }

        // The query lives in a MutableState because the shared playlist UI helpers read it.
        val queryState = rememberSaveable { mutableStateOf("") }
        val query = queryState.value

        // Visible rows: the query filter over the full list. The queue uses the full list.
        val shown: List<SongsModel> = remember(songs, query) {
            if (query.isBlank()) {
                songs
            } else {
                songs.filter {
                    it.title.contains(query, ignoreCase = true) ||
                        it.singer.contains(query, ignoreCase = true)
                }
            }
        }

        // Shared playlists show who added each song. The lookup runs only for playlists with
        // more than one member.
        val addedBy by androidx.compose.runtime.produceState(
            initialValue = emptyMap<String, com.music.spotui.playlistedit.AddedBy>(),
            playlistId, playlist.collaborative, editRevision,
        ) {
            if (playlist.collaborative) value = com.music.spotui.playlistedit.PlaylistEdit.adders(context, playlistId)
        }

        // What the listener may change here. The role belongs to the account it was read for:
        // after an account change it is read again for the next account (M44).
        val accountGeneration = Api.HomeCache.generation()
        var role by remember(playlistId, accountGeneration) { mutableStateOf(PlaylistEdit.knownRole(playlistId)) }
        LaunchedEffect(playlistId, accountGeneration) {
            if (role == null) role = PlaylistEdit.role(context, playlistId)
        }
        val canAdd = role?.canAdd == true
        val canEdit = role?.canEdit == true

        // The owner's own playlists say whether they are public or private. The permission
        // service answers only for the owner, so other playlists show no mark.
        var readVisibility by remember(playlistId) { mutableStateOf(PlaylistEdit.knownVisibility(playlistId)) }
        LaunchedEffect(playlistId, canEdit, playlist.collaborative, editRevision) {
            if (canEdit && !playlist.collaborative) {
                PlaylistEdit.visibility(context, playlistId)?.let { readVisibility = it }
            }
        }
        // A visibility just chosen shows at once, while the change is sent.
        val visibility = PlaylistEdit.shownVisibility(playlistId) ?: readVisibility
        val privatePlaylist = visibility == PlaylistVisibility.PRIVATE

        val savedIds = rememberDownloadedTrackIds(songs)
        val offlineUnavailableState = rememberOfflineUnavailableTrackIdsState(songs, savedIds)
        val downloadedState = remember(songs, savedIds) {
            mutableStateOf(songs.isNotEmpty() && songs.all { savedIds?.contains(it.id) == true })
        }

        // A current track is one of this playlist's tracks that is also playing.
        val playing = songs.any { PlaybackTransitionGuard.isCurrent(it, playlistViewModel.currentSongId.value) } &&
            playlistViewModel.currentSongPlayingState.value

        val title = playlist.name.ifBlank { playlistName }
        val weekly = title.contains("discover weekly", ignoreCase = true)
        val madeForYou = isMadeForYouOwner(playlist.artists)
        val durationText = spotifyDurationText(songs)
        // The header shows the playlist's track count less the blank rows that the list drops.
        val removedRows = rawSongs.size - songs.size
        val trackCount = maxOf(playlist.trackCount - removedRows, songs.size)

        // Scroll retention: the list state is kept per playlist and back-stack entry, and it is
        // saved with the screen so a main screen created again from saved state keeps it.
        val createdState = rememberSaveable(playlistId, saver = LazyListState.Saver) { LazyListState() }
        val listState =
            PlaybackPlaylistTop.state(createdState, currentComposer, playlistId) as LazyListState
        val findReveal = rememberFindBarReveal(listState, queryState)

        // The shuffle menu starts from the web player's mode; an unknown mode shows Off.
        val shuffleState = remember {
            mutableStateOf(
                SpotifyWebPlayer.spotifyShuffleMode.takeUnless {
                    it == SpotifyShuffleMode.UNKNOWN
                } ?: SpotifyShuffleMode.OFF
            )
        }

        val downloadAction: () -> Unit = {
            DownloadPanel.show(
                context, songs, savedIds,
                com.music.spotui.downloads.KeptDownloads.PLAYLIST, playlistId, title, storedCover,
            )
        }
        // A playlist kept downloaded fetches its new songs when it is opened.
        LaunchedEffect(playlistId, songs, savedIds) {
            com.music.spotui.downloads.KeptDownloadSync.onListShown(
                context, com.music.spotui.downloads.KeptDownloads.PLAYLIST, playlistId, songs, savedIds,
            )
        }

        // The shipped handler stores the mode and returns here. The playback branch that
        // follows in the shipped bytecode is unreachable and is not ported.
        val onShuffleModeChange: (SpotifyShuffleMode) -> Unit = { mode ->
            SpotifyWebPlayer.setSpotifyShuffleMode(mode)
            shuffleState.value = mode
        }

        // ── Sheets, pages and Select mode ──────────────────────────────────
        val scope = rememberCoroutineScope()
        var optionsOpen by remember { mutableStateOf(false) }
        var peopleOpen by remember { mutableStateOf(false) }
        var confirmDelete by remember { mutableStateOf(false) }
        // The songs offered to the Add to playlist sheet, and whether they are the whole playlist.
        var choosingFor by remember { mutableStateOf<List<SongsModel>?>(null) }
        var choosingAll by remember { mutableStateOf(false) }
        val ownerName = playlist.artists
        // The owner's picture comes with the playlist; for the listener's own playlists the
        // signed-in profile picture stands in while the playlist does not carry one.
        val profileImage = com.music.spotui.data.api.ProfileCache.imageUrl.orEmpty()
        val ownsByName = ownerName.isNotBlank() &&
            ownerName.equals(com.music.spotui.data.api.ProfileCache.name.orEmpty(), ignoreCase = true)
        val ownerImage = playlist.ownerImageUri.ifBlank { if (canEdit || ownsByName) profileImage else "" }
        val pillColor = remember(paletteState.value) { playlistPillColor(paletteState.value) }

        fun editTarget() = PlaylistEdit.Target(
            id = playlistId,
            name = title,
            description = playlist.time,
            cover = playlist.coverUri,
            trackIds = songs.map { it.spotifyTrackId },
            artwork = songs.asSequence().map { it.coverUri }.filter { it.isNotBlank() }.distinct().take(12).toList(),
        )
        // The first lists of the Add to this playlist page are read a moment after the page has
        // settled, so the page lists them as soon as it opens.
        LaunchedEffect(playlistId, canAdd && !weekly, songs.size) {
            if (!canAdd || weekly || songs.isEmpty()) return@LaunchedEffect
            delay(2_000L)
            PlaylistEdit.readAddListsAhead(context, editTarget())
        }
        val shareAction: () -> Unit = {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "https://open.spotify.com/playlist/$playlistId")
                putExtra(Intent.EXTRA_SUBJECT, title)
            }
            runCatching { context.startActivity(Intent.createChooser(send, Lang.t("Share"))) }
                .onFailure { AppNotice.error(Lang.t("No app can share this link")) }
        }
        // Each addition is announced by the queue, once for the whole selection.
        val queueAll: (List<SongsModel>) -> Unit = { list -> list.forEach { playerViewModel.addToQueue(it) } }

        // A playlist deleted from its option sheet or its details page closes this page.
        LaunchedEffect(playlistId) {
            PlaylistEdit.deletions.collect { if (it == playlistId) navController.navigateUp() }
        }
        // Show on the notice after songs were added scrolls to the first of them. The list holds
        // the find bar and the header above the songs; the list starts four rows above the song,
        // so it lands below the docked bar and the pinned chips.
        val shownRows by rememberUpdatedState(shown)
        LaunchedEffect(playlistId, listState) {
            PlaylistEdit.reveals.collect { (id, trackId) ->
                if (id != playlistId) return@collect
                val index = shownRows.indexOfFirst { it.spotifyTrackId == trackId }
                if (index >= 0) listState.scrollToItem((index + 2 - 4).coerceAtLeast(0))
            }
        }

        // Select mode: rows show check boxes, and the checked songs can be added to another
        // playlist, queued or removed. The boxes slide in as [selectAnim] runs from 0 to 1; rows
        // read it while laying out, so the slide recomposes nothing.
        var selecting by remember(playlistId) { mutableStateOf(false) }
        val checked = remember(playlistId) { androidx.compose.runtime.mutableStateMapOf<String, Boolean>() }
        val selectAnim = remember { androidx.compose.animation.core.Animatable(0f) }
        LaunchedEffect(selecting) {
            selectAnim.animateTo(
                if (selecting) 1f else 0f,
                androidx.compose.animation.core.tween(if (selecting) 180 else 140, easing = PageEase),
            )
        }
        val selectionShown by remember { derivedStateOf { selecting || selectAnim.value > 0f } }
        fun selectKey(song: SongsModel) = song.spotifyTrackId.ifBlank { song.id.toString() }
        fun endSelect() {
            selecting = false
            checked.clear()
        }
        val checkedSongs: () -> List<SongsModel> = { songs.filter { checked[selectKey(it)] == true } }
        BackHandler(enabled = selecting) { endSelect() }

        // The header's tool chips and their pinned copy under the bar share one scroll position.
        val toolScroll = rememberScrollState()
        val sortTool = PlaylistTool(
            label = if (sort.field == PlaylistSortField.CUSTOM) Lang.t("Sort") else sort.label(),
            icon = PlaylistGlyphs.Sort,
        ) { sortSheetOpen = true }
        val tools = buildList {
            if (!weekly && canAdd) add(PlaylistTool(Lang.t("Add"), PlaylistGlyphs.Plus) { PlaylistEdit.openAdd(editTarget()) })
            if (!weekly && canEdit) {
                if (songs.isNotEmpty()) add(PlaylistTool(Lang.t("Edit"), PlaylistGlyphs.Lines) { PlaylistEdit.openReorder(editTarget(), rawSongs) })
                add(PlaylistTool(Lang.t("Name & details"), PlaylistGlyphs.Pencil) { PlaylistEdit.openEdit(editTarget()) })
            }
            add(sortTool)
            if (songs.isNotEmpty()) {
                add(PlaylistTool(Lang.t("Select"), PlaylistGlyphs.Select, on = selecting) {
                    if (selecting) endSelect() else selecting = true
                })
            }
        }

        val playAction: () -> Unit = {
            val current = songs.any { PlaybackTransitionGuard.isCurrent(it, playlistViewModel.currentSongId.value) }
            playOrTogglePlaylist(
                playlistViewModel = playlistViewModel,
                songs = songs,
                current = current,
                playing = current && playlistViewModel.currentSongPlayingState.value,
                context = context,
                playlistName = title,
                skip = skipUnavailable,
            )
        }

        // The top-row hold refers back to this screen; it is released when the screen leaves.
        DisposableEffect(listState) { onDispose { PlaybackPlaylistTop.release(listState) } }
        val collapse = rememberPlaylistCollapse(
            listState,
            "playlist-header",
            if (weekly) CollapseStyle.SCROLL else CollapseStyle.PIN,
        )

        LaunchedEffect(playlist.name, shown.firstOrNull()?.id, shown.size) {
            if (shown.isNotEmpty()) {
                NativePrefetch.offer(shown.take(10), context, false)
            }
        }
        PrefetchPlaylistRows(listState, shown, headerRows = 2)
        PreloadTrackRowArtwork(listState, shown, headerRows = 2)

        Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(findReveal.connection),
            state = listState,
            contentPadding = PaddingValues(bottom = bottomChromeInset()),
        ) {
                val scope = this
                PlaybackPlaylistUi.enter(queryState, paletteState)

                scope.playlistFindBarItem(
                    reveal = findReveal,
                    queryState = queryState,
                    paletteState = paletteState,
                )

                scope.item(key = "playlist-header") {
                  androidx.compose.runtime.CompositionLocalProvider(
                    com.music.spotui.ui.components.LocalQueueAllSongs provides { songs },
                  ) {
                    PlaylistHeroHeader(
                        playlist = playlist,
                        title = title,
                        weekly = weekly,
                        weeklyDescription = if (weekly) discoverWeeklyCopy(playlist.artists) else "",
                        palette = paletteState.value,
                        madeForYou = madeForYou,
                        reach = when {
                            madeForYou || weekly -> PlaylistReach.NONE
                            playlist.collaborative -> PlaylistReach.SHARED
                            visibility == PlaylistVisibility.PRIVATE -> PlaylistReach.PRIVATE
                            visibility == PlaylistVisibility.PUBLIC -> PlaylistReach.PUBLIC
                            else -> PlaylistReach.NONE
                        },
                        trackCount = trackCount,
                        durationText = durationText,
                        ownerImage = ownerImage,
                        canInvite = canEdit,
                        others = addedBy.values.map { it.userUri.ifBlank { it.name } }.distinct()
                            .count { it.isNotBlank() } .minus(1).coerceAtLeast(0),
                        songs = songs,
                        downloaded = downloadedState.value,
                        playing = playing,
                        onDescriptionLink = { url, label ->
                            openPlaylistDescriptionLink(navController, context, url, label)
                        },
                        onBack = { navController.navigateUp() },
                        onDownload = downloadAction,
                        onShare = shareAction,
                        onPreview = {
                            com.music.spotui.preview.PlaylistPreviews.open(
                                navController,
                                com.music.spotui.preview.PlaylistPreviews.Request(title, songs),
                            )
                        },
                        onPeople = { peopleOpen = true },
                        onShuffleModeChange = onShuffleModeChange,
                        shuffleMode = shuffleState.value,
                        onPlay = playAction,
                        tools = tools,
                        toolColor = pillColor,
                        toolScroll = toolScroll,
                        collapse = collapse,
                    )
                  }
                }

                if (shown.isEmpty() && query.isNotBlank()) {
                    scope.item(key = "no-playlist-results") {
                        Text(
                            text = "No songs match ‘$query’",
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
                            color = ZiroTextSecondary,
                            fontSize = 14.sp,
                        )
                    }
                }

                scope.items(
                    count = shown.size,
                    key = { index -> playlistSongRowKey(index, shown[index]) },
                ) { index ->
                    val song = shown[index]
                    val rowChecked = if (selectionShown) checked[selectKey(song)] == true else null
                    // Checked rows sit on a soft card; neighbouring checked rows join into one.
                    val cardModifier = if (rowChecked == true) {
                        val above = index > 0 && checked[selectKey(shown[index - 1])] == true
                        val below = index < shown.lastIndex && checked[selectKey(shown[index + 1])] == true
                        Modifier.checkedCard(above, below)
                    } else {
                        Modifier
                    }
                    Box(cardModifier) {
                    TrackListRow(
                        index = index,
                        song = song,
                        isCurrent = PlaybackTransitionGuard.isCurrent(song, playlistViewModel.currentSongId.value),
                        playing = playlistViewModel.currentSongPlayingState.value,
                        showSavedIn = true,
                        isDownloaded = savedIds?.contains(song.id) == true,
                        offlineUnavailable = song.id in offlineUnavailableState.value,
                        addedBy = addedBy[song.spotifyTrackId],
                        onPlay = {
                            // Tracks with an address can still be played by a search provider.
                            val target = PlaybackTransitionGuard.tapIndex(shown, index, skipUnavailable)
                            if (target != null) {
                                val picked = shown[target]
                                playlistViewModel.updateQueue(shown)
                                playlistViewModel.updateSongState(
                                    picked.coverUri,
                                    picked.title,
                                    picked.singer,
                                    true,
                                    picked.id,
                                    target,
                                    playlist.name,
                                )
                                SongPlayer.playSong(picked.url, context)
                                NativePrefetch.row(picked)
                            }
                        },
                        onQueue = { playerViewModel.addToQueue(song) },
                        onRestart = {
                            val fullIndex = songs.indexOfFirst { it.id == song.id }.takeIf { it >= 0 } ?: index
                            playlistViewModel.updateQueue(songs)
                            playlistViewModel.updateSongState(
                                song.coverUri,
                                song.title,
                                song.singer,
                                true,
                                song.id,
                                fullIndex,
                                playlist.name,
                            )
                            SongPlayer.playSong(song.url, context)
                            NativePrefetch.row(song)
                            Lang.toast(context, "Reloading Spotify • playing ${song.title}", 0)
                                .show()
                        },
                        onMenu = { menuSong = song },
                        selected = rowChecked,
                        selectReveal = { selectAnim.value },
                        onSelect = {
                            val key = selectKey(song)
                            if (checked[key] == true) checked.remove(key) else checked[key] = true
                        },
                    )
                    }
                }
        }
        // The tool chips stay under the bar once they reach it; the bar's docked play control
        // is drawn over their strip, as in the official app.
        PinnedToolChips(collapse, tools, pillColor, toolScroll)
        PlaylistTopBar(
            collapse = collapse,
            title = title,
            palette = paletteState.value,
            playing = playing,
            onBack = { navController.navigateUp() },
            onPlay = playAction,
            onMore = { optionsOpen = true },
        )
        ListFastScroller(
            listState = listState,
            rows = shown.size,
            leadItems = 2,
            top = PLAYLIST_BAR_CLEARANCE,
            bottom = bottomChromeInset(),
        )
        PlaylistSelectionBar(
            visible = selecting && checked.isNotEmpty(),
            color = pillColor,
            canRemove = canEdit || canAdd,
            onClose = { endSelect() },
            onAddToPlaylist = {
                choosingAll = false
                choosingFor = checkedSongs().filter { it.spotifyTrackId.isNotBlank() }
            },
            onAddToQueue = {
                queueAll(checkedSongs())
                endSelect()
            },
            onRemove = {
                val ids = checkedSongs().map { it.spotifyTrackId }.filter { it.isNotBlank() }.toSet()
                endSelect()
                PlaylistEdit.removeSongs(context, playlistId, ids, rawSongs)
            },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomChromeInset()),
        )
        }

        if (optionsOpen) {
            val inLibrary = PlaylistEdit.inLibrary(playlistId)
            val options = buildList {
                add(PlaylistOption(PlaylistGlyphs.Share, Lang.t("Share"), onClick = shareAction))
                add(
                    PlaylistOption(
                        if (downloadedState.value) com.music.spotui.ui.components.MenuGlyphs.Downloaded else PlaylistGlyphs.Download,
                        Lang.t(if (downloadedState.value) "Downloaded" else "Download"),
                        tint = if (downloadedState.value) ZiroRed else null,
                        onClick = downloadAction,
                    ),
                )
                if (canAdd && !weekly) add(PlaylistOption(PlaylistGlyphs.PlusCircle, Lang.t("Add to this playlist")) { PlaylistEdit.openAdd(editTarget()) })
                if (canEdit && !weekly) {
                    if (songs.isNotEmpty()) add(PlaylistOption(PlaylistGlyphs.Lines, Lang.t("Edit playlist")) { PlaylistEdit.openReorder(editTarget(), rawSongs) })
                    add(PlaylistOption(PlaylistGlyphs.Pencil, Lang.t("Name & details")) { PlaylistEdit.openEdit(editTarget()) })
                    add(PlaylistOption(PlaylistGlyphs.CoverArt, Lang.t("Create cover art")) { PlaylistEdit.openCoverEditor(editTarget()) })
                    add(PlaylistOption(PlaylistGlyphs.Trash, Lang.t("Delete playlist")) { confirmDelete = true })
                } else if (inLibrary != null && role != null) {
                    add(
                        PlaylistOption(
                            if (inLibrary) PlaylistGlyphs.Library else PlaylistGlyphs.PlusCircle,
                            Lang.t(if (inLibrary) "Remove from Your Library" else "Add to Your Library"),
                            tint = if (inLibrary) ZiroRed else null,
                        ) {
                            scope.launch {
                                PlaylistEdit.setInLibrary(context, playlistId, title, storedCover, ownerName, !inLibrary)
                            }
                        },
                    )
                }
                if (songs.isNotEmpty()) {
                    add(PlaylistOption(PlaylistGlyphs.AddToList, Lang.t("Add to other playlist")) {
                        choosingAll = true
                        choosingFor = songs.filter { it.spotifyTrackId.isNotBlank() }
                    })
                    add(PlaylistOption(PlaylistGlyphs.Queue, Lang.t("Add to queue")) { queueAll(songs) })
                }
                if (canEdit && !weekly) {
                    add(PlaylistOption(PlaylistGlyphs.PersonPlus, Lang.t("Invite collaborators")) {
                        scope.launch { PlaylistEdit.invite(context, playlistId, title) }
                    })
                }
                if (com.music.spotui.playlistedit.PlaylistEditLogic.offersVisibilityChange(role, visibility)) {
                    val makePublic = visibility == PlaylistVisibility.PRIVATE
                    add(
                        PlaylistOption(
                            if (makePublic) PlaylistGlyphs.Globe else com.music.spotui.ui.components.MenuGlyphs.Lock,
                            Lang.t(if (makePublic) "Make public" else "Make private"),
                        ) {
                            scope.launch {
                                if (PlaylistEdit.setPublic(context, playlistId, makePublic)) {
                                    readVisibility = if (makePublic) PlaylistVisibility.PUBLIC else PlaylistVisibility.PRIVATE
                                }
                            }
                        },
                    )
                }
                add(PlaylistOption(PlaylistGlyphs.Sort, Lang.t("Sort")) { sortSheetOpen = true })
                add(PlaylistOption(com.music.spotui.ui.components.MenuGlyphs.Code, Lang.t("Show Spotify Code")) {
                    com.music.spotui.codes.SpotifyCodeState.show("spotify:playlist:$playlistId", title, ownerName, storedCover)
                })
            }
            val subtitle = buildString {
                if (ownerName.isNotBlank()) append(Lang.t("by {}").replace("{}", ownerName))
                val kind = when {
                    playlist.collaborative -> Lang.t("Collaborative playlist")
                    visibility == PlaylistVisibility.PRIVATE -> Lang.t("Private playlist")
                    visibility == PlaylistVisibility.PUBLIC -> Lang.t("Public playlist")
                    else -> ""
                }
                if (kind.isNotBlank()) {
                    if (isNotEmpty()) append(" • ")
                    append(kind)
                }
            }
            PlaylistOptionsSheet(
                cover = playlist.coverUri,
                title = title,
                subtitle = subtitle,
                options = options,
                extensionUri = "spotify:playlist:$playlistId",
                onDismiss = { optionsOpen = false },
            )
        }
        if (peopleOpen) {
            val people = remember(addedBy, ownerName, ownerImage, trackCount) {
                playlistPeople(addedBy.values.toList(), ownerName, ownerImage, trackCount)
            }
            PlaylistPeopleSheet(
                people = people,
                canInvite = canEdit,
                onInvite = {
                    peopleOpen = false
                    scope.launch { PlaylistEdit.invite(context, playlistId, title) }
                },
                onDismiss = { peopleOpen = false },
            )
        }
        choosingFor?.let { chosen ->
            AddToPlaylistSheet(
                songs = chosen,
                fromId = if (choosingAll) null else playlistId,
                fromRows = rawSongs,
                excludeId = if (choosingAll) playlistId else null,
                onDismiss = {
                    choosingFor = null
                    endSelect()
                },
            )
        }
        if (confirmDelete) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { confirmDelete = false },
                containerColor = com.music.spotui.ui.theme.ZiroSurfaceRaised,
                title = {
                    Text(
                        Lang.t("Delete {}?").replace("{}", title),
                        color = ZiroTextPrimary,
                        fontWeight = FontWeight.Bold,
                    )
                },
                text = { Text(Lang.t("The playlist is removed from your account."), color = ZiroTextSecondary) },
                confirmButton = {
                    androidx.compose.material3.TextButton(onClick = {
                        confirmDelete = false
                        scope.launch { PlaylistEdit.delete(context, playlistId) }
                    }) { Text(Lang.t("Delete"), color = ZiroRed, fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    androidx.compose.material3.TextButton(onClick = { confirmDelete = false }) {
                        Text(Lang.t("Cancel"), color = ZiroTextPrimary)
                    }
                },
            )
        }
    }
}

@Composable
internal fun PrefetchPlaylistRows(listState: LazyListState, songs: List<SongsModel>, headerRows: Int) {
    val context = LocalContext.current
    LaunchedEffect(listState, songs, headerRows) {
        if (songs.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            if (listState.isScrollInProgress) return@snapshotFlow null
            val first = (listState.firstVisibleItemIndex - headerRows).coerceAtLeast(0)
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: headerRows
            val end = maxOf(first + 12, last - headerRows + 1 + 6).coerceAtMost(songs.size)
            first to end
        }.collectLatest { viewport ->
            val (first, end) = viewport ?: return@collectLatest
            if (first > 0) delay(350L)
            if (first < end) {
                SongPlayer.prefetchSongs(songs.subList(first, end), context, count = 16)
            }
        }
    }
}

/**
 * Starts or pauses the playlist. A current track updates the queue first. A playing
 * current track pauses, a paused current track resumes, and otherwise the full list
 * replaces the queue and playback starts from its first track.
 */
private fun playOrTogglePlaylist(
    playlistViewModel: PlaylistViewModel,
    songs: List<SongsModel>,
    current: Boolean,
    playing: Boolean,
    context: Context,
    playlistName: String,
    skip: Boolean,
) {
    if (current) {
        playlistViewModel.updateQueue(songs)
    }
    if (playing) {
        playlistViewModel.setPlaying(false)
    } else if (current) {
        playlistViewModel.setPlaying(true)
    } else if (songs.isNotEmpty()) {
        playlistViewModel.updateQueue(songs)
        // Playback starts at the first row that can play, or at a random playable row while
        // shuffle is on. With no playable row, the first row is used and the failure path passes
        // over the rest of the list.
        val start = PlaybackTransitionGuard.startIndex(songs, skip).coerceAtLeast(0)
        val first = songs[start]
        playlistViewModel.updateSongState(
            first.coverUri,
            first.title,
            first.singer,
            true,
            first.id,
            start,
            playlistName,
        )
        SongPlayer.playSong(first.url, context)
        NativePrefetch.row(first)
    }
}

/** Draws the playlist tint and fades every layer into the same background as its rows. */
internal fun Modifier.playlistAmbience(palette: CoverPaletteColors): Modifier = drawWithCache {
    val layers = AmbienceLayers(palette, size, pageBackground())
    onDrawBehind { layers.draw(this) }
}

@Composable
internal fun BoxScope.PlaylistAmbience(palette: CoverPaletteColors, alpha: Float = 1f) {
    Box(Modifier.matchParentSize().graphicsLayer(alpha = alpha, clip = true).playlistAmbience(palette))
}

/**
 * Playlist header for both Discover Weekly (full-bleed picture with the title over it) and other
 * playlists, laid out after the official app's own-playlist page: the cover 23 dp under the status
 * bar, the title, the owner line right under it, the visibility and length line, the control row
 * and the tool chips. The cover's colours run down behind everything above the chips.
 */
@Composable
private fun PlaylistHeroHeader(
    playlist: AlbumsModel,
    title: String,
    weekly: Boolean,
    weeklyDescription: String,
    palette: CoverPaletteColors,
    madeForYou: Boolean,
    reach: PlaylistReach,
    trackCount: Int,
    durationText: String,
    ownerImage: String,
    canInvite: Boolean,
    others: Int,
    songs: List<SongsModel>,
    downloaded: Boolean,
    playing: Boolean,
    onDescriptionLink: (String, String) -> Unit,
    onBack: () -> Unit,
    onDownload: () -> Unit,
    onShare: () -> Unit,
    onPreview: () -> Unit,
    onPeople: () -> Unit,
    onShuffleModeChange: (SpotifyShuffleMode) -> Unit,
    shuffleMode: SpotifyShuffleMode,
    onPlay: () -> Unit,
    tools: List<PlaylistTool>,
    toolColor: Color,
    toolScroll: ScrollState,
    collapse: PlaylistCollapse? = null,
) {
    var descriptionExpanded by remember { mutableStateOf(false) }
    // The previews thumbnail shows the first song that has a preview to look up, as the official
    // app's shows the first song's cover; a playlist without one has no thumbnail.
    val previewCover = remember(songs) {
        songs.firstOrNull { it.spotifyTrackId.length == 22 && it.coverUri.isNotBlank() }?.coverUri
    }
    val controls: @Composable () -> Unit = {
        PlaylistControlRow(
            songs = songs,
            downloaded = downloaded,
            playing = playing,
            shuffleMode = shuffleMode,
            onShuffleModeChange = onShuffleModeChange,
            onDownload = onDownload,
            onShare = onShare,
            onPlay = onPlay,
            collapse = collapse,
            previewCover = previewCover,
            onPreview = onPreview,
        )
    }

    Column(
        modifier = (PlaybackPlaylistUi.hero(
            LookUi.bgd(Modifier.fillMaxWidth(), AppBackground.value.toLong(), null, 2, null),
            palette,
        ) as Modifier).collapseHeader(collapse),
    ) {
        if (weekly) {
            Box(
                // The picture is the header's first element: it fades out as a whole, title included.
                modifier = LookUi.bgd(
                    Modifier.fillMaxWidth().aspectRatio(1.22f).collapsingCover(collapse),
                    Color(0xFF171717).value.toLong(),
                    null,
                    2,
                    null,
                ).clipToBounds(),
                contentAlignment = Alignment.TopStart,
            ) {
                // The picture moves up more slowly than the page, so it seems to lie behind it.
                PlaylistHeroCover(
                    playlist.coverUri,
                    Modifier.fillMaxSize().graphicsLayer {
                        val top = collapse?.headerTop() ?: 0f
                        translationY = if (top < 0f && top.isFinite()) -top * 0.4f else 0f
                    },
                )
                PlaylistAmbience(palette = palette, alpha = 0.22f)
                Box(
                    modifier = Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.05f), Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                            startY = 0f,
                        ),
                    ),
                )
                // Without a top bar (in a screen that has none) the header keeps its own back control.
                if (collapse == null) {
                    Box(
                        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = Alignment.TopStart,
                    ) {
                        Surface(
                            modifier = Modifier.size(48.dp).clickable(onClick = onBack),
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.32f),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White, modifier = Modifier.size(29.dp))
                            }
                        }
                    }
                }
                Text(
                    text = title,
                    modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 16.dp, vertical = 20.dp)
                        .collapseAnchor(collapse) { titleCenter = it.center.y },
                    color = Color.White,
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-0.9).sp,
                    lineHeight = 42.sp,
                )
            }
            Text(
                text = weeklyDescription,
                modifier = Modifier.padding(start = 16.dp, top = 14.dp, end = 16.dp),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
            PlaylistOwnerLine(
                ownerName = playlist.artists,
                ownerImage = "",
                madeForYou = true,
                canInvite = false,
                others = 0,
                modifier = Modifier.padding(start = 16.dp, top = 10.dp, end = 16.dp),
                onClick = onPeople,
            )
            val facts = listOf(durationText, if (trackCount > 0) "$trackCount songs" else "", "Updated Monday")
                .filter { it.isNotBlank() }
                .joinToString(" • ")
            PlaylistMetaLine(PlaylistReach.NONE, facts, Modifier.padding(start = 16.dp, top = 9.dp, end = 16.dp))
            Spacer(Modifier.height(12.dp))
            controls()
        } else {
            Box(modifier = Modifier.fillMaxWidth()) {
                PlaylistAmbience(palette = palette)
                Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                    if (collapse == null) PlaylistBackRow(null, onBack) else Spacer(Modifier.height(23.dp))
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        PlaylistHeroCover(
                            playlist.coverUri,
                            Modifier.size(PLAYLIST_COVER).collapsingCover(collapse).clip(LookUi.round(4f)),
                        )
                    }
                    Text(
                        text = title,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp)
                            .collapsingTitle(collapse),
                        color = ZiroTextPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.3).sp,
                        lineHeight = 28.sp,
                    )
                    if (playlist.time.isNotBlank()) {
                        LinkedPlaylistDescription(
                            description = playlist.descriptionHtml,
                            fallback = playlist.time,
                            expanded = descriptionExpanded,
                            onExpandedChange = { descriptionExpanded = it },
                            onLink = onDescriptionLink,
                            modifier = Modifier.padding(start = 16.dp, top = 6.dp, end = 16.dp),
                        )
                    }
                    PlaylistOwnerLine(
                        ownerName = playlist.artists,
                        ownerImage = ownerImage,
                        madeForYou = madeForYou,
                        canInvite = canInvite,
                        others = others,
                        modifier = Modifier.padding(start = 16.dp, top = 9.dp, end = 16.dp),
                        onClick = onPeople,
                    )
                    PlaylistMetaLine(reach, durationText, Modifier.padding(start = 16.dp, top = 9.dp, end = 16.dp))
                    Spacer(Modifier.height(12.dp))
                    controls()
                }
            }
        }
        PlaylistToolChips(
            tools,
            toolColor,
            Modifier.padding(top = 14.dp, bottom = 10.dp).collapseTools(collapse),
            scroll = toolScroll,
        )
    }
}

/** Size of a playlist's cover in its header, as in the official app. */
private val PLAYLIST_COVER = 256.dp

/**
 * The soft card behind a checked row in Select mode, inset 8 dp from the screen edges. A row
 * whose neighbour above or below is checked too drops those corners, so a run of checked rows
 * reads as one card.
 */
internal fun Modifier.checkedCard(above: Boolean, below: Boolean): Modifier = drawBehind {
    val inset = 8.dp.toPx()
    val radius = 8.dp.toPx()
    val top = androidx.compose.ui.geometry.CornerRadius(if (above) 0f else radius)
    val bottom = androidx.compose.ui.geometry.CornerRadius(if (below) 0f else radius)
    val card = androidx.compose.ui.geometry.RoundRect(
        left = inset,
        top = 0f,
        right = size.width - inset,
        bottom = size.height,
        topLeftCornerRadius = top,
        topRightCornerRadius = top,
        bottomRightCornerRadius = bottom,
        bottomLeftCornerRadius = bottom,
    )
    drawPath(androidx.compose.ui.graphics.Path().apply { addRoundRect(card) }, ZiroSurface)
}

/**
 * The people of a playlist for the People sheet: the owner first, then everyone else who added
 * songs, each with the number of songs they added. Without adder records the owner holds every
 * song.
 */
internal fun playlistPeople(
    adders: List<com.music.spotui.playlistedit.AddedBy>,
    ownerName: String,
    ownerImage: String,
    trackCount: Int,
): List<PlaylistPerson> {
    val groups = adders.groupBy { it.userUri.ifBlank { it.name } }.filterKeys { it.isNotBlank() }
    val others = groups.values
        .map { group -> group.first() to group.size }
        .filterNot { (who, _) -> who.name.equals(ownerName, ignoreCase = true) }
        .sortedByDescending { it.second }
    val ownerSongs = (trackCount - others.sumOf { it.second }).coerceAtLeast(0)
    val ownerPicture = ownerImage.ifBlank {
        adders.firstOrNull { it.name.equals(ownerName, ignoreCase = true) }?.image.orEmpty()
    }
    return listOf(PlaylistPerson(ownerName, ownerPicture, ownerSongs, owner = true)) +
        others.map { (who, count) -> PlaylistPerson(who.name, who.image, count, owner = false) }
}

@Composable
private fun PlaylistHeroCover(coverUri: String, modifier: Modifier) {
    GlideImage(
        model = coverUri,
        contentDescription = null,
        modifier = modifier,
        contentScale = ContentScale.Crop,
        loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
        failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
        requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
    )
}

/**
 * Playlist description as clickable text. Links inside the provider HTML become red,
 * underlined spans; tapping one opens the playlist it points at, or the link itself.
 * The text is limited to three lines until it is expanded.
 */
@Composable
private fun LinkedPlaylistDescription(
    description: String,
    fallback: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onLink: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val annotated = remember(description, fallback) {
        annotatedPlaylistDescription(description, fallback)
    }
    ClickableText(
        text = annotated,
        modifier = modifier,
        style = TextStyle(
            color = ZiroTextSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        ),
        overflow = TextOverflow.Ellipsis,
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        onClick = { offset ->
            val range = annotated.getStringAnnotations(PLAYLIST_LINK_TAG, offset, offset)
                .firstOrNull()
            if (range == null) {
                onExpandedChange(!expanded)
            } else {
                onLink(range.item, annotated.text.substring(range.start, range.end))
            }
        },
    )
}

/**
 * Builds the description text. Blank HTML falls back to the playlist time line. URL
 * spans from the HTML are kept as tagged annotations so [LinkedPlaylistDescription] can
 * open them.
 */
private fun annotatedPlaylistDescription(description: String, fallback: String): AnnotatedString {
    if (description.isBlank()) {
        return AnnotatedString(fallback)
    }
    val html = HtmlCompat.fromHtml(description, HtmlCompat.FROM_HTML_MODE_COMPACT)
    val builder = AnnotatedString.Builder(html.toString())
    for (span in html.getSpans(0, html.length, URLSpan::class.java)) {
        val start = html.getSpanStart(span).coerceIn(0, builder.length)
        val end = html.getSpanEnd(span).coerceIn(start, builder.length)
        if (start < end && span.url.isNotBlank()) {
            builder.addStyle(
                SpanStyle(
                    color = ZiroRed,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = TextDecoration.Underline,
                ),
                start,
                end,
            )
            builder.addStringAnnotation(PLAYLIST_LINK_TAG, span.url, start, end)
        }
    }
    return builder.toAnnotatedString()
}

/**
 * The back row of the standard header. With a top bar ([collapse]) the row is left empty, because
 * the bar draws the screen's one back control in its place; without one it holds the control.
 */
@Composable
internal fun PlaylistBackRow(collapse: PlaylistCollapse?, onBack: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .padding(horizontal = 20.dp),
        contentAlignment = Alignment.TopStart,
    ) {
        if (collapse != null) return@Box
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = "Back",
            tint = ZiroTextPrimary,
            modifier = Modifier
                .size(30.dp)
                .align(Alignment.CenterStart)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onBack,
                ),
        )
    }
}

/**
 * The playlist owner picture. A blank URL shows the first letter of the owner name on a
 * red circle. A collaborative playlist adds the Spotishit logo to the right.
 */
@Composable
internal fun PlaylistOwnerAvatars(
    ownerImageUri: String,
    artists: String,
    collaborative: Boolean,
) {
    Box(
        modifier = Modifier
            .width(if (collaborative) 50.dp else 32.dp)
            .height(32.dp),
        contentAlignment = Alignment.TopStart,
    ) {
        if (ownerImageUri.isNotBlank()) {
            GlideImage(
                model = ownerImageUri,
                contentDescription = null,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .size(32.dp)
                    .clip(CircleShape),
                contentScale = ContentScale.Crop,
                requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
            )
        } else {
            Box(
                modifier = LookUi.bgd(
                    Modifier
                        .align(Alignment.CenterStart)
                        .size(32.dp)
                        .clip(CircleShape),
                    ZiroRed.copy(alpha = 0.88f).value.toLong(),
                    null,
                    2,
                    null,
                ) as Modifier,
                contentAlignment = Alignment.Center,
            ) {
                val initial = artists.trim().firstOrNull()
                    ?.toString()
                    ?.uppercase(Locale.ROOT)
                    ?: "S"
                Text(
                    text = initial,
                    color = ZiroBackground,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black,
                )
            }
        }
        if (collaborative) {
            SpotuiCircularLogo(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(32.dp)
                    .border(2.dp, ZiroBackground, CircleShape),
                contentDescription = "Collaborators",
            )
        }
    }
}

/**
 * The circular Spotishit mark. [contentDescription] is read by accessibility services.
 */
@Composable
internal fun SpotuiCircularLogo(
    modifier: Modifier = Modifier,
    contentDescription: String = "Spotishit",
) {
    Box(
        modifier = LookUi.bgd(
            modifier.clip(CircleShape),
            Color.Black.value.toLong(),
            null,
            2,
            null,
        ) as Modifier,
        contentAlignment = Alignment.TopStart,
    ) {
        Image(
            painter = painterResource(R.mipmap.ic_launcher_foreground),
            contentDescription = contentDescription,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = 1.12f
                    scaleY = 1.12f
                },
            contentScale = ContentScale.Crop,
        )
    }
}

/**
 * The header action row: the download toggle on the left, then the sort control, the
 * shuffle-mode menu and the round play control on the right. The sort control sits in
 * the header itself, so it is visible when the list opens, on every header variant.
 */
@Composable
internal fun PlaylistActions(
    downloaded: Boolean,
    playing: Boolean,
    onDownload: () -> Unit,
    onShuffleModeChange: (SpotifyShuffleMode) -> Unit,
    shuffleMode: SpotifyShuffleMode,
    onPlay: () -> Unit,
    sortLabel: String,
    onSort: () -> Unit,
    downloadDescription: String = "Download playlist",
    leading: (@Composable () -> Unit)? = null,
    collapse: PlaylistCollapse? = null,
) {
    Row(
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(86.dp)
            .padding(horizontal = 20.dp),
    ) {
        // An album puts its library control before the download control.
        if (leading != null) {
            leading()
            Spacer(modifier = Modifier.width(18.dp))
        }
        // The ring shows the panel's progress for this playlist while it is hidden.
        com.music.spotui.ui.components.ListDownloadButton(
            songs = com.music.spotui.ui.components.LocalQueueAllSongs.current?.invoke().orEmpty(),
            downloaded = downloaded,
            onClick = onDownload,
            contentDescription = downloadDescription,
            size = 36.dp,
            idleTint = ZiroTextSecondary,
            accent = ZiroRed,
        )
        Spacer(modifier = Modifier.weight(1f))
        Surface(
            modifier = Modifier
                .height(36.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onSort,
                ),
            shape = RoundedCornerShape(11.dp),
            color = ZiroSurfaceSoft,
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = sortLabel,
                    color = ZiroTextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(modifier = Modifier.width(16.dp))
        SpotifyShuffleModeMenu(
            mode = shuffleMode,
            onModeChange = onShuffleModeChange,
            size = 29.dp,
        )
        Spacer(modifier = Modifier.width(20.dp))
        PlaylistPlayCircle(
            playing = playing,
            modifier = Modifier
                .collapsePlayAnchor(collapse)
                .semantics {
                    contentDescription = if (playing) "Pause" else "Play"
                    role = Role.Button
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onPlay,
                ),
        )
    }
}

/**
 * Playlist track identity for list keys: the position plus the Spotify track id, or the
 * local track id when the Spotify id is blank. The position keeps duplicate tracks apart.
 */
fun playlistSongRowKey(index: Int, song: SongsModel): String {
    val trackId = song.spotifyTrackId.ifBlank { song.id.toString() }
    return "$index:$trackId"
}

/** Formats a duration in milliseconds as hours:minutes, or as a minute count under an hour. */
fun formatPlaylistDuration(durationMs: Long): String {
    if (durationMs <= 0) {
        return ""
    }
    val totalMinutes = durationMs / 60_000
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) {
        "$hours:${minutes.toString().padStart(2, '0')}"
    } else {
        "${minutes.coerceAtLeast(1)} min"
    }
}

/** Total duration of [songs] as text; tracks without a duration add nothing. */
fun playlistDurationText(songs: List<SongsModel>): String {
    var total = 0L
    for (song in songs) {
        total += song.durationMs.coerceAtLeast(0)
    }
    return formatPlaylistDuration(total)
}

/** Whether the owner name is Spotify, which the header shows as "Made for you". */
fun isMadeForYouOwner(owner: String): Boolean =
    owner.trim().equals("Spotify", ignoreCase = true)

/** Extracts a 22-character Spotify playlist id from a playlist URL or URI. */
fun spotifyPlaylistIdFromLink(url: String): String? {
    val match = Regex(
        "(?i)(?:spotify:playlist:|open\\.spotify\\.com/playlist/)([a-z0-9]{22})",
    ).find(url.trim()) ?: return null
    return match.groupValues.getOrNull(1)
}

/**
 * Opens a description link. Playlist links navigate inside the app; other links are
 * handed to the system, and a failure shows a short message.
 */
private fun openPlaylistDescriptionLink(
    navController: NavController,
    context: Context,
    url: String,
    label: String,
) {
    val playlistId = spotifyPlaylistIdFromLink(url)
    if (playlistId != null) {
        navController.navigate(playlistRoute(playlistId, label.trim()))
        return
    }
    val opened = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
    if (opened.isFailure) {
        Lang.toast(context, "Unable to open this link", 0).show()
    }
}

/** Picks one of four weekly descriptions from the playlist name. */
private fun discoverWeeklyCopy(name: String): String = listOf(
    "Your weekly mix of fresh finds, deep cuts, and future favorites. Updated every Monday.",
    "A new set of songs picked around what you love, ready for a fresh week of listening.",
    "Hidden gems and familiar sounds chosen for you, refreshed with a new mix every Monday.",
    "Your personal shortcut to new artists, unexpected favorites, and songs worth replaying.",
)[Math.floorMod(name.hashCode(), 4)]

/** Tag used for the playlist description's link annotations. */
private const val PLAYLIST_LINK_TAG = "playlist-description-link"
