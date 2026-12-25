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
package com.music.spotui.downloads

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.library.FindText
import com.music.spotui.queue.QueueTools
import com.music.spotui.stream.DownloadBatch
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.Tune
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.TrackDownloadMark
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlinx.coroutines.delay

/**
 * The songs of the download sheet below its options and filters. The list follows the first song on
 * its way until the listener scrolls it. A tap on a song opens its menu. [search] is what the listener
 * looks for, or null while the search is closed; it goes through the whole list.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SongList(
    batch: DownloadBatch,
    totals: DownloadTotals,
    sources: Map<String, DownloadSources.Source>,
    search: String?,
    onSearch: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = rememberLazyListState()
    var wanted by remember(batch) { mutableStateOf(DownloadFilter.ALL) }
    val counts by remember(batch, sources) {
        derivedStateOf {
            DownloadFilter.entries.associateWith { filter -> batch.items.count { filter.takes(batch.stageOf(it), sources[it.url]) } }
        }
    }
    // "All" alone would leave nothing to choose.
    val shown = counts.filterValues { it > 0 }.takeIf { it.size > 1 }.orEmpty()
    val filter = wanted.takeIf { counts[it] != 0 && search == null } ?: DownloadFilter.ALL
    val find = remember(search) { search?.takeIf(String::isNotBlank)?.let(::FindText) }
    val songs by remember(batch, sources, filter, find) {
        derivedStateOf {
            when {
                find != null -> batch.items.filter { QueueTools.matches(it.song, find) }
                filter == DownloadFilter.ALL -> batch.items
                else -> batch.items.filter { filter.takes(batch.stageOf(it), sources[it.url]) }
            }
        }
    }
    val options = if (search == null) downloadOptions(batch, totals) else emptyList()
    val filtered = batch.items.size > 1

    val firstRunning by remember(batch) { derivedStateOf { batch.items.indexOfFirst { batch.stageOf(it) == SongStage.RUNNING } } }
    val dragged by state.interactionSource.collectIsDraggedAsState()
    var follows by remember(batch) { mutableStateOf(true) }
    if (dragged) follows = false
    LaunchedEffect(firstRunning, follows, filter, search != null) {
        if (firstRunning < 0 || !follows || filter != DownloadFilter.ALL || search != null) return@LaunchedEffect
        // The song before it stands under the filters, which stay in place.
        val above = (if (options.isEmpty()) 0 else 1) + (if (filtered) 1 else 0)
        if (firstRunning > 1) state.animateScrollToItem(firstRunning - 1 + above)
    }

    var asked by remember(batch) { mutableStateOf<DownloadBatch.Item?>(null) }
    asked?.let { item -> DownloadFromSheet(batch, item, sources[item.url]) { asked = null } }
    val focus = LocalFocusManager.current
    BackHandler(enabled = search != null) { onSearch(null) }
    LaunchedEffect(find) { if (find != null) state.scrollToItem(0) }

    LazyColumn(
        state = state,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding() + 8.dp),
    ) {
        if (options.isNotEmpty()) item("options") { Column { options.forEach { it() } } }
        if (filtered) stickyHeader("filters") {
            if (search != null) SheetSearchField(search, onSearch) { onSearch(null) }
            else FilterRow(shown, filter, onSearch = { onSearch("") }) { wanted = it }
        }
        if (songs.isEmpty() && search != null) item("none") {
            DownloadText(Lang.format("No songs match ‘{}’", search.trim()), 14.sp, Modifier.padding(20.dp), ZiroTextSecondary, maxLines = 2)
        }
        items(songs, key = { it.url }) { item ->
            SongRow(batch, item, sources[item.url], Modifier.animateItem()) {
                focus.clearFocus()
                asked = item
            }
        }
    }
}

/**
 * A song on its way to the place of [board], in the list of the songs that are there. [percent] tells how
 * far it is while the board knows nothing about it. A tap shows the sheet of the list that it came with,
 * unless [onClick] is given.
 */
