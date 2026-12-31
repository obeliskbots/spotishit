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
package com.music.spotui.wrapped

import android.content.Context
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyPlaylist
import com.music.spotui.cache.ThermalGuard
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.power.PowerMode
import com.music.spotui.replay.replayYearRoute
import com.music.spotui.replay.stats.ListeningStats
import com.music.spotui.replay.stats.RankedEntry
import com.music.spotui.replay.stats.ReplayYearData
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.insidePage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.NumberFormat
import java.time.LocalDate
import java.time.Month
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * When the Wrapped chip shows on Home and which year it covers.
 *
 * The chip shows from the 1st of December to the 15th of January, the weeks in which year-end
 * summaries are published, and at any time while the account's home feed carries a Wrapped chip
 * of its own. In December it covers the current year; in January, the year that just ended.
 */
object WrappedSeason {
    /** Whether [today] falls in the Wrapped weeks. */
    fun inSeason(today: LocalDate): Boolean =
        today.month == Month.DECEMBER || (today.month == Month.JANUARY && today.dayOfMonth <= 15)

    /**
     * The year the page covers: this year in December, the year before otherwise. In November the
     * page is only there when the account has its summary already, which is then this year's.
     */
    fun year(today: LocalDate): Int = if (today.month >= Month.NOVEMBER) today.year else today.year - 1
}

/** One yearly summary playlist: the account's own ([yours]) or one of the catalog's. */
data class WrappedPlaylist(val id: String, val name: String, val image: String, val yours: Boolean)

/**
 * Finds the yearly summary playlists for a year.
 *
 * The account's library is asked for playlists whose name contains the year (the personal
 * "Your Top Songs" playlist is saved there when the summary is opened), and the catalog is
 * searched for the year's summary and chart playlists. Only playlists published by the service
 * itself whose name starts like a yearly summary and names the year are kept. Results are kept in
 * memory per account and year, and in the account's offline catalog, so the page opens on the
 * last list at once; a list older than [FRESH_MS] is shown while it is looked up again.
 */
object WrappedPlaylists {
    private const val TAG = "SpotishitWrapped"
    private const val MAX = 12
    private const val FRESH_MS = 5 * 60 * 1000L
    private const val VERSION = 1

    /** Lists by account, generation and year, with the time each was found. */
    private val cache = ConcurrentHashMap<String, Pair<Long, List<WrappedPlaylist>>>()

    /** The year's listening summary of the Wrapped page, kept for a quick return to it. */
    private val years = ConcurrentHashMap<Int, ReplayYearData>()

    private fun keyOf(context: Context, year: Int): Pair<HomeCache.Scope, String> {
        val scope = HomeCache.scope(context.applicationContext)
        return scope to "${scope.key}|${scope.generation}|$year"
    }

    private fun partName(year: Int) = "wrapped-$year"

    /** The list in memory for [year] and the signed-in account, or null. */
    fun cached(context: Context, year: Int): List<WrappedPlaylist>? = cache[keyOf(context, year).second]?.second

    /** Whether the list in memory for [year] was found recently enough to show without looking again. */
    fun fresh(context: Context, year: Int): Boolean =
        cache[keyOf(context, year).second]?.let { System.currentTimeMillis() - it.first in 0 until FRESH_MS } == true

