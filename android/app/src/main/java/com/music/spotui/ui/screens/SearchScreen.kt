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

import android.os.Bundle
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.PodcastModel
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.RecentItem
import com.music.spotui.data.preferences.addRecentItem
import com.music.spotui.data.preferences.catalogId
import com.music.spotui.data.preferences.getRecentItems
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.data.preferences.recentAlbum
import com.music.spotui.di.SongPlayer
import com.music.spotui.local.LocalChips
import com.music.spotui.local.LocalGroupRow
import com.music.spotui.local.LocalGroupedCard
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.local.LocalPermissionCard
import com.music.spotui.local.LocalSongRow
import com.music.spotui.local.playLocalSongs
import com.music.spotui.modes.AppModes
import com.music.spotui.play.LikeBus
import com.music.spotui.play.SearchOverlay
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.radio.RadioDirectory
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.EpisodeListRow
import com.music.spotui.ui.components.SaveButton
import com.music.spotui.ui.components.SaveSheet
import com.music.spotui.ui.components.offlineUnavailableContent
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIds
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.navigation.categoryRoute
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.navigation.localArtistRoute
import com.music.spotui.ui.navigation.localFolderRoute
import com.music.spotui.ui.navigation.showRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.PageGrey
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.viewmodel.SearchViewModel
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.columnsOnPage
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.update.CatalogUnavailable
import com.music.spotui.update.RefreshCatalogOnConnectionChange

/** What the search looks through while Spotify is switched off. */
private const val LOCAL = "Local"
private const val PODCASTS = "Podcasts"

@Composable
fun SearchScreen(navController: NavController) {
    // The Search overlay keeps its views and state in static fields that a new activity does
    // not restore, so the activity stays while Search is open.
    com.music.spotui.ui.HiddenUiRelease.KeepWhile(true, "search")
    val context = LocalContext.current
    val modes by AppModes.state.collectAsState()
    LaunchedEffect(context) { AppModes.ensure(context) }

    if (!modes.spotify) {
        LocalSearchScreen(navController = navController)
        return
    }

    LaunchedEffect(context) {
        com.music.spotui.data.api.BrowseTileImages.warmNetworkIfNeeded(context)
    }

    val searchViewModel : SearchViewModel = hiltViewModel()
    val results by searchViewModel.results.collectAsState()

    // Results are live search hits (or empty); never gate the search UI on them.
    val searchResults = (results as? Response.Success)?.data ?: SearchResults()

    Surface(
        modifier = Modifier.fillMaxSize().themedBackground(AppBackground)
    ) {
        SumUpSearchScreen(navController = navController, searchResults, searchViewModel)
    }
}