@Composable
internal fun SongOnItsWay(song: SongsModel, board: DownloadBoard, modifier: Modifier = Modifier, percent: Int = -1, onClick: (() -> Unit)? = null) {
    val context = LocalContext.current
    val row = board.row(song.url).value
    val progress = row?.progress ?: (percent / 100f)
    val list = DownloadPanel.runningList(board, song.url)
    val tapped = onClick ?: list?.let { { DownloadPanel.reopen(context, it) } }
    Row(
        modifier
            .fillMaxWidth()
            .then(if (tapped != null) Modifier.clickable(onClick = tapped) else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ResilientArtworkImage(
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)).background(ZiroSurfaceRaised),
            url = song.coverUri,
            compact = true,
        )
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            DownloadText(Lang.name(song.title), 16.sp, color = ZiroTextPrimary)
            Box(Modifier.padding(top = 2.dp)) {
                when (val work = row?.work) {
                    is DownloadBoard.Work.Waiting -> WaitingFor(work, STATE_SIZE)
                    is DownloadBoard.Work.InLine, DownloadBoard.Work.Offline ->
                        Clocked(STATE_SIZE) { DownloadText(heldUpText(work).orEmpty(), STATE_SIZE, color = ZiroTextSecondary) }
                    null -> DownloadText(
                        if (percent > 0) "$percent%" else Lang.t(if (percent == SongPlayer.WAITING) "Waiting" else "Starting"),
                        STATE_SIZE, color = ZiroTextSecondary,
                    )
                    else -> DownloadText(runningText(row, upgrading = false), STATE_SIZE, color = ZiroTextSecondary)
                }
            }
            ThinBar(progress, Modifier.fillMaxWidth().padding(top = 6.dp), height = 2.dp, color = ZiroRed)
        }
    }
}

/** One song: its cover, its title and what is done for it. */
@Composable
private fun SongRow(
    batch: DownloadBatch,
    item: DownloadBatch.Item,
    source: DownloadSources.Source?,
    modifier: Modifier,
    onMenu: () -> Unit,
) {
    val stage = batch.stageOf(item)
    Row(
        modifier
            .fillMaxWidth()
            .clickable(onClickLabel = Lang.t("Download from"), role = Role.Button, onClick = onMenu)
            .heightIn(min = 64.dp)
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ResilientArtworkImage(
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)).background(ZiroSurfaceRaised),
            url = item.song.coverUri,
            compact = true,
        )
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            DownloadText(Lang.name(item.song.title), 16.sp, color = ZiroTextPrimary)
            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (stage == SongStage.QUEUED || stage == SongStage.RUNNING || stage == SongStage.SAVED) {
                    TrackDownloadMark(item.url, item.saved, Modifier.padding(end = 6.dp), size = 16.dp, board = batch.place.board)
                }
                SongState(batch, item, stage, source)
            }
        }
        if (item.status == DownloadBatch.Status.FAILED) RowButton(Icons.Filled.Refresh, "Retry", ZiroTextPrimary) { batch.retry(item) }
        RowButton(Icons.Filled.MoreVert, "More options", ZiroTextSecondary, onMenu)
    }
}

