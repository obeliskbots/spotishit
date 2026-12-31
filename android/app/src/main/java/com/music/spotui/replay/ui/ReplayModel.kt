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
 * Adapted from BitChord (app/src/main/java/com/music/bitchord/ui/replay/ReplayModel.kt, commit
 * 06b658585891248bb7dafa117000b22540a96673), GPL-3.0, by Kushagra Singh and contributors.
 */
package com.music.spotui.replay.ui

import com.music.spotui.replay.compat.*

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.replay.stats.ArtistFacts
import com.music.spotui.replay.stats.HistoryImporter
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.replay.stats.SpotifyTop
import com.music.spotui.replay.stats.ReplayPeriod
import com.music.spotui.replay.stats.ReplaySummary
import com.music.spotui.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale
import com.music.spotui.ui.DateText

/**
 * The Replay's state: which stretch of listening is being shown, and the
 * numbers for it.
 *
 * Held here rather than in [com.music.bitchord.ui.MainViewModel] because it is
 * only alive while the page is: the summary is a merge of a few files and is
 * cheap to make, and keeping a copy of every chart in a view model that outlives
 * the screen would hold artwork URLs and a few hundred rows for the rest of the
 * session in exchange for saving a hundred milliseconds nobody would notice.
 *
 * The *period* does survive, because it is a choice rather than a result.
 */
class ReplayState(
    val period: ReplayPeriod,
    val summary: ReplaySummary?,
    val loading: Boolean,
    /**
     * `MM/YY` of the first month this device recorded anything, for the card.
     *
     * Deliberately all-time rather than the open period's own first month: a
     * card that says "member since" has to mean since you started, and reading
     * it off the period would have it announce a new membership every time the
     * chips were switched to This month.
     */
    val memberSince: String?,
    /**
     * Spotify's own ranking for the nearest time range, shown apart from Spotishit's counts, or
     * null when the account's ranking is not available; see [SpotifyTop].
     */
    val spotifyTop: SpotifyTop.Top? = null,
    /** True while the play history from before Replay is being added; see [HistoryImporter]. */
    val importing: Boolean = false,
)

/**
 * @param active whether the Replay is open in any of its three forms — the
 *   page, the stories, the share sheet. The state is hoisted to the app so all
 *   three read one set of numbers, and this is what stops that hoisting from
 *   costing a file merge on every cold start for a page most launches never
 *   open. It also means reopening Replay re-reads: whatever has been played
 *   since is on it.
 * @param pageOpen whether the Replay page is open (on the stack, or showing
 *   its stories or share sheet). Only there can a tab other than Lifetime be
 *   picked: everywhere else, the Library cards above all, the period is
 *   Lifetime, and the page opens on Lifetime again each time.
 */
