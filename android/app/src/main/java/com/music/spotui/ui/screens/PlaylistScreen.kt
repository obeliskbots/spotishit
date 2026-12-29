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

import android.content.res.Resources
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.scale
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.R
import com.music.spotui.additions.additionKey
import com.music.spotui.data.api.Response
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.di.Palette
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.downloads.KeptDownloadSync
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.playlistedit.AddedBy
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.stream.PlaybackPlaylistTop
import com.music.spotui.stream.PlaybackPlaylistUi
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.LocalQueueAllSongs
import com.music.spotui.ui.components.SeenCovers
import com.music.spotui.ui.components.rememberDownloadedTrackIds
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIdsState
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.PlaylistViewModel
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.CatalogUnavailable
import kotlinx.coroutines.delay

/**
 * Playlist page, laid out after the official app's: a header with the cover, the owner line, the
 * length, the control row (download, share, shuffle mode, play) and the tool chips (Add, Edit,
 * Name & details, Sort, Select), then the track list. The top bar's options control opens the
 * playlist's option sheet, the owner line opens the People sheet, and Select mode checks songs to
 * add to another playlist, queue or remove. The header switches to the Discover Weekly layout
 * when the playlist name contains that phrase. The list filters by title or artist through the
 * search row, and it keeps its scroll position through [PlaybackPlaylistTop].
 *
 * The corner shapes come from [LookUi], and [PlaybackPlaylistUi] hides the header while the
 * search field is in use. Track rows share [TrackListRow] with the Liked Songs page. Each track
 * shown is offered to [NativePrefetch.row], and the download action opens the shared confirmation
 * panel.
 */
@Composable
fun PlaylistScreen(navController: NavController, playlistId: String, playlistName: String = "") {
    val model: PlaylistViewModel = hiltViewModel()
    val player: PlayerViewModel = hiltViewModel()
    val openedAt = remember(playlistId) {
        val now = SystemClock.elapsedRealtime()
        model.preparePlaylist(playlistId)
        now
    }
    val response by model.songs.collectAsState()
    val header by model.playlist.collectAsState()
    val context = LocalContext.current
    KeepPlaylistRead(model, playlistId)

    val read = (response as? Response.Success)?.data.orEmpty()
    LaunchedEffect(playlistId, read.isNotEmpty()) {
        if (read.isNotEmpty()) {
            val elapsed = (SystemClock.elapsedRealtime() - openedAt).coerceAtLeast(0L)
            Log.i("SpotishitCache", "PlaylistScreen($playlistId) rows visible: count=${read.size} openToRowsMs=$elapsed")
        }
    }
    // The sort choice belongs to this playlist. The rows, the queue and playback all use
    // the sorted order, so the list on screen is the order that plays. The stored choice
    // is read from the per-playlist store each time the playlist is entered, rather than
    // restored from saved instance state, so one playlist's choice cannot leak into another.
    var sort by remember(playlistId) { mutableStateOf(PlaylistSortStore.load(context, playlistId)) }
    var sorting by rememberSaveable { mutableStateOf(false) }
    val rows = rememberRowsOf(model, playlistId, read, (header as? Response.Success)?.data?.trackCount, sort)
    // The "Skip unavailable tracks" switch is read when the page opens, so a change in Settings applies here.
    val skipUnavailable = remember(context) { PlaybackTransitionGuard.refresh(context) }
    if (sorting) {
        PlaylistSortSheet(
            current = sort,
            onSelect = {
                sorting = sortSheetStays(sort, it)
                sort = it
                PlaylistSortStore.save(context, playlistId, it)
            },
            onDismiss = { sorting = false },
        )
    }
    val playlist = rememberShownPlaylist(playlistId, playlistName, header, rows)
    val songs = playlist.songs
    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) {
            SongPlayer.prefetchSongs(songs, context, contextId = "playlist:$playlistId")
        }
    }
    // A long playlist loads in pages. When playback was started from the rows loaded so far,
    // the rows that arrive later join the queue (mixed into the songs still to come while
    // shuffle is on), so the whole playlist plays instead of its first page.
    LaunchedEffect(songs) {
        if (songs.isNotEmpty()) model.followLoadedRows(songs)
    }
    val menus = remember { PlaylistSongMenus() }
    PlaylistSongMenus(menus, playlistId, rows, navController)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(ThemeStore.map(AppBackground.toArgb())),
        contentColor = Color.Transparent,
    ) {
        when {
            response is Response.Loading -> Loader()
            response is Response.Error && songs.isEmpty() ->
                CatalogUnavailable(Lang.t("Couldn't load this playlist"), Modifier.fillMaxSize()) { model.loadPlaylist(playlistId) }
            else -> PlaylistPage(navController, model, player, playlist, sort, skipUnavailable, menus, onSort = { sorting = true })
        }
    }
}