/** The line under the title of [item]: the source at work with its share, the wait for it, the saved file or the reason of a failure. */
@Composable
private fun SongState(batch: DownloadBatch, item: DownloadBatch.Item, stage: SongStage, source: DownloadSources.Source?) {
    val row = batch.place.board.row(item.url).value
    val note = item.note
    if (item.removing) return DownloadText(Lang.t("Removing…"), STATE_SIZE, color = ZiroTextSecondary)
    when (stage) {
        SongStage.RUNNING -> DownloadText(runningText(row, item.upgrading), STATE_SIZE, color = ZiroTextSecondary)
        SongStage.WAITING -> {
            val idle = batch.place.board.idle(item.url)
            if (idle is DownloadBoard.Work.Waiting) return WaitingFor(idle, STATE_SIZE)
            val text = heldUpText(idle) ?: Lang.t(item.reason ?: item.error.orEmpty())
            Clocked(STATE_SIZE) { DownloadText(text, STATE_SIZE, color = ZiroTextSecondary, maxLines = REASON_LINES) }
        }
        SongStage.FAILED -> DownloadText(Lang.t(item.error ?: "Failed"), STATE_SIZE, color = DownloadColors.Danger, maxLines = REASON_LINES)
        SongStage.SAVED -> when {
            note != null -> DownloadText(Lang.t(note), STATE_SIZE, color = ZiroTextSecondary, maxLines = 2)
            source != null -> DownloadText(sourceLine(source, ZiroTextPrimary), STATE_SIZE, color = ZiroTextSecondary)
            else -> DownloadText(Lang.name(item.song.singer), STATE_SIZE, color = ZiroTextSecondary)
        }
        SongStage.QUEUED, SongStage.NOT_SAVED -> DownloadText(Lang.name(item.song.singer), STATE_SIZE, color = ZiroTextSecondary)
    }
}

private val STATE_SIZE = 13.5.sp

/** The lines that the reason of a failure may take, which is enough for large texts on a small phone. */
private const val REASON_LINES = 6

/** What is done for a song that is on its way: "Asking Qobuz", then "Qobuz · Lossless · 43%", and "Uploading · 80%" on the way to Drive. */
private fun runningText(row: DownloadBoard.Row?, upgrading: Boolean): String {
    val percent = row?.progress?.takeIf { it > 0f }?.let { " · ${(it * 100).toInt()}%" }.orEmpty()
    return when (val work = row?.work) {
        is DownloadBoard.Work.From -> when {
            percent.isEmpty() -> Lang.format("Asking {}", work.source)
            work.lossless -> work.source + " · " + Lang.t("Lossless") + percent
            else -> work.source + percent
        }
        DownloadBoard.Work.Saving -> Lang.t("Saving")
        DownloadBoard.Work.Sending -> Lang.t("Uploading") + percent
        else -> Lang.t(if (upgrading) "Finding lossless…" else "Finding…") + percent
    }
}

/** What a song waits for when nobody knows how long: its turn at a source, or a connection. Null when it does neither. */
private fun heldUpText(work: DownloadBoard.Work?): String? = when (work) {
    is DownloadBoard.Work.InLine -> listOfNotNull(work.source, Lang.t("Waiting")).joinToString(" · ")
    DownloadBoard.Work.Offline -> Lang.t("You're offline")
    else -> null
}

/** The source of [wait] with the time until it is asked again. */
@Composable
internal fun WaitingFor(wait: DownloadBoard.Work.Waiting, size: TextUnit, modifier: Modifier = Modifier) =
    Clocked(size, modifier) { DownloadText(wait.source + " · " + timeUntil(wait.untilMs), size, color = ZiroTextSecondary) }

/** [content] after a small clock. */
@Composable
private fun Clocked(size: TextUnit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(MenuGlyphs.Timer, contentDescription = Lang.t("Waiting"), Modifier.padding(end = 5.dp).size((size.value + 2.5f).dp), ZiroTextSecondary)
        content()
    }
}

/** The time until [atMs] as "1:05" or "2:01:05", which counts down while it is on the screen. */
@Composable
internal fun timeUntil(atMs: Long): String {
    var now by remember(atMs) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(atMs) {
        while (now < atMs) {
            delay(1_000L - (atMs - now + 999L) % 1_000L + 1L)
            // No frame comes while the display is off, so the count rests until somebody can see it.
            withFrameMillis { }
            now = System.currentTimeMillis()
        }
    }
    return Tune.clock((atMs - now + 999L).coerceAtLeast(0L))
}

/** A 44 dp round control at the end of a song, named [label] for screen readers. */
@Composable
private fun RowButton(icon: ImageVector, label: String, tint: Color, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
    ) { Icon(icon, Lang.t(label), Modifier.size(22.dp), tint) }
}