@Composable
fun rememberReplayState(active: Boolean, pageOpen: Boolean): Pair<ReplayState, (ReplayPeriod) -> Unit> {
    var picked by rememberSaveable { mutableStateOf(ReplayPeriod.ALL_TIME) }
    LaunchedEffect(pageOpen) { if (!pageOpen) picked = ReplayPeriod.ALL_TIME }
    // Read straight off [pageOpen] rather than waiting for the reset above, so
    // the frame the page closes on already asks for Lifetime.
    val period = if (pageOpen) picked else ReplayPeriod.ALL_TIME
    var summary by remember { mutableStateOf<ReplaySummary?>(null) }
    var loading by remember { mutableStateOf(true) }
    var memberSince by remember { mutableStateOf<String?>(null) }
    var spotifyTop by remember { mutableStateOf<SpotifyTop.Top?>(null) }
    // The account generation the ranking was asked for under; after a sign-in, sign-out or
    // switch the ranking on screen is hidden and asked for again for the new account.
    var spotifyTopFor by remember { mutableStateOf(-1L) }
    val accountGeneration by SpotifyTop.accountGeneration.collectAsState()
    val importing by HistoryImporter.importing.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        // The play history kept before Replay existed is added once; this starts it now if the
        // run scheduled at start-up has not happened yet.
        HistoryImporter.ensure(context)
        // A directory listing, so off the composition's thread.
        memberSince = withContext(Dispatchers.IO) { memberSinceLabel() }
    }
    LaunchedEffect(period, active) {
        if (!active) return@LaunchedEffect
        // Only the first read shows a spinner. Switching period must not blank
        // the charts for the beat it takes to merge the files — that reads as
        // the page breaking rather than as it answering a different question.
        val originalRevision = ListeningStats.sourceRevision.value
        loading = summary == null
        summary = ListeningStats.summary(period)
        loading = false

        // Artist pictures and pages arrive after the page has been built — see
        // [ArtistFacts.revision] — so the charts are rebuilt when they do.
        //
        // Collected inside the effect rather than as composed state on purpose:
        // this function is called from the app's root, so a revision held as
        // state would recompose the whole tree every time a lookup landed, even
        // with the Replay closed. `collectLatest` gives the debounce for free —
        // a burst of lookups cancels each pending delay and only the last one
        // gets as far as a rebuild.
        // So do other devices' months, when a sync brings newer ones down.
        // So do imported months, when the play history import finishes.
        merge(ArtistFacts.revision.drop(1), ListeningStats.sourceRevision.dropWhile { it == originalRevision }).collectLatest {
            delay(SETTLE_MILLIS)
            summary = ListeningStats.summary(period)
            memberSince = withContext(Dispatchers.IO) { memberSinceLabel() }
        }
    }
    LaunchedEffect(period, active, accountGeneration) {
        if (!active) return@LaunchedEffect
        val range = SpotifyTop.rangeFor(period)
        if (spotifyTop?.range != range || spotifyTopFor != accountGeneration) spotifyTop = null
        val asked = accountGeneration
        spotifyTop = SpotifyTop.get(context, range)
        spotifyTopFor = asked
    }
    // The page keeps the last tab's charts up while the next one is read (see
    // above). Outside it they would be the wrong numbers: the tab the page was
    // left on, shown on the Library's Lifetime cards until Lifetime arrives.
    val shown = summary?.takeIf { pageOpen || it.period == period }
    return ReplayState(
        period = period,
        summary = shown,
        loading = loading || (summary != null && shown == null),
        memberSince = memberSince,
        spotifyTop = SpotifyTop.shown(spotifyTop, spotifyTopFor, accountGeneration, SpotifyTop.rangeFor(period)),
        importing = importing,
    ) to { next: ReplayPeriod -> picked = next }
}

/** `MM/YY` of the first month with any listening, recorded or imported. */
private fun memberSinceLabel(): String? =
    ListeningStats.allMonths().firstOrNull()?.let {
        "%02d/%02d".format(Locale.ROOT, it.monthValue, it.year % 100)
    }

/** How long a burst of artist lookups is allowed to settle before a rebuild. */
private const val SETTLE_MILLIS = 1_200L

/**
 * One run of a card's headline, and whether it is the emphasised part.
 *
 * The sentence lives here rather than in the story that draws it because it is
 * drawn twice — once on screen and once into the picture the share button
 * produces — and a card that says something different in the version people
 * send is worse than no picture at all.
 */
data class HeadlineRun(val text: String, val bold: Boolean)

/** Whether the app's language puts spaces between words. */
internal fun wordsAreSpaced(): Boolean = Locale.getDefault().language !in setOf("ja", "zh")

/** A headline of [parts] in reading order, each with whether it is the emphasised part, and [end] right after the last. */
internal fun runs(vararg parts: Pair<String, Boolean>, end: String = ""): List<HeadlineRun> {
    val gap = if (wordsAreSpaced()) " " else ""
    return parts.mapIndexed { index, (text, bold) ->
        HeadlineRun(if (index == parts.lastIndex) text else text + gap, bold)
    } + listOfNotNull(end.takeIf { it.isNotEmpty() }?.let { HeadlineRun(it, false) })
}

/** The text [id], which begins with a capital letter, as it is written in the middle of a sentence. */
private fun Context.insideSentence(@StringRes id: Int): String =
    tString(id).replaceFirstChar { it.lowercase(Locale.getDefault()) }

