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
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.music.spotui.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.play.SearchOverlay
import com.music.spotui.queue.QueueTools
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlaybackQueue
import com.music.spotui.stream.PlayerContextLink
import com.music.spotui.stream.QueueActions
import com.music.spotui.stream.SleepTimer
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuSheetHandle
import com.music.spotui.ui.components.MenuSheetShape
import com.music.spotui.ui.components.SheetPeek
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIds
import com.music.spotui.ui.components.shrinkingFrom
import com.music.spotui.ui.components.visibleDelay
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.viewmodel.PlayerViewModel

// The colours of the official app's queue.
internal val QueueSheetColor = Color(0xFF1F1F1F)
internal val QueueTileColor = Color(0xFF363636)
internal val QueueMuted = Color(0xFFB3B3B3)
private val QueueHandle = Color(0xFF636363)
private val QueueScrim = Color.Black.copy(alpha = 0.7f)

/** The part of the window the queue takes when it opens; it can be pulled up from there. */
private const val OPENING_PART = 0.66f

/** In a lower window, such as a phone held sideways, the queue opens fully. */
private val OPENING_MIN_WINDOW = 600.dp

private val FooterTileWidth = 132.dp
private val SearchButtonSize = 44.dp
private val FooterFade = 12.dp
private val FooterGap = 8.dp
private val FooterBottom = 6.dp

/** The play queue, which opens as a sheet over the page that is shown. */
object QueueSheetState {
    var visible by mutableStateOf(false)
        private set

    fun open() {
        SearchOverlay.sheetOpening()
        visible = true
    }

    fun close() {
        visible = false
    }
}

/** Draws the sheet opened through [QueueSheetState]. Placed once in the App shell. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheetHost() {
    if (!QueueSheetState.visible) return
    val peek = remember { SheetPeek(slidesIn = true) }
    val window = LocalWindowInfo.current.containerSize.height
    peek.heightPx = if (window < with(LocalDensity.current) { OPENING_MIN_WINDOW.toPx() }) 0f else window * OPENING_PART
    AppModalBottomSheet(
        onDismissRequest = QueueSheetState::close,
        containerColor = QueueSheetColor,
        contentColor = Color.White,
        shape = MenuSheetShape,
        scrimColor = QueueScrim,
        dragHandle = { MenuSheetHandle(below = 8.dp, color = QueueHandle) },
        peek = peek,
    ) {
        Box(Modifier.fillMaxWidth().belowStatusBar()) { QueueContent(peek) }
    }
}

/** Fills the height that is left when the sheet ends beneath the status bar. */
@Composable
private fun Modifier.belowStatusBar(): Modifier {
    val statusBar = WindowInsets.statusBars
    return layout { measurable, constraints ->
        val height = (constraints.maxHeight - statusBar.getTop(this)).coerceAtLeast(0)
        val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
        layout(placeable.width, height) { placeable.place(0, 0) }
    }
}

