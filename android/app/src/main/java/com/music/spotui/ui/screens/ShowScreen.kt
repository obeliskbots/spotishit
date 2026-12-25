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
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.modes.AppModes
import com.music.spotui.podcast.EpisodeDownloadButton
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.PodcastExtras
import com.music.spotui.podcast.PodcastProgress
import com.music.spotui.podcast.rememberDownloadedEpisodes
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.DateText
import com.music.spotui.ui.components.ArtworkSkeleton
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.SongSwipeRow
import com.music.spotui.ui.components.artworkSkeleton
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.navigation.audiobookRoute
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.ShowViewModel
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal enum class EpisodeFilter { ALL, UNPLAYED, STARTED }

/** Which episodes of a show the list has, and in which order. */
internal class EpisodeOrder(private val context: Context, filter: MutableState<EpisodeFilter>) {
    var filter by filter
    var unplayedFirst by mutableStateOf(PodcastExtras.unplayedFirst(context))
        private set

    /** The choice is remembered for every show. */
    fun switchUnplayedFirst() {
        unplayedFirst = !unplayedFirst
        PodcastExtras.setUnplayedFirst(context, unplayedFirst)
    }

    /** The rows of [episodes], whose progress is [progress]. */
    fun of(episodes: List<EpisodeInfo>, progress: Map<String, PodcastProgress.Entry?>): List<EpisodeInfo> {
        val filtered = when (filter) {
            EpisodeFilter.ALL -> episodes
            EpisodeFilter.UNPLAYED -> episodes.filter { progress[it.id]?.played != true }
            EpisodeFilter.STARTED -> episodes.filter { p -> progress[p.id]?.let { !it.played && it.positionMs > 0 } == true }
        }
        return PodcastExtras.order(filtered, unplayedFirst) { episode ->
            val entry = progress[episode.id]
            when {
                entry?.played == true -> 2
                entry != null && entry.positionMs > 0 -> 0
                else -> 1
            }
        }
    }
}

/** What the buttons and rows of a show do. */
private class ShowActions(
    private val context: Context,
    private val navController: NavController,
    private val vm: ShowViewModel,
    private val player: PlayerViewModel,
    private val showId: String,
) {
    /** Queues the episode at [index] of [list] and those after it and starts it; an episode that plays is paused. */
    fun play(list: List<EpisodeInfo>, index: Int) {
        val episode = list.getOrNull(index) ?: return
        if (!episode.playable) {
            AppNotice.show(Lang.t("This episode isn't available"), AppNoticeKind.WARNING)
            return
        }
        if (episode.song.id == vm.currentSongId.value) {
            SongPlayer.togglePlayback()
            return
        }
        vm.updateQueue(queueFrom(list, index))
        val song = episode.song
        vm.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
        SongPlayer.playSong(song.url, context)
    }

    /** The episode at [index] and those after it, as the queue its play button starts. */
    private fun queueFrom(list: List<EpisodeInfo>, index: Int) = list.drop(index).filter { it.playable }.map { it.song }

    fun open(list: List<EpisodeInfo>, episode: EpisodeInfo) {
        val known = if (episode.showId.isBlank()) episode.copy(showId = showId) else episode
        EpisodePages.open(navController, known, queueFrom(list, list.indexOf(episode)))
    }

    fun queue(episode: EpisodeInfo) = player.addToQueue(episode.song)

    fun setPlayed(episode: EpisodeInfo, played: Boolean) = PodcastProgress.setPlayed(context, episode.id, played, episode.durationMs)

    fun toggleFollow() = vm.toggleFollow(context) { _, ok ->
        if (!ok) AppNotice.error(Lang.t("Couldn't update your library"))
    }

    fun back() {
        navController.navigateUp()
    }
}

/**
 * Podcast show page: the cover on a backdrop in the cover's colour, the show's name, publisher,
 * rating and topics, a Follow button, a play button that continues the episode in progress (or
 * starts the newest unplayed one) and the description. Below, every episode with its date,
 * length, how much was heard and a button to mark it played. Episodes are read page by page as
 * the list scrolls.
 *
 * Tapping an episode opens its page ([EpisodeScreen]). Its play button queues it and the episodes
 * listed after it and starts playback, which resumes where the listener stopped (see
 * [PodcastProgress]).
 *
 * Episodes can be listed with the unplayed ones first, and episodes released since the previous
 * visit to the show are marked New (see [PodcastExtras]).
 */