/** The page of a playlist whose songs are there. */
@Composable
private fun PlaylistPage(
    navController: NavController,
    model: PlaylistViewModel,
    player: PlayerViewModel,
    playlist: ShownPlaylist,
    sort: PlaylistSort,
    skipUnavailable: Boolean,
    menus: PlaylistSongMenus,
    onSort: () -> Unit,
) {
    val context = LocalContext.current
    val songs = playlist.songs
    val palette = rememberPlaylistPalette(playlist)
    // The query lives in a MutableState because the shared playlist UI helpers read it.
    val query = rememberSaveable { mutableStateOf("") }
    val list = rememberFilteredRows(songs, sort.key(), query.value)
    val adders = rememberAdders(playlist)
    val rights = rememberPlaylistRights(playlist)

    val savedIds = rememberDownloadedTrackIds(songs)
    val offlineUnavailable = rememberOfflineUnavailableTrackIdsState(songs, savedIds)
    val downloaded = remember(songs, savedIds, playlist.rows.everyRow) {
        playlist.rows.everyRow && songs.isNotEmpty() && songs.all { savedIds?.contains(it.id) == true }
    }
    val marks = remember(savedIds, offlineUnavailable, adders) { SongMarks(savedIds, offlineUnavailable, adders) }
    // A current track is one of this playlist's tracks that is also playing. Only the play controls
    // read it, so the page itself does not run again when playback starts or pauses.
    val playing = remember(songs) {
        derivedStateOf {
            songs.any { PlaybackTransitionGuard.isCurrent(it, model.currentSongId.value) } && model.currentSongPlayingState.value
        }
    }

    val listState = PlaybackPlaylistTop.rememberListState(playlist.id)
    val findReveal = rememberFindBarReveal(listState, query)
    // The shuffle menu starts from the web player's mode; an unknown mode shows Off.
    val shuffleMode = remember {
        mutableStateOf(SpotifyWebPlayer.spotifyShuffleMode.takeUnless { it == SpotifyShuffleMode.UNKNOWN } ?: SpotifyShuffleMode.OFF)
    }
    KeepDownloadsFollowing(playlist, savedIds)

    // Select mode: the checked songs can be added to another playlist, queued or removed.
    val selection = rememberSongSelection(playlist.id)
    val scope = rememberCoroutineScope()
    val actions = remember { PlaylistActions(context, navController, scope, model, player) }
    actions.shows(playlist, rights, savedIds, skipUnavailable)
    val sheets = remember { PlaylistSheets() }
    menus.gone?.let { gone ->
        LaunchedEffect(gone) {
            menus.gone = null
            PlaylistEdit.openAdd(actions.target(gone))
        }
    }
    // The end of the page: songs that go with a playlist the listener may add to, playlists
    // like one of somebody else. It waits until every song of the playlist is listed.
    val endShown = query.value.isBlank() && !selection.on && rights.role != null && playlist.rows.whole
    val end = rememberPlaylistEnd(playlist.id, songs, rights.canAdd, actions::target, rememberEndNear(playlist.id, listState, endShown))
    ReadAddListsAhead(playlist, rights, actions)
    // A playlist deleted from its option sheet or its details page closes this page.
    LaunchedEffect(playlist.id) {
        PlaylistEdit.deletions.collect { if (it == playlist.id) navController.navigateUp() }
    }

    // The header's tool chips and their pinned copy under the bar share one scroll position.
    val toolScroll = rememberScrollState()
    val tools = playlistTools(playlist, rights, actions, sort, selection, onSort)
    val collapse = rememberPlaylistCollapse(
        listState,
        "playlist-header",
        if (playlist.weekly) CollapseStyle.SCROLL else CollapseStyle.PIN,
    )
    LaunchedEffect(playlist.details.name, list.songs.firstOrNull()?.id, list.songs.size) {
        if (list.songs.isNotEmpty()) {
            NativePrefetch.offer(list.songs.take(10), context, false)
        }
    }
    PrefetchPlaylistRows(listState, list.songs, headerRows = 2)
    PreloadTrackRowArtwork(listState, list.songs, headerRows = 2)

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().nestedScroll(findReveal.connection),
            state = listState,
            contentPadding = pagePadding(bottom = bottomChromeInset()),
        ) {
            PlaybackPlaylistUi.enter(query, palette.value)
            playlistFindBarItem(reveal = findReveal, queryState = query, paletteState = palette)
            item(key = "playlist-header") {
                CompositionLocalProvider(LocalQueueAllSongs provides { songs }) {
                    PlaylistHeroHeader(
                        playlist = playlist,
                        rights = rights,
                        actions = actions,
                        palette = palette.value,
                        others = othersWhoAdded(adders, playlist.details.artists),
                        downloaded = downloaded,
                        playing = playing,
                        shuffleMode = shuffleMode,
                        ordered = sort.field == PlaylistSortField.CUSTOM,
                        tools = tools,
                        toolScroll = toolScroll,
                        collapse = collapse,
                        onPeople = { sheets.people = true },
                    )
                }
            }
            if (list.songs.isEmpty() && query.value.isNotBlank()) noMatches(query.value, key = "no-playlist-results")
            items(count = list.songs.size, key = { index -> list.keys[index] }) { index ->
                PlaylistSongRow(index, list, playlist, marks, selection, model, actions, menus)
            }
            if (endShown) {
                playlistEnd(
                    end,
                    isCurrent = { PlaybackTransitionGuard.isCurrent(it, model.currentSongId.value) },
                    playing = { model.currentSongPlayingState.value },
                    onPlay = actions::playRecommended,
                    onQueue = actions::queue,
                    onMenu = { menus.recommended = it },
                    onOpen = { actions.openPlaylist(it.id, it.name) },
                )
            }
        }
        // The tool chips stay under the bar once they reach it; the bar's docked play control
        // is drawn over their strip, as in the official app.
        PinnedToolChips(collapse, tools, toolScroll)
        PlaylistTopBar(collapse, playlist.title, palette, playing, onBack = actions::back, onPlay = actions::play, onMore = { sheets.options = true })
        ListFastScroller(
            listState = listState,
            rows = list.songs.size,
            leadItems = 2,
            top = PLAYLIST_BAR_CLEARANCE,
            bottom = bottomChromeInset(),
        )
        SelectionBar(playlist, rights, selection, actions, sheets, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomChromeInset()))
    }
    OpenPlaylistSheets(sheets, playlist, rights, actions, adders, downloaded, onSort, onAdded = selection::end)
}

