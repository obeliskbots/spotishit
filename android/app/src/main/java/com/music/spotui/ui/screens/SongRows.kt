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

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.library.FindText
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * The list keys of [songs]: each song's id, numbered when a song appears more than once. A key
 * stays with its song when another row is added or removed, so the rows below glide to their new
 * place instead of being drawn anew. [arrangement] names the order and search of the list; another
 * arrangement gives every row a new key, so the list keeps its place instead of following a song.
 */
internal fun songRowKeys(songs: List<SongsModel>, arrangement: String) = SongRowKeys(songs, arrangement)

/** The keys of [songRowKeys]. Each is made when it is asked for: a list shows a few of its rows. */
internal class SongRowKeys(private val songs: List<SongsModel>, private val arrangement: String) : AbstractList<String>() {
    /** For each row, how many times its song appears up to and including that row. */
    private val copies = IntArray(songs.size)

    init {
        val counts = HashMap<String, Int>(songs.size * 2)
        for (row in songs.indices) copies[row] = counts.merge(id(row), 1, Int::plus) ?: 1
    }

    override val size: Int get() = songs.size

    override fun get(index: Int): String = "$arrangement:${id(index)}:${copies[index]}"

    /** Whether the first rows are those of [before], in the same order. */
    fun beginWith(before: SongRowKeys): Boolean =
        size >= before.size && arrangement == before.arrangement && before.songs.indices.all { id(it) == before.id(it) }

    private fun id(row: Int): String = songs[row].run { spotifyTrackId.ifBlank { id.toString() } }
}

/** The rows that the search field of a page leaves in its list. The queue uses the full list. */
internal class FilteredRows(val songs: List<SongsModel>, val keys: SongRowKeys, val glide: RowGlide)

/** The rows of [songs] that [query] leaves. [arrangement] names their order, as for [songRowKeys]. */
@Composable
internal fun rememberFilteredRows(songs: List<SongsModel>, arrangement: String, query: String): FilteredRows {
    val shown = remember(songs, query) {
        if (query.isBlank()) {
            songs
        } else {
            val find = FindText(query)
            songs.filter { find.isIn(it.title, it.singer) }
        }
    }
    val keys = remember(shown, arrangement, query) { songRowKeys(shown, "$arrangement/$query") }
    val glide = rememberRowGlide(keys)
    return remember(keys, glide) { FilteredRows(shown, keys, glide) }
}

/** Says that no song matches [query], as the row [key] of a list. */
internal fun LazyListScope.noMatches(query: String, key: String) = item(key = key) {
    Text(
        text = Lang.format("No songs match ‘{}’", query),
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 28.dp),
        color = ZiroTextSecondary,
        fontSize = 14.sp,
    )
}

/**
 * Whether the rows of a list glide to their new places now. Only a song that joined or left the
 * list makes them glide. The parts above the rows also change their height while the list is
 * scrolled (the find field opens and closes, the header folds), and the rows then have to move
 * together with them at once.
 */
internal class RowGlide(private var keys: SongRowKeys) {
    var on by mutableStateOf(false)
        private set

    /** Takes the row keys of this composition; a change of them turns gliding on. */
    fun note(now: SongRowKeys) {
        if (now === keys) return
        val before = keys
        keys = now
        // Rows added below the others (the next page of a long list) move nothing.
        if (!now.beginWith(before)) on = true
    }

    fun end() {
        on = false
    }
}

/** The [RowGlide] of a list with these [rowKeys]. */
@Composable
internal fun rememberRowGlide(rowKeys: SongRowKeys): RowGlide {
    val glide = remember { RowGlide(rowKeys) }
    glide.note(rowKeys)
    LaunchedEffect(rowKeys, glide.on) {
        if (!glide.on) return@LaunchedEffect
        delay(ROW_GLIDE_MS + 100L)
        glide.end()
    }
    return glide
}

private const val ROW_GLIDE_MS = 300L

/** How a track row moves when a song joins or leaves its list: it fades out and the rest close up. */
internal fun LazyItemScope.trackRowMotion(glide: RowGlide): Modifier = Modifier.animateItem(
    fadeInSpec = null,
    fadeOutSpec = tween(140),
    placementSpec = if (glide.on) {
        tween(ROW_GLIDE_MS.toInt(), easing = FastOutSlowInEasing)
    } else {
        null
    },
)

/**
 * The soft card behind a checked row in Select mode, inset 8 dp from the screen edges. A row
 * whose neighbour above or below is checked too drops those corners, so a run of checked rows
 * reads as one card.
 */
internal fun Modifier.checkedCard(above: Boolean, below: Boolean): Modifier = drawBehind {
    val inset = 8.dp.toPx()
    val radius = 8.dp.toPx()
    val top = CornerRadius(if (above) 0f else radius)
    val bottom = CornerRadius(if (below) 0f else radius)
    val card = RoundRect(
        left = inset,
        top = 0f,
        right = size.width - inset,
        bottom = size.height,
        topLeftCornerRadius = top,
        topRightCornerRadius = top,
        bottomRightCornerRadius = bottom,
        bottomLeftCornerRadius = bottom,
    )
    drawPath(Path().apply { addRoundRect(card) }, ZiroSurface)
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
