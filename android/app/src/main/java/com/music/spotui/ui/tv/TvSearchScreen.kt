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

@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.music.spotui.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.api.BrowseTileImages
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.RecentItem
import com.music.spotui.data.preferences.addRecentItem
import com.music.spotui.data.preferences.clearRecentItems
import com.music.spotui.data.preferences.getRecentItems
import com.music.spotui.di.SongPlayer
import com.music.spotui.tvsync.PhoneDownloadCatalog
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.viewmodel.SearchViewModel
import kotlinx.coroutines.delay

/** One row of the mixed results list, as on the phone's Search page. */
@Immutable
private sealed class TvSearchRow {
    abstract val key: String

    data class Song(val song: SongsModel) : TvSearchRow() {
        override val key: String get() = "s:${song.id}:${song.url}"
    }

    data class Artist(val artist: ArtistsModel) : TvSearchRow() {
        override val key: String get() = "a:${artist.id.ifBlank { artist.name }}"
    }

    data class Album(val album: AlbumsModel) : TvSearchRow() {
        override val key: String get() = "l:${album.name}:${album.artists}"
    }
}

/**
 * Interleaves songs, artists and albums the same way the phone does: two songs, then an artist,
 * then an album, so the list reads by relevance while songs stay prominent.
 */
private fun mixResults(results: SearchResults): List<TvSearchRow> {
    val songs = results.songs.iterator()
    val artists = results.artists.iterator()
    val albums = results.albums.iterator()
    val out = ArrayList<TvSearchRow>()
    while (songs.hasNext() || artists.hasNext() || albums.hasNext()) {
        repeat(2) { if (songs.hasNext()) out += TvSearchRow.Song(songs.next()) }
        if (artists.hasNext()) out += TvSearchRow.Artist(artists.next())
        if (albums.hasNext()) out += TvSearchRow.Album(albums.next())
    }
    return out
}

