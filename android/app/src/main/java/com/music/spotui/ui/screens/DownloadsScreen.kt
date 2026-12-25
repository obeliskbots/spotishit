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

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PhoneList
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.downloads.DownloadActivity
import com.music.spotui.downloads.DownloadDeletion
import com.music.spotui.downloads.DownloadStorage
import com.music.spotui.downloads.SongOnItsWay
import com.music.spotui.downloads.formatBytes
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.podcast.EpisodeDownloads
import com.music.spotui.queue.QueueTools
import com.music.spotui.stream.DownloadFolder
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.MenuOptionRows
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.StorageBar
import com.music.spotui.ui.components.StorageColors
import com.music.spotui.ui.components.StoragePart
import com.music.spotui.ui.components.rememberPermissionQuestion
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import com.music.spotui.update.NetworkNoticeStore
import com.music.spotui.update.NetworkSavedSongs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The key the Downloaded page's sort choice is stored under. */
private const val DOWNLOADS_SORT_ID = "downloaded"

/** The downloaded songs, as the list that music plays from. */
internal val DownloadedList = PhoneList("Downloaded", Routes.Downloads.route)

/**
 * The Downloaded page, laid out like a playlist: the green header with the song count and size,
 * shuffle and play, and the Sort, Extension and Select chips, which stay under the top bar as the
 * list scrolls; pulling down at the top opens the find field. Songs being saved show above the
 * list with their progress, and each row names the extension that saved the file and its quality.
 * The ⋮ control holds the duplicate finder and Delete all downloads; Select mode removes the
 * chosen downloads, adds them to a playlist or queues them.
 */
@Composable
fun DownloadsScreen(navController: NavController) {
    val player: PlayerViewModel = hiltViewModel()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val now = remember { DownloadsNow() }
    val downloads = rememberDownloadedSongs(now.reload)
    val entries = downloads.entries
    LaunchedEffect(Unit) {
        DownloadRecognition.ensureStarted(context)
        now.follow()
    }

    val query = rememberSaveable { mutableStateOf("") }
    val order = remember { mutableStateOf(LocalSortStore.load(context, DOWNLOADS_SORT_ID)) }
    val filter = rememberSaveable { mutableStateOf<String?>(null) }
    val shown = remember(entries, filter.value, query.value, order.value) {
        sortLocalEntries(filterLocalEntries(byExtension(entries, filter.value), query.value), order.value)
    }
    // A filter whose songs were all removed falls back to every download.
    LaunchedEffect(entries, filter.value) {
        if (filter.value != null && entries.isNotEmpty() && byExtension(entries, filter.value).isEmpty()) filter.value = null
    }
    val shownSongs = remember(shown) { shown.map { it.song } }
    // Select mode, as on playlists: rows show check boxes, and the checked songs can be added to
    // a playlist, queued or removed from the phone.
    val selection = rememberRowSelection("downloaded", LocalEntry::key)

    val finder = rememberDuplicateFinder(onRemoved = now::readAgain)
    val sheets = remember { DownloadsSheets() }
    val countText = countOf(downloads)
    OpenDownloadsSheets(sheets, downloads, order, filter, finder, now, selection, countText, navController)
    val storage by produceState<DownloadStorage?>(null, downloads.library) {
        value = withContext(Dispatchers.IO) { downloads.library?.let { DownloadStorage.read(context, it.sizes) } }
    }

    val shuffleMode = remember {
        mutableStateOf(SpotifyWebPlayer.spotifyShuffleMode.takeUnless { it == SpotifyShuffleMode.UNKNOWN } ?: SpotifyShuffleMode.OFF)
    }
    val toolScroll = rememberScrollState()
    val tools = downloadsTools(entries, order.value, filter.value, selection, sheets)
    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val findReveal = rememberFindBarReveal(listState, query)
    val palette = remember { mutableStateOf(DownloadedLook.palette) }
    val collapse = rememberPlaylistCollapse(listState, "downloads-header")
    val bottomInset = bottomChromeInset()
    // The songs being saved are read here only by their number, which decides where the rows begin.
    val leadItems by remember { derivedStateOf { 2 + if (now.running.isEmpty()) 0 else now.running.size + 1 } }
    PreloadTrackRowArtwork(listState, shownSongs, headerRows = leadItems)
    val playing = remember(shownSongs) {
        derivedStateOf { player.currentSongId.value.let { id -> shownSongs.any { it.id == id } } && player.currentSongPlayingState.value }
    }
    val play: () -> Unit = { playOrToggleCollection(player, shownSongs, DownloadedList, context) }
    // Whether the songs of the cache are being looked through, to play them.
    val checking = remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(pageBackground())) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().nestedScroll(findReveal.connection),
            contentPadding = pagePadding(bottom = bottomInset),
        ) {
            playlistFindBarItem(reveal = findReveal, queryState = query, paletteState = palette, topColor = DownloadedLook.top)
            item(key = "downloads-header") {
                CollectionHeader(
                    collapse = collapse,
                    title = Lang.t("Downloaded"),
                    countText = countText,
                    look = DownloadedLook,
                    tools = tools,
                    toolScroll = toolScroll,
                    details = storage?.let { { StorageOfDownloads(it) } },
                ) {
                    if (shown.isNotEmpty()) ControlsOfDownloads(shownSongs, playing, shuffleMode, play, collapse) else Spacer(Modifier.height(48.dp))
                }
            }
            songsOnTheirWay(now.running, onMenu = { sheets.menuSong = it })
            if (shown.isEmpty() && query.value.isNotBlank()) noMatches(query.value)
            items(count = shown.size, key = { "song:" + shown[it].key }) { index ->
                DownloadRow(shown, index, selection, player, onPlay = { playCollectionFrom(player, shownSongs, index, DownloadedList, context) }) {
                    sheets.menuSong = shown[index].song
                }
            }
            if (downloads.library != null && entries.isEmpty() && now.running.isEmpty()) {
                item(key = "empty") {
                    NoDownloads(checking.value) {
                        checking.value = true
                        scope.launch {
                            try {
                                NetworkSavedSongs.playSavedSongs(context, player)
                            } finally {
                                checking.value = false
                            }
                        }
                    }
                }
            }
        }
        PinnedToolChips(collapse, tools, toolScroll)
        TopBar(
            collapse,
            playing,
            onBack = { if (selection.on) selection.end() else navController.navigateUp() },
            onPlay = if (shown.isEmpty()) null else play,
            onMore = { sheets.managing = true },
        )
        ListFastScroller(
            listState = listState,
            rows = shown.size,
            leadItems = leadItems,
            top = PLAYLIST_BAR_CLEARANCE,
            bottom = bottomInset,
        )
        SelectionBar(shown, selection, sheets, player, Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset))
    }
}

