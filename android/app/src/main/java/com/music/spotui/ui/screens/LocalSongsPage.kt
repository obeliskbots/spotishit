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

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.downloads.DownloadActivity
import com.music.spotui.downloads.DownloadBoard
import com.music.spotui.downloads.DownloadColors
import com.music.spotui.downloads.SongOnItsWay
import com.music.spotui.queue.QueueTools
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.pagePadding

/** What sets one list of songs of [LocalSongsPage] apart from another; [id] also names its saved order. */
internal class LocalSongsKind(
    val id: String,
    val title: String,
    val route: String,
    val look: CollectionLook,
    val sortFields: List<LocalSortField>,
    /** What is said when nothing matches the search, with a place for its text. */
    val noMatch: String,
    val emptyTitle: String,
    val emptyText: String,
)

private const val HEADER = "local-header"

/**
 * A list of songs that the app keeps itself, laid out like a playlist: the header with [countText],
 * the Sort, Extension and Select chips and one row per song, which names the source of the copy.
 * The list counts as empty only once it is [loaded]. With [onRemove] the chosen songs can be
 * removed as well. [details] stand in the header, and the songs [coming] to the list, which [board]
 * knows more about, above the others.
 */
@Composable
internal fun LocalSongsPage(
    navController: NavController,
    kind: LocalSongsKind,
    entries: List<LocalEntry>,
    loaded: Boolean,
    countText: String,
    onRemove: ((List<LocalEntry>) -> Unit)? = null,
    details: (@Composable () -> Unit)? = null,
    coming: List<SongsModel> = emptyList(),
    board: DownloadBoard = DownloadActivity,
) {
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val context = LocalContext.current
    val title = Lang.t(kind.title)
    val list = PhoneList(kind.title, kind.route)

    val queryState = rememberSaveable { mutableStateOf("") }
    var sort by remember { mutableStateOf(LocalSortStore.load(context, kind.id)) }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val query = queryState.value
    val shown = remember(entries, filter, query, sort) {
        sortLocalEntries(filterLocalEntries(byExtension(entries, filter), query), sort)
    }
    val shownSongs = remember(shown) { shown.map { it.song } }

    var selecting by remember { mutableStateOf(false) }
    val checked = remember { mutableStateMapOf<String, Boolean>() }
    val selectAnim = remember { Animatable(0f) }
    LaunchedEffect(selecting) {
        selectAnim.animateTo(if (selecting) 1f else 0f, tween(if (selecting) 180 else 140, easing = PageEase))
    }
    val selectionShown by remember { derivedStateOf { selecting || selectAnim.value > 0f } }
    fun endSelection() {
        selecting = false
        checked.clear()
    }
    BackHandler(enabled = selecting) { endSelection() }
    val checkedSongs: () -> List<SongsModel> = { shown.filter { checked[it.key] == true }.map { it.song } }

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        SongOptionsSheet(song = sel, navController = navController, context = context, onDismiss = { menuSong = null })
    }
    var sortOpen by remember { mutableStateOf(false) }
    if (sortOpen) {
        LocalSortSheet(kind.sortFields, sort, onSelect = {
            // Turning the order around keeps the sheet open, so it can be turned back.
            sortOpen = it.field == sort.field
            sort = it
            LocalSortStore.save(context, kind.id, it)
        }, onDismiss = { sortOpen = false })
    }
    var filterOpen by remember { mutableStateOf(false) }
    if (filterOpen) {
        ExtensionFilterSheet(entries, filter, Lang.t("Unknown"), onSelect = {
            filter = it
            endSelection()
            filterOpen = false
        }, onDismiss = { filterOpen = false })
    }
    var choosingFor by remember { mutableStateOf<List<SongsModel>?>(null) }
    choosingFor?.let { chosen ->
        AddToPlaylistSheet(songs = chosen, fromId = null, fromRows = emptyList(), onDismiss = {
            choosingFor = null
            endSelection()
        })
    }

    val shuffleState = remember {
        mutableStateOf(SpotifyWebPlayer.spotifyShuffleMode.takeUnless { it == SpotifyShuffleMode.UNKNOWN } ?: SpotifyShuffleMode.OFF)
    }
    val toolScroll = rememberScrollState()
    val tools = buildList {
        add(PlaylistTool(sort.label(), PlaylistGlyphs.Sort) { sortOpen = true })
        if (extensionCounts(entries).size > 1 || filter != null) {
            val label = when (filter) {
                null -> Lang.t("Filter")
                UNKNOWN_EXTENSION -> Lang.t("Unknown")
                else -> filter.orEmpty()
            }
            add(PlaylistTool(label, MenuGlyphs.Filter, on = filter != null) { filterOpen = true })
        }
        if (entries.isNotEmpty()) {
            add(PlaylistTool(Lang.t("Select"), PlaylistGlyphs.Select, on = selecting) { if (selecting) endSelection() else selecting = true })
        }
    }
    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val findReveal = rememberFindBarReveal(listState, queryState)
    val paletteState = remember { mutableStateOf(kind.look.palette) }
    val collapse = rememberPlaylistCollapse(listState, HEADER)
    val bottomInset = bottomChromeInset()
    val leadItems = 2 + coming.size
    PreloadTrackRowArtwork(listState, shownSongs, headerRows = leadItems)
    val currentId = playerViewModel.currentSongId.value
    val playing = shownSongs.any { it.id == currentId } && playerViewModel.currentSongPlayingState.value
    val play: () -> Unit = { playOrToggleCollection(playerViewModel, shownSongs, list, context) }

    Box(Modifier.fillMaxSize().background(pageBackground())) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().nestedScroll(findReveal.connection),
            contentPadding = pagePadding(bottom = bottomInset),
        ) {
            playlistFindBarItem(reveal = findReveal, queryState = queryState, paletteState = paletteState, topColor = kind.look.top)
            item(key = HEADER) {
                CollectionHeader(
                    collapse = collapse,
                    title = title,
                    countText = countText,
                    look = kind.look,
                    tools = tools,
                    toolScroll = toolScroll,
                    details = details,
                ) {
                    if (shown.isNotEmpty()) {
                        PlaylistControlRow(
                            songs = shownSongs,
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
                    } else {
                        Spacer(Modifier.height(48.dp))
                    }
                }
            }
            items(coming, key = { "coming:" + it.url }) { song -> SongOnItsWay(song, board, Modifier.animateItem()) }
            if (shown.isEmpty() && query.isNotBlank()) {
                item(key = "no-results") {
                    Text(
                        Lang.format(kind.noMatch, query),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
                        color = ZiroTextSecondary,
                        fontSize = 14.sp,
                    )
                }
            }
            items(count = shown.size, key = { kind.id + ":" + shown[it].key }) { index ->
                val entry = shown[index]
                val rowChecked = if (selectionShown) checked[entry.key] == true else null
                val cardModifier = if (rowChecked == true) {
                    val above = index > 0 && checked[shown[index - 1].key] == true
                    val below = index < shown.lastIndex && checked[shown[index + 1].key] == true
                    Modifier.checkedCard(above, below)
                } else {
                    Modifier
                }
                Box(cardModifier) {
                    TrackListRow(
                        index = index,
                        song = entry.song,
                        isCurrent = entry.song.id == currentId,
                        playing = playerViewModel.currentSongPlayingState.value,
                        onPlay = { playCollectionFrom(playerViewModel, shownSongs, index, list, context) },
                        onQueue = { playerViewModel.addToQueue(entry.song) },
                        onMenu = { menuSong = entry.song },
                        isDownloaded = false,
                        selected = rowChecked,
                        selectReveal = { selectAnim.value },
                        onSelect = { if (checked[entry.key] == true) checked.remove(entry.key) else checked[entry.key] = true },
                        detail = entry.detail,
                        prefetch = false,
                    )
                }
            }
            if (loaded && shown.isEmpty() && query.isBlank()) {
                item(key = "empty") {
                    EmptyCollection(
                        title = Lang.t(kind.emptyTitle),
                        text = Lang.t(kind.emptyText),
                    )
                }
            }
        }
        PinnedToolChips(collapse, tools, toolScroll)
        PlaylistTopBar(
            collapse = collapse,
            title = title,
            palette = kind.look.palette,
            playing = playing,
            onBack = { if (selecting) endSelection() else navController.popBackStack() },
            onPlay = if (shown.isEmpty()) null else play,
            barGradient = kind.look.bar,
        )
        ListFastScroller(
            listState = listState,
            rows = shown.size,
            leadItems = leadItems,
            top = PLAYLIST_BAR_CLEARANCE,
            bottom = bottomInset,
        )
        PlaylistSelectionBar(
            visible = selecting && checked.isNotEmpty(),
            canRemove = onRemove != null,
            onClose = { endSelection() },
            onAddToPlaylist = { choosingFor = checkedSongs().filter { it.spotifyTrackId.isNotBlank() } },
            onAddToQueue = {
                QueueTools.announce(QueueTools.addToQueue(context, playerViewModel, checkedSongs()), next = false)
                endSelection()
            },
            onRemove = {
                onRemove?.invoke(shown.filter { checked[it.key] == true })
                endSelection()
            },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset),
        )
    }
}

/** The line under a song: a mark when the copy is [lossless], its [source] and the [details] of the copy. */
internal fun copyLine(source: String, lossless: Boolean, details: List<String>, nameColor: Color): AnnotatedString =
    buildAnnotatedString {
        if (lossless) withStyle(SpanStyle(color = DownloadColors.Accent)) { append("● ") }
        withStyle(SpanStyle(color = nameColor, fontWeight = FontWeight.SemiBold)) { append(source) }
        for (detail in details) append(" · $detail")
    }