@Composable
fun ShowScreen(navController: NavController, showId: String, showName: String = "") {
    val vm: ShowViewModel = hiltViewModel()
    val context = LocalContext.current
    LaunchedEffect(showId) { vm.loadShow(context, showId) }

    val show by vm.show.collectAsState()
    // Audiobooks have their own page, which looks for a free recording of the book.
    LaunchedEffect(show?.audiobook) {
        val book = show?.takeIf { it.audiobook } ?: return@LaunchedEffect
        navController.popBackStack()
        navController.navigate(audiobookRoute(book.id, book.name, book.authors.firstOrNull() ?: book.publisher, book.cover))
    }
    val episodes by vm.episodes.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val moreFailed by vm.moreFailed.collectAsState()
    val progressRevision by PodcastProgress.revision.collectAsState()
    val filter = rememberSaveable { mutableStateOf(EpisodeFilter.ALL) }
    val aboutOpen = rememberSaveable { mutableStateOf(false) }
    val order = remember { EpisodeOrder(context, filter) }
    val visit = rememberVisit(showId)
    val cover = show?.cover?.ifBlank { null } ?: episodes.firstOrNull()?.cover.orEmpty()
    val backdrop = rememberShowBackdrop(cover)
    val listState = rememberEpisodeListState(vm, episodes)

    // Progress of every listed episode, read again whenever any progress changes.
    val progress = remember(episodes, progressRevision) {
        episodes.associate { it.id to PodcastProgress.entry(context, it.id) }
    }
    val shown = order.of(episodes, progress)
    val newIds = remember(episodes, progress, visit) { visit.newOf(episodes, progress) }
    val player: PlayerViewModel = hiltViewModel()
    val actions = remember { ShowActions(context, navController, vm, player, showId) }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    val downloaded = rememberDownloadedEpisodes()

    val resumeIndex = remember(episodes, progress) { episodeToPlay(episodes, progress) }
    val resuming = progress[episodes.getOrNull(resumeIndex)?.id]?.let { !it.played && it.positionMs > 0 } == true
    // Only the play button reads it, so the page itself does not run again when playback starts or pauses.
    val playing = remember(episodes) {
        derivedStateOf { episodes.any { it.song.id == vm.currentSongId.value } && vm.currentSongPlayingState.value }
    }

    LazyColumn(
        state = listState,
        contentPadding = pagePadding(bottom = bottomChromeInset() + 24.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(AppBackground)
            .drawBehind { drawRect(Brush.verticalGradient(0f to backdrop.value.copy(alpha = 0.75f), 0.45f to AppBackground)) },
    ) {
        item { ShowTopRow(onBack = actions::back) }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                ShowTitle(show, showName, cover)
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (AppModes.spotifyEnabled(context)) {
                        val following by vm.following.collectAsState()
                        FollowButton(following, enabled = show != null, onClick = actions::toggleFollow)
                    }
                    Spacer(Modifier.weight(1f))
                    if (episodes.isNotEmpty()) ShowPlayButton(playing) { actions.play(episodes, resumeIndex) }
                }
                if (episodes.isNotEmpty() && resuming) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        Lang.format("Continue: {}", episodes[resumeIndex].title),
                        color = ZiroTextSecondary,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val about = show?.description.orEmpty()
                if (about.isNotBlank()) {
                    Spacer(Modifier.height(16.dp))
                    AboutPodcast(about, aboutOpen)
                }
                Spacer(Modifier.height(20.dp))
                EpisodesHead(newIds.size, order)
                Spacer(Modifier.height(6.dp))
            }
        }
        if (error && episodes.isEmpty()) item { ShowNotRead { vm.retry(context) } }
        items(shown, key = { it.id }) { episode ->
            EpisodeRow(
                episode = episode,
                entry = progress[episode.id],
                isDownloaded = episode.song.url in downloaded,
                isNew = episode.id in newIds,
                isCurrent = episode.song.id == vm.currentSongId.value,
                isPlaying = vm.currentSongPlayingState.value,
                onOpen = { actions.open(shown, episode) },
                onPlay = { actions.play(shown, shown.indexOf(episode)) },
                onQueue = { actions.queue(episode) },
                onMenu = { menuSong = episode.song },
                onTogglePlayed = { actions.setPlayed(episode, played = progress[episode.id]?.played != true) },
            )
        }
        if (loading) {
            item { Loader() }
        } else if (shown.isEmpty() && episodes.isNotEmpty()) {
            item {
                Text(
                    Lang.t("No episodes match this filter"),
                    color = ZiroTextSecondary,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(18.dp),
                )
            }
        }
        if (moreFailed) {
            item {
                Box(Modifier.fillMaxWidth().padding(18.dp), contentAlignment = Alignment.Center) {
                    FilterChip(Lang.t("Try again"), false) { vm.loadMore(context) }
                }
            }
        }
    }

    menuSong?.let { song ->
        SongOptionsSheet(song = song, navController = navController, context = context, onDismiss = { menuSong = null })
    }
}