/** The sentence at the top of [page]. */
fun ReplaySummary.storyHeadline(context: Context, page: ReplayStoryPage): List<HeadlineRun> = when (page) {
    ReplayStoryPage.INTRO -> runs(
        context.tString(R.string.rp_replay_intro_start) to false,
        "Replay" to true,
        context.tString(R.string.rp_replay_intro_end) to false,
    )
    ReplayStoryPage.MINUTES -> runs(
        context.tString(R.string.rp_replay_minutes_start) to false,
        context.resources.tQuantity(
            R.plurals.rp_replay_minutes_unit,
            formatMinutes(totalMs).replace(",", "").toIntOrNull() ?: 0,
            formatMinutes(totalMs),
        ) to true,
        context.tString(R.string.rp_replay_minutes_end) to false,
    )
    ReplayStoryPage.SONGS -> runs(
        context.tString(R.string.rp_replay_songs_start) to false,
        context.replayCount(totalPlays, R.plurals.rp_replay_play_count) to true,
        context.tString(
            when (period) {
                ReplayPeriod.THIS_WEEK -> R.string.rp_replay_songs_end_week
                ReplayPeriod.THIS_MONTH -> R.string.rp_replay_songs_end
                ReplayPeriod.THIS_YEAR -> R.string.rp_replay_songs_end_year
                ReplayPeriod.ALL_TIME -> R.string.rp_replay_songs_end_all
            },
        ) to false,
    )
    ReplayStoryPage.ARTISTS -> runs(
        context.tString(
            when (period) {
                ReplayPeriod.THIS_WEEK -> R.string.rp_replay_artist_start_week
                ReplayPeriod.THIS_MONTH -> R.string.rp_replay_artist_start
                ReplayPeriod.THIS_YEAR -> R.string.rp_replay_artist_start_year
                ReplayPeriod.ALL_TIME -> R.string.rp_replay_artist_start_all
            },
        ) to false,
        context.insideSentence(R.string.rp_replay_artist_focus) to true,
        context.tString(R.string.rp_replay_artist_end) to false,
    )
    ReplayStoryPage.ALBUMS -> runs(
        context.tString(R.string.rp_replay_album_start) to false,
        context.insideSentence(R.string.rp_replay_album_focus) to true,
        context.tString(R.string.rp_replay_album_end) to false,
    )
    ReplayStoryPage.GENRES -> runs(
        context.tString(R.string.rp_replay_genre_start) to false,
        context.insideSentence(R.string.rp_replay_genre_focus) to true,
        context.tString(R.string.rp_replay_genre_end) to false,
    )
    ReplayStoryPage.HABITS -> runs(
        context.tString(R.string.rp_replay_habits_start) to false,
        context.replayCount(distinctSongs, R.plurals.rp_replay_song_count) to true,
        context.tString(R.string.rp_replay_habits_middle) to false,
        context.replayCount(distinctArtists, R.plurals.rp_replay_artist_count) to true,
        end = if (wordsAreSpaced()) "." else "。",
    )
    ReplayStoryPage.SUMMARY -> runs(
        context.tString(R.string.rp_replay_summary_start) to false,
        when (period) {
            ReplayPeriod.THIS_WEEK -> context.tString(R.string.rp_replay_summary_end_week)
            ReplayPeriod.ALL_TIME -> context.tString(R.string.rp_replay_summary_lifetime)
            else -> localizedLabel(context)
        } to true,
        context.tString(R.string.rp_replay_summary_end) to false,
    )
}

fun ReplayPeriod.localizedChip(context: Context): String = when (this) {
    ReplayPeriod.THIS_WEEK -> context.tString(R.string.rp_replay_this_week)
    ReplayPeriod.THIS_MONTH -> context.tString(R.string.rp_this_month)
    ReplayPeriod.THIS_YEAR -> context.tString(R.string.rp_this_year)
    ReplayPeriod.ALL_TIME -> context.tString(R.string.rp_all_time)
}

/** The period picker's short name for each stretch — see `PeriodPicker`. */
fun ReplayPeriod.localizedTab(context: Context): String = when (this) {
    ReplayPeriod.THIS_WEEK -> context.tString(R.string.rp_replay_period_weekly)
    ReplayPeriod.THIS_MONTH -> context.tString(R.string.rp_replay_period_monthly)
    ReplayPeriod.THIS_YEAR -> context.tString(R.string.rp_replay_period_yearly)
    ReplayPeriod.ALL_TIME -> context.tString(R.string.rp_replay_period_lifetime)
}

fun ReplaySummary.localizedLabel(context: Context): String = when (period) {
    ReplayPeriod.THIS_WEEK -> context.tString(R.string.rp_replay_this_week)
    ReplayPeriod.THIS_MONTH -> DateText.of(LocalDate.now(), "yMMMM")
        .replaceFirstChar { it.titlecase(Locale.getDefault()) }
    ReplayPeriod.THIS_YEAR -> LocalDate.now().year.toString()
    ReplayPeriod.ALL_TIME -> context.tString(R.string.rp_all_time)
}

