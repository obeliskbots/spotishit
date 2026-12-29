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
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.di.PhoneList
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.di.SongPlayer
import com.music.spotui.library.FindText
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.insidePage
import java.util.Locale

/**
 * The colours of a list page that has no cover (Liked Songs, Downloaded, Cached): the header's
 * gradient starts at [top] under the status bar and fades into the page background; once the
 * header has scrolled under the top bar the bar fills from [barTop] to [barBottom].
 */
internal class CollectionLook(val top: Color, val barTop: Color, val barBottom: Color) {
    /** The palette the shared top bar and find row read. */
    val palette = CoverPaletteColors(top, barBottom, top)

    /** The bar's backdrop once the header is under it. */
    val bar: Pair<Color, Color> get() = barTop to barBottom
}

/** The look of Downloaded: a green that matches the download marks. */
internal val DownloadedLook = CollectionLook(Color(0xFF1C5B3A), Color(0xFF1B5537), Color(0xFF183224))

/** The look of Cached: an amber that matches the lightning mark of its Library row. */
internal val CachedLook = CollectionLook(Color(0xFF6B4612), Color(0xFF654211), Color(0xFF36260F))

/** How far down a header's gradient reaches the page background, as on the official app's Liked Songs. */
private val COLLECTION_GRADIENT = 206.dp

/**
 * The header of a list page without a cover, laid out after the official app's Liked Songs: the
 * gradient from the top of the screen into the page background, the title and [countText] under
 * the back control's row, the [controls] row and the tool chips. The title fades out on its way to
 * the top bar through [collapse]. The header folds away while the find field above it is in use.
 * [details] stand between the count and the controls.
 */
@Composable
internal fun CollectionHeader(
    collapse: PlaylistCollapse,
    title: String,
    countText: String,
    look: CollectionLook,
    tools: List<PlaylistTool>,
    toolScroll: ScrollState,
    onCountClick: (() -> Unit)? = null,
    details: (@Composable () -> Unit)? = null,
    controls: @Composable () -> Unit,
) {
    val background = pageBackground()
    // While the find field above the header is in use the header folds away, as a playlist's
    // does, so the matching songs start right under the field.
    val folded = PlaylistFindState.isActive()
    Column(
        Modifier
            .acrossPage()
            .fillMaxWidth()
            .then(if (folded) Modifier.height(0.dp).clipToBounds() else Modifier)
            .collapseHeader(collapse),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .drawWithCache {
                    val end = COLLECTION_GRADIENT.toPx().coerceAtMost(size.height)
                    val brush = Brush.verticalGradient(listOf(look.top, background), startY = 0f, endY = end)
                    onDrawBehind { drawRect(brush) }
                }
                .insidePage()
                .statusBarsPadding(),
        ) {
            // The top bar draws the back control in the row above the title (PlaylistTopBar).
            Spacer(Modifier.height(60.dp))
            Text(
                text = title,
                // With no cover, the title is the header's first element and fades out on its way to the bar.
                modifier = Modifier.padding(horizontal = 16.dp).collapsingTitle(collapse, lead = true),
                color = ZiroTextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                lineHeight = 28.sp,
            )
            Text(
                text = countText,
                modifier = Modifier
                    .padding(start = 16.dp, top = 5.dp)
                    .then(if (onCountClick != null) Modifier.clickable(onClick = onCountClick) else Modifier),
                color = ZiroTextSecondary,
                fontSize = 14.sp,
            )
            if (details != null) Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp)) { details() }
            Spacer(Modifier.height(8.dp))
            controls()
        }
        PlaylistToolChips(
            tools,
            Modifier.insidePage().padding(top = 16.dp, bottom = 10.dp).collapseTools(collapse),
            scroll = toolScroll,
        )
    }
}

/**
 * One song of a list kept on the phone, with what its sort orders and filter need: [key] is
 * unique in the list (the file path of a download), [extension] names the extension the copy came
 * from (null when it is not known), [quality] ranks the copy (higher is better), [addedAt] is when
 * it was kept (larger is newer, 0 when unknown), and [detail] is the row's source and quality line.
 */