@Composable
private fun QueueContent(peek: SheetPeek) {
    val context = LocalContext.current
    val vm: PlayerViewModel = hiltViewModel()
    val queue = vm.queue.value
    val currentId = vm.currentSongId.value
    val playing = vm.currentSongPlayingState.value
    val spotifyShuffle = SpotifyWebPlayer.canUseSpotifyShuffle
    val shuffleOn = if (spotifyShuffle) SpotifyWebPlayer.displayedSpotifyShuffleMode.isEnabled() else vm.shuffleState.value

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
        if (song == null || song.id != entry.song?.id) break
        manualRows += QueueRow(song, entry.ticket, cursor)
        cursor++
    }
    val contextRows = if (index < 0) emptyList() else queue.drop(cursor).mapIndexed { i, song -> QueueRow(song, 0L, cursor + i) }

    var editing by remember { mutableStateOf(false) }
    val selected = remember { mutableStateListOf<String>() }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val accent = Color(AppPalette.toArgb())

    fun closeSearch() {
        searching = false
        query = ""
    }

    Column(Modifier.fillMaxSize()) {
        QueueHeader(
            contextTitle = PlayerContextLink.title(vm.currentSongAlbum.value),
            editing = editing,
            onSearch = {
                if (searching) {
                    closeSearch()
                } else {
                    // The keyboard needs the room beneath the rows, so the sheet takes its full height.
                    peek.raise()
                    searching = true
                }
            },
            onEdit = {
                editing = !editing
                selected.clear()
                closeSearch()
            },
        )
        if (searching) QueueSearchField(query, onQuery = { query = it }, onClose = ::closeSearch)

        // Reordering: the row being dragged, how far it has moved, and its section's working order.
        var draggingKey by remember { mutableStateOf<String?>(null) }
        var dragOffset by remember { mutableFloatStateOf(0f) }
        val rowHeight = with(LocalDensity.current) { queueRowHeight().toPx() }
        val manualOrder = remember(manualRows.map { it.key }) { mutableStateListOf<QueueRow>().apply { addAll(manualRows) } }
        val contextOrder = remember(contextRows.map { it.key }) { mutableStateListOf<QueueRow>().apply { addAll(contextRows) } }
        val allSongs = remember(current, manualRows, contextRows) {
            listOfNotNull(current) + manualRows.map { it.song } + contextRows.map { it.song }
        }
        val offlineUnavailable = rememberOfflineUnavailableTrackIds(allSongs)
        // While a search is typed, only matching rows show and reordering is off, because a
        // drag across hidden rows would not show where the song lands.
        val filtering = searching && query.isNotBlank()
        val manualShown = if (filtering) manualOrder.filter { QueueTools.matches(it.song, query) } else manualOrder
        val contextShown = if (filtering) contextOrder.filter { QueueTools.matches(it.song, query) } else contextOrder
        val currentShown = current != null && (!filtering || QueueTools.matches(current, query))

        /** Moves [row] to place [to] of its section. */
        fun moveTo(row: QueueRow, to: Int) {
            val from = if (row.ticket > 0) manualRows.indexOfFirst { it.key == row.key } else contextRows.indexOfFirst { it.key == row.key }
            if (from < 0 || to < 0 || from == to) return
            if (row.ticket > 0) {
                PlaybackQueue.moveManual(row.ticket, to)
            } else {
                QueueActions.moveUpcoming(contextRows[from].position, contextRows[to].position)
            }
            version++
        }

        fun dragHandle(row: QueueRow, list: MutableList<QueueRow>): Modifier? = if (filtering) null else Modifier.pointerInput(row.key, manualRows, contextRows) {
            detectDragGestures(
                onDragStart = { draggingKey = row.key; dragOffset = 0f },
                onDragEnd = {
                    draggingKey = null
                    dragOffset = 0f
                    moveTo(row, list.indexOfFirst { it.key == row.key })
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
        }.semantics {
            customActions = queueMoves(list.indexOfFirst { it.key == row.key }, list.size) { to -> moveTo(row, to) }
        }

        @Composable
        fun UpcomingRow(row: QueueRow, list: MutableList<QueueRow>, onPlay: () -> Unit) {
            val checked = row.key in selected
            QueueUpcomingRow(
                song = row.song,
                checked = checked.takeIf { editing },
                lifted = if (draggingKey == row.key) dragOffset else null,
                handle = dragHandle(row, list),
                offlineUnavailable = row.song.id in offlineUnavailable,
            ) {
                when {
                    !editing -> onPlay()
                    checked -> selected.remove(row.key)
                    else -> selected.add(row.key)
                }
            }
        }

        val listState = rememberLazyListState()
        // The first match is shown, also when the rows were scrolled before the search.
        LaunchedEffect(query) { if (filtering) listState.scrollToItem(0) }
        Box(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize(), listState, contentPadding = PaddingValues(bottom = FooterFade + FooterGap + iconTileHeight() + FooterBottom)) {
                if (current != null && currentShown) {
                    item(key = "now") {
                        QueueTrackRow(song = current, titleColor = accent, playing = playing) { PlayPause(playing) }
                    }
                }
                if (manualShown.isNotEmpty()) {
                    item(key = "manual-head") {
                        QueueSection(Lang.t("Next in queue")) {
                            if (!filtering) QueueSectionAction("Clear queue") { PlaybackQueue.clearManual(); version++ }
                        }
                    }
                    items(manualShown, key = { it.key }) { row ->
                        UpcomingRow(row, manualOrder) { PlaybackQueue.playManual(row.ticket) }
                    }
                }
                if (contextShown.isNotEmpty()) {
                    item(key = "context-head") {
                        val from = PlayerContextLink.title(vm.currentSongAlbum.value, contextShown.first().song.id).ifBlank { Lang.t("your music") }
                        QueueSection(Lang.format(if (shuffleOn) "Shuffling from: {}" else "Next from: {}", from), shuffled = shuffleOn)
                    }
                    items(contextShown, key = { it.key }) { row ->
                        UpcomingRow(row, contextOrder) {
                            vm.updateSongState(row.song.coverUri, row.song.title, row.song.singer, true, row.song.id, row.position, row.song.album)
                            // A queue row tap is the listener's choice (see SongPlayer.playSong).
                            SongPlayer.markNextPlayOrigin("user")
                            SongPlayer.playSong(row.song.url, context)
                        }
                    }
                }
                if (filtering && !currentShown && manualShown.isEmpty() && contextShown.isEmpty()) {
                    item(key = "no-match") { NoMatch(query.trim()) }
                }
                if (current == null) {
                    item(key = "empty") {
                        Text(
                            "Nothing is playing.\nPick a song to start.",
                            color = QueueMuted,
                            fontSize = 15.sp,
                            modifier = Modifier.fillMaxWidth().padding(32.dp),
                        )
                    }
                }
            }
            // The footer stays at the bottom of the screen while the sheet is lower than its full height.
            QueueFooter(Modifier.align(Alignment.BottomCenter).graphicsLayer { translationY = -peek.loweredPx }) {
                if (editing) {
                    SheetTile(
                        label = if (selected.isEmpty()) "Select songs to remove" else "Remove ${selected.size}",
                        active = selected.isNotEmpty(),
                        accent = accent,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (selected.isEmpty()) return@SheetTile
                        val chosen = selected.toSet()
                        // Songs added by hand by ticket; context rows from the end so positions stay valid.
                        manualRows.filter { it.key in chosen }.forEach { PlaybackQueue.removeManual(it.ticket) }
                        contextRows.filter { it.key in chosen }.sortedByDescending { it.position }.forEach {
                            QueueActions.removeUpcoming(it.song, it.position)
                        }
                        selected.clear()
                        version++
                    }
                } else {
                    SheetTile("Shuffle", shuffleOn, accent, Modifier.width(FooterTileWidth).choice(shuffleOn), painterResource(R.drawable.ic_player_shuffle)) {
                        if (spotifyShuffle) {
                            if (vm.shuffleState.value) vm.updateShuffleState(false)
                            SpotifyWebPlayer.setSpotifyShuffleMode(if (shuffleOn) SpotifyShuffleMode.OFF else SpotifyShuffleMode.SHUFFLE)
                        } else {
                            vm.updateShuffleState(!shuffleOn)
                        }
                        version++
                    }
                    TimerTile(accent)
                }
            }
        }
    }
}

