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

import android.app.Activity
import android.app.RecoverableSecurityException
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedEntries
import com.music.spotui.data.preferences.getListeningHistory
import com.music.spotui.data.preferences.recognitionRevision
import com.music.spotui.di.ArtworkBackfill
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.downloads.DownloadColors
import com.music.spotui.downloads.DownloadDeletion
import com.music.spotui.downloads.DownloadSources
import com.music.spotui.downloads.DownloadText
import com.music.spotui.downloads.ThinBar
import com.music.spotui.downloads.formatBytes
import com.music.spotui.downloads.sourceLine
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.queue.QueueTools
import com.music.spotui.stream.DownloadRecognition
import com.music.spotui.stream.DownloadRecognitionRules
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.MenuOptionRows
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import com.music.spotui.update.NetworkNoticeStore
import com.music.spotui.update.NetworkSavedSongs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The saved songs with the size and last change time of each file, and their total size. */
private class SavedLibrary(
    val entries: List<Pair<SongsModel, String>>,
    val sizes: Map<String, Long>,
    val modified: Map<String, Long>,
) {
    val bytes: Long = sizes.values.sum()
}

/**
 * The last lists the Downloaded page read, kept for the life of the process. The page starts from
 * them when it opens again, for example on returning from Now Playing, and reads the files again
 * in the background. Starting with the songs already listed lets the list return to its saved
 * scroll position: a list that is first laid out with no songs moves its position to the top.
 */
private object DownloadedMemory {
    @Volatile var library: SavedLibrary? = null
    @Volatile var covers: Map<String, String> = emptyMap()
    @Volatile var sources: Map<String, DownloadSources.Source> = emptyMap()
    @Volatile var formats: Map<String, String> = emptyMap()
}

/** The key the Downloaded page's sort choice is stored under. */
private const val DOWNLOADS_SORT_ID = "downloaded"