/** How many songs are saved and how much space they take. */
private fun countOf(downloads: DownloadedSongs): String {
    val entries = downloads.entries
    val library = downloads.library
    return when {
        library == null -> Lang.t("Reading your downloads…")
        entries.isEmpty() -> Lang.t("No downloads yet")
        else -> buildString {
            val lossless = entries.count { it.quality >= TRUE_LOSSLESS }
            append(songCount(entries.size))
            append(" · ").append(formatBytes(library.bytes))
            if (lossless > 0) append(" · ").append(Lang.format("{} lossless", lossless))
        }
    }
}

private fun downloadsTools(
    entries: List<LocalEntry>,
    order: LocalSort,
    filter: String?,
    selection: RowSelection<LocalEntry>,
    sheets: DownloadsSheets,
): List<PlaylistTool> = buildList {
    add(PlaylistTool(order.label(), PlaylistGlyphs.Sort) { sheets.sorting = true })
    if (entries.any { it.extension != null }) {
        val label = when (filter) {
            null -> Lang.t("Filter")
            UNKNOWN_EXTENSION -> Lang.t("Saved earlier")
            else -> filter
        }
        add(PlaylistTool(label, MenuGlyphs.Filter, on = filter != null) { sheets.filtering = true })
    }
    if (entries.isNotEmpty()) {
        add(PlaylistTool(Lang.t("Select"), PlaylistGlyphs.Select, on = selection.on) { selection.switch() })
    }
}

/** Shuffle and play in the header. */
@Composable
private fun ControlsOfDownloads(
    songs: List<SongsModel>,
    playing: State<Boolean>,
    shuffleMode: MutableState<SpotifyShuffleMode>,
    onPlay: () -> Unit,
    collapse: PlaylistCollapse,
) = PlaylistControlRow(
    songs = songs,
    downloaded = true,
    playing = playing.value,
    shuffleMode = shuffleMode.value,
    onShuffleModeChange = { mode ->
        SpotifyWebPlayer.setSpotifyShuffleMode(mode)
        shuffleMode.value = mode
    },
    onDownload = {},
    onShare = {},
    onPlay = onPlay,
    collapse = collapse,
    showShare = false,
    showDownload = false,
)

/** The songs being saved now, above the saved ones. */
private fun LazyListScope.songsOnTheirWay(running: List<Pair<SongsModel, Int>>, onMenu: (SongsModel) -> Unit) {
    if (running.isEmpty()) return
    item(key = "downloading-header") { SectionTitle(Lang.t("Downloading")) }
    itemsIndexed(running, key = { i, item -> "dl:" + item.first.url + "#" + i }) { _, (song, pct) ->
        val menu: () -> Unit = { onMenu(song) }
        // An episode's menu calls its download off.
        SongOnItsWay(song, DownloadActivity, percent = pct, onClick = menu.takeIf { EpisodeDownloads.isEpisode(song.url) })
    }
}