/**
 * Palette colours start from the theme tokens, or from the cover's colours when they are
 * known, and are replaced when the cover has been analysed. The state object itself is
 * handed to the bar and the playlist UI helpers, which read its value.
 * The colours belong to the page: when the picture changes (after an edit) the previous
 * colours stay until the new picture has been analysed, so the page does not flash.
 */
@Composable
private fun rememberPlaylistPalette(playlist: ShownPlaylist): State<CoverPaletteColors> {
    val context = LocalContext.current
    val cover = playlist.storedCover
    val palette = remember(playlist.id) { mutableStateOf(Palette.openingColors(cover)) }
    // The colours are read from the plain picture address, as before covers were drawn here.
    val shownCover = remember(cover) { SeenCovers.other(cover) }
    // The colours of a picture that was replaced meanwhile can arrive after those of the new one.
    val latestCover by rememberUpdatedState(cover)
    LaunchedEffect(cover) {
        if (cover.isNotBlank()) {
            Palette().extractCoverPalette(context, cover, shownCover) { colors ->
                if (latestCover == cover) palette.value = colors
            }
        }
    }
    return palette
}

/** What the rows say of a song beside its name: whether it is downloaded, whether it cannot be played now, and who added it. */
private class SongMarks(val savedIds: Set<Int>?, val offlineUnavailable: State<Set<Int>>, val adders: Map<String, AddedBy>)

