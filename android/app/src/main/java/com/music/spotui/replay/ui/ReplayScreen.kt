/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 *
 * Adapted from BitChord (app/src/main/java/com/music/bitchord/ui/replay/ReplayScreen.kt, commit
 * 06b658585891248bb7dafa117000b22540a96673), GPL-3.0, by Kushagra Singh and contributors.
 */
package com.music.spotui.replay.ui

import com.music.spotui.replay.compat.*

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import com.music.spotui.replay.compat.trs
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.replay.compat.AsyncImage
import com.music.spotui.R
import com.music.spotui.replay.compat.ROW_ART_PX
import com.music.spotui.replay.compat.Song
import com.music.spotui.replay.compat.artworkAt
import com.music.spotui.replay.stats.ArtistFacts
import com.music.spotui.replay.stats.ReplayPeriod
import com.music.spotui.replay.stats.ReplaySummary
import com.music.spotui.replay.stats.SpotifyTop
import com.music.spotui.replay.compat.PAGE_GUTTER
import com.music.spotui.replay.compat.ReplayIcons
import com.music.spotui.replay.compat.MeshGradientBackground
import com.music.spotui.replay.compat.rememberArtworkColors
import com.music.spotui.replay.compat.AccentRed
import com.music.spotui.stream.Lang
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.pagePadding

/** Whether the Replay page is being shown in dark mode (vs light). */
@Composable
private fun isDarkMode(): Boolean =
    MaterialTheme.colorScheme.background.luminance() < 0.5f

/**
 * The Replay page: four headline cards, four charts and a way to play or share
 * the lot.
 *
 * The headline cards are the summary and open the story at their own card; the
 * ranked lists below answer the follow-up questions those cards provoke.
 *
 * ## Why the page is washed in the top song's colours
 *
 * The mesh backdrop is the player's, and that is the point: this page is about
 * one particular year of listening, and running it in the colours of the record
 * that defined that year ties the two together without a line of copy saying so.
 * It also means two people's Replays do not look alike, which a fixed brand
 * gradient could never manage.
 */