internal data class LocalEntry(
    val song: SongsModel,
    val key: String,
    val extension: String?,
    val quality: Int,
    val sizeBytes: Long,
    val addedAt: Long,
    val detail: AnnotatedString?,
)

/** The orders a list kept on the phone can be sorted by, with the direction each starts in. */
internal enum class LocalSortField(val label: String, val defaultDescending: Boolean) {
    RECENT("Recently added", true),
    TITLE("Title", false),
    ARTIST("Artist", false),
    ALBUM("Album", false),
    EXTENSION("Extension", false),
    QUALITY("Quality", true),
    SIZE("Size", true),
    DURATION("Duration", false),
}

/** A sort choice of a list kept on the phone: a [field] and whether it runs [descending]. */
internal data class LocalSort(val field: LocalSortField, val descending: Boolean = field.defaultDescending) {
    /** The short label of the Sort chip. */
    fun label(): String = Lang.t(field.label) + if (descending) " ↓" else " ↑"

    /** What the direction means for this field, shown in the sort sheet. */
    fun directionText(): String = when (field) {
        LocalSortField.RECENT -> if (descending) "Newest first" else "Oldest first"
        LocalSortField.QUALITY -> if (descending) "Best first" else "Lowest first"
        LocalSortField.SIZE -> if (descending) "Largest first" else "Smallest first"
        LocalSortField.DURATION -> if (descending) "Longest first" else "Shortest first"
        else -> if (descending) "Z to A" else "A to Z"
    }
}

/** Remembers the sort choice of each list kept on the phone, beside the playlists' choices. */
internal object LocalSortStore {
    private const val PREFS = "spotishit_playlist_sort"

    /** Returns the sort saved for the list [id], or Recently added. */
    fun load(context: Context, id: String): LocalSort {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("local:$id", null)
        val parts = stored?.split(":").orEmpty()
        val field = LocalSortField.entries.firstOrNull { it.name == parts.getOrNull(0) } ?: return LocalSort(LocalSortField.RECENT)
        return LocalSort(field, descending = parts.getOrNull(1) == "DESC")
    }

    /** Saves [sort] for the list [id]. */
    fun save(context: Context, id: String, sort: LocalSort) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("local:$id", sort.field.name + if (sort.descending) ":DESC" else ":ASC")
            .apply()
    }
}

/**
 * Orders [entries] by [sort]. Text compares without regard to case; ties fall back to the title,
 * then to the list's own order, since the sort is stable. Songs whose extension is not known
 * follow the others in both directions.
 */
internal fun sortLocalEntries(entries: List<LocalEntry>, sort: LocalSort): List<LocalEntry> {
    val title = compareBy<LocalEntry> { it.song.title.lowercase(Locale.ROOT) }
    if (sort.field == LocalSortField.EXTENSION) {
        val (known, unknown) = entries.partition { it.extension != null }
        val byName = compareBy<LocalEntry> { it.extension.orEmpty().lowercase(Locale.ROOT) }
        val ordered = known.sortedWith((if (sort.descending) byName.reversed() else byName).then(title))
        return ordered + unknown.sortedWith(title)
    }
    val primary: Comparator<LocalEntry> = when (sort.field) {
        LocalSortField.RECENT -> compareBy { it.addedAt }
        LocalSortField.TITLE -> title
        LocalSortField.ARTIST -> compareBy { it.song.singer.lowercase(Locale.ROOT) }
        LocalSortField.ALBUM -> compareBy { it.song.album.lowercase(Locale.ROOT) }
        LocalSortField.QUALITY -> compareBy { it.quality }
        LocalSortField.SIZE -> compareBy { it.sizeBytes }
        LocalSortField.DURATION -> compareBy { it.song.durationMs }
        LocalSortField.EXTENSION -> error("handled above")
    }
    return entries.sortedWith((if (sort.descending) primary.reversed() else primary).then(title))
}

/** Keeps the entries whose title, artists or album contain every word of [query], as [FindText] compares. */
internal fun filterLocalEntries(entries: List<LocalEntry>, query: String): List<LocalEntry> {
    if (query.isBlank()) return entries
    val find = FindText(query)
    return entries.filter { find.wordsIn(it.song.title + " " + it.song.singer + " " + it.song.album) }
}

