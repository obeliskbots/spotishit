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

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.EpisodeInfo
import com.music.spotui.podcast.PodcastExtras
import com.music.spotui.podcast.PodcastProgress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.horizontalFadingEdges
import com.music.spotui.ui.extensions.langFormat
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.ShowViewModel
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private enum class EpisodeFilter { ALL, UNPLAYED, STARTED }

/**
 * Podcast show page: the cover on a backdrop in the cover's colour, the show's name, publisher,
 * rating and topics, a Follow button, a play button that continues the episode in progress (or
 * starts the newest unplayed one) and the description. Below, every episode with its date,
 * length, how much was heard and a button to mark it played. Episodes are read page by page as
 * the list scrolls.
 *
 * Tapping an episode queues it and the episodes listed after it and starts playback, which
 * resumes where the listener stopped (see [PodcastProgress]).
 *
 * Episodes can be listed with the unplayed ones first, and episodes released since the previous
 * visit to the show are marked New (see [PodcastExtras]).
 */
@OptIn(ExperimentalGlideComposeApi::class)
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
        navController.navigate(
            com.music.spotui.ui.navigation.audiobookRoute(book.id, book.name, book.authors.firstOrNull() ?: book.publisher, book.cover),
        )
    }
    val episodes by vm.episodes.collectAsState()
    val loading by vm.loading.collectAsState()
    val error by vm.error.collectAsState()
    val following by vm.following.collectAsState()
    val progressRevision by PodcastProgress.revision.collectAsState()
    var filter by rememberSaveable { mutableStateOf(EpisodeFilter.ALL) }
    var aboutOpen by rememberSaveable { mutableStateOf(false) }
    var unplayedFirst by remember { mutableStateOf(PodcastExtras.unplayedFirst(context)) }
    val newMarks = remember { PodcastExtras.newMarks(context) }
    // The previous visit decides which episodes are new; this visit is recorded for next time.
    // Saved with the screen, so a recreated screen does not record a second visit.
    val previousVisit = rememberSaveable(showId) { PodcastExtras.visit(context, showId) }
    val openedAt = rememberSaveable(showId) { System.currentTimeMillis() }
    var tint by remember { mutableStateOf(Color(0xFF3A3A3A)) }
    val backdrop by animateColorAsState(tint, label = "show-tint")
    val cover = show?.cover?.ifBlank { null } ?: episodes.firstOrNull()?.cover.orEmpty()
    LaunchedEffect(cover) {
        if (cover.isNotBlank()) Palette().extractTintColor(context, cover) { tint = it }
    }

    val listState = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 4
        }
    }
    LaunchedEffect(nearEnd, episodes.size) { if (nearEnd && episodes.isNotEmpty()) vm.loadMore(context) }

    // Progress of every listed episode, read again whenever any progress changes.
    val progress = remember(episodes, progressRevision) {
        episodes.associate { it.id to PodcastProgress.entry(context, it.id) }
    }
    val filtered = when (filter) {
        EpisodeFilter.ALL -> episodes
        EpisodeFilter.UNPLAYED -> episodes.filter { progress[it.id]?.played != true }
        EpisodeFilter.STARTED -> episodes.filter { p -> progress[p.id]?.let { !it.played && it.positionMs > 0 } == true }
    }
    val shown = PodcastExtras.order(filtered, unplayedFirst) { episode ->
        val entry = progress[episode.id]
        when {
            entry?.played == true -> 2
            entry != null && entry.positionMs > 0 -> 0
            else -> 1
        }
    }
    val newIds = remember(episodes, progress, previousVisit, newMarks) {
        if (!newMarks) emptySet()
        else episodes.filter { episode ->
            val entry = progress[episode.id]
            PodcastExtras.isNew(
                PodcastExtras.releaseMs(episode.releaseDate),
                previousVisit,
                openedAt,
                heard = entry != null && (entry.played || entry.positionMs > 0),
            )
        }.mapTo(HashSet()) { it.id }
    }
    val currentId = vm.currentSongId.value
    val playing = vm.currentSongPlayingState.value

    fun play(list: List<EpisodeInfo>, index: Int) {
        val episode = list.getOrNull(index) ?: return
        if (!episode.playable) {
            AppNotice.show(Lang.t("This episode isn't available"), AppNoticeKind.WARNING)
            return
        }
        if (episode.song.id == currentId) {
            SongPlayer.togglePlayback()
            return
        }
        val queue = list.drop(index).filter { it.playable }.map { it.song }
        vm.updateQueue(queue)
        val song = episode.song
        vm.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
        SongPlayer.playSong(song.url, context)
    }

    // The play button continues an episode in progress, else the newest unplayed one.
    val resumeIndex = episodes.indexOfFirst { e -> progress[e.id]?.let { !it.played && it.positionMs > 0 } == true }
        .takeIf { it >= 0 }
        ?: episodes.indexOfFirst { progress[it.id]?.played != true }.takeIf { it >= 0 }
        ?: 0
    val resuming = progress[episodes.getOrNull(resumeIndex)?.id]?.let { !it.played && it.positionMs > 0 } == true

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = bottomChromeInset() + 24.dp),
        modifier = Modifier
            .fillMaxSize()
            .background(AppBackground)
            .background(Brush.verticalGradient(0f to backdrop.copy(alpha = 0.75f), 0.45f to AppBackground)),
    ) {
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(start = 6.dp, end = 6.dp, top = 4.dp),
            ) {
                Box(
                    Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClickLabel = Lang.t("Back")) { navController.navigateUp() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = Lang.t("Back"), tint = Color.White)
                }
                Spacer(Modifier.weight(1f))
                // Podcast settings (speed, headset buttons, episode order, ads and sponsor segments) open
                // from the show page, where they apply, instead of from Settings > Playback.
                Box(
                    Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClickLabel = Lang.t("Podcast settings")) {
                            if (!com.music.spotui.stream.SettingsHome.openPodcastSettings()) {
                                AppNotice.error(Lang.t("Couldn't open podcast settings"))
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Filled.Settings, contentDescription = Lang.t("Podcast settings"), tint = Color.White)
                }
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    GlideImage(
                        model = cover,
                        contentScale = ContentScale.Crop,
                        requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                        failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                        loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                        modifier = Modifier
                            .size(196.dp)
                            .shadow(24.dp, RoundedCornerShape(10.dp))
                            .clip(LookUi.round(10f)),
                        contentDescription = null,
                    )
                }
                Spacer(Modifier.height(20.dp))
                Text(
                    text = show?.name ?: showName,
                    color = ZiroTextPrimary,
                    fontSize = 26.sp,
                    lineHeight = 30.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                show?.publisher?.takeIf { it.isNotBlank() }?.let {
                    Spacer(Modifier.height(4.dp))
                    Text(it, color = ZiroTextSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
                val tags = buildList {
                    show?.rating?.let { add("★ " + String.format(Locale.US, "%.1f", it)) }
                    addAll(show?.topics.orEmpty().take(3))
                }
                if (tags.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        tags.forEach { TagChip(it) }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FollowButton(following = following, enabled = show != null) {
                        vm.toggleFollow(context) { follow, ok ->
                            when {
                                !ok -> AppNotice.error(Lang.t("Couldn't update your library. Try again."))
                                follow -> AppNotice.show(Lang.t("Added to Your Library"), AppNoticeKind.SUCCESS)
                                else -> AppNotice.show(Lang.t("Removed from Your Library"), AppNoticeKind.DELETED)
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    if (episodes.isNotEmpty()) {
                        val activeShow = episodes.any { it.song.id == currentId } && playing
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                Modifier
                                    .size(56.dp)
                                    .clip(CircleShape)
                                    .background(ZiroRed)
                                    .clickable(role = Role.Button, onClickLabel = Lang.t("Play")) {
                                        if (activeShow) SongPlayer.togglePlayback() else play(episodes, resumeIndex)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    painterResource(if (activeShow) R.drawable.ic_playing else R.drawable.play_svgrepo_com),
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                        }
                    }
                }
                if (episodes.isNotEmpty() && resuming) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        langFormat("Continue: {}", episodes[resumeIndex].title),
                        color = ZiroTextSecondary,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val about = show?.description.orEmpty()
                if (about.isNotBlank()) {
                    Spacer(Modifier.height(16.dp))
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                            .clickable(role = Role.Button) { aboutOpen = !aboutOpen }
                            .padding(14.dp)
                            .animateContentSize(),
                    ) {
                        Text(Lang.t("About"), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            about,
                            color = ZiroTextSecondary,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            maxLines = if (aboutOpen) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (aboutOpen) Lang.t("Show less") else Lang.t("Show more"),
                            color = ZiroTextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(Lang.t("All episodes"), color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    if (newIds.isNotEmpty()) {
                        Spacer(Modifier.width(10.dp))
                        NewBadge(if (newIds.size == 1) Lang.t("1 new") else langFormat("{} new", newIds.size))
                    }
                }
                Spacer(Modifier.height(10.dp))
                val filterScroll = rememberScrollState()
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.horizontalFadingEdges(filterScroll).horizontalScroll(filterScroll),
                ) {
                    FilterChip(Lang.t("All"), filter == EpisodeFilter.ALL) { filter = EpisodeFilter.ALL }
                    FilterChip(Lang.t("Unplayed"), filter == EpisodeFilter.UNPLAYED) { filter = EpisodeFilter.UNPLAYED }
                    FilterChip(Lang.t("In progress"), filter == EpisodeFilter.STARTED) { filter = EpisodeFilter.STARTED }
                    Box(Modifier.width(1.dp).height(22.dp).background(Color.White.copy(alpha = 0.18f)))
                    // A sort switch, remembered for every show.
                    FilterChip(Lang.t("Unplayed first"), unplayedFirst) {
                        unplayedFirst = !unplayedFirst
                        PodcastExtras.setUnplayedFirst(context, unplayedFirst)
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }

        if (error && episodes.isEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(Lang.t("Couldn't load this show"), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(10.dp))
                    FilterChip(Lang.t("Try again"), false) { vm.retry(context) }
                }
            }
        }

        items(shown, key = { it.id }) { episode ->
            EpisodeRow(
                episode = episode,
                entry = progress[episode.id],
                isNew = episode.id in newIds,
                isCurrent = episode.song.id == currentId,
                isPlaying = playing,
                onPlay = { play(shown, shown.indexOf(episode)) },
                onTogglePlayed = {
                    val played = progress[episode.id]?.played == true
                    PodcastProgress.setPlayed(context, episode.id, !played, episode.durationMs)
                    AppNotice.show(
                        if (played) Lang.t("Marked as unplayed") else Lang.t("Marked as played"),
                        AppNoticeKind.SUCCESS,
                    )
                },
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
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun EpisodeRow(
    episode: EpisodeInfo,
    entry: PodcastProgress.Entry?,
    isNew: Boolean,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onPlay: () -> Unit,
    onTogglePlayed: () -> Unit,
) {
    val played = entry?.played == true
    val started = entry != null && !played && entry.positionMs > 0
    val dim = if (played) 0.55f else 1f
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = langFormat("Play {}", episode.title)) { onPlay() }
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
                        episode.description,
                        color = ZiroTextSecondary.copy(alpha = dim),
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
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
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(2.dp))
                        .background(ZiroTextSecondary)
                        .padding(horizontal = 4.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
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
            Spacer(Modifier.weight(1f))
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

/** "Dec 3 · 54 min", "Dec 3 · 12 min left" or "Dec 3 · Played". */
private fun episodeMeta(episode: EpisodeInfo, entry: PodcastProgress.Entry?): String {
    val date = releaseLabel(episode.releaseDate)
    val length = when {
        entry?.played == true -> Lang.t("Played")
        entry != null && entry.positionMs > 0 && episode.durationMs > 0 ->
            langFormat("{} left", minutes(episode.durationMs - entry.positionMs))
        episode.durationMs > 0 -> minutes(episode.durationMs)
        else -> ""
    }
    return listOf(date, length).filter { it.isNotBlank() }.joinToString(" · ")
}

private fun minutes(ms: Long): String {
    val total = (ms / 60_000L).coerceAtLeast(1L)
    return if (total >= 60) langFormat("{} hr {} min", total / 60, total % 60) else langFormat("{} min", total)
}

/** A short date: "Dec 3" this year, "Dec 3, 2024" otherwise, in the app's language. */
private fun releaseLabel(iso: String): String {
    if (iso.isBlank()) return ""
    val date = runCatching { OffsetDateTime.parse(iso).toLocalDate() }.getOrNull()
        ?: runCatching { LocalDate.parse(iso.take(10)) }.getOrNull()
        ?: return ""
    val locale = runCatching { Locale.forLanguageTag(Lang.tag()) }.getOrDefault(Locale.getDefault())
    return if (date.year == LocalDate.now().year) {
        date.format(DateTimeFormatter.ofPattern("MMM d", locale))
    } else {
        date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
    }
}

@Composable
private fun FollowButton(following: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .height(34.dp)
            .clip(RoundedCornerShape(50))
            .border(1.dp, if (following) ZiroTextPrimary else ZiroTextSecondary, RoundedCornerShape(50))
            .clickable(enabled = enabled, role = Role.Button) { onClick() }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (following) Lang.t("Following") else Lang.t("Follow"),
            color = ZiroTextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun TagChip(label: String) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.1f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (label.startsWith("★ ")) {
            Icon(Icons.Default.Star, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(3.dp))
            Text(label.removePrefix("★ "), color = ZiroTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        } else {
            Text(label, color = ZiroTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** A small red label for episodes released since the last visit. */
@Composable
private fun NewBadge(label: String) {
    Text(
        label,
        color = Color.White,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(ZiroRed)
            .padding(horizontal = 7.dp, vertical = 1.dp),
    )
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) Color.Black else ZiroTextPrimary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.1f))
            .clickable(role = Role.Button) { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}