/**
 * Which cover a card is washed in.
 *
 * The three cards that are *about* something take that thing's artwork. The rest
 * walk a pool of everything on the Replay, so a run of eight cards is lit by
 * eight different records rather than by the top song eight times.
 */
fun ReplaySummary.storyArtwork(page: ReplayStoryPage): String? {
    val pool = (
        songs.map { it.song.thumbnailUrl } +
            artists.map { it.artworkUrl } +
            albums.map { it.artworkUrl }
        ).filterNotNull().distinct()
    val pinned = when (page) {
        ReplayStoryPage.SONGS -> songs.firstOrNull()?.song?.thumbnailUrl
        ReplayStoryPage.ARTISTS -> artists.firstOrNull()?.artworkUrl
        ReplayStoryPage.ALBUMS -> albums.firstOrNull()?.artworkUrl
        else -> null
    }
    if (pinned != null) return pinned
    if (pool.isEmpty()) return null
    return pool[page.ordinal % pool.size]
}

/**
 * How far a card's palette is turned around the colour wheel.
 *
 * The mesh is sampled from artwork, and a Replay is frequently four covers by
 * two artists with the same art direction — which is a run of eight cards in one
 * shade of blue. Rotating the hue per card is what makes the story *look* like a
 * story: every one arrives a different colour, and because only the hue moves,
 * the saturation and lightness the mesh was tuned for are untouched, so no card
 * comes out muddy or blown out.
 *
 * The steps are irregular rather than an even eighth of the wheel: an even walk
 * reads as a colour-picker demo, and the gaps here keep neighbours far enough
 * apart to be obviously different without the run looking mechanical.
 */
fun storyHue(page: ReplayStoryPage): Float = when (page) {
    ReplayStoryPage.INTRO -> 0f
    ReplayStoryPage.MINUTES -> 40f
    ReplayStoryPage.SONGS -> 95f
    ReplayStoryPage.ARTISTS -> 145f
    ReplayStoryPage.ALBUMS -> 195f
    ReplayStoryPage.GENRES -> 240f
    ReplayStoryPage.HABITS -> 285f
    ReplayStoryPage.SUMMARY -> 325f
}

/** Which page of the story view something opens onto. */
enum class ReplayStoryPage {
    INTRO, MINUTES, ARTISTS, SONGS, ALBUMS, GENRES, HABITS, SUMMARY;

    companion object {
        val ordered: List<ReplayStoryPage> = entries
    }
}

// ── Formatting ──────────────────────────────────────────────────────────────

/**
 * Listening time, in the largest unit that still says something.
 *
 * Minutes up to a day's worth, then hours: "1,284 minutes" is a number people
 * read as a number, and "21 hours" is one they read as an amount. Past a
 * thousand hours neither works and it becomes days.
 */
fun formatListening(context: Context, ms: Long): String {
    val minutes = ms / 60_000
    return when {
        minutes < 60 -> context.tString(R.string.rp_minutes_short, minutes)
        minutes < 1_440 -> context.tString(R.string.rp_hours_minutes_short, minutes / 60, minutes % 60)
        else -> context.tString(R.string.rp_minutes_grouped_short, grouped(minutes))
    }
}

/** The headline figure on the minutes card: always minutes, always grouped. */
fun formatMinutes(ms: Long): String = grouped(ms / 60_000)

fun grouped(value: Long): String = String.format(Locale.US, "%,d", value)

/** "3 PM", "midnight" — an hour of the day said the way anyone would say it. */
fun formatHour(context: Context, hour: Int): String = when (hour) {
    0 -> context.tString(R.string.rp_midnight)
    12 -> context.tString(R.string.rp_midday)
    else -> DateText.hour(hour)
}

/** `2026-08-14` as "August 14". */
fun formatDay(iso: String): String = runCatching { DateText.of(LocalDate.parse(iso), "MMMMd") }.getOrDefault(iso)

fun Context.replayCount(count: Int, plural: Int): String =
    resources.tQuantity(plural, count, grouped(count.toLong()))

// ── Rows and cards ──────────────────────────────────────────────────────────

/**
 * One line of one chart, with the four categories flattened onto a common
 * shape.
 *
 * Songs, artists, albums and genres are unlike enough in the data layer to be
 * kept apart there and alike enough on screen to be drawn once. [rank] is
 * carried on the row rather than derived from its index because the same row is
 * drawn in three places — the page, a story, the shared poster — and only one of
 * them has an index to hand.
 */