private fun LazyListScope.noMatches(query: String) = item(key = "no-results") {
    Text(
        Lang.format("No downloads match ‘{}’", query),
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
        color = ZiroTextSecondary,
        fontSize = 14.sp,
    )
}

@Composable
private fun DownloadRow(
    shown: List<LocalEntry>,
    index: Int,
    selection: RowSelection<LocalEntry>,
    player: PlayerViewModel,
    onPlay: () -> Unit,
    onMenu: () -> Unit,
) {
    val entry = shown[index]
    Box(selection.card(shown, index)) {
        TrackListRow(
            index = index,
            song = entry.song,
            isCurrent = entry.song.id == player.currentSongId.value,
            playing = player.currentSongPlayingState.value,
            onPlay = onPlay,
            onQueue = { player.addToQueue(entry.song) },
            onMenu = onMenu,
            isDownloaded = true,
            selected = selection.mark(entry),
            selectReveal = selection::reveal,
            onSelect = { selection.toggle(entry) },
            detail = entry.detail,
            prefetch = false,
        )
    }
}

/** What stands on the page without a download: where to start, and the songs that the cache can play. */
@Composable
private fun NoDownloads(checking: Boolean, onPlaySaved: () -> Unit) {
    val connection by NetworkNoticeStore.state.collectAsState()
    EmptyCollection(
        title = Lang.t("No downloads yet"),
        text = Lang.t("Open a playlist or an album and tap the download button. Saved songs play without a connection."),
        action = if (connection.hasSavedSongs) {
            Lang.t(if (checking) "Checking…" else "Play songs saved for offline")
        } else {
            null
        },
    ) {
        if (!checking) onPlaySaved()
    }
}

/** The page's top bar, which reads whether a download plays by itself. */
@Composable
private fun TopBar(collapse: PlaylistCollapse, playing: State<Boolean>, onBack: () -> Unit, onPlay: (() -> Unit)?, onMore: () -> Unit) = PlaylistTopBar(
    collapse = collapse,
    title = Lang.t("Downloaded"),
    palette = DownloadedLook.palette,
    playing = playing.value,
    onBack = onBack,
    onPlay = onPlay,
    onMore = onMore,
    barGradient = DownloadedLook.bar,
)

/** What can be done with the checked songs. */
@Composable
private fun SelectionBar(
    shown: List<LocalEntry>,
    selection: RowSelection<LocalEntry>,
    sheets: DownloadsSheets,
    player: PlayerViewModel,
    modifier: Modifier,
) {
    val context = LocalContext.current
    PlaylistSelectionBar(
        visible = selection.hasSongs,
        canRemove = !sheets.removing,
        onClose = { selection.end() },
        onAddToPlaylist = { sheets.adding = selection.chosen(shown).map { it.song }.filter { it.spotifyTrackId.isNotBlank() } },
        onAddToQueue = {
            QueueTools.announce(QueueTools.addToQueue(context, player, selection.chosen(shown).map { it.song }), next = false)
            selection.end()
        },
        onRemove = { sheets.confirming = selection.chosen(shown) },
        modifier = modifier,
    )
}

/** Which sheets and questions of the Downloaded page are open. */
private class DownloadsSheets {
    var menuSong by mutableStateOf<SongsModel?>(null)
    var sorting by mutableStateOf(false)
    var filtering by mutableStateOf(false)
    var managing by mutableStateOf(false)

    /** Removing downloads deletes files, so it is confirmed first: the chosen songs, or all of them. */
    var confirming by mutableStateOf<List<LocalEntry>?>(null)

    /** The songs offered to the Add to playlist sheet. */
    var adding by mutableStateOf<List<SongsModel>?>(null)

    /** Whether files are being deleted. */
    var removing by mutableStateOf(false)
}