/**
 * The title, what is playing, and the buttons for searching and editing. The title gets smaller next
 * to the buttons; where it has no room at its smallest size, as with large text on a small phone, the
 * buttons stand beneath it.
 */
@Composable
internal fun QueueHeader(contextTitle: String, editing: Boolean, onSearch: () -> Unit, onEdit: () -> Unit) {
    val name = Lang.t("Queue")
    val action = Lang.t(if (editing) "Done" else "Edit")
    val title = LocalTextStyle.current.copy(color = Color.White, lineHeight = 26.sp, fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
        val beside = with(LocalDensity.current) {
            val buttons = (if (editing) 0.dp else SearchButtonSize + 4.dp) + 32.dp +
                measurer.measure(action, title.copy(fontSize = 13.sp)).size.width.toDp()
            val smallest = title.copy(fontSize = 12.sp / fontScale.coerceAtLeast(1f))
            measurer.measure(name, smallest, maxLines = 1).size.width.toDp() <= maxWidth - buttons - 8.dp
        }
        if (beside) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                QueueTitle(name, contextTitle, title, Modifier.weight(1f).padding(end = 8.dp))
                QueueButtons(action, editing, onSearch, onEdit)
            }
        } else {
            Column {
                QueueTitle(name, contextTitle, title)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.align(Alignment.End).padding(top = 4.dp)) {
                    QueueButtons(action, editing, onSearch, onEdit)
                }
            }
        }
    }
}