/** This visit to a show, which decides which of its episodes are new. */
private class ShowVisit(private val previous: Long, private val openedAt: Long, private val marksNew: Boolean) {
    /** The ids of the [episodes] released since the previous visit of which nothing was heard. */
    fun newOf(episodes: List<EpisodeInfo>, progress: Map<String, PodcastProgress.Entry?>): Set<String> {
        if (!marksNew) return emptySet()
        return episodes.filter { episode ->
            val entry = progress[episode.id]
            PodcastExtras.isNew(
                PodcastExtras.releaseMs(episode.releaseDate),
                previous,
                openedAt,
                heard = entry != null && (entry.played || entry.positionMs > 0),
            )
        }.mapTo(HashSet()) { it.id }
    }
}

/**
 * The previous visit decides which episodes are new; this visit is recorded for next time.
 * Saved with the screen, so a recreated screen does not record a second visit.
 */
@Composable
private fun rememberVisit(showId: String): ShowVisit {
    val context = LocalContext.current
    val marksNew = remember { PodcastExtras.newMarks(context) }
    val previous = rememberSaveable(showId) { PodcastExtras.visit(context, showId) }
    val openedAt = rememberSaveable(showId) { System.currentTimeMillis() }
    return remember(previous, openedAt) { ShowVisit(previous, openedAt, marksNew) }
}

/** The colour of the show's [cover], to which the page turns once it is known. Only the drawing of the page reads it. */
@Composable
private fun rememberShowBackdrop(cover: String): State<Color> {
    val context = LocalContext.current
    var tint by remember { mutableStateOf(Palette.known(cover) ?: Color(0xFF3A3A3A)) }
    val backdrop = animateColorAsState(tint, label = "show-tint")
    LaunchedEffect(cover) {
        if (cover.isNotBlank()) Palette().extractTintColor(context, cover) { tint = it }
    }
    return backdrop
}

/** The place in the list of [episodes], which are read page by page as it is scrolled. */
@Composable
private fun rememberEpisodeListState(vm: ShowViewModel, episodes: List<EpisodeInfo>): LazyListState {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    // After the app was ended in the background the episodes are read again, so the place in the
    // list, which the shorter list cannot hold, is taken once they are there.
    val left = remember { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
    LaunchedEffect(episodes.isEmpty()) {
        if (episodes.isNotEmpty() && left.first > listState.firstVisibleItemIndex) listState.scrollToItem(left.first, left.second)
    }
    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 4
        }
    }
    LaunchedEffect(nearEnd, episodes.size) { if (nearEnd && episodes.isNotEmpty()) vm.loadMore(context) }
    return listState
}

@Composable
private fun ShowNotRead(onRetry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(Lang.t("Couldn't load this show"), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        FilterChip(Lang.t("Try again"), false, onRetry)
    }
}

/**
 * An episode of the show. A tap opens its page and the play button plays it at once; as on a
 * song's row, a swipe to the right adds it to the queue and a long press or the dots open its menu.
 */