data class ReplayRow(
    val key: String,
    val rank: Int,
    val title: String,
    val subtitle: String?,
    val artworkUrl: String?,
    val ms: Long,
    val plays: Int,
)

fun ReplaySummary.songRows(limit: Int): List<ReplayRow> =
    songs.take(limit).mapIndexed { index, entry ->
        ReplayRow(
            key = entry.song.videoId,
            rank = index + 1,
            title = entry.song.title,
            subtitle = entry.song.artist.takeIf { it.isNotBlank() },
            artworkUrl = entry.song.thumbnailUrl,
            ms = entry.ms,
            plays = entry.plays,
        )
    }

fun ReplaySummary.artistRows(limit: Int): List<ReplayRow> =
    artists.take(limit).mapIndexed { index, entry ->
        ReplayRow(
            key = entry.title,
            rank = index + 1,
            title = entry.title,
            subtitle = null,
            artworkUrl = entry.artworkUrl,
            ms = entry.ms,
            plays = entry.plays,
        )
    }

fun ReplaySummary.albumRows(limit: Int): List<ReplayRow> =
    albums.take(limit).mapIndexed { index, entry ->
        ReplayRow(
            key = entry.title + "|" + entry.subtitle.orEmpty(),
            rank = index + 1,
            title = entry.title,
            subtitle = entry.subtitle,
            artworkUrl = entry.artworkUrl,
            ms = entry.ms,
            plays = entry.plays,
        )
    }

/**
 * Genres, with the artwork deliberately dropped.
 *
 * The cover of whichever artist happened to lead the genre is not a picture of
 * the genre, and putting it there makes a row of five look like five artists
 * mislabelled. [com.music.spotui.replay.ui.InitialTile] stands in instead.
 */
fun ReplaySummary.genreRows(limit: Int): List<ReplayRow> =
    genres.take(limit).mapIndexed { index, entry ->
        ReplayRow(
            key = entry.title,
            rank = index + 1,
            title = entry.title,
            subtitle = null,
            artworkUrl = null,
            ms = entry.ms,
            plays = entry.plays,
        )
    }

/** One of the Replay headline cards shown on Library and inside Replay. */
data class ReplayHeroCard(
    val label: String,
    val value: String,
    val detail: String?,
    val artworkUrl: String?,
    val page: ReplayStoryPage,
)

/**
 * The four headline facts, in their Library navigation order: overview, songs,
 * artists and albums.
 *
 * Minutes leads because it is the one figure that needs no context to mean
 * something. A category with nothing in it is left out rather than shown empty:
 * a Replay of loose singles has no album chart, and a card reading "—" is worse
 * than three cards.
 */
fun ReplaySummary.cards(context: Context): List<ReplayHeroCard> = buildList {
    add(
        ReplayHeroCard(
            label = context.tString(R.string.rp_minutes_listened),
            value = formatMinutes(totalMs),
            detail = "${context.replayCount(totalPlays, R.plurals.rp_replay_play_count)} · " +
                localizedLabel(context),
            artworkUrl = songs.firstOrNull()?.song?.thumbnailUrl,
            page = ReplayStoryPage.MINUTES,
        ),
    )
    songs.firstOrNull()?.let {
        add(
            ReplayHeroCard(
                label = context.tString(R.string.rp_top_song),
                value = it.song.title,
                detail = "${it.song.artist} · ${context.replayCount(it.plays, R.plurals.rp_replay_play_count)}",
                artworkUrl = it.song.thumbnailUrl,
                page = ReplayStoryPage.SONGS,
            ),
        )
    }
    artists.firstOrNull()?.let {
        add(
            ReplayHeroCard(
                label = context.tString(R.string.rp_top_artist),
                value = it.title,
                detail = "${formatListening(context, it.ms)} · " +
                    context.replayCount(it.plays, R.plurals.rp_replay_play_count),
                artworkUrl = it.artworkUrl,
                page = ReplayStoryPage.ARTISTS,
            ),
        )
    }
    albums.firstOrNull()?.let {
        add(
            ReplayHeroCard(
                label = context.tString(R.string.rp_top_album),
                value = it.title,
                detail = listOfNotNull(it.subtitle, formatListening(context, it.ms)).joinToString(" · "),
                artworkUrl = it.artworkUrl,
                page = ReplayStoryPage.ALBUMS,
            ),
        )
    }
}