@Composable
private fun QueueTitle(name: String, contextTitle: String, style: TextStyle, modifier: Modifier = Modifier) {
    Column(modifier) {
        BasicText(
            name,
            maxLines = 1,
            autoSize = shrinkingFrom(22.sp, 12.sp, step = 1.sp),
            style = style,
            modifier = Modifier.semantics { heading() },
        )
        if (contextTitle.isNotBlank()) {
            Text(playingLine(contextTitle), color = QueueMuted, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun QueueButtons(action: String, editing: Boolean, onSearch: () -> Unit, onEdit: () -> Unit) {
    if (!editing) {
        val label = Lang.t("Search the queue")
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(end = 4.dp)
                .size(SearchButtonSize)
                .clip(CircleShape)
                .clickable(onClick = onSearch)
                .semantics { contentDescription = label },
        ) { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(24.dp)) }
    }
    Text(
        action,
        color = if (editing) Color.Black else Color.White,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .clip(CircleShape)
            .background(if (editing) Color.White else QueueTileColor)
            .clickable(onClick = onEdit)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** "Playing [title]" with the title in white, wherever the language puts it. */
private fun playingLine(title: String) = buildAnnotatedString {
    val shown = Lang.t(Lang.name(title))
    val line = Lang.format("Playing {}", title)
    append(line)
    val start = line.lastIndexOf(shown)
    if (start >= 0) addStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.Medium), start, start + shown.length)
}

/** The search field shown under the header. It takes focus when it opens. */
@Composable
private fun QueueSearchField(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(QueueTileColor)
            .padding(start = 14.dp, end = 4.dp),
    ) {
        Icon(Icons.Default.Search, contentDescription = null, tint = QueueMuted, modifier = Modifier.size(20.dp))
        Box(modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 14.dp)) {
            if (query.isEmpty()) {
                Text(Lang.t("Search the queue"), color = QueueMuted, fontSize = 15.sp, maxLines = 1)
            }
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontFamily = AppSans, fontSize = 15.sp),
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
            Icon(Icons.Default.Close, contentDescription = Lang.t("Close search"), tint = QueueMuted, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun NoMatch(query: String) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp),
    ) {
        Icon(Icons.Default.Search, contentDescription = null, tint = QueueMuted, modifier = Modifier.size(36.dp))
        Text(
            Lang.format("No songs in the queue match “{}”", query),
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

@Composable
private fun PlayPause(playing: Boolean) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .padding(end = 16.dp)
            .size(32.dp)
            .clip(CircleShape)
            .background(Color.White)
            .clickable { SongPlayer.togglePlayback() },
    ) {
        Icon(
            painter = painterResource(if (playing) R.drawable.ic_playing else R.drawable.play_svgrepo_com),
            contentDescription = if (playing) "Pause" else "Play",
            tint = Color.Black,
            modifier = Modifier.size(14.dp),
        )
    }
}

/** The tiles at the bottom. The rows fade out beneath its upper edge. */
@Composable
private fun QueueFooter(modifier: Modifier, tiles: @Composable RowScope.() -> Unit) {
    val navigationBar = WindowInsets.navigationBars.getBottom(LocalDensity.current)
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                val fade = FooterFade.toPx()
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, QueueSheetColor), endY = fade), size = Size(size.width, fade))
                // The rows reach further down than the footer while the sheet is low.
                drawRect(QueueSheetColor, Offset(0f, fade), Size(size.width, size.height - fade + navigationBar))
            }
            .padding(start = 16.dp, end = 16.dp, top = FooterFade + FooterGap, bottom = FooterBottom),
        content = tiles,
    )
}

/** Opens the sleep timer and shows the time that is left. */
@Composable
private fun TimerTile(accent: Color) {
    var open by remember { mutableStateOf(false) }
    var mode by remember { mutableIntStateOf(SleepTimer.mode()) }
    var left by remember { mutableLongStateOf(SleepTimer.remainingMs()) }
    LaunchedEffect(open) {
        mode = SleepTimer.mode()
        left = SleepTimer.remainingMs()
        while (mode != SleepTimer.OFF) {
            visibleDelay(1_000L)
            mode = SleepTimer.mode()
            left = SleepTimer.remainingMs()
        }
    }
    val label = when (mode) {
        SleepTimer.MINUTES -> SleepTimer.clock(left)
        SleepTimer.END_OF_SONG -> "End of song"
        else -> "Timer"
    }
    SheetTile(label, mode != SleepTimer.OFF, accent, Modifier.width(FooterTileWidth), rememberVectorPainter(MenuGlyphs.Timer)) { open = true }
    if (open) SleepTimerSheet(onDismiss = { open = false })
}