@OptIn(ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
private fun EpisodeRow(
    episode: EpisodeInfo,
    entry: PodcastProgress.Entry?,
    isDownloaded: Boolean,
    isNew: Boolean,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    onMenu: () -> Unit,
    onTogglePlayed: () -> Unit,
) {
    val played = entry?.played == true
    val started = entry != null && !played && entry.positionMs > 0
    val dim = if (played) 0.55f else 1f
    SongSwipeRow(onQueue) {
        Column(
            Modifier
                .fillMaxWidth()
                .combinedClickable(onLongClick = onMenu, onClick = onOpen)
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                GlideImage(
                    model = episode.cover,
                    contentScale = ContentScale.Crop,
                    requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                    failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                    loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                    modifier = Modifier.size(64.dp).clip(LookUi.round(6f)),
                    contentDescription = null,
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    BeatReactiveTrackTitle(
                        text = episode.title,
                        songId = episode.song.id,
                        subtitle = null,
                        isCurrent = isCurrent,
                        isPlaying = isPlaying,
                        color = ZiroTextPrimary.copy(alpha = dim),
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                    )
                    if (episode.description.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            Lang.name(episode.description),
                            color = ZiroTextSecondary.copy(alpha = dim),
                            fontSize = 13.sp,
                            lineHeight = 17.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(
                    painterResource(R.drawable.ic_dots),
                    contentDescription = Lang.t("More options"),
                    tint = ZiroTextSecondary,
                    // The dots stand at the end of the row, above the play button; their touch area reaches further.
                    modifier = Modifier
                        .graphicsLayer {
                            translationX = 10.dp.toPx()
                            translationY = -10.dp.toPx()
                        }
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onMenu)
                        .padding(11.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isNew) {
                    NewBadge(Lang.t("New"))
                    Spacer(Modifier.width(6.dp))
                }
                if (episode.explicit) {
                    Text(
                        "E",
                        color = Color.Black,
                        fontSize = 9.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(2.dp))
                            .background(ZiroTextSecondary)
                            .padding(horizontal = 4.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                // The date and the bar share what the buttons leave, so the buttons stand at the end of every row.
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        episodeMeta(episode, entry),
                        color = ZiroTextSecondary.copy(alpha = dim),
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (started) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier
                                .width(56.dp)
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color.White.copy(alpha = 0.18f)),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(entry?.fraction?.coerceIn(0.04f, 1f) ?: 0f)
                                    .background(ZiroRed),
                            )
                        }
                    }
                }
                EpisodeDownloadButton(episode.song, isDownloaded, size = 30.dp, touch = 40.dp)
                // Mark played / not played.
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = if (played) Lang.t("Mark as unplayed") else Lang.t("Mark as played"),
                        ) { onTogglePlayed() },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .then(
                                if (played) Modifier.background(ZiroRed)
                                else Modifier.border(1.5.dp, ZiroTextSecondary, CircleShape),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (played) Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    }
                }
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(if (episode.playable) Color.White else ZiroSurfaceRaised)
                        .clickable(role = Role.Button, enabled = episode.playable) { onPlay() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(if (isCurrent && isPlaying) R.drawable.ic_playing else R.drawable.play_svgrepo_com),
                        contentDescription = null,
                        tint = Color.Black,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

/** "Dec 3 · 54 min", "Dec 3 · 12 min left" or "Dec 3 · Played". */
internal fun episodeMeta(episode: EpisodeInfo, entry: PodcastProgress.Entry?): String {
    val date = releaseLabel(episode.releaseDate)
    val length = when {
        entry?.played == true -> Lang.t("Played")
        entry != null && entry.positionMs > 0 && episode.durationMs > 0 ->
            Lang.format("{} left", minutes(episode.durationMs - entry.catalogMs))
        episode.durationMs > 0 -> minutes(episode.durationMs)
        else -> ""
    }
    return listOf(date, length).filter { it.isNotBlank() }.joinToString(" · ")
}

private fun minutes(ms: Long): String {
    val total = (ms / 60_000L).coerceAtLeast(1L)
    return if (total >= 60) Lang.format("{} hr {} min", total / 60, total % 60) else Lang.format("{} min", total)
}

/** A short date: "Dec 3" this year, "Dec 3, 2024" otherwise, in the app's language. */
private fun releaseLabel(iso: String): String {
    if (iso.isBlank()) return ""
    val date = runCatching { OffsetDateTime.parse(iso).toLocalDate() }.getOrNull()
        ?: runCatching { LocalDate.parse(iso.take(10)) }.getOrNull()
        ?: return ""
    val locale = runCatching { Locale.forLanguageTag(Lang.tag()) }.getOrDefault(Locale.getDefault())
    return if (date.year == LocalDate.now().year) {
        DateText.of(date, "MMMd", locale)
    } else {
        date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    }
}

/**
 * The index of the episode a show's play button starts: the one in progress, else the newest
 * unplayed one, else the newest. Episodes that cannot be played are passed over; 0 when all are.
 */
internal fun episodeToPlay(episodes: List<EpisodeInfo>, progress: Map<String, PodcastProgress.Entry?>): Int {
    fun first(wanted: (PodcastProgress.Entry?) -> Boolean) =
        episodes.indexOfFirst { it.playable && wanted(progress[it.id]) }.takeIf { it >= 0 }
    return first { it != null && !it.played && it.positionMs > 0 }
        ?: first { it?.played != true }
        ?: first { true }
        ?: 0
}