@OptIn(ExperimentalFoundationApi::class, ExperimentalGlideComposeApi::class)
@Composable
fun SumUpSearchScreen(
    navController: NavController,
    results: SearchResults,
    searchViewModel: SearchViewModel,
) {
    val context = LocalContext.current

    // The shell overlay clears these states through reflection, so keep explicit
    // handles for them as well as the delegated values.
    val textState = remember { mutableStateOf("") }
    var text by textState
    // Recents are the *items opened from results* (songs/artists/albums), not the
    // typed queries, and only appear once the user taps into the search bar.
    val searchFocusedState = remember { mutableStateOf(false) }
    var searchFocused by searchFocusedState
    var recents by remember {
        mutableStateOf(com.music.spotui.data.preferences.getRecentItems(context))
    }
    val recordRecent: (com.music.spotui.data.preferences.RecentItem) -> Unit = { item ->
        com.music.spotui.data.preferences.addRecentItem(context, item)
        recents = com.music.spotui.data.preferences.getRecentItems(context)
    }
    // Live Spotify search results for the current query.
    val searchedList = results.songs
    // One relevance-mixed list (songs, artists, albums interleaved) instead of
    // separate type sections — matches how most music apps present search.
    val mixed = remember(results) { mixSearchResults(results) }
    val offlineUnavailableIds = rememberOfflineUnavailableTrackIds(searchedList + results.episodes)

    // Warm the stream cache for the top search hits so tapping a result plays
    // (near-)instantly instead of resolving YouTube on the tap.
    LaunchedEffect(searchedList) {
        if (searchedList.isNotEmpty()) {
            SongPlayer.prefetchSongs(searchedList, context, count = 10)
        }
    }

    val localEnabled = AppModes.localEnabled(context)
    val localSnap by LocalLibraryStore.snapshot.collectAsState()
    val playerVm: PlayerViewModel = hiltViewModel()
    LaunchedEffect(localEnabled) {
        if (localEnabled) LocalLibraryStore.ensureStarted(context)
    }

    // An open search comes back after Android has ended the app in the background.
    rememberSaveable(saver = Saver<Unit, Bundle>(save = { SearchOverlay.save() }, restore = { SearchOverlay.restore(it) })) { }

    LazyColumn(
        contentPadding = pagePadding(bottom = bottomChromeInset()),
        // The status-bar inset wraps the painted background, as in the shipped
        // build, so the tint stops below the status bar.
        modifier = Modifier.fillMaxSize().themedBackground(AppBackground).statusBarsPadding()
    ){
        // Share text and focus with the shell's focused mobile search overlay and
        // hide this list while the overlay is composed, as the shipped page does.
        SearchOverlay.capture(searchViewModel, context, navController, textState)
        SearchOverlay.focusState(searchFocusedState)
        if (SearchOverlay.composeHidden()) return@LazyColumn

        item{
            SearchTopBar()
        }
        stickyHeader {
            SearchStickyBar(
                text = text,
                onFocusChange = { focused ->
                    // The focused bar hands the screen to the search overlay.
                    SearchOverlay.focus(focused)
                    searchFocused = focused
                },
                onOpenOverlay = {
                    SearchOverlay.openNow()
                },
            ) {
                text = it
                searchViewModel.search(it)
            }
        }

        if (text.isBlank()) {
            if (searchFocused && recents.isNotEmpty()) {
                // ── Recent searches: the items the user opened (Spotify-style),
                // shown only once the search bar is focused ──
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp, 16.dp, 16.dp, 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            Lang.t("Recent searches"),
                            color = ZiroTextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            Lang.t("Clear"),
                            color = PageGrey,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                com.music.spotui.data.preferences.clearRecentItems(context)
                                recents = emptyList()
                            },
                        )
                    }
                }
                items(recents.size) { i ->
                    val item = recents[i]
                    RecentItemRow(
                        item = item,
                        onClick = {
                            when (item.type) {
                                "song" -> if (item.songUrl.startsWith("episode:")) {
                                    com.music.spotui.podcast.EpisodePages.open(
                                        navController,
                                        SongsModel(
                                            item.songId, item.name, item.songAlbum, item.singer, item.image, item.songUrl,
                                            explicit = item.explicit, durationMs = item.durationMs,
                                        ),
                                    )
                                } else {
                                    val songUrl = item.songUrl.ifBlank {
                                        SongPlayer.buildSpotifyPlayQuery(item.spotifyTrackId, item.name, item.singer)
                                    }.let { savedUrl ->
                                        if (
                                            item.spotifyTrackId.isNotBlank() &&
                                            !savedUrl.startsWith("spotify:track:")
                                        ) {
                                            SongPlayer.buildSpotifyPlayQuery(item.spotifyTrackId, item.name, item.singer)
                                        } else {
                                            savedUrl
                                        }
                                    }
                                    val song = SongsModel(
                                        item.songId, item.name, item.songAlbum, item.singer,
                                        item.image, songUrl, item.spotifyTrackId,
                                        explicit = item.explicit,
                                        durationMs = item.durationMs,
                                    )
                                    NativePrefetch.row(song)
                                    searchViewModel.startRadioFromSong(song)
                                    searchViewModel.updateSongState(
                                        song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
                                    SongPlayer.playChosen(song.url, context)
                                }
                                "artist" -> navController.navigate(artistRoute(item.name, item.catalogId))
                                "album" -> navController.navigate(albumRoute(item.name, item.singer, id = item.catalogId))
                                "show" -> navController.navigate(showRoute(item.key, item.name))
                            }
                        },
                        onRemove = {
                            com.music.spotui.data.preferences.removeRecentItem(context, item)
                            recents = com.music.spotui.data.preferences.getRecentItems(context)
                        },
                    )
                }
            } else {
                // ── Spotify-style "Browse all" category grid ──
                item {
                    // Real Spotify opens a genre *catalogue* (a page of curated
                    // playlists) rather than running a keyword song search.
                    // A radio extension adds a Live radio tile in front of the categories.
                    val radio = remember { RadioDirectory.available() }
                    BrowseAllSection(
                        showRadio = radio,
                        onRadio = { navController.navigate(com.music.spotui.ui.navigation.Routes.Radio.route) },
                        onPreviews = { navController.navigate(com.music.spotui.ui.navigation.Routes.Previews.route) },
                    ) { genre, title ->
                        navController.navigate(categoryRoute(genre, title))
                    }
                }
            }
        } else {
            items(mixed.size) { i ->
                when (val row = mixed[i]) {
                    is SearchRow.Song -> SearchSongRow(
                        row.song,
                        searchedList,
                        searchViewModel,
                        offlineUnavailable = row.song.id in offlineUnavailableIds,
                        onPlayed = {
                            recordRecent(row.song.toRecentItem())
                        },
                    )
                    is SearchRow.Artist -> SearchArtistRow(row.artist) {
                        recordRecent(com.music.spotui.data.preferences.RecentItem(
                            type = "artist",
                            key = row.artist.id.ifBlank { row.artist.name },
                            name = row.artist.name,
                            image = row.artist.coverUri,
                        ))
                        navController.navigate(artistRoute(row.artist.name, row.artist.id))
                    }
                    is SearchRow.Album -> SearchAlbumRow(row.album) {
                        recordRecent(recentAlbum(row.album))
                        navController.navigate(albumRoute(row.album.name, row.album.artists, row.album.time, row.album.spotifyId))
                    }
                }
            }
            podcastResults(results, navController, playerVm, searchViewModel, recordRecent)
            if (localEnabled && text.isNotBlank()) {
                val q = text.trim().lowercase(java.util.Locale.ROOT)
                val localMatches = localSnap.songs.filter {
                    it.title.lowercase(java.util.Locale.ROOT).contains(q) ||
                        it.artist.lowercase(java.util.Locale.ROOT).contains(q) ||
                        it.album.lowercase(java.util.Locale.ROOT).contains(q)
                }
                if (localMatches.isNotEmpty()) {
                    item { SearchSectionHeader(Lang.t("Local")) }
                    items(localMatches.size) { i ->
                        val song = localMatches[i]
                        LocalSongRow(song, navController, playerVm) { playLocalSongs(localMatches, i, playerVm, context) }
                    }
                }
            }
        }

        item{
            Spacer(modifier = Modifier.height(130.dp))
        }

    }
}