@Composable
fun ReplayScreen(
    state: ReplayState,
    /** The signed-in account name embossed on the Replay cards. */
    holder: String,
    onPeriodChange: (ReplayPeriod) -> Unit,
    onOpenStory: (ReplayStoryPage) -> Unit,
    onPlaySong: (Song) -> Unit,
    /**
     * Opens the artist's page. The browse id is null for most rows — an artist
     * is counted by name, and the id only rides along when the track that
     * credited them carried one — so the caller has to be able to find the page
     * from the name alone. Same for the album below.
     */
    onOpenArtist: (String?, String) -> Unit,
    onOpenAlbum: (String?, String, String?, String?) -> Unit,
    onShare: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    /** Plays a song from the "On Spotify" chart, with the rest of that chart queued after it. */
    onPlaySpotifySong: (List<Song>, Song) -> Unit = { _, _ -> },
    listState: LazyListState = rememberLazyListState(),
) {
    val context = LocalContext.current
    val summary = state.summary
    val leadArtwork = summary?.songs?.firstOrNull()?.song?.thumbnailUrl
    val palette = rememberArtworkColors(leadArtwork)
    val topSongs = trs(R.string.rp_top_songs)
    val topArtists = trs(R.string.rp_top_artists)
    val topAlbums = trs(R.string.rp_top_albums)
    val topGenres = trs(R.string.rp_top_genres)

    // Another period begins at the top. Once only: back from an artist or album
    // opened off this page composes it again, and scrolling a second time threw
    // away wherever it had been scrolled to. Saveable, so it outlives that trip —
    // the page's state is kept while it is on the back stack.
    var landed by rememberSaveable(state.period) { mutableStateOf(false) }
    LaunchedEffect(state.period, summary == null) {
        if (landed) return@LaunchedEffect
        listState.scrollToItem(0)
        if (summary != null) landed = true
    }

    Box(modifier.fillMaxSize()) {
        MeshGradientBackground(palette = palette, trackKey = leadArtwork, animated = false)
        // The mesh is built to sit behind a player, where the only thing over it
        // is a handful of large controls. A page of ranked lists needs a good
        // deal more separation than that, so most of it is put back under ink.
        val dark = isDarkMode()
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        if (dark) listOf(
                            Color.Black.copy(alpha = 0.30f),
                            Color.Black.copy(alpha = 0.72f),
                            Color.Black.copy(alpha = 0.88f),
                        ) else listOf(
                            Color.White.copy(alpha = 0.25f),
                            Color.White.copy(alpha = 0.65f),
                            Color.White.copy(alpha = 0.82f),
                        ),
                    ),
                ),
        )

        val textColor = if (dark) Color.White else Color.Black
        val textVariant = if (dark) Color.White.copy(alpha = 0.55f) else Color.Black.copy(alpha = 0.55f)

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            item("heading") { Heading(state, onPeriodChange, dark) }
            if (state.importing) {
                item("importing") {
                    Note(
                        text = trs(R.string.rp_replay_importing),
                        dark = dark,
                        modifier = Modifier.padding(start = PAGE_GUTTER + 4.dp, end = PAGE_GUTTER + 4.dp, bottom = 14.dp),
                    )
                }
            }

            when {
                state.loading && summary == null -> item("loading") {
                    Box(Modifier.fillMaxWidth().padding(64.dp), Alignment.Center) {
                        CircularProgressIndicator(color = textColor.copy(alpha = 0.6f))
                    }
                }
                summary == null || summary.isEmpty -> {
                    item("empty") { EmptyReplay(state.period, dark) }
                    state.spotifyTop?.let { top ->
                        spotifySection(top, dark, onPlaySpotifySong, onOpenArtist)
                    }
                }
                else -> {
                    item("cards") {
                        ReplayCardRow(
                            cards = summary.cards(context),
                            holder = holder,
                            memberSince = state.memberSince,
                            onCardClick = onOpenStory,
                        )
                    }
                    item("open") {
                        ReplayActionRow(ReplayIcons.Play, trs(R.string.rp_play_your_replay), dark) {
                            onOpenStory(ReplayStoryPage.INTRO)
                        }
                    }

                    chart(
                        key = "songs",
                        title = topSongs,
                        rows = summary.songRows(CHART_LENGTH),
                        dark = dark,
                        onClick = { index ->
                            summary.songs.getOrNull(index)?.let { onPlaySong(it.song) }
                        },
                    )
                    chart(
                        key = "artists",
                        title = topArtists,
                        rows = summary.artistRows(CHART_LENGTH),
                        dark = dark,
                        circular = true,
                        onClick = { index ->
                            val artist = summary.artists.getOrNull(index) ?: return@chart
                            onOpenArtist(artist.browseId, artist.title)
                        },
                    )
                    chart(
                        key = "albums",
                        title = topAlbums,
                        rows = summary.albumRows(CHART_LENGTH),
                        dark = dark,
                        onClick = { index ->
                            val album = summary.albums.getOrNull(index) ?: return@chart
                            onOpenAlbum(album.browseId, album.title, album.subtitle, album.artworkUrl)
                        },
                    )
                    if (summary.genres.isNotEmpty()) {
                        chart(
                            key = "genres",
                            title = topGenres,
                            rows = summary.genreRows(CHART_LENGTH),
                            dark = dark,
                            onClick = {},
                        )
                    } else if (ArtistFacts.genresAvailable) {
                        item("genres-pending") {
                            Note(
                                text = trs(R.string.rp_genres_pending),
                                dark = dark,
                                modifier = Modifier.padding(horizontal = PAGE_GUTTER + 4.dp),
                            )
                        }
                    }

                    item("habits") { Habits(summary, dark) }
                    if (summary.fromHistory) {
                        item("from-history") {
                            Note(
                                text = trs(R.string.rp_replay_from_history),
                                dark = dark,
                                modifier = Modifier.padding(
                                    start = PAGE_GUTTER + 4.dp,
                                    end = PAGE_GUTTER + 4.dp,
                                    top = 10.dp,
                                ),
                            )
                        }
                    }
                    item("habits-gap") { Spacer(Modifier.height(20.dp)) }
                    state.spotifyTop?.let { top ->
                        spotifySection(top, dark, onPlaySpotifySong, onOpenArtist)
                    }
                    item("share") {
                        ReplayActionRow(
                            ReplayIcons.Share,
                            trs(R.string.rp_share_my_replay),
                            dark,
                            onShare,
                        )
                    }
                }
            }
        }

    }
}

// ── Heading ─────────────────────────────────────────────────────────────────