    /** The list stored in the offline catalog for [year], placed in memory when memory has none. */
    suspend fun stored(context: Context, year: Int): List<WrappedPlaylist>? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val (scope, key) = keyOf(app, year)
        cache[key]?.let { return@withContext it.second }
        if (scope.key.isBlank()) return@withContext null
        val json = runCatching { HomeCache.persistent(app).extra(scope.key, partName(year)) }.getOrNull() ?: return@withContext null
        val saved = runCatching { decode(json) }.getOrNull() ?: return@withContext null
        if (HomeCache.isUnchanged(app, scope.key, scope.generation)) cache.putIfAbsent(key, saved)
        saved.second
    }

    /** The year's listening summary from memory, or null before it was read in this process. */
    fun cachedYear(year: Int): ReplayYearData? = years[year]

    /** Reads the year's listening summary and keeps it for the next visit. */
    suspend fun year(year: Int): ReplayYearData? =
        runCatching { ListeningStats.year(year) }.getOrNull()?.also { years[year] = it }

    private fun encode(list: List<WrappedPlaylist>, savedAt: Long): org.json.JSONObject {
        val items = org.json.JSONArray()
        list.forEach {
            items.put(org.json.JSONObject().put("id", it.id).put("name", it.name).put("image", it.image).put("yours", it.yours))
        }
        return org.json.JSONObject().put("version", VERSION).put("savedAt", savedAt).put("playlists", items)
    }

    private fun decode(json: org.json.JSONObject): Pair<Long, List<WrappedPlaylist>>? {
        if (json.optInt("version") != VERSION) return null
        val items = json.optJSONArray("playlists") ?: return null
        val list = (0 until items.length()).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            if (id.isBlank()) null else WrappedPlaylist(id, item.optString("name"), item.optString("image"), item.optBoolean("yours"))
        }
        return if (list.isEmpty()) null else json.optLong("savedAt") to list
    }

    /** How a yearly summary playlist's name begins, lower case. */
    private val SUMMARY_NAMES = listOf(
        "your top songs", "your wrapped", "wrapped", "your artists revealed",
        "top tracks of", "top songs of", "top artists of", "top albums of", "top podcasts of",
    )

    /**
     * The playlists for [year], from memory when they were found recently for this account, and
     * looked up again otherwise. A list that was found is kept in memory and in the offline catalog.
     */
    suspend fun load(context: Context, year: Int): List<WrappedPlaylist> = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val (scope, key) = keyOf(app, year)
        cache[key]?.let { if (System.currentTimeMillis() - it.first in 0 until FRESH_MS) return@withContext it.second }
        val signedIn = scope.key.isNotBlank() &&
            withTimeoutOrNull(8_000L) { SpotifyTokenProvider.ensureToken(app) } == true
        val catalogReady = signedIn || runCatching { SpotifyTokenProvider.ensurePublicCatalogToken(app) }.getOrDefault(false)
        val found = coroutineScope {
            val library = if (signedIn) {
                async {
                    Spotify.myPlaylists(limit = 50, textFilter = year.toString())
                        .onFailure { Log.w(TAG, "Library lookup failed for $year", it) }
                        .getOrNull()?.items.orEmpty()
                }
            } else {
                null
            }
            val searched = if (catalogReady) {
                listOf("Your Top Songs $year", "Top Tracks of $year", "Wrapped $year").map { query ->
                    async {
                        Spotify.search(query, types = listOf("playlist"), limit = 20)
                            .onFailure { Log.w(TAG, "Search failed for $query", it) }
                            .getOrNull()?.playlists?.items.orEmpty()
                    }
                }
            } else {
                emptyList()
            }
            pick(year, library?.await().orEmpty(), searched.awaitAll().flatten())
        }
        if (found.isNotEmpty() && HomeCache.isUnchanged(app, scope.key, scope.generation)) {
            val now = System.currentTimeMillis()
            cache[key] = now to found
            if (scope.key.isNotBlank()) {
                runCatching { HomeCache.persistent(app).saveExtra(scope.key, partName(year), encode(found, now)) }
                    .onFailure { Log.w(TAG, "Wrapped playlists were not stored", it) }
            }
        }
        found.ifEmpty { cache[key]?.second.orEmpty() }
    }

    /**
     * The playlists to show for [year]: the library's first, then the catalog's, the personal
     * and summary playlists ahead of the charts and the global chart ahead of regional ones.
     */
    internal fun pick(year: Int, library: List<SpotifyPlaylist>, catalog: List<SpotifyPlaylist>): List<WrappedPlaylist> {
        val wanted = year.toString()
        fun fromService(playlist: SpotifyPlaylist): Boolean {
            val owner = playlist.owner ?: return false
            return owner.id.equals("spotify", ignoreCase = true) || owner.displayName.equals("Spotify", ignoreCase = true)
        }
        fun matches(playlist: SpotifyPlaylist): Boolean {
            val lower = playlist.name.trim().lowercase()
            return playlist.id.isNotBlank() && wanted in lower && fromService(playlist) &&
                SUMMARY_NAMES.any { lower.startsWith(it) }
        }
        fun rank(name: String): Int {
            val lower = name.lowercase()
            return when {
                lower.startsWith("your") -> 0
                "wrapped" in lower -> 1
                "global" in lower -> 2
                else -> 3
            }
        }
        val own = library.filter(::matches).map { it.tile(yours = true) }
        val others = catalog.filter(::matches).sortedBy { rank(it.name) }.map { it.tile(yours = false) }
        return (own + others).distinctBy { it.id }.take(MAX)
    }

    private fun SpotifyPlaylist.tile(yours: Boolean) =
        WrappedPlaylist(id, name, images.firstOrNull()?.url.orEmpty(), yours)

    /** Forgets every loaded list and summary. */
    fun clear() {
        cache.clear()
        years.clear()
    }
}

