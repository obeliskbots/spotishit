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
import android.content.Context
import android.util.Log
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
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
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.addLikedAlbumId
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.preferences.LikeToggle
import com.music.spotui.data.preferences.isAlbumLiked
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.data.preferences.removeLikedAlbumId
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.play.LikeBus
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NativePrefetch
import com.music.spotui.stream.PlaybackArtists
import com.music.spotui.stream.DownloadPanel
import com.music.spotui.ui.components.offlineUnavailableContent
import com.music.spotui.ui.components.rememberDownloadedTrackIds
import com.music.spotui.ui.components.rememberOfflineUnavailableTrackIds
import com.music.spotui.ui.components.BeatReactiveTrackTitle
import com.music.spotui.ui.components.LikedSongsScreen
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.Snackbar
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.viewmodel.AlbumViewModel
import kotlinx.coroutines.delay

/**
 * Album page. Shows the album header, the library, download, shuffle and play
 * controls, and the track list. The "Liked Songs" entry is handed to
 * [LikedSongsScreen] instead of the album layout.
 *
 * Backgrounds and corner shapes go through [LookUi] so the selected Look applies.
 * Track titles use [BeatReactiveTrackTitle], which draws the playing indicator for
 * the current track. The artist lines pass through [PlaybackArtists.singer]. Every
 * track the page shows or starts is offered to [NativePrefetch.row].
 */
@Composable
fun AlbumScreen(navController: NavController, albumName: String, artist: String = "", releaseDate: String = "") {


    val albumViewModel : AlbumViewModel = hiltViewModel()
    val songs by albumViewModel.songs.collectAsState()
    val albums by albumViewModel.albums.collectAsState()

    // Load this album's actual tracks from Spotify (by name, disambiguated by artist).
    LaunchedEffect(albumName, artist) {
        albumViewModel.loadAlbumSongs(albumName, artist)
    }

    val context = LocalContext.current

    Log.d("check", albumName.toString())

    // The surface paints nothing itself: the Look background drawn by LookUi.bgd
    // is what shows behind the page.
    Surface(
        modifier = LookUi.bgd(
            Modifier.fillMaxSize(),
            Color(AppBackground.toArgb()).value.toLong(),
            null,
            2,
            null,
        ),
        color = Color.Transparent,
        contentColor = Color.Transparent,
    ) {
        val albumsResponse = (albums as? Response.Success)?.data.orEmpty()
        val songsResponse = (songs as? Response.Success)?.data.orEmpty()

        when {
            albums is Response.Loading && songs is Response.Loading -> {
                Log.d("homeMain", "loading..-albums")
                Loader()
            }

            else -> {
                Log.d("homeMain", "albums ready")
                if (albumName == "Liked Songs"){
                    LikedSongsScreen(albumsResponse, songsResponse, navController, context)
                }
                else{
                    SumUpAlbumScreen(navController = navController,albumViewModel, albumsResponse, songsResponse, albumName, context, releaseDate)
                }
            }
        }
    }

}

/**
 * Album layout for a single album: header, controls and track rows. [albums] is
 * the cached new-releases list and [songs] is this album's track list. When the
 * album is missing from [albums] (for example when it was opened from search), a
 * model is built from the first track.
 */