@Composable
private fun Heading(state: ReplayState, onPeriodChange: (ReplayPeriod) -> Unit, dark: Boolean) {
    val context = LocalContext.current
    val textColor = if (dark) Color.White else Color.Black
    Column(Modifier.padding(horizontal = PAGE_GUTTER + 4.dp)) {
        Spacer(Modifier.height(48.dp))
        Text(
            text = trs(R.string.rp_replay),
            style = MaterialTheme.typography.displayLarge,
            fontWeight = FontWeight.W800,
            color = textColor,
        )
        Text(
            text = state.summary?.localizedLabel(context) ?: state.period.localizedChip(context),
            style = MaterialTheme.typography.titleMedium,
            color = textColor.copy(alpha = 0.6f),
        )
        Spacer(Modifier.height(14.dp))
        PeriodPicker(state.period, onPeriodChange, dark)
        Spacer(Modifier.height(18.dp))
    }
}

/**
 * The four stretches a Replay can cover.
 *
 * Weeks and months rather than a date range, because that is the granularity the
 * listening is actually kept at — see [com.music.spotui.replay.stats.ListeningStats].
 * A "last 30 days" chip would have to be answered from monthly totals, which
 * would make it a lie for the first thirty days of every month.
 */
@Composable
private fun PeriodPicker(selected: ReplayPeriod, onSelect: (ReplayPeriod) -> Unit, dark: Boolean) {
    val context = LocalContext.current
    val textColor = if (dark) Color.White else Color.Black
    // Four equal shares of the full width, each held to one line. Sized to
    // their labels instead, the chips ran past the edge on a narrow phone and
    // the last was squeezed into whatever was left, one letter to a line.
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(textColor.copy(alpha = 0.10f))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        ReplayPeriod.entries.forEach { period ->
            val active = period == selected
            val background by animateColorAsState(
                if (active) textColor.copy(alpha = 0.92f) else Color.Transparent,
                tween(160),
                label = "periodChip",
            )
            Text(
                text = period.localizedTab(context),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.W700,
                color = if (active) if (dark) Color.Black else Color.White else textColor.copy(alpha = 0.75f),
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(background)
                    .clickable { onSelect(period) }
                    .padding(horizontal = 6.dp, vertical = 8.dp),
            )
        }
    }
}

// ── The cards ───────────────────────────────────────────────────────────────

/** The wallet of cards at the top of the page. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReplayCardRow(
    cards: List<ReplayHeroCard>,
    holder: String,
    memberSince: String?,
    onCardClick: (ReplayStoryPage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val rowState = rememberLazyListState()
    LazyRow(
        modifier = modifier.acrossPage(),
        state = rowState,
        contentPadding = pagePadding(side = PAGE_GUTTER + 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        flingBehavior = rememberSnapFlingBehavior(lazyListState = rowState),
    ) {
        items(cards, key = { it.label }) { card ->
            ReplayCreditCard(
                label = card.label,
                value = card.value,
                detail = card.detail,
                artworkUrl = card.artworkUrl,
                holder = holder,
                memberSince = memberSince,
                onClick = { onCardClick(card.page) },
                modifier = Modifier.width(300.dp),
            )
        }
    }
}

/**
 * The two things this page can do, drawn the same way.
 *
 * They sit at either end of it and are the same kind of act — open the Replay,
 * send the Replay — so they have no business looking unalike. The share button
 * used to be a filled red slab, which on a page with no destructive control on
 * it was the loudest thing there and read like one.
 */
@Composable
private fun ReplayActionRow(icon: ImageVector, label: String, dark: Boolean, onClick: () -> Unit) {
    val textColor = if (dark) Color.White else Color.Black
    Row(
        Modifier
            .padding(horizontal = PAGE_GUTTER + 4.dp, vertical = 18.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(textColor.copy(alpha = 0.12f))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = textColor,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = textColor,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = ReplayIcons.ChevronRight,
            contentDescription = null,
            tint = textColor.copy(alpha = 0.5f),
            modifier = Modifier.size(16.dp),
        )
    }
}

// ── Charts ──────────────────────────────────────────────────────────────────