/** "Browse all" categories shared with the phone: name, tile colour and the catalogue query. */
private val tvBrowseCategories: List<Triple<String, Color, String>> = listOf(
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

/**
 * TV Search, modelled on the phone's Search page.
 *
 * The search bar opens the device's own keyboard (with its voice input), as any Android TV text
 * field does; the remote's search key opens it too. With an empty query the page shows the items
 * opened from earlier searches and the "Browse all" categories. While typing, results arrive as
 * the same relevance-mixed list of songs, artists and albums as on the phone, followed by
 * episodes. Opened results are stored as recent searches, shared with the phone's list.
 */
@Composable
fun TvSearchScreen(
    searchViewModel: SearchViewModel,
    account: AccountModel,
    nowPlayingTitle: String,
    nowPlayingArtist: String,
    nowPlayingCover: String,
    isPlaying: Boolean,
    phoneOnline: Boolean,
    onOpenNowPlaying: () -> Unit,
    onSelectHome: () -> Unit,
    onSelectLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAlbum: (name: String, artist: String) -> Unit,
    onOpenArtist: (name: String, id: String) -> Unit,
    onOpenCategory: (genre: String, title: String) -> Unit,
) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var recents by remember { mutableStateOf(getRecentItems(context)) }
    val resultsResp by searchViewModel.results.collectAsState()
    val phoneDownloads by PhoneDownloadCatalog.entries.collectAsState()

    val barFocus = remember { FocusRequester() }
    val fieldFocus = remember { FocusRequester() }

    // Typing is debounced so each key press does not start a catalogue request.
    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@LaunchedEffect
        delay(280L)
        searchViewModel.search(trimmed)
    }
    LaunchedEffect(editing) {
        if (editing) {
            delay(30L)
            runCatching { fieldFocus.requestFocus() }
            keyboard?.show()
        }
    }
    // Opening Search with nothing typed puts the cursor in the bar and brings up the keyboard.
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { barFocus.requestFocus() }
        if (query.isBlank()) editing = true
    }

    fun finishEditing() {
        keyboard?.hide()
        editing = false
        runCatching { barFocus.requestFocus() }
    }
    BackHandler(enabled = editing) { finishEditing() }

    // Back on the remote first closes the keyboard itself; editing ends with it, so one press
    // returns to the page instead of leaving an invisible text cursor behind.
    val imeVisible = WindowInsets.isImeVisible
    val imeWasVisible = remember { booleanArrayOf(false) }
    LaunchedEffect(imeVisible) {
        if (imeVisible) {
            imeWasVisible[0] = true
        } else if (imeWasVisible[0]) {
            imeWasVisible[0] = false
            if (editing) finishEditing()
        }
    }

    val results = (resultsResp as? Response.Success)?.data ?: SearchResults()
    val mixed = remember(results) { mixResults(results) }

    LaunchedEffect(results.songs) {
        if (results.songs.isNotEmpty()) SongPlayer.prefetchSongs(results.songs, context, count = if (TvPerf.lowEnd) 4 else 10)
    }

    fun rememberRecent(item: RecentItem) {
        addRecentItem(context, item)
        recents = getRecentItems(context)
    }

    fun playSong(song: SongsModel) {
        rememberRecent(song.toRecent())
        searchViewModel.startRadioFromSong(song)
        searchViewModel.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
        SongPlayer.markNextPlayOrigin("user")
        SongPlayer.playSong(song.url, context)
    }

    fun openRecent(item: RecentItem) {
        when (item.type) {
            "song" -> {
                val url = if (item.spotifyTrackId.isNotBlank()) {
                    SongPlayer.buildSpotifyPlayQuery(item.spotifyTrackId, item.name, item.singer)
                } else {
                    item.songUrl
                }
                if (url.isBlank()) return
                val song = SongsModel(
                    item.songId, item.name, item.songAlbum, item.singer, item.image, url, item.spotifyTrackId,
                    explicit = item.explicit,
                    durationMs = item.durationMs,
                )
                playSong(song)
            }
            "artist" -> onOpenArtist(item.name, item.key.takeIf { it != item.name }.orEmpty())
            "album" -> onOpenAlbum(item.name, item.singer)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.background())
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Search) {
                    editing = true
                    true
                } else {
                    false
                }
            },
    ) {
        TvTopBar(
            activeTab = TvTopTab.SEARCH,
            nowPlayingTitle = nowPlayingTitle,
            nowPlayingArtist = nowPlayingArtist,
            nowPlayingCover = nowPlayingCover,
            isPlaying = isPlaying,
            account = account,
            phoneOnline = phoneOnline,
            onOpenNowPlaying = onOpenNowPlaying,
            onSelectHome = onSelectHome,
            onSelectSearch = { editing = true },
            onSelectLibrary = onSelectLibrary,
            onOpenSettings = onOpenSettings,
        )

        TvSearchBar(
            query = query,
            editing = editing,
            barFocus = barFocus,
            fieldFocus = fieldFocus,
            onStartEditing = { editing = true },
            onQueryChange = { query = it },
            onSubmit = { finishEditing() },
            onExitDown = {
                finishEditing()
                focusManager.moveFocus(FocusDirection.Down)
            },
            onFieldFocusLost = { if (editing) editing = false },
            onClear = {
                query = ""
                editing = true
            },
            modifier = Modifier.padding(horizontal = TvDimens.screenPadding).padding(top = 4.dp, bottom = 14.dp),
        )

        // Result types offered as filters, in Spotify's order; only types with results are shown.
        val filters = remember(results) {
            buildList {
                add("All")
                if (results.songs.isNotEmpty()) add("Songs")
                if (results.artists.isNotEmpty()) add("Artists")
                if (results.albums.isNotEmpty()) add("Albums")
                if (results.shows.isNotEmpty()) add("Podcasts & Shows")
                if (results.episodes.isNotEmpty()) add("Episodes")
            }
        }
        var filter by rememberSaveable(query.trim()) { mutableStateOf("All") }
        val shown = if (filter in filters) filter else "All"

        if (query.isNotBlank() && mixed.isNotEmpty()) {
            Row(
                modifier = Modifier.padding(horizontal = TvDimens.screenPadding).padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                filters.forEach { label ->
                    TvFocusPill(label = label, selected = shown == label, compact = true, onClick = { filter = label })
                }
            }
        }

        fun openArtist(artist: ArtistsModel) {
            rememberRecent(RecentItem(type = "artist", key = artist.id.ifBlank { artist.name }, name = artist.name, image = artist.coverUri))
            onOpenArtist(artist.name, artist.id)
        }

        fun openAlbum(album: AlbumsModel) {
            rememberRecent(RecentItem(type = "album", key = album.name, name = album.name, singer = album.artists, image = album.coverUri))
            onOpenAlbum(album.name, album.artists)
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                query.isBlank() -> TvBrowseAll(onOpenCategory = onOpenCategory)

                resultsResp is Response.Loading && mixed.isEmpty() -> CircularProgressIndicator(
                    color = TvColors.accent(),
                    modifier = Modifier.align(Alignment.Center),
                )

                mixed.isEmpty() && results.episodes.isEmpty() -> Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("No results found for \"${query.trim()}\"", color = Color.White, fontFamily = AppTitle, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text("Check the spelling, or try fewer or different words.", color = Color.White.copy(alpha = 0.6f), fontFamily = AppSans, fontSize = 14.sp)
                }

                shown == "All" -> LazyColumn(
                    contentPadding = PaddingValues(bottom = 60.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "top") {
                        TvSearchShelf("Top results") {
                            items(mixed.take(12), key = { it.key }) { row ->
                                TvSearchCard(row, phoneDownloads, ::playSong, ::openArtist, ::openAlbum)
                            }
                        }
                    }
                    if (results.songs.isNotEmpty()) {
                        item(key = "songs") {
                            TvSearchShelf("Songs") {
                                items(results.songs, key = { "s:${it.id}:${it.url}" }) { song ->
                                    TvSearchCard(TvSearchRow.Song(song), phoneDownloads, ::playSong, ::openArtist, ::openAlbum)
                                }
                            }
                        }
                    }
                    if (results.artists.isNotEmpty()) {
                        item(key = "artists") {
                            TvSearchShelf("Artists") {
                                items(results.artists, key = { "a:${it.id.ifBlank { it.name }}" }) { artist ->
                                    TvSearchCard(TvSearchRow.Artist(artist), phoneDownloads, ::playSong, ::openArtist, ::openAlbum)
                                }
                            }
                        }
                    }
                    if (results.albums.isNotEmpty()) {
                        item(key = "albums") {
                            TvSearchShelf("Albums") {
                                items(results.albums, key = { "l:${it.name}:${it.artists}" }) { album ->
                                    TvSearchCard(TvSearchRow.Album(album), phoneDownloads, ::playSong, ::openArtist, ::openAlbum)
                                }
                            }
                        }
                    }
                    if (results.shows.isNotEmpty()) {
                        item(key = "shows") {
                            TvSearchShelf("Podcasts & Shows") {
                                items(results.shows, key = { "p:${it.id.ifBlank { it.name }}" }) { show ->
                                    TvHomeCarouselCard(
                                        title = show.name,
                                        subtitle = show.publisher.ifBlank { "Podcast" },
                                        imageUrl = show.coverUri,
                                        circular = false,
                                        onFocused = {},
                                        onClick = {},
                                    )
                                }
                            }
                        }
                    }
                    if (results.episodes.isNotEmpty()) {
                        item(key = "episodes") {
                            TvSearchShelf("Episodes") {
                                items(results.episodes, key = { "e:${it.id}:${it.url}" }) { ep ->
                                    TvHomeCarouselCard(
                                        title = ep.title,
                                        subtitle = ep.singer.ifBlank { "Episode" },
                                        imageUrl = ep.coverUri,
                                        circular = false,
                                        onFocused = {},
                                        onClick = { playSong(ep) },
                                    )
                                }
                            }
                        }
                    }
                }

                else -> {
                    // One result type as a grid of cards, five to a row.
                    val cells: List<TvSearchRow> = when (shown) {
                        "Songs" -> results.songs.map { TvSearchRow.Song(it) }
                        "Artists" -> results.artists.map { TvSearchRow.Artist(it) }
                        "Albums" -> results.albums.map { TvSearchRow.Album(it) }
                        "Episodes" -> results.episodes.map { TvSearchRow.Song(it) }
                        else -> emptyList()
                    }
                    val showCells = if (shown == "Podcasts & Shows") results.shows else emptyList()
                    LazyColumn(
                        contentPadding = PaddingValues(start = TvDimens.screenPadding, end = TvDimens.screenPadding, top = 8.dp, bottom = 60.dp),
                        verticalArrangement = Arrangement.spacedBy(22.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        val rows = cells.chunked(5)
                        items(rows.size, key = { "grid-$shown-$it" }) { index ->
                            Row(horizontalArrangement = Arrangement.spacedBy(TvDimens.rowSpacing)) {
                                rows[index].forEach { row ->
                                    TvSearchCard(row, phoneDownloads, ::playSong, ::openArtist, ::openAlbum)
                                }
                            }
                        }
                        val showRows = showCells.chunked(5)
                        items(showRows.size, key = { "shows-$it" }) { index ->
                            Row(horizontalArrangement = Arrangement.spacedBy(TvDimens.rowSpacing)) {
                                showRows[index].forEach { show ->
                                    TvHomeCarouselCard(
                                        title = show.name,
                                        subtitle = show.publisher.ifBlank { "Podcast" },
                                        imageUrl = show.coverUri,
                                        circular = false,
                                        onFocused = {},
                                        onClick = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A titled, horizontally scrolling row of result cards. */
@Composable
private fun TvSearchShelf(title: String, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(modifier = Modifier.padding(top = 8.dp, bottom = 14.dp)) {
        Text(
            text = title,
            color = Color.White,
            fontFamily = AppTitle,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = TvDimens.screenPadding).padding(bottom = 12.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = TvDimens.screenPadding),
            horizontalArrangement = Arrangement.spacedBy(TvDimens.rowSpacing),
            content = content,
        )
    }
}

/** One result as a TV card: square artwork (round for artists) with its title and type line. */
@Composable
private fun TvSearchCard(
    row: TvSearchRow,
    phoneDownloads: List<com.music.spotui.tvsync.RemoteDownloadEntry>,
    onPlay: (SongsModel) -> Unit,
    onArtist: (ArtistsModel) -> Unit,
    onAlbum: (AlbumsModel) -> Unit,
) {
    when (row) {
        is TvSearchRow.Song -> {
            val onPhone = remember(row.song.id, phoneDownloads) { PhoneDownloadCatalog.hasTrack(row.song) }
            TvHomeCarouselCard(
                title = row.song.title,
                subtitle = listOf(row.song.album, row.song.singer).filter { it.isNotBlank() }.joinToString(" • ") +
                    if (onPhone) " • On your phone" else "",
                imageUrl = row.song.coverUri,
                circular = false,
                onFocused = {},
                onClick = { onPlay(row.song) },
            )
        }
        is TvSearchRow.Artist -> TvHomeCarouselCard(
            title = row.artist.name,
            subtitle = "Artist",
            imageUrl = row.artist.coverUri,
            circular = true,
            onFocused = {},
            onClick = { onArtist(row.artist) },
        )
        is TvSearchRow.Album -> TvHomeCarouselCard(
            title = row.album.name,
            subtitle = "Album • ${row.album.artists}",
            imageUrl = row.album.coverUri,
            circular = false,
            onFocused = {},
            onClick = { onAlbum(row.album) },
        )
    }
}

private fun SongsModel.toRecent(): RecentItem = RecentItem(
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

/**
 * The search bar. While idle it is a focusable pill showing the query; selecting it swaps in the
 * text field and shows the system keyboard. Leaving the field (Back, Search on the keyboard, or
 * moving focus away) returns to the pill.
 */
@Composable
private fun TvSearchBar(
    query: String,
    editing: Boolean,
    barFocus: FocusRequester,
    fieldFocus: FocusRequester,
    onStartEditing: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onExitDown: () -> Unit,
    onFieldFocusLost: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        TvFocusableSurface(
            onClick = onStartEditing,
            shape = CircleShape,
            containerColor = if (editing) Color.White else TvColors.tileFill(),
            focusedContainerColor = Color.White,
            focusedScale = 1.01f,
            modifier = Modifier
                .weight(1f)
                .height(52.dp)
                .focusRequester(barFocus),
        ) { focused ->
            val light = focused || editing
            val ink = if (light) Color(0xFF0E1114) else Color.White
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(TvGlyphs.SearchBold, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(14.dp))
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    // The field reports "not focused" once when it appears; only a loss after it
                    // has held focus ends editing.
                    val heldFocus = remember { booleanArrayOf(false) }
                    if (editing) {
                        BasicTextField(
                            value = query,
                            onValueChange = onQueryChange,
                            singleLine = true,
                            textStyle = TextStyle(color = ink, fontFamily = AppSans, fontSize = 17.sp, fontWeight = FontWeight.Bold),
                            cursorBrush = SolidColor(TvColors.brandRed),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { onSubmit() }, onDone = { onSubmit() }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(fieldFocus)
                                // A single-line field would use Down to move the cursor; on a TV
                                // remote it leaves the field for the results instead.
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown) {
                                        onExitDown()
                                        true
                                    } else {
                                        false
                                    }
                                }
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        heldFocus[0] = true
                                    } else if (heldFocus[0]) {
                                        heldFocus[0] = false
                                        onFieldFocusLost()
                                    }
                                },
                        )
                    }
                    if (query.isEmpty()) {
                        Text(
                            text = "What do you want to listen to?",
                            color = ink.copy(alpha = 0.55f),
                            fontFamily = AppSans,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    } else if (!editing) {
                        Text(
                            text = query,
                            color = ink,
                            fontFamily = AppSans,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(TvGlyphs.Mic, contentDescription = "Voice search", tint = ink.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))
            }
        }
        if (query.isNotEmpty() && !editing) {
            Spacer(Modifier.width(12.dp))
            TvFocusPill(label = "Clear", compact = true, onClick = onClear)
        }
    }
}

@Composable
private fun TvSearchHeader(title: String) {
    Text(
        text = title,
        color = Color.White,
        fontFamily = AppTitle,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 18.dp, bottom = 8.dp),
    )
}

/** A result row: artwork (round for artists), title, type and artist line, and badges. */
@Composable
private fun TvResultRow(
    image: String,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    circular: Boolean = false,
    explicit: Boolean = false,
    onPhone: Boolean = false,
) {
    TvFocusableSurface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        containerColor = Color.Transparent,
        focusedContainerColor = Color.White.copy(alpha = 0.14f),
        focusedBorderColor = Color.White.copy(alpha = 0.7f),
        focusedScale = 1.01f,
        modifier = Modifier.fillMaxWidth().height(66.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvImage(
                model = image,
                size = 50.dp,
                shape = if (circular) CircleShape else RoundedCornerShape(5.dp),
                contentDescription = title,
                modifier = Modifier.size(50.dp),
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = Color.White,
                    fontFamily = AppSans,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (explicit) TvExplicitBadge()
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.62f),
                        fontFamily = AppSans,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (onPhone) {
                Spacer(Modifier.width(10.dp))
                TvPhoneStreamBadge("Phone")
            }
        }
    }
}

/** The "Browse all" categories, shown while nothing is typed, as on the phone's Search page. */
@Composable
private fun TvBrowseAll(onOpenCategory: (String, String) -> Unit) {
    val rows = remember { tvBrowseCategories.chunked(5) }
    LazyColumn(
        contentPadding = PaddingValues(bottom = 40.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "browse-title") {
            Text(
                "Browse all",
                color = Color.White,
                fontFamily = AppTitle,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = TvDimens.screenPadding).padding(top = 4.dp, bottom = 12.dp),
            )
        }
        items(rows.size, key = { "browse-$it" }) { index ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = TvDimens.screenPadding).padding(bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val row = rows[index]
                row.forEach { (name, color, genre) ->
                    TvBrowseTile(name, color, genre, Modifier.weight(1f)) { onOpenCategory(genre, name) }
                }
                repeat(5 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** Category tile: the category colour with the cover of its top playlist tilted in the corner. */
@Composable
private fun TvBrowseTile(name: String, color: Color, genre: String, modifier: Modifier, onClick: () -> Unit) {
    val context = LocalContext.current
    val cover by produceState(initialValue = "", key1 = genre) {
        value = runCatching { BrowseTileImages.coverFor(context, genre) }.getOrDefault("")
    }
    val tile = remember(color, TvColors.accent()) { androidx.compose.ui.graphics.lerp(color, TvColors.accent(), 0.18f) }
    TvFocusableSurface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        containerColor = tile,
        focusedContainerColor = tile,
        focusedScale = 1.06f,
        modifier = modifier.height(92.dp),
    ) {
        if (cover.isNotBlank()) {
            TvImage(
                model = cover,
                size = 64.dp,
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 14.dp, y = 10.dp)
                    .rotate(25f)
                    .size(64.dp),
            )
        }
        Text(
            text = name,
            color = Color.White,
            fontFamily = AppSans,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            modifier = Modifier.padding(12.dp),
        )
    }
}