// ---------------------------------------------------------------------------------------------
// Shortcut & section data models
// ---------------------------------------------------------------------------------------------

/** One actionable item in the 2-column Wrapped shortcut grid. */
internal sealed interface WrappedShortcut {
    val key: String

    data class Story(val year: Int) : WrappedShortcut {
        override val key: String = "shortcut-story-$year"
    }

    data object Replay : WrappedShortcut {
        override val key: String = "shortcut-replay"
    }

    data class Playlist(val playlist: WrappedPlaylist) : WrappedShortcut {
        override val key: String = "shortcut-playlist-${playlist.id}"
    }

    data class Artist(val artist: RankedEntry) : WrappedShortcut {
        override val key: String = "shortcut-artist-${artist.title}"
    }
}

/**
 * Builds up to 8 shortcut tiles for the top 2-column grid, always pairing every item with a real
 * destination. Places Your Wrapped first, Your Replay second, the user's own Top Songs playlist
 * third (matching the reference's Row 2 Left position), and up to five more catalog playlists.
 * If the resulting list has an odd count and a top artist is known, that artist balances the final row.
 */
internal fun buildShortcutTiles(
    year: Int,
    playlists: List<WrappedPlaylist>,
    topArtist: RankedEntry?,
): List<WrappedShortcut> {
    val tiles = ArrayList<WrappedShortcut>(8)
    tiles.add(WrappedShortcut.Story(year))
    tiles.add(WrappedShortcut.Replay)
    val personal = playlists.firstOrNull { it.yours }
    if (personal != null) {
        tiles.add(WrappedShortcut.Playlist(personal))
    }
    val remaining = playlists.filter { it.id != personal?.id }
    val room = (8 - tiles.size).coerceAtLeast(0)
    remaining.take(room).forEach { tiles.add(WrappedShortcut.Playlist(it)) }
    if (tiles.size < 8 && tiles.size % 2 == 1 && topArtist != null) {
        tiles.add(WrappedShortcut.Artist(topArtist))
    }
    return tiles
}

/** One square card in the "Made for you" row. */
internal sealed interface MadeForYouItem {
    val key: String
    val caption: String

    data class ReplayHub(val year: Int, override val caption: String) : MadeForYouItem {
        override val key: String = "mfy-replay-$year"
    }

    data class TopSongs(val playlist: WrappedPlaylist, override val caption: String) : MadeForYouItem {
        override val key: String = "mfy-playlist-${playlist.id}"
    }

    data class YearStory(val year: Int, override val caption: String) : MadeForYouItem {
        override val key: String = "mfy-story-$year"
    }

    data class TopAlbum(val album: RankedEntry, override val caption: String) : MadeForYouItem {
        override val key: String = "mfy-album-${album.title}"
    }
}