@Composable
private fun OpenDownloadsSheets(
    sheets: DownloadsSheets,
    downloads: DownloadedSongs,
    order: MutableState<LocalSort>,
    filter: MutableState<String?>,
    finder: DuplicateFinder,
    now: DownloadsNow,
    selection: RowSelection<LocalEntry>,
    countText: String,
    navController: NavController,
) {
    val context = LocalContext.current
    val entries = downloads.entries
    val audioQuestion = rememberPermissionQuestion(LocalLibraryStore.audioPermission()) { granted ->
        if (granted) finder.scan()
        else AppNotice.show(Lang.t("Allow access to audio files"), AppNoticeKind.INFO)
    }
    finder.groups?.let { groups -> DuplicateDialog(groups, onDismiss = finder::close, onRemove = { finder.remove(groups) }) }
    sheets.menuSong?.let { song ->
        SongOptionsSheet(
            song = song,
            navController = navController,
            context = context,
            onDismiss = {
                sheets.menuSong = null
                now.readAgain()
            },
        )
    }
    if (sheets.sorting) {
        LocalSortSheet(LocalSortField.entries, order.value, onSelect = {
            // Turning the order around keeps the sheet open, so it can be turned back.
            sheets.sorting = it.field == order.value.field
            order.value = it
            LocalSortStore.save(context, DOWNLOADS_SORT_ID, it)
        }, onDismiss = { sheets.sorting = false })
    }
    if (sheets.filtering) {
        ExtensionFilterSheet(entries, filter.value, "Saved earlier", onSelect = {
            filter.value = it
            selection.end()
            sheets.filtering = false
        }, onDismiss = { sheets.filtering = false })
    }
    sheets.confirming?.let { chosen ->
        RemoveQuestion(chosen.size, all = chosen.size == entries.size, onDismiss = { sheets.confirming = null }) {
            sheets.confirming = null
            val targets = downloads.targets(chosen)
            if (sheets.removing || targets.isEmpty()) return@RemoveQuestion
            sheets.removing = true
            DownloadDeletion.remove(context, { targets.filterNot { it.path.startsWith("content://") && !DownloadFolder.isDocument(it.path) } }) {
                sheets.removing = false
                now.readAgain()
                selection.end()
            }
        }
    }
    sheets.adding?.let { chosen ->
        AddToPlaylistSheet(songs = chosen, fromId = null, fromRows = emptyList(), onDismiss = {
            sheets.adding = null
            selection.end()
        })
    }
    if (sheets.managing) {
        OptionsMenuSheet(
            onDismiss = { sheets.managing = false },
            header = {
                MenuSheetHeader(cover = "", title = Lang.t("Downloaded"), subtitle = countText, artwork = {
                    Box(Modifier.fillMaxSize().background(DownloadedLook.top), contentAlignment = Alignment.Center) {
                        Icon(MenuGlyphs.Download, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                })
            },
        ) {
            MenuOptionRows(
                buildList {
                    add(MenuOption(MenuGlyphs.Copies, Lang.t("Find duplicate downloads"), enabled = !finder.scanning) {
                        if (LocalLibraryStore.hasAudioPermission(context)) finder.scan()
                        else audioQuestion.ask()
                    })
                    if (entries.isNotEmpty()) {
                        add(MenuOption(MenuGlyphs.Trash, Lang.t("Delete all downloads"), enabled = !sheets.removing) { sheets.confirming = entries })
                    }
                },
                onDismiss = { sheets.managing = false },
            )
        }
    }
}

/** Asks before the files of [count] songs are deleted. */
@Composable
private fun RemoveQuestion(count: Int, all: Boolean, onDismiss: () -> Unit, onRemove: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurfaceRaised,
        title = {
            Text(
                when {
                    all -> Lang.t("Delete all downloads?")
                    count == 1 -> Lang.t("Remove 1 download?")
                    else -> Lang.format("Remove {} downloads?", count)
                },
                color = ZiroTextPrimary,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Text(
                Lang.t("The files are deleted from this phone. Your playlists and Liked Songs stay as they are."),
                color = ZiroTextSecondary,
            )
        },
        confirmButton = {
            TextButton(onClick = onRemove) { Text(Lang.t(if (all) "Delete" else "Remove"), color = ZiroRed, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(Lang.t("Cancel"), color = ZiroTextPrimary) }
        },
    )
}

/** A small heading inside the list, such as "Downloading". */
@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
        color = ZiroTextPrimary,
        fontSize = 16.sp,
        fontWeight = FontWeight.Bold,
    )
}

/** The storage of the downloads: what they, the songs in the cache and everything else take of it. */
@Composable
private fun StorageOfDownloads(storage: DownloadStorage) = StorageBar(
    listOf(
        StoragePart("Other apps", storage.others, formatBytes(storage.others), StorageColors.Others),
        StoragePart("Downloads", storage.downloads, formatBytes(storage.downloads), ZiroRed),
        StoragePart("Cache", storage.cache, formatBytes(storage.cache), StorageColors.Second),
    ),
    total = storage.total,
    free = formatBytes(storage.free),
)

/** Shown when a list kept on the phone is empty: a title, where to start, and an optional action. */
@Composable
internal fun EmptyCollection(title: String, text: String, action: String? = null, onAction: () -> Unit = {}) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(text, modifier = Modifier.padding(top = 6.dp), color = ZiroTextSecondary, fontSize = 14.sp, textAlign = TextAlign.Center)
        if (action != null) {
            Box(
                Modifier
                    .padding(top = 18.dp)
                    .clip(RoundedCornerShape(50))
                    .background(ZiroTextPrimary)
                    .clickable(onClick = onAction)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text(action, color = pageBackground(), fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