/** Hands the songs of the playlist to its downloads as they arrive. */
@Composable
private fun KeepDownloadsFollowing(playlist: ShownPlaylist, savedIds: Set<Int>?) {
    val context = LocalContext.current
    val songs = playlist.songs
    val everyRow = playlist.rows.everyRow
    // A sheet that was opened while the first rows were there gets the others as they come.
    LaunchedEffect(playlist.id, songs, everyRow) {
        DownloadPanel.follow(KeptDownloads.PLAYLIST, playlist.id, songs, everyRow)
    }
    // A playlist kept downloaded fetches its new songs when it is opened.
    LaunchedEffect(playlist.id, songs, savedIds, everyRow) {
        if (everyRow) KeptDownloadSync.onListShown(context, KeptDownloads.PLAYLIST, playlist.id, songs, savedIds)
    }
}

/**
 * The first lists of the Add to this playlist page are read a moment after the page has
 * settled, so the page lists them as soon as it opens.
 */
@Composable
private fun ReadAddListsAhead(playlist: ShownPlaylist, rights: PlaylistRights, actions: PlaylistActions) {
    val context = LocalContext.current
    val offered = rights.canAdd && !playlist.weekly
    LaunchedEffect(playlist.id, offered, playlist.songs.size) {
        if (!offered || playlist.songs.isEmpty()) return@LaunchedEffect
        delay(2_000L)
        PlaylistEdit.readAddListsAhead(context, actions.target())
    }
}

/** How many people beside the owner added songs. */
private fun othersWhoAdded(adders: Map<String, AddedBy>, ownerName: String): Int =
    adders.values
        .filterNot { it.name.equals(ownerName, ignoreCase = true) }
        .map { it.userUri.ifBlank { it.name } }
        .distinct()
        .count { it.isNotBlank() }

@Composable
private fun LazyItemScope.PlaylistSongRow(
    index: Int,
    list: FilteredRows,
    playlist: ShownPlaylist,
    marks: SongMarks,
    selection: SongSelection,
    model: PlaylistViewModel,
    actions: PlaylistActions,
    menus: PlaylistSongMenus,
) {
    val song = list.songs[index]
    Box(trackRowMotion(list.glide).then(selection.card(list.songs, index))) {
        TrackListRow(
            index = index,
            song = song,
            isCurrent = PlaybackTransitionGuard.isCurrent(song, model.currentSongId.value),
            playing = model.currentSongPlayingState.value,
            showSavedIn = true,
            isDownloaded = marks.savedIds?.contains(song.id) == true,
            offlineUnavailable = song.id in marks.offlineUnavailable.value,
            addedBy = marks.adders[PlaylistEdit.listedId(song)],
            addedHere = song.additionKey in playlist.rows.addedKeys,
            onPlay = { actions.playRow(list.songs, index) },
            onQueue = { actions.queue(song) },
            onMenu = { menus.song = song },
            selected = selection.mark(song),
            selectReveal = selection::reveal,
            onSelect = { selection.toggle(song) },
        )
    }
}