private fun LazyListScope.chart(
    key: String,
    title: String,
    rows: List<ReplayRow>,
    dark: Boolean,
    onClick: (Int) -> Unit,
    circular: Boolean = false,
) {
    if (rows.isEmpty()) return
    item("$key-title") { SectionTitle(title, dark) }
    // The rank is in the key so two rows can never share one: a duplicate key
    // crashes the whole list, and the data behind these rows is years of files
    // written by older builds.
    items(rows, key = { "$key-${it.rank}-${it.key}" }) { row ->
        ReplayChartRow(row, circular, dark) { onClick(row.rank - 1) }
    }
    item("$key-gap") { Spacer(Modifier.height(20.dp)) }
}

/**
 * Spotify's own ranking of the account's top artists and songs, under its own heading and with
 * a note naming the time range. Rows show a rank and no minutes or plays, because Spotify gives
 * none; nothing here is added to Spotishit's numbers.
 */
private fun LazyListScope.spotifySection(
    top: SpotifyTop.Top,
    dark: Boolean,
    onPlay: (List<Song>, Song) -> Unit,
    onOpenArtist: (String?, String) -> Unit,
) {
    item("spotify-title") { SectionTitle(trs(R.string.rp_spotify_top_title), dark) }
    item("spotify-note") {
        Note(
            text = trs(
                when (top.range) {
                    SpotifyTop.Range.SHORT -> R.string.rp_spotify_top_short
                    SpotifyTop.Range.MEDIUM -> R.string.rp_spotify_top_medium
                    SpotifyTop.Range.LONG -> R.string.rp_spotify_top_long
                },
            ),
            dark = dark,
            modifier = Modifier.padding(start = PAGE_GUTTER + 4.dp, end = PAGE_GUTTER + 4.dp, bottom = 12.dp),
        )
    }
    val artists = top.artists.take(CHART_LENGTH)
    if (artists.isNotEmpty()) {
        item("spotify-artists-title") { SubTitle(trs(R.string.rp_spotify_top_artists), dark) }
        items(artists.withIndex().toList(), key = { "spotify-artist-${it.index}-${it.value.id}" }) { (index, artist) ->
            RankRow(index + 1, artist.name, null, artist.art, circular = true, dark = dark) {
                onOpenArtist(artist.id, artist.name)
            }
        }
    }
    val tracks = top.tracks.take(CHART_LENGTH)
    if (tracks.isNotEmpty()) {
        item("spotify-songs-title") { SubTitle(trs(R.string.rp_spotify_top_songs), dark) }
        val songs = tracks.map { it.toSong() }
        items(songs.withIndex().toList(), key = { "spotify-song-${it.index}-${it.value.videoId}" }) { (index, song) ->
            RankRow(index + 1, song.title, song.artist.takeIf { it.isNotBlank() }, song.thumbnailUrl, circular = false, dark = dark) {
                onPlay(songs, song)
            }
        }
    }
    item("spotify-gap") { Spacer(Modifier.height(20.dp)) }
}

@Composable
private fun SubTitle(text: String, dark: Boolean) {
    val textColor = if (dark) Color.White else Color.Black
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.W700,
        color = textColor.copy(alpha = 0.85f),
        modifier = Modifier.padding(start = PAGE_GUTTER + 4.dp, end = PAGE_GUTTER + 4.dp, top = 6.dp, bottom = 4.dp),
    )
}

