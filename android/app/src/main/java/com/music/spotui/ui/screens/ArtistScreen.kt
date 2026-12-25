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

import android.annotation.SuppressLint
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.library.FollowedArtists
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.LikeBus
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.components.opensArtistsOf
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.SaveButton
import com.music.spotui.ui.components.SaveSheet
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.offlineUnavailableContent
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistReleasesRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.viewmodel.ArtistViewModel
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.ui.window.pictureAlignment

private val SpotifyGreen = AppPalette

private fun grouped(n: Long): String =
    "%,d".format(n)

@Composable
fun ArtistScreen(navController: NavController, artistName: String, artistId: String = "") {
    val artistViewModel: ArtistViewModel = hiltViewModel()
    val overview by artistViewModel.overview.collectAsState()

    LaunchedEffect(artistName, artistId) { artistViewModel.loadArtistOverview(artistName, artistId) }

    Surface(
        modifier = Modifier.fillMaxSize().themedBackground(AppBackground)
    ) {
        when (val state = overview) {
            is Response.Loading -> Loader()
            is Response.Error -> {
                val reload = { artistViewModel.reloadArtistOverview(artistName, artistId) }
                com.music.spotui.update.RefreshCatalogOnConnectionChange(reload)
                com.music.spotui.update.CatalogUnavailable("Couldn't load this artist", Modifier.fillMaxSize(), reload)
            }
            is Response.Success -> ArtistOverviewContent(
                navController, artistViewModel, state.data, artistName,
            )
        }
    }
}