/** The podcasts a search has found, then single episodes. A show opens its page, an episode plays. */
private fun LazyListScope.podcastResults(
    results: SearchResults,
    navController: NavController,
    player: PlayerViewModel,
    search: SearchViewModel,
    onOpened: (RecentItem) -> Unit,
) {
    if (results.shows.isNotEmpty()) {
        item { SearchSectionHeader(Lang.t("Podcasts")) }
        items(results.shows) { show ->
            SearchShowRow(show) {
                onOpened(RecentItem(type = "show", key = show.id, name = show.name, singer = show.publisher, image = show.coverUri))
                navController.navigate(showRoute(show.id, show.name))
            }
        }
    }
    if (results.episodes.isNotEmpty()) {
        item { SearchSectionHeader(Lang.t("Episodes")) }
        items(results.episodes) { episode ->
            val context = LocalContext.current
            EpisodeListRow(
                navController,
                player,
                EpisodePages.infoOf(episode),
                subtitle = Lang.t("Episode") + (if (episode.singer.isNotBlank()) " • ${episode.singer}" else ""),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                onOpen = {
                    onOpened(episode.toRecentItem())
                    EpisodePages.open(navController, episode)
                },
            ) {
                onOpened(episode.toRecentItem())
                if (episode.id == player.currentSongId.value) {
                    SongPlayer.togglePlayback()
                } else {
                    search.startRadioFromSong(episode)
                    player.updateSongState(episode.coverUri, episode.title, episode.singer, true, episode.id, 0, episode.album)
                    SongPlayer.playSong(episode.url, context)
                }
            }
        }
    }
}