/** Builds the real clickable items for the "Made for you" showcase row. */
internal fun buildMadeForYouItems(
    year: Int,
    playlists: List<WrappedPlaylist>,
    yearData: ReplayYearData?,
): List<MadeForYouItem> {
    val items = ArrayList<MadeForYouItem>(4)
    val minutes = yearData?.summary?.minutes ?: 0L
    val replayCaption = if (minutes > 1L) {
        Lang.format("{} minutes listened and top charts.", NumberFormat.getIntegerInstance(Locale.getDefault()).format(minutes))
    } else {
        Lang.t("Your listening stats and top charts.")
    }
    items.add(MadeForYouItem.ReplayHub(year, replayCaption))

    val personal = playlists.firstOrNull { it.yours }
    if (personal != null) {
        items.add(
            MadeForYouItem.TopSongs(
                playlist = personal,
                caption = Lang.t("The songs you played most this year."),
            ),
        )
    }

    items.add(
        MadeForYouItem.YearStory(
            year = year,
            caption = Lang.t("Relive your year in listening, slide by slide."),
        ),
    )

    val topAlbum = yearData?.summary?.albums?.firstOrNull { !it.artworkUrl.isNullOrBlank() }
    if (topAlbum != null) {
        items.add(
            MadeForYouItem.TopAlbum(
                album = topAlbum,
                caption = Lang.format("Your most played album: {}", topAlbum.title),
            ),
        )
    }
    return items
}

/**
 * The listening time under a top artist or album card. Replay ranks both by listening time, so the
 * numbers fall in the same order as the cards; a play count is shown only when no time was recorded.
 */
internal fun formatArtistMetric(plays: Int, ms: Long): String {
    val minutes = ms / 60_000L
    return when {
        minutes >= 120L -> {
            val hours = minutes / 60L
            val rem = minutes % 60L
            if (rem > 0L) Lang.format("{}h {}m", hours, rem)
            else Lang.format("{}h", hours)
        }
        minutes >= 1L -> Lang.format("{} min", minutes)
        ms > 0L -> Lang.t("Under a minute")
        plays > 1 -> Lang.format("{} plays", plays)
        plays == 1 -> Lang.t("1 play")
        else -> Lang.t("No plays")
    }
}

// ---------------------------------------------------------------------------------------------
// Page
// ---------------------------------------------------------------------------------------------

/**
 * The Wrapped page under the Home filter chip: a 2-column shortcut grid (Your Wrapped story,
 * Your Replay hub, and the year's summary playlists), the framed "Your <year> Wrapped" hero card
 * with a one-shot luminous border sweep, the "Made for you" square feature row, top artists in
 * editorial portrait cards, and the year's catalog playlists and top albums.
 */
@Composable
fun WrappedFeed(navController: NavController) {
    val context = LocalContext.current
    val year = remember { WrappedSeason.year(LocalDate.now()) }
    val still = remember(context) { PowerMode.heatFloor(context) != ThermalGuard.NONE }
    val motion = rememberWrappedMotion()

    // The last list and summary show at once; a list older than a few minutes is looked up again
    // and replaced only when it changed.
    var playlists by remember(year) { mutableStateOf(WrappedPlaylists.cached(context, year).orEmpty()) }
    LaunchedEffect(year) {
        if (playlists.isEmpty()) WrappedPlaylists.stored(context, year)?.let { playlists = it }
        if (WrappedPlaylists.fresh(context, year)) return@LaunchedEffect
        val loaded = runCatching { WrappedPlaylists.load(context, year) }.getOrDefault(emptyList())
        if (loaded.isNotEmpty() && loaded != playlists) playlists = loaded
    }
    var yearData by remember(year) { mutableStateOf(WrappedPlaylists.cachedYear(year)) }
    LaunchedEffect(year) {
        val read = WrappedPlaylists.year(year)
        if (read != null && read != yearData) yearData = read
    }

    val openStory = remember(navController, year) {
        { navController.navigate(replayYearRoute(year)) { launchSingleTop = true } }
    }
    val openReplay = remember(navController) {
        { navController.navigate(Routes.Replay.route) { launchSingleTop = true } }
    }
    val openPlaylist = remember(navController) {
        { playlist: WrappedPlaylist -> navController.navigate(playlistRoute(playlist.id, playlist.name)) }
    }
    val openArtist = remember(navController) {
        { artist: RankedEntry -> navController.navigate(artistRoute(artist.title, artist.browseId.orEmpty())) }
    }
    val openAlbum = remember(navController) {
        { album: RankedEntry ->
            navController.navigate(albumRoute(album.title, album.subtitle.orEmpty(), id = album.browseId.orEmpty()))
        }
    }

    WrappedFeedContent(
        year = year,
        playlists = playlists,
        yearData = yearData,
        motion = motion,
        still = still,
        onOpenStory = openStory,
        onOpenReplay = openReplay,
        onOpenPlaylist = openPlaylist,
        onOpenArtist = openArtist,
        onOpenAlbum = openAlbum,
    )
}

