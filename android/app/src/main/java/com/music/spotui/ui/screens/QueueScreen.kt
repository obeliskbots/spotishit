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
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import com.music.spotui.queue.QueueTools
import com.music.spotui.stream.Lang
import com.music.spotui.update.AppNotice
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.music.spotui.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PlayerContextLink
import com.music.spotui.stream.QueueActions
import com.music.spotui.stream.SleepTimer
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.components.InWindowBottomSheet
import com.music.spotui.ui.viewmodel.PlayerViewModel

// Colors of the queue sheet, close to the official app's dark sheet.
private val SheetColor = Color(0xFF1C1C1C)
private val TileColor = Color(0xFF2A2A2A)
private val Muted = Color(0xFFB3B3B3)

/** Whether the queue sheet is open over Now Playing. */
object QueueSheetState {
    var visible by mutableStateOf(false)
}

/**
 * The play queue as a full screen, used when the queue is opened from outside Now Playing (for
 * example from the "Added to queue" notice).
 */
@Composable
fun QueueScreen(navController: NavController) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(SheetColor)
            .statusBarsPadding(),
    ) {
        QueueContent(navController = navController, onClose = { navController.popBackStack() })
    }
}

/**
 * The play queue as a sheet over Now Playing, like the official app's queue.
 *
 * The App shell draws it above the screens while Now Playing is shown. It is drawn in the
 * activity window ([InWindowBottomSheet]) rather than in a separate window, which saves a full
 * set of window buffers while the queue is open.
 */
@Composable
fun QueueSheet(navController: NavController, onDismiss: () -> Unit) {
    InWindowBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = SheetColor,
        // The colour the sheet's content inherited when it was hosted inside Now Playing, which
        // sits in the shell Scaffold on the theme background.
        contentColor = contentColorFor(MaterialTheme.colorScheme.background),
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f)) {
            QueueContent(navController = navController, onClose = onDismiss)
        }
    }
}