/**
 * Search while Spotify is switched off: the music on this phone or, when the listener chooses them,
 * podcasts, which are looked up in the public catalogue.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LocalSearchScreen(
    navController: NavController,
    radio: Boolean = remember { RadioDirectory.available() },
    playerViewModel: PlayerViewModel = hiltViewModel(),
    searchViewModel: SearchViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val snapshot by LocalLibraryStore.snapshot.collectAsState()
    LaunchedEffect(context) { LocalLibraryStore.ensureStarted(context) }

    var text by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf(LOCAL) }
    val found by searchViewModel.results.collectAsState()
    // Nothing that is typed leaves the phone while its own music is searched.
    LaunchedEffect(kind, text) { if (kind == PODCASTS) searchViewModel.search(text.trim()) }
    RefreshCatalogOnConnectionChange {
        if (kind == PODCASTS && found is Response.Error) searchViewModel.search(text.trim())
    }

    val q = text.trim().lowercase(java.util.Locale.ROOT)
    val matchingSongs = remember(snapshot.songs, q) {
        if (q.isEmpty()) emptyList()
        else snapshot.songs.filter {
            it.title.lowercase(java.util.Locale.ROOT).contains(q) ||
                it.artist.lowercase(java.util.Locale.ROOT).contains(q) ||
                it.album.lowercase(java.util.Locale.ROOT).contains(q)
        }
    }
    val matchingAlbums = remember(snapshot.albums, q) {
        if (q.isEmpty()) emptyList()
        else snapshot.albums.filter {
            it.name.lowercase(java.util.Locale.ROOT).contains(q) ||
                it.artist.lowercase(java.util.Locale.ROOT).contains(q)
        }
    }
    val matchingArtists = remember(snapshot.artists, q) {
        if (q.isEmpty()) emptyList()
        else snapshot.artists.filter {
            it.name.lowercase(java.util.Locale.ROOT).contains(q)
        }
    }
    val matchingFolders = remember(snapshot.folders, q) {
        if (q.isEmpty()) emptyList()
        else snapshot.folders.filter {
            it.name.lowercase(java.util.Locale.ROOT).contains(q)
        }
    }

    // The rows of a card touch each other, so the space between the parts of the page is their own.
    val gap = 10.dp
    Surface(
        modifier = Modifier.fillMaxSize().themedBackground(AppBackground),
    ) {
        LazyColumn(
            contentPadding = pagePadding(bottom = bottomChromeInset()),
            modifier = Modifier.fillMaxSize().themedBackground(AppBackground).statusBarsPadding(),
        ) {
            item { Box(Modifier.padding(bottom = gap)) { SearchTopBar() } }
            stickyHeader {
                SearchStickyBar(
                    text = text,
                    onFocusChange = {},
                    onTextChange = { text = it },
                )
            }
            item { LocalChips(listOf(LOCAL, PODCASTS), kind, Modifier.padding(top = 4.dp)) { kind = it } }
            if (radio && q.isEmpty() && kind == LOCAL) {
                item { LiveRadioRow(Modifier.padding(top = gap)) { navController.navigate(Routes.Radio.route) } }
            }
            if (kind == PODCASTS) {
                localPodcasts(text.trim(), found, navController, playerViewModel, searchViewModel) { addRecentItem(context, it) }
            } else if (!snapshot.hasPermission) {
                item { LocalPermissionCard(Modifier.padding(top = gap)) }
            } else if (q.isEmpty()) {
                item {
                    Text(
                        text = Lang.t("Search songs, albums and artists on this phone."),
                        color = ZiroTextSecondary,
                        fontSize = 14.5.sp,
                        modifier = Modifier.padding(top = gap).padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                val recent = snapshot.recentlyAdded.take(5)
                if (recent.isNotEmpty()) {
                    localSectionCard("local-recently-added", Lang.t("Recently added"), recent, top = gap, countText = Lang.t("Local")) { i, song ->
                        LocalSongRow(song, navController, playerViewModel) { playLocalSongs(recent, i, playerViewModel, context) }
                    }
                }
            } else if (matchingSongs.isEmpty() && matchingAlbums.isEmpty() && matchingArtists.isEmpty() && matchingFolders.isEmpty()) {
                if (!snapshot.loading) item {
                    LocalGroupedCard(Modifier.padding(top = gap)) {
                        Text(
                            text = Lang.t("No matching local tracks."),
                            color = ZiroTextSecondary,
                            fontSize = 15.sp,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp),
                        )
                    }
                }
            } else {
                if (matchingSongs.isNotEmpty()) {
                    localSectionCard("local-songs", Lang.t("Songs"), matchingSongs, top = gap, countText = matchingSongs.size.toString()) { i, song ->
                        LocalSongRow(song, navController, playerViewModel) { playLocalSongs(matchingSongs, i, playerViewModel, context) }
                    }
                }
                if (matchingAlbums.isNotEmpty()) {
                    localSectionCard("local-albums", Lang.t("Albums"), matchingAlbums, top = gap, countText = matchingAlbums.size.toString()) { _, album ->
                        LocalGroupRow(
                            title = album.name,
                            subtitle = Lang.name(Lang.format("{} · {}", album.artist, localCountLabel("{} songs", album.songs.size))),
                            artUri = album.artUri,
                            onClick = { navController.navigate(localAlbumRoute(album.id, album.name)) },
                        )
                    }
                }
                if (matchingArtists.isNotEmpty()) {
                    localSectionCard("local-artists", Lang.t("Artists"), matchingArtists, top = gap, countText = matchingArtists.size.toString()) { _, artist ->
                        val count = localCountLabel("{} songs", artist.songs.size)
                        LocalGroupRow(
                            title = artist.name,
                            subtitle = count,
                            artUri = artist.artUri,
                            circleArt = true,
                            onClick = { navController.navigate(localArtistRoute(artist.name)) },
                        )
                    }
                }
                if (matchingFolders.isNotEmpty()) {
                    localSectionCard("local-folders", Lang.t("Folders"), matchingFolders, top = gap, countText = matchingFolders.size.toString()) { _, folder ->
                        LocalGroupRow(
                            title = folder.name,
                            subtitle = localCountLabel("{} songs", folder.songs.size),
                            artUri = folder.songs.firstNotNullOfOrNull { it.albumArtUri },
                            onClick = { navController.navigate(localFolderRoute(folder)) },
                        )
                    }
                }
            }
        }
    }
}

/** The podcasts found for [query], or without one those opened from a search before. */
private fun LazyListScope.localPodcasts(
    query: String,
    found: Response<SearchResults>,
    navController: NavController,
    player: PlayerViewModel,
    search: SearchViewModel,
    onOpened: (RecentItem) -> Unit,
) {
    if (query.isEmpty()) {
        item { OpenedShows(navController) }
        return
    }
    if (found is Response.Error) {
        item { CatalogUnavailable("Couldn't load results", Modifier.fillMaxWidth().padding(top = 48.dp)) { search.search(query) } }
        return
    }
    val results = (found as? Response.Success)?.data ?: return
    if (results.shows.isEmpty() && results.episodes.isEmpty()) {
        if (!search.hasAnswered(query)) return
        item {
            Text(
                text = Lang.format("No results found for “{}”", query),
                color = ZiroTextSecondary,
                fontSize = 15.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
            )
        }
        return
    }
    podcastResults(results, navController, player, search, onOpened)
}