/**
 * Pure presentation composable for the Wrapped tab, taking already-loaded data and motion state so
 * it stays directly renderable in headless Robolectric visual checks as well as live on device.
 */
@Composable
internal fun WrappedFeedContent(
    year: Int,
    playlists: List<WrappedPlaylist>,
    yearData: ReplayYearData?,
    motion: WrappedMotionState,
    still: Boolean,
    onOpenStory: () -> Unit,
    onOpenReplay: () -> Unit,
    onOpenPlaylist: (WrappedPlaylist) -> Unit,
    onOpenArtist: (RankedEntry) -> Unit,
    onOpenAlbum: (RankedEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val artists = remember(yearData) { yearData?.summary?.artists.orEmpty().take(10) }
    val albums = remember(yearData) { yearData?.summary?.albums.orEmpty().take(10) }
    val shortcuts = remember(year, playlists, artists) {
        buildShortcutTiles(year, playlists, artists.firstOrNull())
    }
    val madeForYou = remember(year, playlists, yearData) {
        buildMadeForYouItems(year, playlists, yearData)
    }
    val catalogPlaylists = remember(playlists) { playlists.filter { !it.yours } }

    Column(modifier = modifier.insidePage().fillMaxWidth().padding(top = 4.dp)) {
        ShortcutGrid(
            tiles = shortcuts,
            still = still,
            onOpenStory = onOpenStory,
            onOpenReplay = onOpenReplay,
            onOpenPlaylist = onOpenPlaylist,
            onOpenArtist = onOpenArtist,
            modifier = Modifier.staggerReveal(motion.gridReveal, travel = 8.dp),
        )

        YearHeroCard(
            year = year,
            motion = motion,
            still = still,
            onOpen = onOpenStory,
            modifier = Modifier.staggerReveal(motion.cardReveal, travel = 12.dp),
        )

        Column(Modifier.staggerReveal(motion.rowsReveal, travel = 12.dp)) {
            MadeForYouSection(
                items = madeForYou,
                still = still,
                onOpenStory = onOpenStory,
                onOpenReplay = onOpenReplay,
                onOpenPlaylist = onOpenPlaylist,
                onOpenAlbum = onOpenAlbum,
            )

            if (artists.isNotEmpty()) {
                TopArtistsSection(
                    artists = artists,
                    still = still,
                    onOpenArtist = onOpenArtist,
                )
            }

            if (catalogPlaylists.isNotEmpty()) {
                YearMusicSection(
                    year = year,
                    playlists = catalogPlaylists,
                    still = still,
                    onOpenPlaylist = onOpenPlaylist,
                )
            }

            if (albums.size >= 2) {
                TopAlbumsSection(
                    albums = albums,
                    still = still,
                    onOpenAlbum = onOpenAlbum,
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }
}

// ---------------------------------------------------------------------------------------------
// Sections
// ---------------------------------------------------------------------------------------------

@Composable
private fun SectionHeading(title: String) {
    Text(
        text = title,
        color = ZiroTextPrimary,
        fontFamily = AppSans,
        fontSize = 21.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.3).sp,
        modifier = Modifier.padding(start = 16.dp, top = 28.dp, end = 16.dp, bottom = 12.dp),
    )
}

/** Two-column grid of compact 48 dp shortcut tiles, matching the Home and Wrapped proportions. */
@Composable
private fun ShortcutGrid(
    tiles: List<WrappedShortcut>,
    still: Boolean,
    onOpenStory: () -> Unit,
    onOpenReplay: () -> Unit,
    onOpenPlaylist: (WrappedPlaylist) -> Unit,
    onOpenArtist: (RankedEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val rows = (tiles.size + 1) / 2
        for (row in 0 until rows) {
            val first = tiles[row * 2]
            val second = tiles.getOrNull(row * 2 + 1)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ShortcutTileItem(
                    item = first,
                    still = still,
                    onOpenStory = onOpenStory,
                    onOpenReplay = onOpenReplay,
                    onOpenPlaylist = onOpenPlaylist,
                    onOpenArtist = onOpenArtist,
                    modifier = Modifier.weight(1f),
                )
                if (second != null) {
                    ShortcutTileItem(
                        item = second,
                        still = still,
                        onOpenStory = onOpenStory,
                        onOpenReplay = onOpenReplay,
                        onOpenPlaylist = onOpenPlaylist,
                        onOpenArtist = onOpenArtist,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ShortcutTileItem(
    item: WrappedShortcut,
    still: Boolean,
    onOpenStory: () -> Unit,
    onOpenReplay: () -> Unit,
    onOpenPlaylist: (WrappedPlaylist) -> Unit,
    onOpenArtist: (RankedEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    when (item) {
        is WrappedShortcut.Story -> ShortcutTileFrame(
            title = Lang.t("Your Wrapped"),
            still = still,
            onClick = onOpenStory,
            modifier = modifier,
        ) {
            YourWrappedTileCover(item.year)
        }
        WrappedShortcut.Replay -> ShortcutTileFrame(
            title = Lang.t("Your Replay"),
            still = still,
            onClick = onOpenReplay,
            modifier = modifier,
        ) {
            YourReplayTileCover()
        }
        is WrappedShortcut.Playlist -> ShortcutTileFrame(
            title = item.playlist.name,
            still = still,
            onClick = { onOpenPlaylist(item.playlist) },
            modifier = modifier,
        ) {
            ArtworkOrFallback(url = item.playlist.image, label = item.playlist.name)
        }
        is WrappedShortcut.Artist -> ShortcutTileFrame(
            title = item.artist.title,
            still = still,
            onClick = { onOpenArtist(item.artist) },
            modifier = modifier,
        ) {
            ArtworkOrFallback(url = item.artist.artworkUrl.orEmpty(), label = item.artist.title)
        }
    }
}

/** One compact 48 dp shortcut tile with flush-left square cover and bold 2-line title. */
@Composable
private fun ShortcutTileFrame(
    title: String,
    still: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cover: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(48.dp)
            .pressScale(interaction, pressedScale = 0.97f, still = still)
            .clip(RoundedCornerShape(4.dp))
            .background(GridBackground)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Box(Modifier.size(48.dp)) { cover() }
        Text(
            text = title,
            color = ZiroTextPrimary,
            fontFamily = AppSans,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
            lineHeight = 15.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 9.dp, end = 8.dp),
        )
    }
}

/**
 * The centerpiece "Your <year> Wrapped" card: dark charcoal-indigo canvas with film grain,
 * blurred iridescent acoustic ripples above and below, a one-shot travelling gradient border light,
 * lavender display typography, and a compact white "Let's go" pill.
 */
@Composable
private fun YearHeroCard(
    year: Int,
    motion: WrappedMotionState,
    still: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cardInteraction = remember { MutableInteractionSource() }
    val pillInteraction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .padding(start = 16.dp, end = 16.dp, top = 24.dp)
            .fillMaxWidth()
            .aspectRatio(1.635f)
            .pressScale(cardInteraction, pressedScale = 0.985f, still = still)
            .clip(RoundedCornerShape(16.dp))
            .wrappedHeroSurface(waveProgress = motion.waveBloom)
            .wrappedHeroBorderOverlay(cornerRadiusDp = 16f, borderProgress = motion.borderSweep)
            .clickable(interactionSource = cardInteraction, indication = null, role = Role.Button, onClick = onOpen),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        ) {
            // Places the headline in the quiet dark charcoal band cleanly beneath the upper waves.
            Spacer(Modifier.weight(0.24f))
            Text(
                text = Lang.format("Your {} Wrapped", year),
                color = WrappedPalette.CardLavender,
                fontFamily = AppTitle,
                fontSize = 25.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-0.5).sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.graphicsLayer { scaleX = 1.09f },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = Lang.t("Dive into your year in listening."),
                color = WrappedPalette.CardSubtitle.copy(alpha = 0.95f),
                fontFamily = AppSans,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Normal,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.weight(0.29f))
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .pressScale(pillInteraction, pressedScale = 0.94f, still = still)
                    .shadow(elevation = 4.dp, shape = RoundedCornerShape(50), clip = false)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White)
                    .clickable(
                        interactionSource = pillInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = onOpen,
                    )
                    .padding(horizontal = 19.dp, vertical = 8.dp),
            ) {
                Text(
                    text = Lang.t("Let's go"),
                    color = WrappedPalette.PillText,
                    fontFamily = AppSans,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(27.dp))
        }
    }
}

/** "Made for you" row of 144 dp square cards with muted 2-line captions and faded scroll edges. */
@Composable
private fun MadeForYouSection(
    items: List<MadeForYouItem>,
    still: Boolean,
    onOpenStory: () -> Unit,
    onOpenReplay: () -> Unit,
    onOpenPlaylist: (WrappedPlaylist) -> Unit,
    onOpenAlbum: (RankedEntry) -> Unit,
) {
    if (items.isEmpty()) return
    SectionHeading(Lang.t("Made for you"))
    val scrollState = rememberScrollState()
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScrollFade(scrollState)
            .horizontalScroll(scrollState)
            .padding(horizontal = 16.dp),
    ) {
        for (i in items.indices) {
            when (val item = items[i]) {
                is MadeForYouItem.ReplayHub -> SquareCaptionCard(
                    caption = item.caption,
                    still = still,
                    onClick = onOpenReplay,
                ) {
                    ReplayFeatureCover(item.year, Modifier.fillMaxSize())
                }
                is MadeForYouItem.TopSongs -> SquareCaptionCard(
                    caption = item.caption,
                    still = still,
                    onClick = { onOpenPlaylist(item.playlist) },
                ) {
                    ArtworkOrFallback(url = item.playlist.image, label = item.playlist.name)
                }
                is MadeForYouItem.YearStory -> SquareCaptionCard(
                    caption = item.caption,
                    still = still,
                    onClick = onOpenStory,
                ) {
                    StoryFeatureCover(item.year, Modifier.fillMaxSize())
                }
                is MadeForYouItem.TopAlbum -> SquareCaptionCard(
                    caption = item.caption,
                    still = still,
                    onClick = { onOpenAlbum(item.album) },
                ) {
                    ArtworkOrFallback(url = item.album.artworkUrl.orEmpty(), label = item.album.title)
                }
            }
        }
    }
}

/** One 144 dp square card with a 2-line muted caption below, matching the reference's Made for you cards. */
@Composable
private fun SquareCaptionCard(
    caption: String,
    still: Boolean,
    onClick: () -> Unit,
    art: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .width(144.dp)
            .pressScale(interaction, pressedScale = 0.97f, still = still)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .size(144.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(GridBackground),
        ) {
            art()
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = caption,
            color = ZiroTextSecondary,
            fontFamily = AppSans,
            fontSize = 12.sp,
            lineHeight = 15.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** "Your top artists" row in tall editorial portrait cards with faded horizontal edges. */
@Composable
private fun TopArtistsSection(
    artists: List<RankedEntry>,
    still: Boolean,
    onOpenArtist: (RankedEntry) -> Unit,
) {
    SectionHeading(Lang.t("Your top artists"))
    val scrollState = rememberScrollState()
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScrollFade(scrollState)
            .horizontalScroll(scrollState)
            .padding(horizontal = 16.dp),
    ) {
        for (i in artists.indices) {
            ArtistPortraitCard(
                rank = i + 1,
                artist = artists[i],
                still = still,
                onClick = { onOpenArtist(artists[i]) },
            )
        }
    }
}

@Composable
private fun ArtistPortraitCard(
    rank: Int,
    artist: RankedEntry,
    still: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val scrim = remember {
        Brush.verticalGradient(
            colorStops = arrayOf(
                0.00f to Color.Transparent,
                0.46f to Color.Transparent,
                0.76f to Color(0x990D0D12),
                1.00f to Color(0xE60B0B10),
            ),
        )
    }
    val metric = remember(artist.plays, artist.ms) { formatArtistMetric(artist.plays, artist.ms) }
    Box(
        modifier = Modifier
            .width(128.dp)
            .height(184.dp)
            .pressScale(interaction, pressedScale = 0.97f, still = still)
            .clip(RoundedCornerShape(10.dp))
            .background(GridBackground)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
    ) {
        val url = artist.artworkUrl?.trim().orEmpty()
        if (url.isNotEmpty()) {
            ResilientArtworkImage(
                url = url,
                modifier = Modifier.fillMaxSize(),
                highRes = false,
                compact = true,
                contentDescription = "",
            )
        } else {
            ArtistPortraitFallback(name = artist.title, modifier = Modifier.fillMaxSize())
        }
        Box(Modifier.fillMaxSize().drawBehind { drawRect(scrim) })
        Text(
            text = "#$rank",
            color = if (rank == 1) WrappedPalette.CardLavender else Color.White.copy(alpha = 0.92f),
            fontFamily = AppSans,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(50))
                .background(Color(0x99111117))
                .padding(horizontal = 8.dp, vertical = 2.dp),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 10.dp, vertical = 10.dp),
        ) {
            Text(
                text = Lang.name(artist.title),
                color = Color.White,
                fontFamily = AppSans,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = metric,
                color = Color(0xFFD0D0DC),
                fontFamily = AppSans,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** "<year> in Music" row of yearly catalog playlists with faded horizontal edges. */
@Composable
private fun YearMusicSection(
    year: Int,
    playlists: List<WrappedPlaylist>,
    still: Boolean,
    onOpenPlaylist: (WrappedPlaylist) -> Unit,
) {
    SectionHeading(Lang.format("{} in Music", year))
    val scrollState = rememberScrollState()
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScrollFade(scrollState)
            .horizontalScroll(scrollState)
            .padding(horizontal = 16.dp),
    ) {
        for (i in playlists.indices) {
            val playlist = playlists[i]
            SquareTitledCard(
                title = playlist.name,
                subtitle = Lang.t("Spotify"),
                imageUrl = playlist.image,
                cardSizeDp = 144,
                still = still,
                onClick = { onOpenPlaylist(playlist) },
            )
        }
    }
}

/** "Your top albums" row from Replay listening history with faded horizontal edges. */
@Composable
private fun TopAlbumsSection(
    albums: List<RankedEntry>,
    still: Boolean,
    onOpenAlbum: (RankedEntry) -> Unit,
) {
    SectionHeading(Lang.t("Your top albums"))
    val scrollState = rememberScrollState()
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScrollFade(scrollState)
            .horizontalScroll(scrollState)
            .padding(horizontal = 16.dp),
    ) {
        for (i in albums.indices) {
            val album = albums[i]
            SquareTitledCard(
                title = album.title,
                subtitle = album.subtitle.orEmpty().ifBlank { formatArtistMetric(album.plays, album.ms) },
                imageUrl = album.artworkUrl.orEmpty(),
                cardSizeDp = 136,
                still = still,
                onClick = { onOpenAlbum(album) },
            )
        }
    }
}

@Composable
private fun SquareTitledCard(
    title: String,
    subtitle: String,
    imageUrl: String,
    cardSizeDp: Int,
    still: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .width(cardSizeDp.dp)
            .pressScale(interaction, pressedScale = 0.97f, still = still)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .size(cardSizeDp.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(GridBackground),
        ) {
            ArtworkOrFallback(url = imageUrl, label = title)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            color = ZiroTextPrimary,
            fontFamily = AppSans,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 16.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = ZiroTextSecondary,
                fontFamily = AppSans,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ArtworkOrFallback(url: String, label: String) {
    val clean = url.trim()
    if (clean.isNotEmpty()) {
        ResilientArtworkImage(
            url = clean,
            modifier = Modifier.fillMaxSize(),
            highRes = false,
            compact = true,
            contentDescription = "",
        )
    } else {
        ArtistPortraitFallback(name = label, modifier = Modifier.fillMaxSize())
    }
}