@SuppressLint("UnusedMaterial3ScaffoldPaddingParameter")
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
fun SumUpAlbumScreen(
    navController: NavController,
    albumViewModel: AlbumViewModel,
    albums: List<AlbumsModel>,
    songs: List<SongsModel>,
    albumName: String,
    context: Context,
    releaseDate: String = "",
) {
    // `songs` is already this album's track list (loaded by AlbumViewModel).
    val albumSongs: List<SongsModel> = songs
    val savedIds = rememberDownloadedTrackIds(albumSongs)
    val offlineUnavailableIds = rememberOfflineUnavailableTrackIds(albumSongs, savedIds)
    val albumDownloaded = remember(albumSongs, savedIds) {
        albumSongs.isNotEmpty() && albumSongs.all { savedIds?.contains(it.id) == true }
    }

    // Warm the stream cache for the first few tracks so the first tap plays
    // (near-)instantly instead of resolving YouTube on the tap.
    LaunchedEffect(albumSongs) {
        if (albumSongs.isNotEmpty()) {
            SongPlayer.prefetchSongs(albumSongs, context, contextId = "album:$albumName")
        }
    }

    val albumByName : Map<String, List<AlbumsModel>> = albums.groupBy { it.name }
    // The album may not be in the cached new-releases list (e.g. opened from
    // search) — fall back to a model built from the album's first track.
    val album : List<AlbumsModel> = albumByName[albumName]
        ?: listOf(
            AlbumsModel(
                id = albumName.hashCode() and 0x7fffffff,
                artists = albumSongs.firstOrNull()?.singer ?: "",
                coverUri = albumSongs.firstOrNull()?.coverUri ?: "",
                name = albumName,
                time = releaseDate,
            )
        )
    var dominentColor by remember {
        mutableStateOf(Color(AppBackground.toArgb()))
    }
    Palette().extractSecondColorFromCoverUrl(context = context, album[0].coverUri){ color ->
        dominentColor = color
    }

    var isAlbumLiked by remember { mutableStateOf( isAlbumLiked(context, album[0].id.toString())) }

    var snackbarMessage by remember {
        mutableStateOf("")
    }
    var snackbarVisible by remember {
        mutableStateOf(false)
    }
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        com.music.spotui.ui.components.SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }
    LaunchedEffect(snackbarVisible) {
        delay(1500)
        snackbarVisible = false
    }



    Log.d("color", dominentColor.toString())
    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                modifier = Modifier.padding(16.dp, 0.dp),
                navigationIcon = {
                    Icon(
                        modifier = Modifier.clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            navController.navigateUp()
                        },
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "",
                        tint = Color.White)
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = Color.White,
                ),
                title = {
                    Text(text = "")
                }
            )
        }
    ){


        Column(
            modifier = LookUi.bgd(
                Modifier.fillMaxSize(),
                Color(AppBackground.toArgb()).value.toLong(),
                null,
                2,
                null,
            ).verticalScroll(rememberScrollState()).padding(bottom = bottomChromeInset())
        ) {

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(460.dp)
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(dominentColor, Color(AppBackground.toArgb())),
                            startY = -100f,

                            ),

                        )
                ,
                verticalArrangement = Arrangement.Center,
            ) {
                Spacer(modifier = Modifier.padding(25.dp))

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    GlideImage(
                        modifier = Modifier.size(230.dp),
                        model = album[0].coverUri,
                        failure = placeholder(R.drawable.placeholder),
                        contentDescription = "",
                    )
                }
                Spacer(modifier = Modifier.padding(5.dp))
                Text(modifier = Modifier
                    .padding(20.dp, 5.dp, 0.dp, 0.dp),
                    text = albumName,
                    color = Color.White,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold)
                Text(modifier = PlaybackArtists.singer(
                    albumSongs.firstOrNull(),
                    Modifier.padding(20.dp, 0.dp, 0.dp, 0.dp),
                ) as Modifier,
                    text = album[0].artists.ifBlank { albumSongs.firstOrNull()?.singer ?: "" },
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium)
                // The release date line is omitted when the date is unknown (an album opened
                // from search has no date in the cached list), so no bare "Album : " label shows.
                if (album[0].time.isNotBlank()) {
                    Text(modifier = Modifier
                        .padding(20.dp, 0.dp, 0.dp, 0.dp),
                        text = "Album : ${album[0].time}",
                        color = Color.Gray,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Row(horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .padding(20.dp, 0.dp)
                ){

                    if (snackbarVisible){
                            Snackbar(showMessage = snackbarMessage)
                        }
                    else{
                        // Let the action icons take their natural width — a fixed
                        // 75dp squeezed the add + download buttons together.
                        Row(horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {

                            GlideImage(
                                modifier = Modifier
                                    .height(60.dp)
                                    .width(32.dp)
                                    .padding(0.dp, 5.dp)
                                    .clip(LookUi.round(5f))
                                ,
                                model = album[0].coverUri,
                                failure = placeholder(R.drawable.placeholder),
                                contentScale = ContentScale.Crop,
                                contentDescription = "",
                            )
                            Icon(
                                modifier = Modifier
                                    .size(23.dp)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) {
                                        if (isAlbumLiked) {
                                            removeLikedAlbumId(context, album[0].id.toString())
                                            snackbarMessage = "Removed from Library"
                                        } else {
                                            addLikedAlbumId(context, album[0].id.toString())
                                            snackbarMessage = "Added to Library"
                                        }
                                        isAlbumLiked = isAlbumLiked(context, album[0].id.toString())
                                        snackbarVisible = true

                                    },
                                painter = if (isAlbumLiked){
                                    painterResource(id = R.drawable.added)
                                }
                                else{
                                    painterResource(id = R.drawable.ic_add)
                                }
                                ,
                                tint = if (isAlbumLiked){
                                    Color(AppPalette.toArgb())
                                }
                                else{
                                    Color.White
                                },
                                contentDescription = ""
                            )
                            Icon(
                                imageVector = if (albumDownloaded)
                                    Icons.Default.CheckCircle else ImageVector.vectorResource(R.drawable.ic_download),
                                tint = if (albumDownloaded) Color(AppPalette.toArgb()) else Color.White,
                                modifier = Modifier
                                    .size(24.dp)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) {
                                        DownloadPanel.show(context, albumSongs, savedIds)
                                    },
                                contentDescription = "Download album",
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            // Shuffle-play: start the album in random order.
                            Icon(
                                painter = painterResource(id = R.drawable.ic_player_shuffle),
                                tint = Color.White,
                                modifier = Modifier
                                    .size(24.dp)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                    ) {
                                        albumViewModel.startShuffled(albumSongs)?.let { first ->
                                            SongPlayer.playSong(first.url, context)
                                            NativePrefetch.row(first)
                                            albumViewModel.updateSongState(
                                                first.coverUri,
                                                first.title,
                                                first.singer,
                                                true,
                                                first.id,
                                                0,
                                                albumName,
                                            )
                                        }
                                    },
                                contentDescription = "Shuffle play",
                            )
                        }


                        // Always visible. A playing album pauses. Otherwise the queue
                        // is replaced and playback starts from the first track, as
                        // the shipped build does.
                        if (albumSongs.isNotEmpty()) {
                            val playing = albumViewModel.currentSongPlayingState.value
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = LookUi.bgd(
                                    Modifier
                                        .size(52.dp)
                                        .clip(LookUi.round(100f)),
                                    Color.White.value.toLong(),
                                    null,
                                    2,
                                    null,
                                ).clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    val albumIsCurrent = albumSongs.any {
                                        it.id == albumViewModel.currentSongId.value
                                    }
                                    if (albumIsCurrent) {
                                        albumViewModel.updateQueue(albumSongs)
                                    }
                                    if (playing) {
                                        albumViewModel.setPlaying(false)
                                    } else {
                                        if (albumIsCurrent) {
                                            albumViewModel.setPlaying(true)
                                        }
                                        albumViewModel.updateQueue(albumSongs)
                                        SongPlayer.playSong(albumSongs[0].url, context)
                                        NativePrefetch.row(albumSongs[0])
                                        albumViewModel.updateSongState(
                                            albumSongs[0].coverUri,
                                            albumSongs[0].title,
                                            albumSongs[0].singer,
                                            true,
                                            albumSongs[0].id,
                                            0,
                                            albumName
                                        )
                                    }
                                }
                            ) {
                                Icon(
                                    modifier = Modifier
                                        .size(25.dp),
                                    tint = Color.Black,
                                    painter = painterResource(
                                        id = if (playing) R.drawable.ic_playing else R.drawable.play_svgrepo_com,
                                    ),
                                    contentDescription = if (playing) "Pause" else "Play")
                            }
                        }
                    }

                }

            }

            if(albumSongs.isNotEmpty()){
                repeat(albumSongs.size) {song ->

                    val songId = albumSongs[song].id

                    // The like state is bound to LikeBus, so like changes made
                    // elsewhere reach this row.
                    val likedState = remember {
                        mutableStateOf(LikeBus.expect(context, songId.toString()))
                            .also { LikeBus.bind(it) }
                    }
                    var isLiked by likedState
                    val likeState = albumViewModel.likeState.value
                    LaunchedEffect(likeState){
                        isLiked = isSongLiked(context, songId.toString())
                    }

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp, 8.dp)
                            .combinedClickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onLongClick = { menuSong = albumSongs[song] },
                                onClick = {
                                    albumViewModel.updateQueue(albumSongs)
                                    SongPlayer.playSong(albumSongs[song].url, context)
                                    NativePrefetch.row(albumSongs[song])
                                    albumViewModel.updateSongState(
                                        albumSongs[song].coverUri,
                                        albumSongs[song].title,
                                        albumSongs[song].singer,
                                        true,
                                        albumSongs[song].id,
                                        song,
                                        albumName
                                    )
                                },
                            )
                    ) {

                        Row(
                            horizontalArrangement = Arrangement.Start,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .width(200.dp)
                                .offlineUnavailableContent(songId in offlineUnavailableIds),
                        ) {
                            Column {
                                NativePrefetch.row(albumSongs[song])
                                BeatReactiveTrackTitle(
                                    text = albumSongs[song].title,
                                    songId = songId,
                                    subtitle = albumSongs[song].spotifyTrackId,
                                    isCurrent = songId == albumViewModel.currentSongId.value,
                                    isPlaying = albumViewModel.currentSongPlayingState.value,
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier,
                                    playingColor = Color.Unspecified,
                                    maxLines = 0,
                                )
                                Text(
                                    text = albumSongs[song].singer,
                                    color = Color.Gray,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (savedIds?.contains(albumSongs[song].id) == true) {
                            Icon(
                                imageVector = androidx.compose.material.icons.Icons.Default.CheckCircle,
                                contentDescription = com.music.spotui.stream.Lang.t("Downloaded"),
                                tint = Color(0xFF1DB954),
                                modifier = Modifier.padding(end = 8.dp).size(16.dp),
                            )
                        }

                        Icon(
                            modifier = Modifier
                                .size(20.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    // The heart changes only after Spotify confirms the change.
                                    val target = LikeToggle.target(isLiked)
                                    SpotifySync.setLiked(context, songId, albumSongs[song].spotifyTrackId, target) { ok ->
                                        if (ok) albumViewModel.updateLikeState(!albumViewModel.likeState.value)
                                    }

                                },
                            painter = if (isLiked){
                                painterResource(id = R.drawable.added)
                            }
                            else{
                                painterResource(id = R.drawable.ic_add)
                            }
                            ,
                            tint = (if (isLiked){
                                Color.White
                            }else{
                                Color.Gray
                            }).copy(
                                alpha = if (SpotifySync.isLikePending(songId.toString())) 0.4f else 1f,
                            ),
                            contentDescription = ""
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.padding(80.dp))
        }

    }
}