/** A ranked row with no listening figures, for the "On Spotify" section. */
@Composable
private fun RankRow(
    rank: Int,
    title: String,
    subtitle: String?,
    artworkUrl: String?,
    circular: Boolean,
    dark: Boolean,
    onClick: () -> Unit,
) {
    val textColor = if (dark) Color.White else Color.Black
    val textVariant = if (dark) Color.White.copy(alpha = 0.55f) else Color.Black.copy(alpha = 0.55f)
    val shape = if (circular) CircleShape else RoundedCornerShape(6.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = PAGE_GUTTER + 4.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RankBadge(rank, AccentRed)
        if (artworkUrl != null) {
            AsyncImage(
                model = artworkUrl.artworkAt(ROW_ART_PX),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(48.dp).clip(shape),
            )
        } else {
            InitialTile(title, 48.dp, shape)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = Lang.name(title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.W600,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            subtitle?.let {
                Text(
                    text = Lang.name(it),
                    style = MaterialTheme.typography.bodyMedium,
                    color = textVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String, dark: Boolean) {
    val textColor = if (dark) Color.White else Color.Black
    Text(
        text = text,
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.W800,
        color = textColor,
        modifier = Modifier.padding(
            start = PAGE_GUTTER + 4.dp,
            end = PAGE_GUTTER + 4.dp,
            top = 8.dp,
            bottom = 10.dp,
        ),
    )
}

@Composable
private fun ReplayChartRow(row: ReplayRow, circular: Boolean, dark: Boolean, onClick: () -> Unit) {
    val textColor = if (dark) Color.White else Color.Black
    val textVariant = if (dark) Color.White.copy(alpha = 0.55f) else Color.Black.copy(alpha = 0.55f)
    val shape = if (circular) CircleShape else RoundedCornerShape(6.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = PAGE_GUTTER + 4.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RankBadge(row.rank, AccentRed)
        if (row.artworkUrl != null) {
            AsyncImage(
                model = row.artworkUrl.artworkAt(ROW_ART_PX),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(48.dp).clip(shape),
            )
        } else {
            InitialTile(row.title, 48.dp, shape)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = Lang.name(row.title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.W600,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(row.subtitle, formatListening(LocalContext.current, row.ms))
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = textVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (row.plays > 0) {
            Text(
                text = row.plays.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = textColor.copy(alpha = 0.45f),
            )
        }
    }
}

// ── Tail ────────────────────────────────────────────────────────────────────

@Composable
private fun Habits(summary: ReplaySummary, dark: Boolean) {
    val context = LocalContext.current
    Column(Modifier.padding(horizontal = PAGE_GUTTER + 4.dp)) {
        SectionTitleInline(trs(R.string.rp_listening_shape), dark)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile(trs(R.string.rp_songs), summary.distinctSongs.toString(), dark, Modifier.weight(1f))
            StatTile(trs(R.string.rp_artists), summary.distinctArtists.toString(), dark, Modifier.weight(1f))
            StatTile(trs(R.string.rp_albums), summary.distinctAlbums.toString(), dark, Modifier.weight(1f))
        }
        summary.peakHour?.let {
            Spacer(Modifier.height(10.dp))
            Note(trs(R.string.rp_listen_most_around, formatHour(context, it)), dark)
        }
        summary.busiestDay?.let {
            Spacer(Modifier.height(6.dp))
            Note(
                trs(
                    R.string.rp_biggest_day_note,
                    formatDay(it),
                    formatListening(context, summary.busiestDayMs),
                ),
                dark,
            )
        }
    }
}

@Composable
private fun SectionTitleInline(text: String, dark: Boolean) {
    val textColor = if (dark) Color.White else Color.Black
    Text(
        text = text,
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.W800,
        color = textColor,
        modifier = Modifier.padding(top = 8.dp, bottom = 10.dp),
    )
}

@Composable
private fun StatTile(label: String, value: String, dark: Boolean, modifier: Modifier = Modifier) {
    val textColor = if (dark) Color.White else Color.Black
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(textColor.copy(alpha = 0.09f))
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.W800,
            color = textColor,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = textColor.copy(alpha = 0.55f),
            letterSpacing = 1.sp,
        )
    }
}

@Composable
private fun Note(text: String, dark: Boolean, modifier: Modifier = Modifier) {
    val textColor = if (dark) Color.White else Color.Black
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = textColor.copy(alpha = 0.6f),
        modifier = modifier,
    )
}

@Composable
private fun EmptyReplay(period: ReplayPeriod, dark: Boolean) {
    val emptyColor = if (dark) Color.White else Color.Black
    val emptyVariant = if (dark) Color.White.copy(alpha = 0.4f) else Color.Black.copy(alpha = 0.4f)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 36.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = ReplayIcons.Clock,
            contentDescription = null,
            tint = emptyVariant,
            modifier = Modifier.size(44.dp),
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = trs(R.string.rp_not_enough_listening),
            style = MaterialTheme.typography.titleLarge,
            color = emptyColor,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = when (period) {
                ReplayPeriod.THIS_WEEK -> trs(R.string.rp_not_enough_this_week)
                ReplayPeriod.THIS_MONTH -> trs(R.string.rp_not_enough_this_month)
                else -> trs(R.string.rp_replay_empty_description)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = emptyColor.copy(alpha = 0.6f),
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * How far down each chart the page goes.
 *
 * Five. Ten was the first guess and it made the page a scroll of forty rows
 * whose second half nobody has an opinion about — a top five is a result, and a
 * top ten is a list.
 */
private const val CHART_LENGTH = 5