/** A row the queue shows after the song playing: added by hand ([ticket] > 0) or from the context. */
private data class QueueRow(val song: SongsModel, val ticket: Long, val position: Int) {
    val key: String get() = if (ticket > 0) "q$ticket" else "c$position:${song.id}"
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun QueueContent(navController: NavController, onClose: () -> Unit) {
    // The queue's search, selection and edits are not part of the saved state.
    com.music.spotui.ui.HiddenUiRelease.KeepWhile(true, "queue")
    val context = LocalContext.current
    val vm: PlayerViewModel = hiltViewModel()
    val queue = vm.queue.value
    val currentId = vm.currentSongId.value
    val playing = vm.currentSongPlayingState.value
    val shuffle = vm.shuffleState.value
    val repeat = vm.trackRepeat.value

    // Songs added by hand are tracked by PlaybackQueue; its listener bumps [version].
    var version by remember { mutableIntStateOf(0) }
    val listener = remember { PlaybackQueue.Listener { version++ } }
    DisposableEffect(listener) {
        PlaybackQueue.listen(listener, true)
        onDispose { PlaybackQueue.listen(listener, false) }
    }
    var index = vm.currentSongIndex.value
    if (queue.getOrNull(index)?.id != currentId) index = queue.indexOfFirst { it.id == currentId }
    val current = queue.getOrNull(index)
    val pending = remember(version, queue, index) { PlaybackQueue.snapshot(null).pending }
    // Songs added by hand play right after the current one; the context continues after them.
    val manualRows = mutableListOf<QueueRow>()
    var cursor = index + 1
    for (entry in pending) {
        val song = queue.getOrNull(cursor)
        val entrySong = entry.song as? SongsModel ?: break
        if (song == null || song.id != entrySong.id) break
        manualRows += QueueRow(song, entry.ticket, cursor)
        cursor++
    }
    val contextRows = if (index < 0) emptyList() else queue.drop(cursor).mapIndexed { i, song -> QueueRow(song, 0L, cursor + i) }

    var editing by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    var timerOpen by remember { mutableStateOf(false) }
    // Search inside the queue, and the Save as playlist dialog.
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var moreOpen by remember { mutableStateOf(false) }
    var saveOpen by remember { mutableStateOf(false) }
    val accent = Color(AppPalette.toArgb())

    Column(modifier = Modifier.fillMaxSize()) {
        // Header: title, what is playing, the output device, and Edit / Done.
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 4.dp, bottom = 10.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Queue", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black)
                val contextTitle = PlayerContextLink.title(vm.currentSongAlbum.value).ifBlank { "" }
                if (contextTitle.isNotBlank()) {
                    Text(
                        buildAnnotatedString {
                            withStyle(SpanStyle(color = Muted)) { append("Playing ") }
                            withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.SemiBold)) { append(contextTitle) }
                        },
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                QueueDeviceLine(context, accent)
            }
            if (!editing) {
                QueueRoundButton(
                    label = Lang.t("Search the queue"),
                    active = searching,
                    onClick = {
                        searching = !searching
                        if (!searching) query = ""
                    },
                ) { tint -> Icon(Icons.Default.Search, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp)) }
                Box {
                    QueueRoundButton(label = Lang.t("More options"), active = false, onClick = { moreOpen = true }) { tint ->
                        Icon(Icons.Default.MoreVert, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                    }
                    DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }, shape = RoundedCornerShape(14.dp)) {
                        DropdownMenuItem(
                            text = { Text(Lang.t("Save as playlist")) },
                            leadingIcon = { Icon(Icons.Default.Add, contentDescription = null) },
                            enabled = current != null,
                            onClick = {
                                moreOpen = false
                                saveOpen = true
                            },
                        )
                        // While shuffle is on, the songs after the current one can be put in a
                        // new random order.
                        if (SpotifyWebPlayer.displayedSpotifyShuffleMode.isEnabled()) {
                            DropdownMenuItem(
                                text = { Text(Lang.t("Shuffle again")) },
                                leadingIcon = {
                                    Icon(painterResource(R.drawable.ic_player_shuffle), contentDescription = null, modifier = Modifier.size(22.dp))
                                },
                                enabled = current != null,
                                onClick = {
                                    moreOpen = false
                                    if (com.music.spotui.play.LocalShuffle.reshuffle()) {
                                        Lang.toast(context, "Shuffled again", 0).show()
                                    }
                                },
                            )
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
            }
            QueuePill(if (editing) "Done" else "Edit", filled = editing) {
                editing = !editing
                selected.clear()
                if (editing) {
                    searching = false
                    query = ""
                }
            }
        }
        if (searching) {
            QueueSearchField(query = query, onQuery = { query = it }, onClose = { searching = false; query = "" })
        }

        val listState = rememberLazyListState()
        // Reordering: the row being dragged, how far it has moved, and its section's working order.
        var draggingKey by remember { mutableStateOf<String?>(null) }
        var dragOffset by remember { mutableFloatStateOf(0f) }
        val rowHeight = with(LocalDensity.current) { 64.dp.toPx() }
        val manualOrder = remember(manualRows.map { it.key }) { mutableStateListOf<QueueRow>().apply { addAll(manualRows) } }
        val contextOrder = remember(contextRows.map { it.key }) { mutableStateListOf<QueueRow>().apply { addAll(contextRows) } }
        val allQueueSongs = remember(current, manualRows, contextRows) {
            buildList {
                if (current != null) add(current)
                manualRows.forEach { add(it.song) }
                contextRows.forEach { add(it.song) }
            }
        }
        val offlineUnavailableIds = com.music.spotui.ui.components.rememberOfflineUnavailableTrackIds(allQueueSongs)
        // While a search is typed, only matching rows show and reordering is off, because a
        // drag across hidden rows would not show where the song lands.
        val filtering = searching && query.isNotBlank()
        val manualShown = if (filtering) manualOrder.filter { QueueTools.matches(it.song, query) } else manualOrder
        val contextShown = if (filtering) contextOrder.filter { QueueTools.matches(it.song, query) } else contextOrder
        val currentShown = current != null && (!filtering || QueueTools.matches(current, query))

        fun dragHandle(row: QueueRow, list: MutableList<QueueRow>): Modifier = Modifier.pointerInput(row.key, manualRows, contextRows) {
            detectDragGestures(
                onDragStart = { draggingKey = row.key; dragOffset = 0f },
                onDragEnd = {
                    val from = if (row.ticket > 0) manualRows.indexOfFirst { it.key == row.key } else contextRows.indexOfFirst { it.key == row.key }
                    val to = list.indexOfFirst { it.key == row.key }
                    draggingKey = null
                    dragOffset = 0f
                    if (from >= 0 && to >= 0 && from != to) {
                        if (row.ticket > 0) {
                            PlaybackQueue.moveManual(row.ticket, to)
                        } else {
                            QueueActions.moveUpcoming(contextRows[from].position, contextRows[to].position)
                        }
                        version++
                    }
                },
                onDragCancel = { draggingKey = null; dragOffset = 0f },
                onDrag = { change, amount ->
                    change.consume()
                    dragOffset += amount.y
                    val at = list.indexOfFirst { it.key == row.key }
                    if (dragOffset > rowHeight / 2 && at < list.size - 1) {
                        list.add(at + 1, list.removeAt(at)); dragOffset -= rowHeight
                    } else if (dragOffset < -rowHeight / 2 && at > 0) {
                        list.add(at - 1, list.removeAt(at)); dragOffset += rowHeight
                    }
                },
            )
        }

        LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (current != null && currentShown) {
                item(key = "now") {
                    QueueTrackRow(
                        song = current,
                        highlight = accent,
                        playingNow = true,
                        isPlaying = playing,
                        trailing = {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(Color.White)
                                    .clickable { SongPlayer.togglePlayback() },
                            ) {
                                Icon(
                                    painter = painterResource(if (playing) R.drawable.ic_playing else R.drawable.play_svgrepo_com),
                                    contentDescription = if (playing) "Pause" else "Play",
                                    tint = Color.Black,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                    )
                }
            }
            if (manualShown.isNotEmpty()) {
                item(key = "manual-head") {
                    if (filtering) {
                        QueueSection(Lang.t("Next in queue"))
                    } else {
                        QueueSection("Next in queue", action = "Clear queue") { PlaybackQueue.clearManual(); version++ }
                    }
                }
                itemsIndexed(manualShown, key = { _, row -> row.key }) { _, row ->
                    QueueEditableRow(
                        row, editing, selected, draggingKey, dragOffset,
                        if (filtering) Modifier else dragHandle(row, manualOrder),
                        showHandle = !filtering,
                        offlineUnavailable = row.song.id in offlineUnavailableIds,
                    ) {
                        PlaybackQueue.playManual(row.ticket)
                    }
                }
            }
            if (contextShown.isNotEmpty()) {
                item(key = "context-head") {
                    val from = PlayerContextLink.title(vm.currentSongAlbum.value).ifBlank { "your music" }
                    QueueSection("Next from: $from")
                }
                itemsIndexed(contextShown, key = { _, row -> row.key }) { _, row ->
                    QueueEditableRow(
                        row, editing, selected, draggingKey, dragOffset,
                        if (filtering) Modifier else dragHandle(row, contextOrder),
                        showHandle = !filtering,
                        offlineUnavailable = row.song.id in offlineUnavailableIds,
                    ) {
                        vm.updateSongState(row.song.coverUri, row.song.title, row.song.singer, true, row.song.id, row.position, row.song.album)
                        // A queue row tap is the listener's choice (see SongPlayer.playSong).
                        SongPlayer.markNextPlayOrigin("user")
                        SongPlayer.playSong(row.song.url, context)
                    }
                }
            }
            if (filtering && !currentShown && manualShown.isEmpty() && contextShown.isEmpty()) {
                item(key = "no-match") {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null, tint = Muted, modifier = Modifier.size(36.dp))
                        Text(
                            Lang.t("No songs in the queue match “{}”").replace("{}", query.trim()),
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                        Text(
                            Lang.t("Try a title, an artist or an album."),
                            color = Muted,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            if (current == null) {
                item(key = "empty") {
                    Text(
                        "Nothing is playing.\nPick a song to start.",
                        color = Muted,
                        fontSize = 15.sp,
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                    )
                }
            }
            item(key = "end") { Spacer(Modifier.height(12.dp)) }
        }

        // Bottom: Remove while editing, otherwise Shuffle, Repeat and Timer.
        if (editing) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).navigationBarsPadding(),
            ) {
                val count = selected.size
                QueueTile(
                    label = if (count == 0) "Select songs to remove" else "Remove $count",
                    active = count > 0,
                    accent = accent,
                    modifier = Modifier.weight(1f),
                ) {
                    if (count == 0) return@QueueTile
                    val chosen = selected.toSet()
                    // Hand-added songs by ticket; context rows from the end so positions stay valid.
                    manualRows.filter { it.key in chosen }.forEach { PlaybackQueue.removeManual(it.ticket) }
                    contextRows.filter { it.key in chosen }.sortedByDescending { it.position }.forEach {
                        QueueActions.removeUpcoming(it.song, it.position)
                    }
                    selected.clear()
                    version++
                }
            }
        } else {
            val spotifyShuffle = SpotifyWebPlayer.canUseSpotifyShuffle
            val shuffleOn = if (spotifyShuffle) SpotifyWebPlayer.displayedSpotifyShuffleMode.isEnabled() else shuffle
            var timerMode by remember { mutableIntStateOf(SleepTimer.mode()) }
            var timerLeft by remember { mutableLongStateOf(SleepTimer.remainingMs()) }
            LaunchedEffect(timerOpen) {
                timerMode = SleepTimer.mode()
                timerLeft = SleepTimer.remainingMs()
                while (timerMode != SleepTimer.OFF) {
                    com.music.spotui.ui.components.visibleDelay(1_000L)
                    timerMode = SleepTimer.mode()
                    timerLeft = SleepTimer.remainingMs()
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).navigationBarsPadding(),
            ) {
                QueueTile("Shuffle", shuffleOn, accent, Modifier.weight(1f), icon = { tint ->
                    Icon(painterResource(R.drawable.ic_player_shuffle), contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                }) {
                    if (spotifyShuffle) {
                        if (shuffle) vm.updateShuffleState(false)
                        SpotifyWebPlayer.setSpotifyShuffleMode(if (shuffleOn) SpotifyShuffleMode.OFF else SpotifyShuffleMode.SHUFFLE)
                    } else {
                        vm.updateShuffleState(!shuffle)
                    }
                    version++
                }
                QueueTile(repeat.label, repeat != com.music.spotui.di.TrackRepeat.OFF, accent, Modifier.weight(1f), icon = { tint ->
                    Icon(
                        painterResource(repeatIcon(repeat)),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(22.dp),
                    )
                }) { vm.cycleTrackRepeat() }
                val timerLabel = when (timerMode) {
                    SleepTimer.MINUTES -> SleepTimer.clock(timerLeft)
                    SleepTimer.END_OF_SONG -> "End of song"
                    else -> "Timer"
                }
                QueueTile(timerLabel, timerMode != SleepTimer.OFF, accent, Modifier.weight(1f), icon = { tint -> TimerGlyph(tint) }) {
                    timerOpen = true
                }
            }
        }
    }

    if (timerOpen) {
        SleepTimerSheet(onDismiss = { timerOpen = false })
    }
    if (saveOpen) {
        val contextTitle = PlayerContextLink.title(vm.currentSongAlbum.value).ifBlank { "" }
        val songs = buildList {
            if (current != null) add(current)
            manualRows.forEach { add(it.song) }
            contextRows.forEach { add(it.song) }
        }
        SaveQueueDialog(
            suggested = QueueTools.suggestedName(contextTitle),
            songs = songs,
            onDismiss = { saveOpen = false },
        )
    }
}

/** A small round header button of the queue sheet. */
@Composable
private fun QueueRoundButton(label: String, active: Boolean, onClick: () -> Unit, icon: @Composable (Color) -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .padding(end = 6.dp)
            .size(38.dp)
            .clip(CircleShape)
            .background(if (active) Color.White else TileColor)
            .clickable(onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
    ) { icon(if (active) Color.Black else Color.White) }
}

/** The search field shown under the queue header. It takes focus when it opens. */
@Composable
private fun QueueSearchField(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(TileColor)
            .padding(start = 14.dp, end = 4.dp),
    ) {
        Icon(Icons.Default.Search, contentDescription = null, tint = Muted, modifier = Modifier.size(20.dp))
        Box(modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 14.dp)) {
            if (query.isEmpty()) {
                Text(Lang.t("Search the queue"), color = Muted, fontSize = 15.sp, maxLines = 1)
            }
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                cursorBrush = SolidColor(Color(AppPalette.toArgb())),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(onClickLabel = Lang.t("Close search"), onClick = onClose),
        ) {
            Icon(Icons.Default.Close, contentDescription = Lang.t("Close search"), tint = Muted, modifier = Modifier.size(20.dp))
        }
    }
}