/** What can be done with the checked songs. */
@Composable
private fun SelectionBar(
    playlist: ShownPlaylist,
    rights: PlaylistRights,
    selection: SongSelection,
    actions: PlaylistActions,
    sheets: PlaylistSheets,
    modifier: Modifier,
) {
    val songs = playlist.songs
    val addedKeys = playlist.rows.addedKeys
    PlaylistSelectionBar(
        visible = selection.hasSongs,
        canRemove = rights.canEdit || rights.canAdd || addedKeys.isNotEmpty() && selection.chosen(songs).all { it.additionKey in addedKeys },
        onClose = { selection.end() },
        onAddToPlaylist = { sheets.add(selection.chosen(songs), all = false) },
        onAddToQueue = {
            actions.queueAll(selection.chosen(songs))
            selection.end()
        },
        onRemove = {
            val chosen = selection.chosen(songs)
            selection.end()
            actions.remove(chosen)
        },
        modifier = modifier,
    )
}

/**
 * The people of a playlist for the People sheet: the owner first, then everyone else who added
 * songs, each with the number of songs they added. Without adder records the owner holds every
 * song.
 */
internal fun playlistPeople(
    adders: List<AddedBy>,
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

/**
 * The launcher picture at the size the round mark shows it at. The picture itself is up to 432 pixels
 * wide, so it is read and made smaller once, and every page that shows the mark uses the result.
 */
private object LogoPicture {
    private var kept: ImageBitmap? = null

    fun of(resources: Resources, pixels: Int): ImageBitmap = kept?.takeIf { it.width == pixels }
        ?: ImageBitmap.imageResource(resources, R.mipmap.ic_launcher_foreground).asAndroidBitmap()
            .scale(pixels, pixels).asImageBitmap().also { kept = it }
}

/** How much larger than the round mark its picture is, which leaves the picture's empty edge outside. */
private const val LOGO_ZOOM = 1.12f

/**
 * The circular Spotishit mark. [contentDescription] is read by accessibility services.
 */
@Composable
internal fun SpotuiCircularLogo(
    size: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String = "Spotishit",
) {
    val resources = LocalContext.current.resources
    val pixels = with(LocalDensity.current) { (size * LOGO_ZOOM).roundToPx() }
    Box(
        modifier = modifier.size(size).clip(CircleShape).themedBackground(Color.Black),
        contentAlignment = Alignment.TopStart,
    ) {
        Image(
            bitmap = remember(pixels) { LogoPicture.of(resources, pixels) },
            contentDescription = contentDescription,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = LOGO_ZOOM
                    scaleY = LOGO_ZOOM
                },
            contentScale = ContentScale.Crop,
        )
    }
}

/** Whether the owner name is Spotify, whose playlists nobody can be invited to. */
fun isServicePlaylist(owner: String): Boolean =
    owner.trim().equals("Spotify", ignoreCase = true)

/** The beginnings of the ids of playlists that Spotify makes for each listener. */
private val PERSONAL_PLAYLIST_ID = Regex("^37i9dQZ(F1[EF]|EVX(?!b[A-Z]))")

/**
 * Whether Spotify makes the playlist with [id] for each listener: daily mixes, stations, Release
 * Radar, Discover Weekly and the songs of a year. The header shows such a playlist as "Made for
 * you". Spotify's other playlists, which are those of its editors and its charts, are the same for
 * everyone; the beginning of the id tells the two kinds apart.
 */
fun isPersonalPlaylist(id: String): Boolean = PERSONAL_PLAYLIST_ID.containsMatchIn(id)

/** Extracts a 22-character Spotify playlist id from a playlist URL or URI. */
fun spotifyPlaylistIdFromLink(url: String): String? {
    val match = Regex(
        "(?i)(?:spotify:playlist:|open\\.spotify\\.com/playlist/)([a-z0-9]{22})",
    ).find(url.trim()) ?: return null
    return match.groupValues.getOrNull(1)
}