/** The extensions of [entries] with their song counts, most songs first; unknown ones are left out. */
internal fun extensionCounts(entries: List<LocalEntry>): List<Pair<String, Int>> =
    entries.mapNotNull { it.extension }.groupingBy { it }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase(Locale.ROOT) })
        .map { it.key to it.value }

/** The Sort by sheet of a list kept on the phone, offering [fields]. */
@Composable
internal fun LocalSortSheet(
    fields: List<LocalSortField>,
    current: LocalSort,
    onSelect: (LocalSort) -> Unit,
    onDismiss: () -> Unit,
) {
    SortBySheet(
        rows = fields.map { field ->
            val selected = current.field == field
            val next = if (selected) current.copy(descending = !current.descending) else LocalSort(field)
            SortSheetRow(field.label, selected, if (selected) current.directionText() else null, if (selected) current.descending else null) { onSelect(next) }
        },
        onDismiss = onDismiss,
    )
}

/** The value of the extension filter that keeps the songs whose extension is not known. */
internal const val UNKNOWN_EXTENSION = "\u0000unknown"

/**
 * The sheet of the Extension chip: every extension that provided songs to the list, with how many,
 * and All at the top; the chosen one is checked. [unknownLabel] names the songs whose extension is
 * not known, listed last when there are any.
 */
@Composable
internal fun ExtensionFilterSheet(
    entries: List<LocalEntry>,
    current: String?,
    unknownLabel: String,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val unknown = entries.count { it.extension == null }
    val rows = buildList {
        add(SortSheetRow(Lang.t("All extensions"), current == null, entries.size.toString()) { onSelect(null) })
        extensionCounts(entries).forEach { (name, count) ->
            add(SortSheetRow(name, current == name, count.toString()) { onSelect(name) })
        }
        if (unknown > 0) add(SortSheetRow(unknownLabel, current == UNKNOWN_EXTENSION, unknown.toString()) { onSelect(UNKNOWN_EXTENSION) })
    }
    SortBySheet(rows = rows, onDismiss = onDismiss, title = Lang.t("Show songs from"))
}

/** Keeps the entries from the extension [filter] names, or all of them when it is null. */
internal fun byExtension(entries: List<LocalEntry>, filter: String?): List<LocalEntry> = when (filter) {
    null -> entries
    UNKNOWN_EXTENSION -> entries.filter { it.extension == null }
    else -> entries.filter { it.extension == filter }
}

/**
 * Plays a list kept on the phone. A current song that is playing pauses and a paused one resumes;
 * otherwise [songs] become the queue and playback starts at the first song, or at a random playable
 * one while shuffle is on, with [list] as the playing context.
 */
internal fun playOrToggleCollection(
    playerViewModel: PlayerViewModel,
    songs: List<SongsModel>,
    list: PhoneList,
    context: Context,
) {
    val current = songs.any { it.id == playerViewModel.currentSongId.value }
    val playing = playerViewModel.currentSongPlayingState.value
    when {
        current && playing -> SongPlayer.pause()
        current -> SongPlayer.play()
        songs.isNotEmpty() -> {
            val start = PlaybackTransitionGuard.startIndex(songs, PlaybackTransitionGuard.skipUnavailable()).coerceAtLeast(0)
            playCollectionFrom(playerViewModel, songs, start, list, context)
        }
    }
}

/** Makes [songs] the queue and plays the song at [index], with [list] as the playing context. */
internal fun playCollectionFrom(
    playerViewModel: PlayerViewModel,
    songs: List<SongsModel>,
    index: Int,
    list: PhoneList,
    context: Context,
) {
    val song = songs.getOrNull(index) ?: return
    SongPlayer.registerSongs(songs)
    playerViewModel.updateQueue(songs)
    playerViewModel.nameStartedList(list)
    SongPlayer.playChosen(song.url, context)
    playerViewModel.updateSongState(song.coverUri, song.title, song.singer, true, song.id, index, list.name)
}

/** "1 song" or "12 songs". */
internal fun songCount(count: Int): String =
    if (count == 1) Lang.t("1 song") else Lang.format("{} songs", count)