/**
 * Asks for a playlist name and saves the queue to the library. Songs that are files on the
 * phone cannot join a catalog playlist; the result notice says how many were left out.
 */
@Composable
private fun SaveQueueDialog(suggested: String, songs: List<SongsModel>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(TextFieldValue(suggested, TextRange(0, suggested.length))) }
    var saving by remember { mutableStateOf(false) }
    val catalog = remember(songs) { songs.count { QueueTools.trackIdOf(it) != null } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        containerColor = TileColor,
        titleContentColor = Color.White,
        textContentColor = Muted,
        title = { Text(Lang.t("Save as playlist"), fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(
                    when {
                        catalog == 0 -> Lang.t("None of these songs can be added to a playlist.")
                        catalog == songs.size -> if (catalog == 1) Lang.t("1 song will be saved.") else Lang.t("{} songs will be saved.").replace("{}", catalog.toString())
                        else -> Lang.t("{} songs will be saved. Files on this phone can't be added to a playlist.").replace("{}", catalog.toString())
                    },
                    fontSize = 14.sp,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    enabled = !saving,
                    label = { Text(Lang.t("Playlist name")) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(AppPalette.toArgb()),
                        cursorColor = Color(AppPalette.toArgb()),
                        focusedLabelColor = Color(AppPalette.toArgb()),
                    ),
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp).focusRequester(focus),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving && catalog > 0 && name.text.isNotBlank(),
                onClick = {
                    saving = true
                    scope.launch {
                        val result = QueueTools.saveAsPlaylist(context.applicationContext, name.text, songs)
                        saving = false
                        when {
                            result.error != null -> AppNotice.error(result.error)
                            result.leftOut > 0 -> AppNotice.success(
                                Lang.t("Saved {} songs. {} files on this phone were left out.")
                                    .replaceFirst("{}", result.saved.toString())
                                    .replaceFirst("{}", result.leftOut.toString()),
                            )
                            else -> AppNotice.success(
                                if (result.saved == 1) Lang.t("Saved 1 song to “{}”").replace("{}", name.text.trim())
                                else Lang.t("Saved {} songs to “{}”").replaceFirst("{}", result.saved.toString()).replaceFirst("{}", name.text.trim()),
                            )
                        }
                        if (result.error == null) onDismiss()
                    }
                },
            ) {
                if (saving) {
                    CircularProgressIndicator(strokeWidth = 2.dp, color = Color.White, modifier = Modifier.size(18.dp))
                } else {
                    Text(Lang.t("Save"), color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text(Lang.t("Cancel"), color = Muted) }
        },
    )
}

/** The output the music plays on: a paired TV, Bluetooth, headphones or this phone. */
@Composable
private fun QueueDeviceLine(context: Context, accent: Color) {
    val tv by com.music.spotui.tvsync.TvCast.activeName.collectAsState()
    val name = tv ?: remember { currentAudioRoute(context) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(top = 6.dp)
            .clickable { com.music.spotui.connect.ConnectSheet.show(context) },
    ) {
        Icon(painterResource(R.drawable.ic_devices), contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
        Text(
            name,
            color = accent,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

@Composable
private fun QueuePill(label: String, filled: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (filled) Color.White else TileColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
    ) {
        Text(label, color = if (filled) Color.Black else Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun QueueSection(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 18.dp, bottom = 6.dp),
    ) {
        Text(
            title,
            color = Color.White,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (action != null) {
            Text(
                action,
                color = Muted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onAction).padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun QueueEditableRow(
    row: QueueRow,
    editing: Boolean,
    selected: MutableList<String>,
    draggingKey: String?,
    dragOffset: Float,
    handle: Modifier,
    showHandle: Boolean = true,
    offlineUnavailable: Boolean = false,
    onPlay: () -> Unit,
) {
    val dragging = draggingKey == row.key
    val checked = row.key in selected
    Box(
        modifier = Modifier
            .zIndex(if (dragging) 1f else 0f)
            .graphicsLayer { translationY = if (dragging) dragOffset else 0f }
            .background(if (dragging) TileColor else Color.Transparent),
    ) {
        QueueTrackRow(
            song = row.song,
            highlight = Color.White,
            playingNow = false,
            isPlaying = false,
            offlineUnavailable = offlineUnavailable,
            leading = if (editing) {
                {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .padding(end = 12.dp)
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(if (checked) Color(AppPalette.toArgb()) else Color.Transparent)
                            .border(2.dp, if (checked) Color(AppPalette.toArgb()) else Muted, CircleShape),
                    ) {
                        if (checked) CheckGlyph(Color.Black)
                    }
                }
            } else null,
            onClick = {
                if (editing) {
                    if (checked) selected.remove(row.key) else selected.add(row.key)
                } else {
                    onPlay()
                }
            },
            trailing = {
                if (showHandle) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .then(handle)
                            .semantics { contentDescription = "Drag to move ${row.song.title}" },
                    ) { HandleGlyph(Muted) }
                }
            },
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun QueueTrackRow(
    song: SongsModel,
    highlight: Color,
    playingNow: Boolean,
    isPlaying: Boolean,
    offlineUnavailable: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    trailing: @Composable () -> Unit,
) {
    val contentAlpha = if (offlineUnavailable) com.music.spotui.ui.components.OFFLINE_UNAVAILABLE_ALPHA else 1f
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 20.dp, end = 8.dp),
    ) {
        leading?.invoke()
        com.music.spotui.ui.components.ResilientArtworkImage(
            url = song.coverUri,
            modifier = Modifier
                .size(50.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(TileColor)
                .graphicsLayer { alpha = contentAlpha },
            highRes = false,
            compact = true,
            contentDescription = "",
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 14.dp, end = 8.dp)
                .graphicsLayer { alpha = contentAlpha },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (playingNow && isPlaying) {
                    PlayingBars(highlight)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    song.title,
                    color = highlight,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                if (song.explicit) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(end = 6.dp).size(16.dp).clip(RoundedCornerShape(2.dp)).background(Muted),
                    ) { Text("E", color = Color.Black, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
                }
                Text(song.singer, color = Muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing()
    }
}

@Composable
private fun QueueTile(
    label: String,
    active: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    icon: (@Composable (Color) -> Unit)? = null,
    onClick: () -> Unit,
) {
    val tint = if (active) accent else Color.White
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .height(if (icon != null) 70.dp else 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(TileColor)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
    ) {
        icon?.invoke(tint)
        Text(
            label,
            color = tint,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = if (icon != null) 6.dp else 0.dp),
        )
    }
}

/** Sleep timer choices, opened from the queue's Timer tile. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SleepTimerSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val accent = Color(AppPalette.toArgb())
    var mode by remember { mutableIntStateOf(SleepTimer.mode()) }
    var left by remember { mutableLongStateOf(SleepTimer.remainingMs()) }
    var custom by remember { mutableFloatStateOf(SleepTimer.lastMinutes(context).toFloat().coerceIn(5f, 180f)) }
    LaunchedEffect(mode) {
        while (mode != SleepTimer.OFF) {
            com.music.spotui.ui.components.visibleDelay(1_000L)
            mode = SleepTimer.mode()
            left = SleepTimer.remainingMs()
        }
    }
    fun refresh() { mode = SleepTimer.mode(); left = SleepTimer.remainingMs() }
    com.music.spotui.ui.components.AppModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SheetColor,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text("Sleep timer", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black)
            Text(
                when (mode) {
                    SleepTimer.MINUTES -> "Music stops in ${SleepTimer.clock(left)}"
                    SleepTimer.END_OF_SONG -> "Music stops when this song ends"
                    else -> "Off"
                },
                color = if (mode == SleepTimer.OFF) Muted else accent,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
            )
            if (mode == SleepTimer.MINUTES) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    QueueTile("+5 minutes", false, accent, Modifier.weight(1f)) { SleepTimer.extend(5); refresh() }
                    QueueTile("+15 minutes", false, accent, Modifier.weight(1f)) { SleepTimer.extend(15); refresh() }
                }
            }
            val choices = listOf(5, 10, 15, 30, 45, 60, 90)
            choices.chunked(4).forEach { line ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                    line.forEach { minutes ->
                        QueueTile("$minutes min", false, accent, Modifier.weight(1f)) { SleepTimer.start(context, minutes); refresh() }
                    }
                    repeat(4 - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            QueueTile("End of this song", mode == SleepTimer.END_OF_SONG, accent, Modifier.fillMaxWidth()) {
                SleepTimer.endOfSong(context); refresh()
            }
            // A duration of your own, from 5 minutes to 3 hours.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 18.dp)) {
                Text("Your own time", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text(formatMinutes(custom.toInt()), color = accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            Slider(
                value = custom,
                onValueChange = { custom = (it / 5f).toInt() * 5f },
                valueRange = 5f..180f,
                colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = accent, inactiveTrackColor = TileColor),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                QueueTile("Start ${formatMinutes(custom.toInt())}", true, accent, Modifier.weight(1f)) {
                    SleepTimer.start(context, custom.toInt()); refresh()
                }
                if (mode != SleepTimer.OFF) {
                    QueueTile("Turn off", false, accent, Modifier.weight(1f)) { SleepTimer.off(context); refresh() }
                }
            }
        }
    }
}

private fun formatMinutes(minutes: Int): String =
    if (minutes < 60) "$minutes min" else if (minutes % 60 == 0) "${minutes / 60} h" else "${minutes / 60} h ${minutes % 60} min"

/** Three bars that move while the song plays. */
@Composable
private fun PlayingBars(color: Color) {
    val active = com.music.spotui.ui.components.rememberAnimationsActive()
    val phaseState = if (active) {
        rememberInfiniteTransition(label = "queueBars").animateFloat(
            0f,
            1f,
            infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart),
            label = "queueBarsPhase",
        )
    } else null
    Canvas(modifier = Modifier.size(width = 14.dp, height = 14.dp).graphicsLayer()) {
        val w = size.width / 5f
        val phase = phaseState?.value
        for (i in 0 until 3) {
            val h = if (phase != null) {
                val t = (phase + i * 0.33f) % 1f
                size.height * (0.35f + 0.65f * kotlin.math.abs(kotlin.math.sin(t * Math.PI)).toFloat())
            } else {
                size.height * (if (i == 1) 0.85f else if (i == 0) 0.45f else 0.65f)
            }
            drawRoundRect(color, topLeft = Offset(i * 2 * w, size.height - h), size = Size(w, h), cornerRadius = CornerRadius(w / 3, w / 3))
        }
    }
}

/** Three short lines: the handle for dragging a row. */
@Composable
private fun HandleGlyph(color: Color) {
    Canvas(modifier = Modifier.size(width = 20.dp, height = 14.dp)) {
        val stroke = 2.dp.toPx()
        for (i in 0 until 3) {
            val y = stroke / 2 + i * (size.height - stroke) / 2
            drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
}

/** A stopwatch, for the Timer tile. */
@Composable
private fun TimerGlyph(color: Color) {
    Canvas(modifier = Modifier.size(22.dp)) {
        val stroke = 2.dp.toPx()
        val r = size.minDimension * 0.36f
        val center = Offset(size.width / 2, size.height * 0.58f)
        drawCircle(color, r, center, style = Stroke(stroke))
        drawLine(color, center, Offset(center.x, center.y - r * 0.6f), stroke, StrokeCap.Round)
        drawLine(color, Offset(center.x - r * 0.35f, size.height * 0.06f), Offset(center.x + r * 0.35f, size.height * 0.06f), stroke, StrokeCap.Round)
        drawLine(color, Offset(center.x, size.height * 0.06f), Offset(center.x, center.y - r), stroke, StrokeCap.Round)
    }
}

/** A check mark for selected rows. */
@Composable
private fun CheckGlyph(color: Color) {
    Canvas(modifier = Modifier.size(14.dp)) {
        val stroke = 2.2.dp.toPx()
        drawLine(color, Offset(size.width * 0.12f, size.height * 0.52f), Offset(size.width * 0.4f, size.height * 0.8f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.4f, size.height * 0.8f), Offset(size.width * 0.9f, size.height * 0.22f), stroke, StrokeCap.Round)
    }
}
