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

import com.music.spotui.ui.navigation.bottomChromeInset
import android.annotation.SuppressLint
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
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
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.preferences.LikeToggle
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.LikeBus
import com.music.spotui.stream.ArtistUi
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.stream.PlaybackArtists
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.offlineUnavailableContent
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.extensions.langFormat
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistReleasesRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.viewmodel.ArtistViewModel

private val SpotifyGreen = AppPalette

private fun grouped(n: Long): String =
    "%,d".format(n)

@Composable
fun ArtistScreen(navController: NavController, artistName: String, artistId: String = "") {
    val artistViewModel: ArtistViewModel = hiltViewModel()
    val overview by artistViewModel.overview.collectAsState()

    LaunchedEffect(artistName, artistId) { artistViewModel.loadArtistOverview(artistName, artistId) }

    Surface(
        modifier = LookUi.bgd(
            Modifier.fillMaxSize(),
            Color(AppBackground.toArgb()).value.toLong(),
            null,
            2,
            null,
        )
    ) {
        when (val state = overview) {
            is Response.Loading -> Loader()
            is Response.Error -> ArtistOverviewContent(
                navController, artistViewModel,
                ArtistOverviewModel(name = artistName), artistName,
            )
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

    // Followed = known locally OR followed on the real Spotify account.
    val followedIds by artistViewModel.followedArtistIds.collectAsState()
    var following by remember(overview.id, followedIds) {
        mutableStateOf(
            com.music.spotui.data.preferences.isArtistFollowed(context, overview.id) ||
                overview.id in followedIds
        )
    }

    val popularSongs = remember(tracks) { tracks.map { it.song } }
    val offlineUnavailableIds = com.music.spotui.ui.components.rememberOfflineUnavailableTrackIds(popularSongs)

    fun playTrackAt(index: Int) {
        if (index !in tracks.indices) return
        val songs = tracks.map { it.song }
        artistViewModel.updateQueue(songs)
        val s = songs[index]
        SongPlayer.playSong(s.url, context)
        NativePrefetch.row(s)
        artistViewModel.updateSongState(s.coverUri, s.title, s.singer, true, s.id, index)
    }

    LazyColumn(
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = bottomChromeInset()),
        modifier = LookUi.bgd(
            Modifier.fillMaxSize(),
            Color(AppBackground.toArgb()).value.toLong(),
            null,
            2,
            null,
        )
    ) {
        // ── Header: big artist image with scrim + name ──
        item {
            Box(modifier = Modifier
                .fillMaxWidth()
                .height(340.dp)
            ) {
                GlideImage(
                    requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                    modifier = Modifier.fillMaxSize(),
                    model = overview.headerImage.ifBlank { overview.avatarImage },
                    contentScale = ContentScale.Crop,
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
                    contentDescription = "",
                    tint = Color.White,
                    modifier = Modifier
                        .padding(16.dp, 40.dp)
                        .size(26.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { navController.navigateUp() },
                )
                Text(
                    text = displayName,
                    color = Color.White,
                    fontSize = java.lang.Float.intBitsToFloat(ArtistUi.nameSize(displayName).toInt()).sp,
                    fontWeight = FontWeight.ExtraBold,
                    lineHeight = java.lang.Float.intBitsToFloat(ArtistUi.nameLine(ArtistUi.nameSize(displayName)).toInt()).sp,
                    maxLines = 2,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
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
                    Box(modifier = ArtistUi.badge(
                        LookUi.bgd(
                            Modifier
                                .size(18.dp)
                                .clip(CircleShape),
                            Color(0xFF4A90E2).value.toLong(),
                            CircleShape,
                            2,
                            null,
                        ),
                    ) as Modifier,
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Verified Artist", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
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
                        ) {
                            following = !following
                            // Persist locally and mirror the follow to the real
                            // Spotify account.
                            if (following) com.music.spotui.data.preferences.addFollowedArtist(context, overview.id, displayName)
                            else com.music.spotui.data.preferences.removeFollowedArtist(context, overview.id)
                            com.music.spotui.data.api.SpotifySync.setArtistFollowed(context, overview.id, following)
                        }
                        .padding(16.dp, 7.dp),
                    ) {
                        Text(
                            text = if (following) "Following" else "Follow",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.width(16.dp))
                    Icon(
                        painter = painterResource(id = R.drawable.ic_dots),
                        contentDescription = "",
                        tint = Color.Gray,
                        modifier = Modifier.size(22.dp),
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_player_shuffle),
                        contentDescription = "",
                        tint = Color.White,
                        modifier = Modifier
                            .size(26.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { if (tracks.isNotEmpty()) playTrackAt(tracks.indices.random()) },
                    )
                    Spacer(Modifier.width(20.dp))
                    Box(modifier = LookUi.bgd(
                        Modifier
                            .size(56.dp)
                            .clip(CircleShape),
                        SpotifyGreen.value.toLong(),
                        null,
                        2,
                        null,
                    )
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { playTrackAt(0) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(id = R.drawable.play_svgrepo_com),
                            contentDescription = "",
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
                    color = Color.White,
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
                ) { playTrackAt(index) }
            }
            items(
                count = ArtistUi.first(popular.size),
                itemContent = rowContent,
            )
            ArtistUi.more(this, popular, rowContent)
        }

        // ── Popular releases (discography) — vertical list, first few + "Show all" ──
        if (overview.popularReleases.isNotEmpty()) {
            item { SectionHeader("Popular releases") }
            itemsIndexed(overview.popularReleases.take(4)) { _, album ->
                ReleaseRow(album) {
                    navController.navigate(albumRoute(album.name, album.artists.ifBlank { displayName }, album.time.take(4)))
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
            item { SectionHeader("About") }
            item {
                Box(modifier = LookUi.bgd(
                    Modifier
                        .fillMaxWidth()
                        .padding(16.dp, 4.dp)
                        .clip(LookUi.round(10f)),
                    Color.White.copy(alpha = 0.06f).value.toLong(),
                    null,
                    2,
                    null,
                )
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
                                color = Color.White,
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
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 0.dp),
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
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 0.dp),
                ) {
                    items(overview.appearsOn.size) { i ->
                        ReleaseCard(overview.appearsOn[i]) {
                            navController.navigate(albumRoute(overview.appearsOn[i].name, overview.appearsOn[i].artists))
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(120.dp)) }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun PopularTrackRow(
    item: ArtistTrackUi,
    index: Int,
    artistViewModel: ArtistViewModel,
    offlineUnavailable: Boolean = false,
    onPlay: () -> Unit,
) {
    val context = LocalContext.current
    val song = item.song
    var isLiked by remember { mutableStateOf(LikeBus.expect(context, song.id.toString())) }.also { LikeBus.bind(it) }
    val likeState = artistViewModel.likeState.value
    LaunchedEffect(likeState) { isLiked = isSongLiked(context, song.id.toString()) }
    val currentSongId = artistViewModel.currentSongId.value
    val playingState = artistViewModel.currentSongPlayingState.value

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 6.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onPlay() },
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
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            item.playcount?.let {
                Text(text = grouped(it), color = Color.Gray, fontSize = 12.sp, maxLines = 1)
            } ?: Text(
                text = song.singer,
                color = Color.Gray,
                fontSize = 12.sp,
                maxLines = 1,
                modifier = PlaybackArtists.singer(song, Modifier) as Modifier,
            )
        }
        Icon(
            painter = if (isLiked) painterResource(id = R.drawable.added) else painterResource(id = R.drawable.ic_add),
            contentDescription = "",
            tint = (if (isLiked) Color.White else Color.Gray).copy(
                alpha = if (SpotifySync.isLikePending(song.id.toString())) 0.4f else 1f,
            ),
            modifier = Modifier
                .size(20.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    // The heart changes only after Spotify confirms the change.
                    val target = LikeToggle.target(isLiked)
                    SpotifySync.setLiked(context, song.id, song.spotifyTrackId, target) { ok ->
                        if (ok) artistViewModel.updateLikeState(!artistViewModel.likeState.value)
                    }
                },
        )
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        color = Color.White,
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
        Text(text = album.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        Text(
            text = album.time.ifBlank { album.artists }.let { if (album.time.isNotBlank()) "${album.time} • Album" else it },
            color = Color.Gray,
            fontSize = 11.sp,
            maxLines = 1,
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
            Text(text = album.name, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            val kind = if (album.type.equals("ep", ignoreCase = true)) "EP" else album.type.replaceFirstChar { it.uppercase() }
            val year = releaseYear(album)
            Text(
                text = listOf(year, kind).filter { it.isNotBlank() }.joinToString(" • "),
                color = Color.Gray,
                fontSize = 13.sp,
                maxLines = 1,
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
        Text(text = "Show all", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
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
        modifier = LookUi.bgd(
            Modifier.fillMaxSize(),
            Color(AppBackground.toArgb()).value.toLong(),
            null,
            2,
            null,
        )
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
            navController.navigate(albumRoute(album.name, album.artists.ifBlank { artistName }, album.time.take(4)))
        }

        LazyColumn(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = bottomChromeInset()),
            modifier = LookUi.bgd(
                Modifier.fillMaxSize(),
                Color(AppBackground.toArgb()).value.toLong(),
                null,
                2,
                null,
            )
        ) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp, 40.dp, 16.dp, 12.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "",
                        tint = Color.White,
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
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        val subtitle = when {
                            loadingAll -> Lang.t("Loading all releases")
                            releases.isNotEmpty() -> langFormat("{} releases", releases.size)
                            else -> ""
                        }
                        if (subtitle.isNotEmpty()) {
                            Text(text = subtitle, color = Color.Gray, fontSize = 12.sp, maxLines = 1)
                        }
                    }
                    if (loadingAll) {
                        Spacer(Modifier.weight(1f))
                        androidx.compose.material3.CircularProgressIndicator(
                            color = Color.White,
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
        color = Color.White,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(16.dp, 18.dp, 16.dp, 8.dp),
    )
}

@Composable
private fun ReleaseFilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = LookUi.bgd(
            Modifier.clip(LookUi.round(20f)),
            (if (selected) Color.White else Color(0xFF2A2A2A)).value.toLong(),
            null,
            2,
            null,
        )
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
        Text(text = artist.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        Text(text = "Artist", color = Color.Gray, fontSize = 11.sp)
    }
}