/** The quality rank a true lossless file starts at; higher ranks mean more bits or a higher rate. */
private const val TRUE_LOSSLESS = 1_000_000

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
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Saved songs with each file's size and change time, read off the main thread and again when
    // the recognised files change, a download finishes or songs are removed. The previous list
    // stays on screen meanwhile.
    val recognitionRev = recognitionRevision().collectAsState().value
    var reload by remember { mutableIntStateOf(0) }
    val library by produceState(DownloadedMemory.library, recognitionRev, reload) {
        value = withContext(Dispatchers.IO) {
            val entries = getDownloadedEntries(context)
            val sizes = HashMap<String, Long>(entries.size * 2)
            val modified = HashMap<String, Long>(entries.size * 2)
            for ((_, path) in entries) {
                val file = File(path)
                if (file.isFile) {
                    sizes[path] = file.length()
                    modified[path] = file.lastModified()
                }
            }
            SavedLibrary(entries, sizes, modified)
        }.also { DownloadedMemory.library = it }
    }
    val downloads = library?.entries.orEmpty()
    val localCovers by produceState(DownloadedMemory.covers, downloads) {
        val entries = downloads
        value = withContext(Dispatchers.IO) {
            val history by lazy { getListeningHistory(context) }
            buildMap {
                for ((song, path) in entries) {
                    ensureActive()
                    if (song.coverUri.isBlank()) {
                        ArtworkBackfill.localDownloadCover(context, song, path) { history }?.let { put(path, it) }
                    }
                }
            }
        }.also { DownloadedMemory.covers = it }
    }
    // Which source saved each file, read again when a record or a file check arrives.
    val sourcesRevision = DownloadSources.revision.intValue
    val sources by produceState(DownloadedMemory.sources, sourcesRevision) {
        value = withContext(Dispatchers.IO) { DownloadSources.all(context) }.also { DownloadedMemory.sources = it }
    }
    // The format of each file without a source record. Telling AAC from ALAC reads the start of
    // the file, so it is done here off the main thread instead of while a row is composed.
    val formats by produceState(DownloadedMemory.formats, downloads, sources) {
        val entries = downloads
        val known = sources
        value = withContext(Dispatchers.IO) {
            buildMap {
                for ((song, path) in entries) {
                    ensureActive()
                    if (known[song.url] == null) DownloadSources.formatOfFile(path)?.let { put(path, it.first) }
                }
            }
        }.also { DownloadedMemory.formats = it }
    }
    var inProgress by remember { mutableStateOf(SongPlayer.downloadingSnapshot()) }
    LaunchedEffect(Unit) {
        DownloadRecognition.ensureStarted(context)
        while (true) {
            val snap = SongPlayer.downloadingSnapshot()
            // A download leaving the list means it finished, so the saved list is read again.
            if (snap.size != inProgress.size) reload++
            inProgress = snap
            // Progress moves every 400 ms while something downloads; otherwise a new download only
            // needs to appear, so the list is looked at less often.
            com.music.spotui.ui.components.visibleDelay(if (snap.isEmpty()) 1_500 else 400)
        }
    }

    // One entry per saved file, with what the sort orders, the filter and the rows need. The keys
    // stay unique even if the same file appears twice: a repeated key makes the list fail as soon
    // as both rows are composed at once.
    val nameColor = ZiroTextPrimary
    val files = remember(library) {
        val lib = library
        if (lib == null) emptyMap() else uniqueKeys(lib.entries.map { it.second }).zip(lib.entries).toMap()
    }
    val entries = remember(files, sources, formats, localCovers, nameColor) {
        val lib = library ?: return@remember emptyList()
        files.map { (key, file) ->
            val (song, path) = file
            val source = sources[song.url]
            val cover = localCovers[path]
            LocalEntry(
                song = if (song.coverUri.isBlank() && cover != null) song.copy(coverUri = cover) else song,
                key = key,
                extension = source?.name,
                quality = downloadQuality(source, formats[path]),
                sizeBytes = lib.sizes[path] ?: 0L,
                addedAt = source?.savedAt?.takeIf { it > 0L } ?: lib.modified[path] ?: 0L,
                detail = source?.let { sourceLine(it, nameColor) } ?: formats[path]?.let { AnnotatedString(it) },
            )
        }
    }

    val queryState = rememberSaveable { mutableStateOf("") }
    var sort by remember { mutableStateOf(LocalSortStore.load(context, DOWNLOADS_SORT_ID)) }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val query = queryState.value
    val shown = remember(entries, filter, query, sort) {
        sortLocalEntries(filterLocalEntries(byExtension(entries, filter), query), sort)
    }
    // A filter whose songs were all removed falls back to every download.
    LaunchedEffect(entries, filter) {
        if (filter != null && entries.isNotEmpty() && byExtension(entries, filter).isEmpty()) filter = null
    }
    val shownSongs = remember(shown) { shown.map { it.song } }

    // Select mode, as on playlists: rows show check boxes, and the checked songs can be added to
    // a playlist, queued or removed from the phone.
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
    val checkedEntries: () -> List<LocalEntry> = { shown.filter { checked[it.key] == true } }

    var removing by remember { mutableStateOf(false) }
    fun removeEntries(chosen: List<LocalEntry>, after: () -> Unit = {}) {
        val targets = chosen.mapNotNull { entry -> files[entry.key]?.let { (song, path) -> DownloadDeletion.Target(song, path) } }
        if (removing || targets.isEmpty()) return
        removing = true
        DownloadDeletion.remove(context, { targets.filterNot { it.path.startsWith("content://") } }) { removed ->
            removing = false
            reload++
            after()
            AppNotice.show(
                if (removed == 0) Lang.t("No downloads removed")
                else if (removed == 1) Lang.t("Removed 1 download")
                else Lang.t("Removed {} downloads").replace("{}", removed.toString()),
                if (removed == 0) AppNoticeKind.INFO else AppNoticeKind.SUCCESS,
            )
        }
    }

    // The duplicate finder: it keeps the best copy of each song and asks before deleting files.
    var scanningDuplicates by remember { mutableStateOf(false) }
    var duplicateGroups by remember { mutableStateOf<List<DownloadRecognitionRules.DuplicateGroup>?>(null) }
    var pendingRemoveGroups by remember { mutableStateOf<List<DownloadRecognitionRules.DuplicateGroup>>(emptyList()) }
    var pendingApi29Uris by remember { mutableStateOf<List<Uri>>(emptyList()) }

    fun finishConfirmedDuplicateRemoval(groups: List<DownloadRecognitionRules.DuplicateGroup>) {
        val extras = groups.flatMap { it.remove }
        scope.launch {
            withContext(Dispatchers.IO) {
                DownloadRecognition.deleteConfirmedPrivateDuplicates(extras)
                DownloadRecognition.onDuplicatesDeleted(context, groups)
            }
            reload++
            pendingRemoveGroups = emptyList()
            pendingApi29Uris = emptyList()
            duplicateGroups = null
            AppNotice.success(Lang.t("Removed duplicates"))
        }
    }

    lateinit var processApi29Queue: (List<Uri>, List<DownloadRecognitionRules.DuplicateGroup>) -> Unit
    val deleteRequestLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) {
            pendingRemoveGroups = emptyList()
            pendingApi29Uris = emptyList()
            AppNotice.show(Lang.t("No duplicates removed"), AppNoticeKind.INFO)
            return@rememberLauncherForActivityResult
        }
        val activeGroups = pendingRemoveGroups
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            finishConfirmedDuplicateRemoval(activeGroups)
        } else {
            val currentUris = pendingApi29Uris
            val head = currentUris.firstOrNull()
            val tail = if (currentUris.size > 1) currentUris.drop(1) else emptyList()
            scope.launch {
                if (head != null) {
                    withContext(Dispatchers.IO) { runCatching { context.contentResolver.delete(head, null, null) } }
                }
                if (tail.isEmpty()) finishConfirmedDuplicateRemoval(activeGroups) else processApi29Queue(tail, activeGroups)
            }
        }
    }

    processApi29Queue = { uris, groups ->
        scope.launch {
            var idx = 0
            while (idx < uris.size) {
                val uri = uris[idx]
                val recoverable = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.delete(uri, null, null)
                        null
                    } catch (sec: RecoverableSecurityException) {
                        sec
                    } catch (_: Throwable) {
                        null
                    }
                }
                if (recoverable != null) {
                    pendingApi29Uris = uris.subList(idx, uris.size)
                    deleteRequestLauncher.launch(IntentSenderRequest.Builder(recoverable.userAction.actionIntent.intentSender).build())
                    return@launch
                }
                idx++
            }
            finishConfirmedDuplicateRemoval(groups)
        }
    }

    fun startDuplicateScan() {
        if (scanningDuplicates) return
        scanningDuplicates = true
        scope.launch {
            val found = withContext(Dispatchers.IO) { DownloadRecognition.scanDuplicates(context) }
            // An empty result needs no decision, so it is reported on the notice pill.
            if (found.isEmpty()) {
                duplicateGroups = null
                AppNotice.show(Lang.t("No duplicate downloads found"), AppNoticeKind.SUCCESS)
            } else {
                duplicateGroups = found
            }
            scanningDuplicates = false
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startDuplicateScan()
        else AppNotice.show(Lang.t("Permission needed to inspect saved audio files"), AppNoticeKind.INFO)
    }

    fun requestConfirmedDelete(groups: List<DownloadRecognitionRules.DuplicateGroup>) {
        if (groups.isEmpty()) {
            duplicateGroups = null
            return
        }
        val uris = DownloadRecognition.externalDeleteUris(groups.flatMap { it.remove })
        if (uris.isEmpty()) {
            finishConfirmedDuplicateRemoval(groups)
            return
        }
        pendingRemoveGroups = groups
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, uris)
            deleteRequestLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        } else {
            processApi29Queue(uris, groups)
        }
    }

    duplicateGroups?.let { groups -> DuplicateDialog(groups, onDismiss = { duplicateGroups = null }, onRemove = { requestConfirmedDelete(groups) }) }

    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = {
                menuSong = null
                reload++
            },
        )
    }

    var sortOpen by remember { mutableStateOf(false) }
    if (sortOpen) {
        LocalSortSheet(LocalSortField.entries, sort, onSelect = {
            sort = it
            LocalSortStore.save(context, DOWNLOADS_SORT_ID, it)
            sortOpen = false
        }, onDismiss = { sortOpen = false })
    }
    var filterOpen by remember { mutableStateOf(false) }
    if (filterOpen) {
        ExtensionFilterSheet(entries, filter, "Saved earlier", onSelect = {
            filter = it
            endSelection()
            filterOpen = false
        }, onDismiss = { filterOpen = false })
    }
    // Removing downloads deletes files, so it is confirmed first: the chosen songs, or all of them.
    var confirmRemove by remember { mutableStateOf<List<LocalEntry>?>(null) }
    confirmRemove?.let { chosen ->
        val all = chosen.size == entries.size
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            containerColor = ZiroSurfaceRaised,
            title = {
                Text(
                    when {
                        all -> Lang.t("Delete all downloads?")
                        chosen.size == 1 -> Lang.t("Remove 1 download?")
                        else -> Lang.t("Remove {} downloads?").replace("{}", chosen.size.toString())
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
                TextButton(onClick = {
                    confirmRemove = null
                    removeEntries(chosen) { endSelection() }
                }) { Text(Lang.t(if (all) "Delete" else "Remove"), color = ZiroRed, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = null }) { Text(Lang.t("Cancel"), color = ZiroTextPrimary) }
            },
        )
    }
    var choosingFor by remember { mutableStateOf<List<SongsModel>?>(null) }
    choosingFor?.let { chosen ->
        AddToPlaylistSheet(songs = chosen, fromId = null, fromRows = emptyList(), onDismiss = {
            choosingFor = null
            endSelection()
        })
    }

    val lossless = remember(entries) { entries.count { it.quality >= TRUE_LOSSLESS } }
    val countText = when {
        library == null -> Lang.t("Reading your downloads…")
        entries.isEmpty() -> Lang.t("No downloads yet")
        else -> buildString {
            append(songCount(entries.size))
            append(" · ").append(formatBytes(library?.bytes ?: 0L))
            if (lossless > 0) append(" · ").append(Lang.t("{} lossless").replace("{}", lossless.toString()))
        }
    }
    var manageOpen by remember { mutableStateOf(false) }
    if (manageOpen) {
        OptionsMenuSheet(
            onDismiss = { manageOpen = false },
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
                    add(MenuOption(MenuGlyphs.Copies, Lang.t("Find duplicate downloads"), enabled = !scanningDuplicates) {
                        if (LocalLibraryStore.hasAudioPermission(context)) startDuplicateScan()
                        else audioPermissionLauncher.launch(LocalLibraryStore.audioPermission())
                    })
                    if (entries.isNotEmpty()) {
                        add(MenuOption(MenuGlyphs.Trash, Lang.t("Delete all downloads"), enabled = !removing) { confirmRemove = entries })
                    }
                },
                onDismiss = { manageOpen = false },
            )
        }
    }

    val shuffleState = remember {
        mutableStateOf(SpotifyWebPlayer.spotifyShuffleMode.takeUnless { it == SpotifyShuffleMode.UNKNOWN } ?: SpotifyShuffleMode.OFF)
    }
    val toolScroll = rememberScrollState()
    val tools = buildList {
        add(PlaylistTool(sort.label(), PlaylistGlyphs.Sort) { sortOpen = true })
        if (entries.any { it.extension != null }) {
            val label = when (val f = filter) {
                null -> Lang.t("Filter")
                UNKNOWN_EXTENSION -> Lang.t("Saved earlier")
                else -> f
            }
            add(PlaylistTool(label, MenuGlyphs.Filter, on = filter != null) { filterOpen = true })
        }
        if (entries.isNotEmpty()) {
            add(PlaylistTool(Lang.t("Select"), PlaylistGlyphs.Select, on = selecting) { if (selecting) endSelection() else selecting = true })
        }
    }

    val connection by NetworkNoticeStore.state.collectAsState()
    var loadingSavedQueue by remember { mutableStateOf(false) }
    val listState = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val findReveal = rememberFindBarReveal(listState, queryState)
    val paletteState = remember { mutableStateOf(DownloadedLook.palette) }
    val collapse = rememberPlaylistCollapse(listState, "downloads-header")
    val bottomInset = bottomChromeInset()
    val leadItems = 2 + if (inProgress.isEmpty()) 0 else inProgress.size + 1
    PreloadTrackRowArtwork(listState, shownSongs, headerRows = leadItems)
    val currentId = playerViewModel.currentSongId.value
    val playing = shownSongs.any { it.id == currentId } && playerViewModel.currentSongPlayingState.value
    val play: () -> Unit = { playOrToggleCollection(playerViewModel, shownSongs, "Downloaded", context) }

    Box(Modifier.fillMaxSize().background(pageBackground())) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().nestedScroll(findReveal.connection),
            contentPadding = PaddingValues(bottom = bottomInset),
        ) {
            playlistFindBarItem(reveal = findReveal, queryState = queryState, paletteState = paletteState, topColor = DownloadedLook.top)
            item(key = "downloads-header") {
                CollectionHeader(
                    collapse = collapse,
                    title = Lang.t("Downloaded"),
                    countText = countText,
                    look = DownloadedLook,
                    tools = tools,
                    toolScroll = toolScroll,
                ) {
                    if (shown.isNotEmpty()) {
                        PlaylistControlRow(
                            songs = shownSongs,
                            downloaded = true,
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
            if (inProgress.isNotEmpty()) {
                item(key = "downloading-header") { SectionTitle(Lang.t("Downloading")) }
                itemsIndexed(inProgress, key = { i, item -> "dl:" + item.first.url + "#" + i }) { _, (song, pct) ->
                    DownloadingRow(song, pct)
                }
            }
            if (shown.isEmpty() && query.isNotBlank()) {
                item(key = "no-results") {
                    Text(
                        Lang.t("No downloads match ‘{}’").replace("{}", query),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
                        color = ZiroTextSecondary,
                        fontSize = 14.sp,
                    )
                }
            }
            items(count = shown.size, key = { "song:" + shown[it].key }) { index ->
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
                        onPlay = { playCollectionFrom(playerViewModel, shownSongs, index, "Downloaded", context) },
                        onQueue = { playerViewModel.addToQueue(entry.song) },
                        onRestart = {
                            val all = entries.map { it.song }
                            playCollectionFrom(playerViewModel, all, all.indexOfFirst { it.id == entry.song.id }.coerceAtLeast(0), "Downloaded", context)
                        },
                        onMenu = { menuSong = entry.song },
                        isDownloaded = true,
                        selected = rowChecked,
                        selectReveal = { selectAnim.value },
                        onSelect = { if (checked[entry.key] == true) checked.remove(entry.key) else checked[entry.key] = true },
                        detail = entry.detail,
                        prefetch = false,
                    )
                }
            }
            if (library != null && entries.isEmpty() && inProgress.isEmpty()) {
                item(key = "empty") {
                    EmptyCollection(
                        title = Lang.t("No downloads yet"),
                        text = Lang.t("Open a playlist or an album and tap the download button. Saved songs play without a connection."),
                        action = if (connection.hasSavedSongs) {
                            Lang.t(if (loadingSavedQueue) "Checking…" else "Play songs saved for offline")
                        } else {
                            null
                        },
                    ) {
                        if (!loadingSavedQueue) {
                            loadingSavedQueue = true
                            scope.launch {
                                try {
                                    NetworkSavedSongs.playSavedSongs(context, playerViewModel)
                                } finally {
                                    loadingSavedQueue = false
                                }
                            }
                        }
                    }
                }
            }
        }
        PinnedToolChips(collapse, tools, DownloadedLook.chip, toolScroll)
        PlaylistTopBar(
            collapse = collapse,
            title = Lang.t("Downloaded"),
            palette = DownloadedLook.palette,
            playing = playing,
            onBack = { if (selecting) endSelection() else navController.navigateUp() },
            onPlay = if (shown.isEmpty()) null else play,
            onMore = { manageOpen = true },
            barGradient = DownloadedLook.bar,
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
            color = DownloadedLook.chip,
            canRemove = !removing,
            onClose = { endSelection() },
            onAddToPlaylist = { choosingFor = checkedEntries().map { it.song }.filter { it.spotifyTrackId.isNotBlank() } },
            onAddToQueue = {
                QueueTools.announce(QueueTools.addToQueue(context, playerViewModel, checkedEntries().map { it.song }), next = false)
                endSelection()
            },
            onRemove = { confirmRemove = checkedEntries() },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset),
        )
    }
}

