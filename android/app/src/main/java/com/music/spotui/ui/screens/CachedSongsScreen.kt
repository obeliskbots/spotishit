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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.downloads.DownloadColors
import com.music.spotui.queue.QueueTools
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.update.NetworkSavedSongs

/**
 * The last list of cached songs the Cached page found, kept for the life of the process. The page
 * starts from it when it opens again, for example on returning from Now Playing, and looks again
 * in the background, so the list returns to its saved scroll position instead of the top.
 */
private object CachedMemory {
    @Volatile var found: List<NetworkSavedSongs.CachedSong>? = null
}

/** The key the Cached page's sort choice is stored under. */
private const val CACHED_SORT_ID = "cached"

/** The orders the Cached page offers: a cached copy has no file of its own to measure. */
private val CachedSortFields = LocalSortField.entries.filter { it != LocalSortField.SIZE }

/**
 * The Cached list in the Library, laid out like a playlist: songs the playback cache holds in full,
 * so they play without a connection. Each row names the extension whose copy is cached and its
 * quality; the Sort, Extension and Select chips work as on Downloaded. Songs come from
 * [NetworkSavedSongs.findCachedSongs], newest first where the order is known; downloads are on the
 * Downloaded page instead.
 */
@Composable
fun CachedSongsScreen(navController: NavController) {
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val context = LocalContext.current
    val found by produceState(CachedMemory.found) {
        value = runCatching { NetworkSavedSongs.findCachedSongs(context) }.getOrDefault(emptyList())
            .also { CachedMemory.found = it }
    }
    val nameColor = ZiroTextPrimary
    val entries = remember(found, nameColor) {
        val list = found.orEmpty()
        val keys = uniqueKeys(list.map { it.song.spotifyTrackId.ifBlank { "id:" + it.song.id } })
        list.mapIndexed { index, cached ->
            LocalEntry(
                song = cached.song,
                key = keys[index],
                extension = cached.source,
                quality = tierRank(cached.tier),
                sizeBytes = 0L,
                // The lookup lists the newest copies first, so a higher number is newer.
                addedAt = (list.size - index).toLong(),
                detail = cachedLine(cached, nameColor),
            )
        }
    }

    val queryState = rememberSaveable { mutableStateOf("") }
    var sort by remember { mutableStateOf(LocalSortStore.load(context, CACHED_SORT_ID)) }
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
        LocalSortSheet(CachedSortFields, sort, onSelect = {
            sort = it
            LocalSortStore.save(context, CACHED_SORT_ID, it)
            sortOpen = false
        }, onDismiss = { sortOpen = false })
    }
    var filterOpen by remember { mutableStateOf(false) }
    if (filterOpen) {
        ExtensionFilterSheet(entries, filter, "Unknown", onSelect = {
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
            add(PlaylistTool(filter ?: Lang.t("Filter"), MenuGlyphs.Filter, on = filter != null) { filterOpen = true })
        }
        if (entries.isNotEmpty()) {
            add(PlaylistTool(Lang.t("Select"), PlaylistGlyphs.Select, on = selecting) { if (selecting) endSelection() else selecting = true })
        }
    }
    val countText = when {
        found == null -> Lang.t("Looking for cached songs…")
        entries.isEmpty() -> Lang.t("Nothing cached yet")
        else -> songCount(entries.size) + " · " + Lang.t("plays offline")
    }

    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val findReveal = rememberFindBarReveal(listState, queryState)
    val paletteState = remember { mutableStateOf(CachedLook.palette) }
    val collapse = rememberPlaylistCollapse(listState, "cached-header")
    val bottomInset = bottomChromeInset()
    PreloadTrackRowArtwork(listState, shownSongs, headerRows = 2)
    val currentId = playerViewModel.currentSongId.value
    val playing = shownSongs.any { it.id == currentId } && playerViewModel.currentSongPlayingState.value
    val play: () -> Unit = { playOrToggleCollection(playerViewModel, shownSongs, Lang.t("Cached"), context) }

    Box(Modifier.fillMaxSize().background(pageBackground())) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().nestedScroll(findReveal.connection),
            contentPadding = PaddingValues(bottom = bottomInset),
        ) {
            playlistFindBarItem(reveal = findReveal, queryState = queryState, paletteState = paletteState, topColor = CachedLook.top)
            item(key = "cached-header") {
                CollectionHeader(
                    collapse = collapse,
                    title = Lang.t("Cached"),
                    countText = countText,
                    look = CachedLook,
                    tools = tools,
                    toolScroll = toolScroll,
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
            if (shown.isEmpty() && query.isNotBlank()) {
                item(key = "no-results") {
                    Text(
                        Lang.t("No cached songs match ‘{}’").replace("{}", query),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
                        color = ZiroTextSecondary,
                        fontSize = 14.sp,
                    )
                }
            }
            items(count = shown.size, key = { "cached:" + shown[it].key }) { index ->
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
                        onPlay = { playCollectionFrom(playerViewModel, shownSongs, index, Lang.t("Cached"), context) },
                        onQueue = { playerViewModel.addToQueue(entry.song) },
                        onRestart = {
                            val all = entries.map { it.song }
                            playCollectionFrom(playerViewModel, all, all.indexOfFirst { it.id == entry.song.id }.coerceAtLeast(0), Lang.t("Cached"), context)
                        },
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
            if (found != null && entries.isEmpty()) {
                item(key = "empty") {
                    EmptyCollection(
                        title = Lang.t("Nothing cached yet"),
                        text = Lang.t("Songs you play are kept here once they are cached in full."),
                    )
                }
            }
        }
        PinnedToolChips(collapse, tools, CachedLook.chip, toolScroll)
        PlaylistTopBar(
            collapse = collapse,
            title = Lang.t("Cached"),
            palette = CachedLook.palette,
            playing = playing,
            onBack = { if (selecting) endSelection() else navController.popBackStack() },
            onPlay = if (shown.isEmpty()) null else play,
            barGradient = CachedLook.bar,
        )
        ListFastScroller(
            listState = listState,
            rows = shown.size,
            leadItems = 2,
            top = PLAYLIST_BAR_CLEARANCE,
            bottom = bottomInset,
        )
        PlaylistSelectionBar(
            visible = selecting && checked.isNotEmpty(),
            color = CachedLook.chip,
            canRemove = false,
            onClose = { endSelection() },
            onAddToPlaylist = { choosingFor = checkedSongs().filter { it.spotifyTrackId.isNotBlank() } },
            onAddToQueue = {
                QueueTools.announce(QueueTools.addToQueue(context, playerViewModel, checkedSongs()), next = false)
                endSelection()
            },
            onRemove = {},
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset),
        )
    }
}

/** How good a cached copy is, from its quality tier: lossless first, then by bit rate. */
private fun tierRank(tier: String?): Int = when {
    tier == null -> 0
    tier == com.music.spotui.plugin.api.PluginContract.Quality.LOSSLESS -> 1_000_000
    else -> tier.toIntOrNull() ?: 0
}

/** The row's source line: the extension whose copy is cached and the copy's quality, for example "Monochrome · Lossless". */
private fun cachedLine(cached: NetworkSavedSongs.CachedSong, nameColor: androidx.compose.ui.graphics.Color): AnnotatedString =
    buildAnnotatedString {
        val lossless = cached.tier == com.music.spotui.plugin.api.PluginContract.Quality.LOSSLESS
        if (lossless) {
            pushStyle(SpanStyle(color = DownloadColors.Accent))
            append("● ")
            pop()
        }
        pushStyle(SpanStyle(color = nameColor, fontWeight = FontWeight.SemiBold))
        append(cached.source)
        pop()
        when {
            lossless -> append(" · " + Lang.t("Lossless"))
            cached.tier?.toIntOrNull() != null -> append(" · " + cached.tier + " kbps")
        }
    }