/** The podcasts that were opened from a search before, or what the page is for while there are none. */
@Composable
private fun OpenedShows(navController: NavController) {
    val context = LocalContext.current
    val shows = remember { getRecentItems(context).filter { it.type == "show" } }
    if (shows.isEmpty()) {
        Column(
            Modifier.fillMaxWidth().padding(top = 88.dp, start = 40.dp, end = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(painterResource(R.drawable.ic_search_big), contentDescription = null, modifier = Modifier.size(48.dp), tint = ZiroTextSecondary)
            Text(
                Lang.t("Play what you love"),
                Modifier.padding(top = 16.dp),
                color = ZiroTextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
        }
        return
    }
    Column {
        SearchSectionHeader(Lang.t("Recent searches"))
        shows.forEach { show ->
            SearchShowRow(PodcastModel(show.key, show.name, show.singer, show.image)) {
                navController.navigate(showRoute(show.key, show.name))
            }
        }
    }
}

/** A single row in the search results: a track, an artist, or an album. */
sealed class SearchRow {
    data class Song(val song: SongsModel) : SearchRow()
    data class Artist(val artist: com.music.spotui.data.entity.ArtistsModel) : SearchRow()
    data class Album(val album: com.music.spotui.data.entity.AlbumsModel) : SearchRow()
}

/**
 * Interleaves the three result types into one list, weighted toward songs
 * (2 songs per artist+album cycle) so the list reads as mixed rather than
 * grouped, while songs — the most common search intent — stay prominent.
 */
private fun mixSearchResults(results: SearchResults): List<SearchRow> {
    val songs = results.songs.iterator()
    val artists = results.artists.iterator()
    val albums = results.albums.iterator()
    val out = ArrayList<SearchRow>()
    while (songs.hasNext() || artists.hasNext() || albums.hasNext()) {
        repeat(2) { if (songs.hasNext()) out += SearchRow.Song(songs.next()) }
        if (artists.hasNext()) out += SearchRow.Artist(artists.next())
        if (albums.hasNext()) out += SearchRow.Album(albums.next())
    }
    return out
}

/** Maps a tapped search-result song to a persisted recent item. */
private fun SongsModel.toRecentItem(): com.music.spotui.data.preferences.RecentItem {
    NativePrefetch.row(this)
    return com.music.spotui.data.preferences.RecentItem(
        type = "song",
        key = spotifyTrackId.ifBlank { url },
        name = title,
        singer = singer,
        image = coverUri,
        songId = id,
        songAlbum = album,
        songUrl = url,
        spotifyTrackId = spotifyTrackId,
        explicit = explicit,
        durationMs = durationMs,
    )
}

/** A recent item row (song/artist/album/show the user opened), with remove (x). */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun RecentItemRow(
    item: com.music.spotui.data.preferences.RecentItem,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() }
            .padding(16.dp, 8.dp),
    ) {
        GlideImage(
            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
            modifier = Modifier
                .size(48.dp)
                .clip(LookUi.round(if (item.type == "artist") 100f else 6f)),
            model = item.image,
            contentScale = ContentScale.Crop,
            failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
            loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
            contentDescription = "",
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, end = 8.dp),
        ) {
            Text(text = Lang.name(item.name), color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val subtitle = when (item.type) {
                "song" -> Lang.format("Song • {}", Lang.name(item.singer))
                "artist" -> Lang.t("Artist")
                "album" -> Lang.format("Album • {}", Lang.name(item.singer))
                "show" -> Lang.t("Podcast") + (if (item.singer.isNotBlank()) " • ${Lang.name(item.singer)}" else "")
                else -> ""
            }
            Text(text = subtitle, color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(
            imageVector = Icons.Default.Close,
            tint = PageGrey,
            modifier = Modifier
                .size(20.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onRemove() },
            contentDescription = Lang.t("Remove"),
        )
    }
}


@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun SearchSongRow(
    song: SongsModel,
    songList: List<SongsModel>,
    searchViewModel: SearchViewModel,
    offlineUnavailable: Boolean = false,
    onPlayed: () -> Unit = {},
) {
    val context = LocalContext.current
    var isLiked by remember(song.id) {
        mutableStateOf(LikeBus.expect(context, song.id.toString())).also { LikeBus.bind(it) }
    }
    val likeState = searchViewModel.likeState.value
    LaunchedEffect(song.id, likeState) { isLiked = isSongLiked(context, song.id.toString()) }

    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 8.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                onPlayed()
                // Start a radio from the tapped track (queue = this song + Spotify
                // recommendations) rather than queuing the whole search list.
                searchViewModel.startRadioFromSong(song)
                searchViewModel.updateSongState(
                    song.coverUri,
                    song.title,
                    song.singer,
                    true,
                    song.id,
                    0,
                    song.album,
                )
                SongPlayer.playChosen(song.url, context)
                NativePrefetch.row(song)
            },
    ) {
        Row(
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .width(280.dp)
                .offlineUnavailableContent(offlineUnavailable),
        ) {
            GlideImage(
                requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                modifier = Modifier
                    .padding(0.dp, 0.dp, 10.dp, 0.dp)
                    .size(48.dp)
                    .clip(LookUi.round(6f)),
                model = song.coverUri,
                contentScale = ContentScale.Crop,
                failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                contentDescription = "",
            )
            Column {
                NativePrefetch.row(song)
                BeatReactiveTrackTitle(
                    text = song.title,
                    songId = song.id,
                    // Episode URLs carry no Spotify track id, so they show no
                    // track subtitle at all.
                    subtitle = if (song.url.startsWith("episode:")) "" else song.spotifyTrackId,
                    isCurrent = song.id == searchViewModel.currentSongId.value,
                    isPlaying = searchViewModel.currentSongPlayingState.value,
                    color = ZiroTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(text = Lang.format("Song • {}", Lang.name(song.singer)), color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        val saveView = LocalView.current
        SaveButton(
            saved = isLiked,
            item = song.id,
            size = 20.dp,
            touch = 36.dp,
            off = Color.Gray,
        ) { SaveSheet.tap(context, saveView, song) }
    }
}

@Composable
fun SearchSectionHeader(title: String) {
    Text(
        text = title,
        color = ZiroTextPrimary,
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(16.dp, 18.dp, 16.dp, 4.dp),
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun SearchMediaRow(
    coverUri: String,
    title: String,
    subtitle: String,
    cornerRadius: Float = 6f,
    titleMaxLines: Int = Int.MAX_VALUE,
    subtitleMaxLines: Int = 1,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 8.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        GlideImage(
            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
            modifier = Modifier
                .padding(0.dp, 0.dp, 10.dp, 0.dp)
                .size(48.dp)
                .clip(LookUi.round(cornerRadius)),
            model = coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
            loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
            contentDescription = "",
        )
        Column {
            Text(Lang.name(title), color = ZiroTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = titleMaxLines)
            Text(subtitle, color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = subtitleMaxLines)
        }
    }
}

@Composable
fun SearchShowRow(show: com.music.spotui.data.entity.PodcastModel, onClick: () -> Unit) {
    SearchMediaRow(
        coverUri = show.coverUri,
        title = show.name,
        subtitle = Lang.t("Podcast") + (if (show.publisher.isNotBlank()) " • ${show.publisher}" else ""),
        titleMaxLines = 1,
        onClick = onClick,
    )
}

@Composable
fun SearchArtistRow(artist: com.music.spotui.data.entity.ArtistsModel, onClick: () -> Unit) {
    SearchMediaRow(
        coverUri = artist.coverUri,
        title = artist.name,
        subtitle = Lang.t("Artist"),
        cornerRadius = 100f,
        subtitleMaxLines = Int.MAX_VALUE,
        onClick = onClick,
    )
}

@Composable
fun SearchAlbumRow(album: com.music.spotui.data.entity.AlbumsModel, onClick: () -> Unit) {
    SearchMediaRow(
        coverUri = album.coverUri,
        title = album.name,
        subtitle = Lang.format("Album • {}", Lang.name(album.artists)),
        onClick = onClick,
    )
}

/** Spotify's "Browse all" categories: name + tile colour + the search query it runs. */
internal val browseCategories: List<Triple<String, Color, String>> = listOf(
    Triple("Music", Color(0xFFDC148C), "Top hits"),
    Triple("Podcasts", Color(0xFF1E3264), "Podcast"),
    Triple("Made For You", Color(0xFF8768A8), "Discover weekly"),
    Triple("New Releases", Color(0xFFE8115B), "New releases"),
    Triple("Pop", Color(0xFF8D67AB), "Pop"),
    Triple("Hip-Hop", Color(0xFF477D95), "Hip hop"),
    Triple("Rock", Color(0xFFE61E32), "Rock"),
    Triple("Latin", Color(0xFFE1118C), "Latin"),
    Triple("Country", Color(0xFFD84000), "Country"),
    Triple("R&B", Color(0xFFBA5D07), "R&B"),
    Triple("K-Pop", Color(0xFF148A08), "K-pop"),
    Triple("Indie", Color(0xFF608108), "Indie"),
    Triple("Dance/Electronic", Color(0xFF056952), "Electronic dance"),
    Triple("Metal", Color(0xFF777777), "Metal"),
    Triple("Chill", Color(0xFF1E3264), "Chill"),
    Triple("Charts", Color(0xFF8C1932), "Top charts"),
    Triple("Workout", Color(0xFF777777), "Workout"),
    Triple("Jazz", Color(0xFF503750), "Jazz"),
)

/** The name of the Live radio tile; a tap opens the Radio page instead of a category. */
private const val LIVE_RADIO_TILE = "Live radio"

private val LiveRadioColor = Color(0xFFB0302A)

/** The name of the Previews tile; a tap opens the preview reel instead of a category. */
private const val PREVIEWS_TILE = "Previews"

@Composable
fun BrowseAllSection(
    showRadio: Boolean = false,
    onRadio: () -> Unit = {},
    onPreviews: (() -> Unit)? = null,
    onCategoryClick: (genre: String, title: String) -> Unit,
) {
    val own = buildList {
        if (onPreviews != null) add(Triple(PREVIEWS_TILE, Color(0xFF6D3FD8), ""))
        if (showRadio) add(Triple(LIVE_RADIO_TILE, LiveRadioColor, ""))
    }
    val tiles = own + browseCategories
    val columns = columnsOnPage(2, atMost = 4)
    Column(modifier = Modifier.acrossPage().fillMaxWidth()) {
        Text(
            text = Lang.t("Browse all"),
            color = ZiroTextPrimary,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(16.dp, 12.dp, 16.dp, 8.dp),
        )
        tiles.chunked(columns).forEach { rowItems ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp, 4.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                rowItems.forEach { (name, color, query) ->
                    val icon = when (name) {
                        LIVE_RADIO_TILE -> com.music.spotui.R.drawable.radio_live
                        PREVIEWS_TILE -> com.music.spotui.R.drawable.ic_previews
                        else -> null
                    }
                    BrowseCategoryTile(name, color, query, Modifier.weight(1f), icon) {
                        when (name) {
                            LIVE_RADIO_TILE -> onRadio()
                            PREVIEWS_TILE -> onPreviews?.invoke()
                            else -> onCategoryClick(query, name)
                        }
                    }
                }
                // The last row keeps the width of its tiles when it has fewer of them.
                repeat(columns - rowItems.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** The Live radio tile by itself, as wide as it is among the other tiles. */
@Composable
private fun LiveRadioRow(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val columns = columnsOnPage(2, atMost = 4)
    Row(
        modifier = modifier.acrossPage().fillMaxWidth().padding(8.dp, 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BrowseCategoryTile(LIVE_RADIO_TILE, LiveRadioColor, "", Modifier.weight(1f), R.drawable.radio_live, onClick)
        repeat(columns - 1) { Spacer(Modifier.weight(1f)) }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun BrowseCategoryTile(
    name: String,
    color: Color,
    query: String,
    modifier: Modifier = Modifier,
    iconRes: Int? = null,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    // Cover of the category's top playlist, shown tilted in the corner like
    // Spotify web's browse tiles. Empty until resolved (cached per session).
    // A tile with its own icon (Live radio) has no catalog query and draws the icon instead.
    // A cover saved by the start-up warm-up is drawn on the first frame; a missing one is looked up.
    val cover by androidx.compose.runtime.produceState(
        initialValue = com.music.spotui.data.api.BrowseTileImages.cachedCover(query),
        key1 = query,
    ) {
        if (query.isNotEmpty() && value.isEmpty()) {
            value = runCatching { com.music.spotui.data.api.BrowseTileImages.coverFor(context, query) }.getOrDefault("")
        }
    }
    Box(
        modifier = modifier
            .height(96.dp)
            .clip(LookUi.round(8f))
            .themedBackground(color)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
    ) {
        if (cover.isNotBlank()) {
            com.music.spotui.ui.components.TiltedCover(
                url = cover,
                size = 64.dp,
                shape = LookUi.round(4f),
                degrees = 25f,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(64.dp)
                    .offset(x = 16.dp, y = 10.dp),
            )
        }
        if (iconRes != null) {
            Icon(
                painter = androidx.compose.ui.res.painterResource(iconRes),
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 10.dp, bottom = 8.dp)
                    .size(48.dp)
                    .rotate(-12f),
            )
        }
        Text(
            text = name,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
fun SearchTopBar() {
    Row(horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .acrossPage()
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Text(text = Lang.t("Search"), color = ZiroTextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        //Icon(imageVector = Icons.Default.Person, contentDescription = "", tint = Color.White)
        Spacer(modifier = Modifier.weight(1f))
        // Opens the Spotify Code scanner.
        androidx.compose.material3.IconButton(onClick = { com.music.spotui.codes.SpotifyCodeState.scan() }) {
            Icon(
                imageVector = com.music.spotui.codes.SpotifyCodeIcon,
                contentDescription = com.music.spotui.stream.Lang.t("Scan a Spotify Code"),
                tint = ZiroTextPrimary,
            )
        }
    }

}

@OptIn(ExperimentalMaterial3Api::class)

@Composable
fun SearchStickyBar(
    text: String,
    onFocusChange: (Boolean) -> Unit = {},
    onOpenOverlay: (() -> Unit)? = null,
    onTextChange: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val shape = LookUi.round(10f)
    val baseModifier = Modifier
        .acrossPage()
        .fillMaxWidth()
        .padding(10.dp)
        .clip(shape)
        .height(55.dp * LocalDensity.current.fontScale.coerceAtLeast(1f))
        .themedBackground(ZiroSurfaceSoft, shape)
    val rowModifier = if (onOpenOverlay != null) {
        baseModifier
            .clickable {
                focusManager.clearFocus(force = true)
                onOpenOverlay()
            }
            .padding(10.dp, 0.dp)
    } else {
        baseModifier.padding(10.dp, 0.dp)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = rowModifier,
    ){
        Icon(
            painterResource(id = R.drawable.ic_search_big),
            tint = ZiroTextPrimary,
            contentDescription = "")

        TextField(
            enabled = onOpenOverlay == null,
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { onFocusChange(it.isFocused) },
            value = text,
            textStyle = TextStyle.Default.copy(fontSize = 16.sp, color = ZiroTextPrimary, fontWeight = FontWeight(500)),
            colors = TextFieldDefaults.colors(
                unfocusedContainerColor = Color.Transparent,
                disabledContainerColor = Color.Transparent,
                focusedContainerColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledTextColor = ZiroTextPrimary,
                disabledPlaceholderColor = ZiroTextSecondary,
                cursorColor = AppPalette

            ),
            singleLine = true,
            onValueChange = onTextChange,
            placeholder = {
                Text(
                    color = ZiroTextSecondary,
                    textAlign = TextAlign.Start,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    text = Lang.t("What do you want to listen to?")

                )
            }
        )
    }
}