/**
 * How good a saved file is, for the Quality order: a lossless file the check did not contradict
 * ranks above a lossless container with a warning, which ranks above any lossy file; within each,
 * more bits, a higher sample rate or a higher bit rate rank higher. A file without a source record
 * is ranked by its format alone.
 */
private fun downloadQuality(source: DownloadSources.Source?, format: String?): Int = when {
    source == null -> if (format != null && LOSSLESS_FORMAT.containsMatchIn(format)) TRUE_LOSSLESS / 2 else 0
    source.trueLossless -> TRUE_LOSSLESS + source.bitDepth * 10_000 + source.sampleRateHz / 100
    source.lossless -> TRUE_LOSSLESS / 2 + source.bitDepth * 10_000 + source.sampleRateHz / 100
    else -> source.kbps
}

/** Format names of lossless files, for files without a source record. */
private val LOSSLESS_FORMAT = Regex("(?i)flac|alac|wav|aiff")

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

/** A song being saved: its cover, its title and a progress bar with the percentage. */
@Composable
private fun DownloadingRow(song: SongsModel, pct: Int) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 20.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ResilientArtworkImage(
            modifier = Modifier.size(TrackRowCoverSize).clip(RoundedCornerShape(5.dp)),
            url = song.coverUri,
            compact = true,
        )
        Column(Modifier.padding(start = 13.dp).weight(1f)) {
            Text(song.title, color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                ThinBar(pct.coerceIn(0, 100) / 100f, Modifier.weight(1f), color = ZiroRed)
                Text(
                    if (pct in 1..100) "$pct%" else Lang.t("Starting"),
                    modifier = Modifier.padding(start = 10.dp),
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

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

/** The duplicate finder's result: what is kept and removed in each group, in the theme's colours. */
@Composable
private fun DuplicateDialog(
    groups: List<DownloadRecognitionRules.DuplicateGroup>,
    onDismiss: () -> Unit,
    onRemove: () -> Unit,
) {
    val totalRemove = groups.sumOf { it.remove.size }
    val totalReclaim = groups.sumOf { it.reclaimBytes }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurfaceRaised,
        shape = RoundedCornerShape(16.dp),
        title = { DownloadText("Duplicate downloads", 18.sp, weight = FontWeight.SemiBold) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DownloadText(
                    "${groups.size} ${Lang.t("songs")} · $totalRemove ${Lang.t("extra files")} · ${formatBytes(totalReclaim)}",
                    13.sp,
                    color = ZiroTextSecondary,
                )
                groups.forEach { group ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(ZiroSurface).padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        DownloadText(
                            if (group.displayArtist.isNotBlank()) "${group.displayTitle} — ${group.displayArtist}" else group.displayTitle,
                            14.sp,
                            weight = FontWeight.SemiBold,
                            maxLines = 2,
                        )
                        DownloadText(
                            "${Lang.t("Keep")}: ${group.keep.fileName} (${formatBytes(group.keep.fileSizeBytes)}${qualityOf(group.keep)})",
                            12.sp,
                            color = DownloadColors.Accent,
                            maxLines = 2,
                        )
                        group.remove.forEach { extra ->
                            DownloadText(
                                "${Lang.t("Remove")}: ${extra.fileName} (${formatBytes(extra.fileSizeBytes)}${qualityOf(extra)})",
                                12.sp,
                                color = DownloadColors.Danger,
                                maxLines = 2,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onRemove) {
                Text(
                    "${Lang.t("Remove duplicates")} ($totalRemove · ${formatBytes(totalReclaim)})",
                    color = DownloadColors.Danger,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(Lang.t("Cancel"), color = ZiroTextSecondary) }
        },
    )
}

/** ", Lossless", ", 256 kbps" and the folder of a file found by the duplicate finder. */
private fun qualityOf(file: DownloadRecognitionRules.AudioCandidate): String {
    val quality = when {
        file.lossless -> Lang.t("Lossless")
        file.effectiveBitrateBps() > 0L -> "${file.effectiveBitrateBps() / 1000L} kbps"
        else -> ""
    }
    return (if (quality.isNotEmpty()) ", $quality" else "") + (if (file.folderName.isNotEmpty()) ", ${file.folderName}" else "")
}

/**
 * Returns [keys] with every repeat made unique by a suffix, so a list keyed by them never holds
 * the same key twice. The first occurrence keeps its key.
 */
internal fun uniqueKeys(keys: List<String>): List<String> {
    val seen = HashMap<String, Int>(keys.size * 2)
    return keys.map { key ->
        val count = seen[key] ?: 0
        seen[key] = count + 1
        if (count == 0) key else "$key#$count"
    }
}