@SuppressLint("DefaultLocale")
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ArtistOverviewContent(
    navController: NavController,
    artistViewModel: ArtistViewModel,
    overview: ArtistOverviewModel,
    artistName: String,
) {
    val context = LocalContext.current
    val tracks = overview.topTracks
    val displayName = overview.name.ifBlank { artistName }

    // Warm the stream cache for the top tracks so the first tap plays instantly.
    LaunchedEffect(tracks) {
        if (tracks.isNotEmpty()) {
            SongPlayer.prefetchSongs(tracks.map { it.song }, context, contextId = "artist:${overview.name.ifBlank { artistName }}")
        }
    }

    val following by remember(overview.id) { FollowedArtists.followed(overview.id) }
        .collectAsState(FollowedArtists.follows(overview.id))
    LaunchedEffect(overview.id) { FollowedArtists.look(context, listOf(overview.id)) }

    val popularSongs = remember(tracks) { tracks.map { it.song } }
    var menuOpen by remember { mutableStateOf(false) }
    if (menuOpen) {
        ArtistMenuSheet(ArtistsModel(displayName, overview.avatarImage, overview.id), following) { menuOpen = false }
    }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { song ->
        SongOptionsSheet(song = song, navController = navController, context = context, onDismiss = { menuSong = null })
    }
    val offlineUnavailableIds = com.music.spotui.ui.components.rememberOfflineUnavailableTrackIds(popularSongs)

    fun playTrackAt(index: Int) {
        if (index !in tracks.indices) return
        val songs = tracks.map { it.song }
        artistViewModel.updateQueue(songs)
        val s = songs[index]
        SongPlayer.playChosen(s.url, context)
        NativePrefetch.row(s)
        artistViewModel.updateSongState(s.coverUri, s.title, s.singer, true, s.id, index)
    }

    LazyColumn(
        contentPadding = pagePadding(bottom = bottomChromeInset()),
        modifier = Modifier.fillMaxSize().themedBackground(AppBackground)
    ) {
        // ── Header: big artist image with scrim + name ──
        item {
            Box(modifier = Modifier
                .acrossPage()
                .fillMaxWidth()
                .height(340.dp)
            ) {
                GlideImage(
                    requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                    modifier = Modifier.fillMaxSize(),
                    model = overview.headerImage.ifBlank { overview.avatarImage },
                    contentScale = ContentScale.Crop,
                    alignment = pictureAlignment(),
                    failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                    loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                    contentDescription = "",
                )
                Box(modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.35f),
                                Color.Transparent,
                                Color(AppBackground.toArgb()),
                            ),
                        )
                    )
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = Color.White,
                    modifier = Modifier
                        .belowStatusBar(40.dp)
                        .padding(horizontal = 16.dp)
                        .size(26.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { navController.navigateUp() },
                )
                Text(
                    text = Lang.name(displayName),
                    color = Color.White,
                    fontSize = artistNameSp(displayName).sp,
                    fontWeight = FontWeight.ExtraBold,
                    lineHeight = (artistNameSp(displayName) * 1.08f).sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .insidePage()
                        .padding(16.dp, 0.dp, 16.dp, 12.dp),
                )
            }
        }

        // ── Verified + monthly listeners ──
        item {
            if (overview.verified) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(16.dp, 0.dp, 16.dp, 4.dp),
                ) {
                    VerifiedBadge()
                    Spacer(Modifier.width(6.dp))
                    Text("Verified Artist", color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
            overview.monthlyListeners?.let {
                Text(
                    text = "${grouped(it)} monthly listeners",
                    color = Color.Gray,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(16.dp, 2.dp, 16.dp, 0.dp),
                )
            }
        }

        // ── Action row: Follow + shuffle + play ──
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp, 16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(modifier = Modifier
                        .clip(LookUi.round(20f))
                        .border(1.dp, Color.Gray, LookUi.round(20f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { FollowedArtists.set(context, overview.id, displayName, !following) }
                        .padding(16.dp, 7.dp),
                    ) {
                        Text(
                            text = Lang.t(if (following) "Following" else "Follow"),
                            color = ZiroTextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    // An artist found by name alone has no address to share and nothing else to offer.
                    if (overview.id.isNotBlank()) {
                        Spacer(Modifier.width(7.dp))
                        Icon(
                            painter = painterResource(id = R.drawable.ic_dots),
                            contentDescription = "More options",
                            tint = Color.Gray,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { menuOpen = true }
                                .padding(9.dp),
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_player_shuffle),
                        contentDescription = "Shuffle",
                        tint = ZiroTextPrimary,
                        modifier = Modifier
                            .size(26.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { if (tracks.isNotEmpty()) playTrackAt(tracks.indices.random()) },
                    )
                    Spacer(Modifier.width(20.dp))
                    Box(modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .themedBackground(SpotifyGreen)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { playTrackAt(0) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.play_svgrepo_com),
                            contentDescription = "Play",
                            tint = Color.Black,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
        }

        // ── Popular tracks ──
        if (tracks.isNotEmpty()) {
            item {
                Text(
                    text = "Popular",
                    color = ZiroTextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(16.dp, 8.dp, 16.dp, 4.dp),
                )
            }
            val popular = tracks.take(10)
            val rowContent: @Composable LazyItemScope.(Int) -> Unit = { index ->
                PopularTrackRow(
                    item = popular[index],
                    index = index,
                    artistViewModel = artistViewModel,
                    offlineUnavailable = popular[index].song.id in offlineUnavailableIds,
                    onMenu = { menuSong = popular[index].song },
                ) { playTrackAt(index) }
            }
            items(
                count = popular.size.coerceAtMost(POPULAR_COLLAPSED),
                itemContent = rowContent,
            )
            morePopularTracks(popular, rowContent)
        }

        // ── Popular releases (discography) — vertical list, first few + "Show all" ──
        if (overview.popularReleases.isNotEmpty()) {
            item { SectionHeader("Popular releases") }
            itemsIndexed(overview.popularReleases.take(4)) { _, album ->
                ReleaseRow(album) {
                    navController.navigate(albumRoute(album.name, album.artists.ifBlank { displayName }, album.time.take(4), album.spotifyId))
                }
            }
            // The full discography arrives after the overview; "Show all" opens it whenever it
            // holds more than the releases shown here.
            if (overview.popularReleases.size > 4 || overview.discography.size > 4) {
                item {
                    ShowAllButton {
                        navController.navigate(artistReleasesRoute(artistName, overview.id))
                    }
                }
            }
        }

        // ── About ──
        if (!overview.biography.isNullOrBlank()) {
            item { SectionHeader("About the artist") }
            item {
                Box(modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp, 4.dp)
                    .clip(LookUi.round(10f))
                    .themedBackground(Color.White.copy(alpha = 0.06f))
                ) {
                    Column {
                        if (overview.avatarImage.isNotBlank()) {
                            GlideImage(
                                requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(200.dp),
                                model = overview.avatarImage,
                                contentScale = ContentScale.Crop,
                                failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                                contentDescription = "",
                            )
                        }
                        overview.monthlyListeners?.let {
                            Text(
                                text = "${grouped(it)} monthly listeners",
                                color = ZiroTextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(14.dp, 12.dp, 14.dp, 4.dp),
                            )
                        }
                        Text(
                            text = overview.biography.orEmpty(),
                            color = Color.Gray,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(14.dp, 4.dp, 14.dp, 16.dp),
                        )
                    }
                }
            }
        }

        // ── Fans also like ──
        if (overview.relatedArtists.isNotEmpty()) {
            item { SectionHeader("Fans also like") }
            item {
                LazyRow(
                    modifier = Modifier.acrossPage(),
                    contentPadding = pagePadding(side = 12.dp),
                ) {
                    items(overview.relatedArtists.size) { i ->
                        RelatedArtistCard(overview.relatedArtists[i]) {
                            navController.navigate(artistRoute(overview.relatedArtists[i].name, overview.relatedArtists[i].id))
                        }
                    }
                }
            }
        }

        // ── Appears on ──
        if (overview.appearsOn.isNotEmpty()) {
            item { SectionHeader("Appears on") }
            item {
                LazyRow(
                    modifier = Modifier.acrossPage(),
                    contentPadding = pagePadding(side = 12.dp),
                ) {
                    items(overview.appearsOn.size) { i ->
                        val album = overview.appearsOn[i]
                        ReleaseCard(album) {
                            navController.navigate(albumRoute(album.name, album.artists, id = album.spotifyId))
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(120.dp)) }
    }
}

@OptIn(ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
private fun PopularTrackRow(
    item: ArtistTrackUi,
    index: Int,
    artistViewModel: ArtistViewModel,
    offlineUnavailable: Boolean = false,
    onMenu: () -> Unit,
    onPlay: () -> Unit,
) {
    val context = LocalContext.current
    val song = item.song
    var isLiked by remember(song.id) {
        mutableStateOf(LikeBus.expect(context, song.id.toString())).also { LikeBus.bind(it) }
    }
    val likeState = artistViewModel.likeState.value
    LaunchedEffect(song.id, likeState) { isLiked = isSongLiked(context, song.id.toString()) }
    val currentSongId = artistViewModel.currentSongId.value
    val playingState = artistViewModel.currentSongPlayingState.value

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 6.dp)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onLongClick = onMenu,
                onClick = onPlay,
            ),
    ) {
        Text(
            text = "${index + 1}",
            color = Color.Gray,
            fontSize = 15.sp,
            modifier = Modifier
                .width(24.dp)
                .offlineUnavailableContent(offlineUnavailable),
        )
        GlideImage(
            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
            modifier = Modifier
                .padding(8.dp, 0.dp, 12.dp, 0.dp)
                .size(48.dp)
                .clip(LookUi.round(4f))
                .offlineUnavailableContent(offlineUnavailable),
            model = song.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
            loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
            contentDescription = "",
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .offlineUnavailableContent(offlineUnavailable),
        ) {
            NativePrefetch.row(song)
            BeatReactiveTrackTitle(
                text = song.title,
                songId = song.id,
                subtitle = song.spotifyTrackId,
                isCurrent = song.id == currentSongId,
                isPlaying = playingState,
                color = ZiroTextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            item.playcount?.let {
                Text(text = grouped(it), color = Color.Gray, fontSize = 12.sp, maxLines = 1)
            } ?: Text(
                text = Lang.name(song.singer),
                color = Color.Gray,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.opensArtistsOf(song),
            )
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
private fun SectionHeader(title: String) {
    Text(
        text = title,
        color = ZiroTextPrimary,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 8.dp),
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ReleaseCard(album: AlbumsModel, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(140.dp)
            .padding(4.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
    ) {
        GlideImage(
            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
            modifier = Modifier
                .size(132.dp)
                .clip(LookUi.round(6f)),
            model = album.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
            loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
            contentDescription = "",
        )
        Spacer(Modifier.height(6.dp))
        Text(text = Lang.name(album.name), color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            text = album.time.ifBlank { album.artists }.let { if (album.time.isNotBlank()) "${album.time} • Album" else Lang.name(it) },
            color = Color.Gray,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ReleaseRow(album: AlbumsModel, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 6.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
    ) {
        GlideImage(
            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
            modifier = Modifier
                .size(88.dp)
                .clip(LookUi.round(4f)),
            model = album.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
            loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
            contentDescription = "",
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = Lang.name(album.name), color = ZiroTextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val kind = if (album.type.equals("ep", ignoreCase = true)) "EP" else album.type.replaceFirstChar { it.uppercase() }
            val year = releaseYear(album)
            Text(
                text = listOf(year, kind).filter { it.isNotBlank() }.joinToString(" • "),
                color = Color.Gray,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun ShowAllButton(onClick: () -> Unit) {
    Box(modifier = Modifier
        .padding(16.dp, 10.dp, 16.dp, 4.dp)
        .clip(LookUi.round(20f))
        .border(1.dp, Color.Gray, LookUi.round(20f))
        .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
        ) { onClick() }
        .padding(20.dp, 8.dp),
    ) {
        Text(text = "Show all", color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Release-year helper: Spotify release dates come as "2024" or "2024-05-17". */
private fun releaseYear(album: AlbumsModel): String = album.time.take(4)

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun ArtistReleasesScreen(navController: NavController, artistName: String, artistId: String = "") {
    val artistViewModel: ArtistViewModel = hiltViewModel()
    val overview by artistViewModel.overview.collectAsState()

    LaunchedEffect(artistName, artistId) { artistViewModel.loadArtistOverview(artistName, artistId) }

    Surface(
        modifier = Modifier.fillMaxSize().themedBackground(AppBackground)
    ) {
        val data = (overview as? Response.Success)?.data
        // The complete discography replaces the overview's first page as soon as it arrives.
        val releases = (data?.discography?.ifEmpty { null } ?: data?.popularReleases ?: emptyList())
            .sortedByDescending { it.time }
        val loadingAll = data?.discographyPending == true
        val featuredOn = data?.appearsOn ?: emptyList()
        // Spotify's Releases view: filter chips + a "Latest release" spotlight,
        // then releases grouped by kind, newest first.
        val albums = releases.filter { it.type == "album" || it.type == "compilation" }
        val singles = releases.filter { it.type == "single" || it.type == "ep" }
        val untyped = releases.filter { it.type.isBlank() }
        val latest = releases.maxByOrNull { it.time }
        var filter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") } // "" | "albums" | "singles" | "featured"

        fun openAlbum(album: AlbumsModel) {
            navController.navigate(albumRoute(album.name, album.artists.ifBlank { artistName }, album.time.take(4), album.spotifyId))
        }

        LazyColumn(
            contentPadding = pagePadding(bottom = bottomChromeInset()),
            modifier = Modifier.fillMaxSize().themedBackground(AppBackground)
        ) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .acrossPage()
                        .fillMaxWidth()
                        .belowStatusBar(40.dp)
                        .padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = ZiroTextPrimary,
                        modifier = Modifier
                            .size(26.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { navController.navigateUp() },
                    )
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            text = Lang.t("Discography"),
                            color = ZiroTextPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        val subtitle = when {
                            loadingAll -> Lang.t("Loading all releases")
                            releases.size == 1 -> Lang.t("1 release")
                            releases.isNotEmpty() -> Lang.format("{} releases", releases.size)
                            else -> ""
                        }
                        if (subtitle.isNotEmpty()) {
                            Text(text = subtitle, color = Color.Gray, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (loadingAll) {
                        Spacer(Modifier.weight(1f))
                        androidx.compose.material3.CircularProgressIndicator(
                            color = ZiroTextPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            item {
                Row(modifier = Modifier.padding(12.dp, 0.dp, 12.dp, 8.dp)) {
                    ReleaseFilterChip("Albums", filter == "albums") {
                        filter = if (filter == "albums") "" else "albums"
                    }
                    Spacer(Modifier.width(8.dp))
                    ReleaseFilterChip("Singles and EPs", filter == "singles") {
                        filter = if (filter == "singles") "" else "singles"
                    }
                    if (featuredOn.isNotEmpty()) {
                        Spacer(Modifier.width(8.dp))
                        ReleaseFilterChip("Featured on", filter == "featured") {
                            filter = if (filter == "featured") "" else "featured"
                        }
                    }
                }
            }
            if (overview is Response.Loading) {
                item { Loader() }
            }
            when (filter) {
                "albums" -> items(albums.size) { i -> ReleaseRow(albums[i]) { openAlbum(albums[i]) } }
                "singles" -> items(singles.size) { i -> ReleaseRow(singles[i]) { openAlbum(singles[i]) } }
                "featured" -> items(featuredOn.size) { i -> ReleaseRow(featuredOn[i]) { openAlbum(featuredOn[i]) } }
                else -> {
                    latest?.let {
                        item { ReleaseSectionHeader("Latest release") }
                        item { ReleaseRow(it) { openAlbum(it) } }
                    }
                    if (albums.isNotEmpty()) {
                        item { ReleaseSectionHeader("Albums") }
                        items(albums.size) { i -> ReleaseRow(albums[i]) { openAlbum(albums[i]) } }
                    }
                    if (singles.isNotEmpty()) {
                        item { ReleaseSectionHeader("Singles and EPs") }
                        items(singles.size) { i -> ReleaseRow(singles[i]) { openAlbum(singles[i]) } }
                    }
                    if (untyped.isNotEmpty()) {
                        if (albums.isEmpty() && singles.isEmpty()) {
                            item { ReleaseSectionHeader("Popular releases") }
                        }
                        items(untyped.size) { i -> ReleaseRow(untyped[i]) { openAlbum(untyped[i]) } }
                    }
                }
            }
            item { Spacer(Modifier.height(120.dp)) }
        }
    }
}

@Composable
private fun ReleaseSectionHeader(title: String) {
    Text(
        text = title,
        color = ZiroTextPrimary,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(16.dp, 18.dp, 16.dp, 8.dp),
    )
}

@Composable
private fun ReleaseFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier.clip(LookUi.round(20f)).themedBackground(if (selected) Color.White else Color(0xFF2A2A2A))
            .choice(selected)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() }
            .padding(14.dp, 8.dp),
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun RelatedArtistCard(artist: ArtistsModel, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(130.dp)
            .padding(4.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
    ) {
        GlideImage(
            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
            modifier = Modifier
                .size(122.dp)
                .clip(CircleShape),
            model = artist.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
            loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
            contentDescription = "",
        )
        Spacer(Modifier.height(6.dp))
        Text(text = Lang.name(artist.name), color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text = "Artist", color = Color.Gray, fontSize = 11.sp)
    }
}

/** Starts this [usual] below the window's edge, or just below the status bar where a camera makes that higher. */
@Composable
private fun Modifier.belowStatusBar(usual: Dp): Modifier =
    padding(top = maxOf(usual, WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 4.dp))
