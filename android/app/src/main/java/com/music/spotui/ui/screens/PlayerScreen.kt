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

import com.music.spotui.update.NoticePill
import com.music.spotui.update.canCancel
import com.music.spotui.update.message
import com.music.spotui.update.playbackStatusAccent
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.components.PlaybackTransportGlyph
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith

import com.music.spotui.stream.ProviderBridge
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.LayoutInflater
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.LongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.vectorResource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.LikeToggle
import com.music.spotui.data.preferences.alternativeStreamKey
import com.music.spotui.data.preferences.clearAlternativeStream
import com.music.spotui.data.preferences.getAlternativeStream
import com.music.spotui.data.preferences.getLikedSongIds
import com.music.spotui.data.preferences.getSongsByIds
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.data.preferences.setLocalAlternativeStream
import com.music.spotui.data.preferences.setYouTubeAlternativeStream
import com.music.spotui.desk.Desk
import com.music.spotui.desk.DeskPanel
import com.music.spotui.di.Palette
import com.music.spotui.di.TrackRepeat
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.dj.DjUi
import com.music.spotui.lyrics.ResourceMedia
import com.music.spotui.play.LikeBus
import com.music.spotui.stream.Controls
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.NowArtwork
import com.music.spotui.stream.NowLayout
import com.music.spotui.stream.NbStream
import com.music.spotui.stream.PlaybackSourceLabel
import com.music.spotui.stream.PlaybackStart
import com.music.spotui.stream.PlaybackVideo
import com.music.spotui.stream.PlayerContextLink
import com.music.spotui.stream.SeekStyle
import com.music.spotui.ui.components.Snackbar
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

// Both values are floored at zero. An unknown duration can be reported as a negative
// number, and such a value is kept out of the time labels and the seek bar.
private fun activePositionMs(): Long =
    (if (SongPlayer.webPlaybackActive()) SpotifyWebPlayer.positionMs else SongPlayer.getCurrentPosition())
        .coerceAtLeast(0L)

private fun activeDurationMs(): Long =
    (if (SongPlayer.webPlaybackActive()) SpotifyWebPlayer.durationMs else SongPlayer.getDuration())
        .coerceAtLeast(0L)

/** Delay before the animated backdrop is built on low-end phones, so the opening transition runs first. */
private const val LOW_END_BACKDROP_DELAY_MS = 300L

/** Time a low-end phone may take to show a Canvas video's first frame before the cover is used. */
private const val LOW_END_CANVAS_FIRST_FRAME_MS = 2_500L

/** Time a standard device may take to show a Canvas video's first frame before the cover is used. */
private const val STANDARD_CANVAS_FIRST_FRAME_MS = 1_000L

/** Maximum disk space reserved for cached Canvas loop videos. */
private const val CANVAS_CACHE_LIMIT_BYTES = 24L * 1024L * 1024L

/** Screens shorter than this (in dp) use the compact Now Playing layout with larger artwork. */
private const val COMPACT_PLAYER_HEIGHT_DP = 700

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private object CanvasVideoCache {
    @Volatile
    private var cache: androidx.media3.datasource.cache.SimpleCache? = null

    fun factory(context: Context): androidx.media3.exoplayer.source.DefaultMediaSourceFactory {
        val app = context.applicationContext
        val simpleCache = cache ?: synchronized(this) {
            cache ?: androidx.media3.datasource.cache.SimpleCache(
                java.io.File(app.cacheDir, "canvas-video"),
                androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(CANVAS_CACHE_LIMIT_BYTES),
                androidx.media3.database.StandaloneDatabaseProvider(app),
            ).also { cache = it }
        }
        val upstream = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
        val cacheDataSource = androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return androidx.media3.exoplayer.source.DefaultMediaSourceFactory(cacheDataSource)
    }
}

@OptIn(ExperimentalGlideComposeApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun PlayerScreen(navController: NavController, canvas: CanvasPreload) {
    val playerViewModel : PlayerViewModel = hiltViewModel()
    val songTitle = playerViewModel.currentSongTitle.value
    val songSinger = playerViewModel.currentSongSinger.value
    val songCoverUri = playerViewModel.currentSongCoverUri.value
    val songPlayingState = playerViewModel.currentSongPlayingState.value
    val songId = playerViewModel.currentSongId.value
    val context = LocalContext.current
    val isLiked = remember { mutableStateOf(LikeBus.expect(context, songId.toString())) }.also { LikeBus.bind(it) }
    var showMenu by remember { mutableStateOf(false) }
    val showLyricsState = remember { mutableStateOf(false) }
    var showSavedIn by remember { mutableStateOf(false) }
    var spotifyPreparing by remember { mutableStateOf(SongPlayer.isPreparingSpotifyPlayback()) }
    var spotifyPlaybackStarted by remember { mutableStateOf(SpotifyWebPlayer.hasStartedRequestedRoutePlayback) }
    var playbackLoading by remember { mutableStateOf(SongPlayer.isBufferingOrLoading()) }
    var playbackRebuffering by remember { mutableStateOf(SongPlayer.isRebuffering()) }
    var spotifyShuffleAvailable by remember { mutableStateOf(SpotifyWebPlayer.canUseSpotifyShuffle) }
    var spotifyShuffleMode by remember { mutableStateOf(SpotifyWebPlayer.displayedSpotifyShuffleMode) }

    if (showMenu) {
        PlayerOptionsSheet(
            navController = navController,
            playerViewModel = playerViewModel,
            context = context,
            isLiked = isLiked,
            onDismiss = { showMenu = false }
        )
    }

    if (showSavedIn) {
        playerViewModel.queue.value.firstOrNull { it.id == songId }?.let { track ->
            com.music.spotui.ui.components.SavedInSheet(
                song = track,
                context = context,
                onDismiss = { showSavedIn = false },
                onLikedChanged = { isLiked.value = it },
            )
        } ?: run { showSavedIn = false }
    }


    val position = remember(songId) { mutableLongStateOf(activePositionMs()) }
    val duration = remember(songId) { mutableLongStateOf(activeDurationMs()) }
    var playbackSource by remember(songId) { mutableStateOf(SongPlayer.currentSource) }
    var playbackQuality by remember(songId) { mutableStateOf(SongPlayer.currentQuality) }

    var dominentColor by remember(songCoverUri) {
        mutableStateOf(Color(AppBackground.toArgb()))
    }
    LaunchedEffect(songCoverUri) {
        if (songCoverUri.isNotBlank()) {
            Palette().extractSecondColorFromCoverUrl(context = context, songCoverUri) { color ->
                if (playerViewModel.currentSongCoverUri.value == songCoverUri) {
                    dominentColor = Color(DjUi.tint(color.value.toLong()))
                }
            }
        }
    }

    val shuffle = playerViewModel.shuffleState.value
    val repeat = playerViewModel.trackRepeat.value

    // The queue is whatever list the user actually started playing (album tracks,
    // search results, liked songs) ” stored when the song was tapped. Falling back
    // to the global top-tracks feed used to crash / be empty (it's rate-limited).
    val queueSongs = playerViewModel.queue.value

    // â”€â”€ Now-playing swipe pager â”€â”€
    // Index of the playing track in the queue (fallback to 0 so the pager is valid
    // even before the queue/current id line up).
    val queueIndex = remember(queueSongs, songId) { queueSongs.indexOfFirst { it.id == songId } }
    val currentIndex = queueIndex.coerceAtLeast(0)
    val currentTrack = queueSongs.getOrNull(queueIndex)
    val artworkPagerState = rememberPagerState(
        initialPage = currentIndex,
        pageCount = { queueSongs.size.coerceAtLeast(1) },
    )
    var userSwipedPager by remember { mutableStateOf(false) }
    LaunchedEffect(artworkPagerState) {
        artworkPagerState.interactionSource.interactions.collect { interaction ->
            if (interaction is androidx.compose.foundation.interaction.DragInteraction.Start) {
                userSwipedPager = true
            }
        }
    }
    // External track changes (auto-advance, prev/next buttons, queue edits) → snap the
    // pager to the new track. Guard on settled state so we don't fight an in-progress swipe.
    LaunchedEffect(currentIndex, queueSongs.size) {
        if (currentIndex in 0 until queueSongs.size &&
            artworkPagerState.currentPage != currentIndex &&
            !artworkPagerState.isScrollInProgress
        ) {
            userSwipedPager = false
            artworkPagerState.scrollToPage(currentIndex)
        }
    }
    // User settled the pager on a different page → play that track. Only act when the page
    // change came from an explicit user drag gesture on the pager so opening Now Playing or
    // programmatic page sync never triggers an unrequested track change or back-and-forth loop.
    LaunchedEffect(artworkPagerState, queueSongs) {
        snapshotFlow { artworkPagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                if (!userSwipedPager) return@collect
                userSwipedPager = false
                queueSongs.getOrNull(page)?.let { target ->
                    if (target.id != playerViewModel.currentSongId.value) {
                        SongPlayer.markNextPlayOrigin("user")
                        playerViewModel.playSongAt(queueSongs, page, context)
                        isLiked.value = isSongLiked(context, target.id.toString())
                    }
                }
            }
    }

    // Prewarm only the single next track in the queue and preload 640 px artwork for current and next.
    LaunchedEffect(songId, songCoverUri, queueSongs) {
        val nextSong = if (queueIndex >= 0) queueSongs.getOrNull(queueIndex + 1) else null
        NowArtwork.preload(context, songCoverUri, nextSong?.coverUri)
        if (queueIndex >= 0) {
            PlaybackStart.next(context, queueSongs, songId)
        }
    }

    // Playback ticker, every 300 ms for the life of the screen. It refreshes the progress and
    // duration values (both floored at zero) and the Spotify/buffering state that the shuffle
    // control and the loading indicator read.
    LaunchedEffect(songId) {
        while (true) {
            position.longValue = activePositionMs()
            duration.longValue = activeDurationMs()
            playbackSource = SongPlayer.currentSource
            playbackQuality = SongPlayer.currentQuality
            spotifyPreparing = SongPlayer.isPreparingSpotifyPlayback()
            spotifyPlaybackStarted = SpotifyWebPlayer.hasStartedRequestedRoutePlayback
            playbackLoading = SongPlayer.isBufferingOrLoading()
            playbackRebuffering = SongPlayer.isRebuffering()
            spotifyShuffleAvailable = SpotifyWebPlayer.canUseSpotifyShuffle
            spotifyShuffleMode = SpotifyWebPlayer.displayedSpotifyShuffleMode
            com.music.spotui.ui.components.visibleDelay(300L)
        }
    }

    val vmPreparing = playerViewModel.currentSongPreparingState.value
    LaunchedEffect(vmPreparing, songId) {
        if (!vmPreparing) {
            playbackLoading = SongPlayer.isBufferingOrLoading()
            playbackRebuffering = SongPlayer.isRebuffering()
        }
    }
    val showPlaybackLoading = com.music.spotui.ui.components.rememberDelayedPlaybackLoading(
        loading = playbackLoading || vmPreparing || (spotifyPreparing && !spotifyPlaybackStarted),
        resetKey = songId,
    )

    // Backfill missing artwork when the current track arrived without a cover URL (for example,
    // history-seeded DJ tracks), retrying automatically if connectivity recovers.
    val connectivityVersion = com.music.spotui.stream.PlaybackOfflineSignal.currentVersion()
    LaunchedEffect(songId, songCoverUri, connectivityVersion) {
        if (songCoverUri.isBlank() && songTitle.isNotBlank()) {
            val state = SongPlayer.currentState()
            if (state != null) {
                val sid = com.music.spotui.di.ArtworkBackfill.extractSpotifyTrackId(currentTrack)
                com.music.spotui.di.ArtworkBackfill.resolveIfMissing(
                    context = context,
                    state = state,
                    songId = songId,
                    spotifyTrackId = sid,
                    title = songTitle,
                    singer = songSinger,
                )
            }
        }
    }









    val canvasPlayer = canvas.player
    val canvasUrl = NowLayout.canvas(Desk.canvas(canvas.url))
    val canvasVisible = PlaybackVideo.visible(canvasUrl, currentComposer)
    var showCanvas by remember(songId, canvasUrl) { mutableStateOf<Boolean?>(null) }
    val lowEndDevice = remember { com.music.spotui.cache.BackgroundBudget.lowEndDevice(context) }
    // A Canvas whose URL is known is about to render its first frame: keep the cover and backdrop
    // hidden briefly so the cover never flashes over the opening video frame.
    val canvasExpected = canvasUrl != null && showCanvas == null
    // On slow phones the animated backdrop is built after the opening transition has run.
    var backdropReady by remember { mutableStateOf(!lowEndDevice) }
    LaunchedEffect(Unit) {
        if (!backdropReady) {
            delay(LOW_END_BACKDROP_DELAY_MS)
            backdropReady = true
        }
    }
    LaunchedEffect(songId, canvasUrl, canvasPlayer) {
        if (canvasUrl == null) {
            if (canvas.resolved) showCanvas = false
            return@LaunchedEffect
        }
        if (showCanvas == true) return@LaunchedEffect
        if (canvasPlayer == null) return@LaunchedEffect
        // Wait for the Canvas surface to render frame 1. Once frame 1 appears, lock Canvas mode
        // so transient decoder buffering never flashes the cover. If it fails to render in time,
        // release CanvasView and fall back cleanly to the cover.
        val appeared = withTimeoutOrNull(if (lowEndDevice) LOW_END_CANVAS_FIRST_FRAME_MS else STANDARD_CANVAS_FIRST_FRAME_MS) {
            snapshotFlow {
                PlaybackVideo.visible(NowLayout.canvas(Desk.canvas(canvas.url)), null)
            }.first { it }
        } == true
        showCanvas = appeared || PlaybackVideo.visible(NowLayout.canvas(Desk.canvas(canvas.url)), null)
    }
    val renderCanvas = showCanvas != false && canvasUrl != null && canvasPlayer != null
    val canvasShowing = renderCanvas && (canvasVisible || showCanvas == true)
    val showCover = !canvasShowing && !canvasExpected
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(dominentColor, AppBackground),
                    startY = 100f
                )
            ),
    ) {
        if (renderCanvas) {
            key(canvasPlayer) {
                CanvasVideo(
                    canvasPlayer,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (canvasShowing) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.50f),
                                Color.Black.copy(alpha = 0.10f),
                                Color.Black.copy(alpha = 0.35f),
                                Color.Black.copy(alpha = 0.80f),
                            )
                        )
                    )
            )
        } else if (showCover && backdropReady) {
            SpicyBackdropHook.render()
        }
        Box(
            modifier = Desk.noStatusBarsPadding(Modifier.fillMaxSize()) as Modifier,
        ) {
        // Short screens (for example 480x800 phones) give the artwork the height that the fixed
        // controls block would otherwise leave empty: the controls take only the height they need
        // and the artwork keeps less padding. Taller screens keep the original layout.
        val compactPlayer = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < COMPACT_PLAYER_HEIGHT_DP
        val artworkPadding = if (compactPlayer) 4.dp else 20.dp
        androidx.compose.foundation.lazy.LazyColumn(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
        item {
        Column(
            verticalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillParentMaxHeight()
                .fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            PlayerTopBar(
                navController,
                onMenuClick = { showMenu = true },
                contextName = playerViewModel.currentSongAlbum.value,
                compact = compactPlayer,
            )
            //Spacer(modifier = Modifier.padding(16.dp))
            // Swipe the artwork left/right to skip to the next/previous track. Using a
            // HorizontalPager makes the artwork follow the finger and snap, syncing the
            // change with the track (Spotify's now-playing gesture) instead of an abrupt
            // swipe-then-switch. When the queue is empty fall back to a static image.
            // When a Canvas is playing it fills the screen behind this column, so the
            // artwork is hidden (alpha 0) rather than removed ” the pager stays in
            // the layout so the swipe-to-skip gesture keeps working over the video.
            // The artwork is the FLEXIBLE part of the screen (weight), capped at its
            // old 385dp size. On short/scaled displays the fixed-size version pushed
            // the slider and playback buttons off the bottom of the screen; now the
            // artwork shrinks instead and the controls always fit.
            Box(
                contentAlignment = Alignment.Center,
                modifier = Desk.playerStack(Modifier
                    .weight(1f)
                    .fillMaxWidth()) as Modifier,
            ) {
                if (queueSongs.isEmpty()) {
                    com.music.spotui.ui.components.ResilientArtworkImage(
                        url = songCoverUri,
                        modifier = Modifier
                            .sizeIn(maxWidth = 385.dp, maxHeight = 385.dp)
                            .aspectRatio(1f)
                            .padding(artworkPadding)
                            .clip(LookUi.round(10f))
                            .alpha(if (showCover) 1f else 0f),
                        highRes = true,
                        compact = false,
                        contentDescription = "",
                    )
                } else {
                    HorizontalPager(
                        state = artworkPagerState,
                        beyondViewportPageCount = 1,
                        modifier = Controls.artwork(Desk.playerArtwork(Modifier
                            .sizeIn(maxWidth = 385.dp, maxHeight = 385.dp)
                            .aspectRatio(1f))) as Modifier,
                    ) { page ->
                        val pageCoverUri = queueSongs.getOrNull(page)?.coverUri?.ifBlank { songCoverUri } ?: songCoverUri
                        com.music.spotui.ui.components.ResilientArtworkImage(
                            url = pageCoverUri,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(artworkPadding)
                                .clip(LookUi.round(10f))
                                .alpha(if (showCover) 1f else 0f),
                            highRes = true,
                            compact = false,
                            contentDescription = "",
                        )
                    }
                }
            }
            DjUi.art(currentComposer)
            //Spacer(modifier = Modifier.padding(30.dp))

            Column(
                verticalArrangement = if (compactPlayer) Arrangement.spacedBy(2.dp) else Arrangement.SpaceBetween,
                modifier = if (compactPlayer) {
                    Modifier.padding(0.dp, 0.dp, 0.dp, 6.dp)
                } else {
                    Modifier
                        .height(300.dp)
                        .padding(0.dp, 0.dp, 0.dp, 50.dp)
                }
            ){
                // Reads each 300ms tick (songProgress recomposition) so it reflects
                // the current engine ” Spotify vs Lossless (SpotiFLAC) vs YouTube.
                val effectiveTrackId = currentTrack?.spotifyTrackId?.takeIf { it.isNotBlank() }
                    ?: currentTrack?.url
                        ?.takeIf { it.startsWith("spotify:track:") }
                        ?.removePrefix("spotify:track:")
                        ?.substringBefore('|')
                        ?.substringBefore('?')
                        .orEmpty()
                PlayerInfo(
                    songTitle, songSinger, songId, context, isLiked,
                    source = playbackSource,
                    quality = PlaybackSourceLabel.quality(playbackQuality),
                    onArtistClick = {
                        playerViewModel.goToArtist(effectiveTrackId, songSinger) { route ->
                            navController.navigate(route)
                        }
                    },
                    spotifyTrackId = effectiveTrackId,
                    onShowSavedIn = { showSavedIn = true },
                )

                PlayerPlaybackProgress(
                    position = position,
                    duration = duration,
                    songPlayingState = songPlayingState,
                    playbackLoading = showPlaybackLoading,
                    playbackRebuffering = playbackRebuffering && showPlaybackLoading,
                    playerViewModel = playerViewModel,
                )

                if (!compactPlayer) Spacer(modifier = Modifier.padding(5.dp))
                PlayerFull(
                    songPlayingState,
                    spotifyPreparing && showPlaybackLoading,
                    spotifyPlaybackStarted,
                    showPlaybackLoading,
                    spotifyShuffleAvailable,
                    spotifyShuffleMode,
                    playerViewModel, context, isLiked, shuffle, repeat, queueSongs,
                    compact = compactPlayer,
                )
            }

            // Spotify-style bottom row: current audio device (Connect) on the left,
            // share + queue on the right.
            PlayerConnectRow(
                navController = navController,
                context = context,
                currentTrack = currentTrack,
            )

            //PlayerEndInfo()
        }
        }
        item {
            InlineLyrics(
                title = songTitle,
                artist = songSinger,
                album = playerViewModel.currentSongAlbum.value,
                accentColor = dominentColor,
                onExpand = { showLyricsState.value = true },
            )
        }
        }

        val showLyrics: Boolean = run {
            Desk.lyricsState(showLyricsState)
            showLyricsState.value
        }
        if (showLyrics) {
            LyricsScreen(
                title = songTitle,
                artist = songSinger,
                album = playerViewModel.currentSongAlbum.value,
                accentColor = dominentColor,
                onClose = { showLyricsState.value = false }
            )
        }
        // The queue opens as a sheet over Now Playing, as in the official app.
        if (QueueSheetState.visible) {
            QueueSheet(navController) { QueueSheetState.visible = false }
        }
        DisposableEffect(Unit) { onDispose { QueueSheetState.visible = false } }
        }
    }
}

@Composable
private fun PlayerPlaybackProgress(
    position: LongState,
    duration: LongState,
    songPlayingState: Boolean,
    playbackLoading: Boolean,
    playbackRebuffering: Boolean,
    playerViewModel: PlayerViewModel,
) {
    val connectionWait by SongPlayer.connectionWait.collectAsState()
    // Follow the finger while dragging and send a single seek on release.
    var isDragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf(0f) }
    val durationMillis = duration.longValue
    val elapsedMillis = if (isDragging) (dragValue * durationMillis).toLong() else position.longValue
    val elapsedSeconds = elapsedMillis / 1000
    val durationSeconds = durationMillis / 1000
    val elapsedLabel = remember(elapsedSeconds) { playerViewModel.formatDuration(elapsedMillis) }
    val durationLabel = remember(durationSeconds) { playerViewModel.formatDuration(durationMillis) }
    val liveFraction = if (durationMillis > 0) {
        (elapsedMillis.toFloat() / durationMillis).coerceIn(0f, 1f)
    } else 0f
    CustomSlider(
        value = if (isDragging) dragValue else liveFraction,
        onValueChange = { newValue ->
            isDragging = true
            dragValue = newValue
        },
        onValueChangeFinished = {
            SongPlayer.seekTo((dragValue * activeDurationMs()).toLong())
            isDragging = false
            if (!songPlayingState) {
                SongPlayer.play()
                playerViewModel.updateSongState(
                    playerViewModel.currentSongCoverUri.value,
                    playerViewModel.currentSongTitle.value,
                    playerViewModel.currentSongSinger.value,
                    true,
                    playerViewModel.currentSongId.value,
                    playerViewModel.currentSongIndex.value,
                    playerViewModel.currentSongAlbum.value
                )
            }
        },
        valueRange = 0f..1f,
        steps = 0,
        enabled = connectionWait == SongPlayer.ConnectionWait.NONE,
        modifier = Desk.hideModifier(Modifier
            .fillMaxWidth()
            .padding(28.dp, 14.dp, 28.dp, 0.dp)) as Modifier,
        colors = SliderDefaults.colors(
            thumbColor = Color.White,
            activeTrackColor = Color.White,
            inactiveTrackColor = Color.Gray
        )
    )

    Row(
        modifier = Desk.hideModifier(Modifier
            .fillMaxWidth()
            .padding(25.dp, 0.dp)) as Modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = elapsedLabel,
            color = Color.Gray,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
        val statusMessage = connectionWait.message(playbackRebuffering)
            ?: if (playbackLoading) "Loading playback" else null
        val statusTint = playbackStatusAccent(connectionWait, playbackRebuffering, AppPalette)
        AnimatedContent(
            targetState = statusMessage,
            contentAlignment = Alignment.Center,
            transitionSpec = {
                (fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 3 }) togetherWith fadeOut(tween(100))
            },
            modifier = Modifier.weight(1f).heightIn(min = 24.dp).padding(horizontal = 8.dp).semantics {
                liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite
            },
            label = "Playback connection status",
        ) { message ->
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (message == null) {
                    NoticePill()
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                            .background(statusTint.copy(alpha = 0.18f))
                            .padding(horizontal = 9.dp, vertical = 2.dp),
                    ) {
                        Box(Modifier.size(6.dp).background(statusTint, CircleShape))
                        Text(
                            Lang.t(message),
                            color = statusTint,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        Text(
            text = durationLabel,
            color = Color.Gray,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
    }
}










@Composable
fun PlayerTopBar(
    navController: NavController,
    onMenuClick: () -> Unit,
    contextName: String = "",
    compact: Boolean = false,
) {
    if (DeskPanel.header(navController, PlayerContextLink.title(contextName), currentComposer)) {
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = if (compact) 2.dp else 16.dp)
    ) {
        Icon(modifier = Modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                if (!Desk.panelUp(navController)) {
                    navController.navigateUp()
                }
            },
            painter = painterResource(id = R.drawable.ic_down),
            tint = Color.White,
            contentDescription = "")

        // Spotify shows the source context here (album/playlist), not a generic label.
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "PLAYING FROM",
                color = Color(0xFFB3B3B3),
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = PlayerContextLink.title(contextName).ifBlank { "Now Playing" },
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = PlayerContextLink.clickable(
                    Modifier.widthIn(max = 200.dp),
                    navController,
                    onMenuClick,
                ) as Modifier,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.MoreVert,
                tint = Color.White,
                modifier = Modifier
                    .size(23.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onMenuClick() },
                contentDescription = "")
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PlayerInfo(
    songTitle: String,
    songSinger: String,
    songId: Int,
    context: Context,
    isLiked: MutableState<Boolean>,
    source: String = "",
    quality: String = "",
    onArtistClick: (() -> Unit)? = null,
    spotifyTrackId: String = "",
    onShowSavedIn: (() -> Unit)? = null,
) {

    var snackbarMessage by remember {
        mutableStateOf("")
    }
    var snackbarVisible by remember {
        mutableStateOf(false)
    }

    LaunchedEffect(snackbarVisible) {
        delay(1500)
        snackbarVisible = false
    }


    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(25.dp, 10.dp)
    ) {

        if (snackbarVisible){
            Snackbar(showMessage = snackbarMessage)
        }
        else{
        Row(
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .width(270.dp)
        ) {
//                        GlideImage(
//                            modifier = Modifier.size(60.dp),
//                            model = albumSongs[song].coverUri,
//                            contentScale = ContentScale.Crop,
//                            contentDescription = ""
//                        )
            Column {
                Text(
                    // The last mask (62) tells the marquee helper to use the default
                    // spacing; without it the null spacing crashes on the draw pass.
                    // With lighter effects a long title scrolls once per track instead of looping.
                    modifier = Desk.marquee(Modifier, Int.MAX_VALUE, 0, 0, 0, null, 0f, 62, null) as Modifier,
                    text = songTitle,
                    color = Color.White,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = songSinger,
                    color = Color.White.copy(alpha = 0.75f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = if (onArtistClick != null) Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onArtistClick() } else Modifier,
                )
                if (source.isNotBlank()) {
                    val badge = NbStream.label(source)
                    val badgeColor = when {
                        badge == "Spotify" -> Color(0xFF1ED760)
                        badge.startsWith("Lossless") -> Color(0xFFFFC862)
                        badge == "WebView" -> Color(0xFFFF9F1C)
                        badge == "Downloaded" -> Color(0xFF9C9C9C)
                        else -> Color(0xFFFF6B6B)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 3.dp),
                    ) {
                        Box(
                            modifier = LookUi.bgd(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape),
                                badgeColor.value.toLong(),
                                null,
                                2,
                                null,
                            )
                        )
                        Text(
                            // Don't advertise the fallback engine ” just "Streamed".
                            // Append the stream quality (codec/bitrate or FLAC depth)
                            // so the user can see what they're actually hearing.
                            text = (if (badge == "YouTube") "Streamed" else badge) +
                                (if (quality.isNotBlank()) " • $quality" else ""),
                            color = badgeColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 5.dp),
                        )
                    }
                }
            }
        }

        Icon(
            modifier = Modifier
                .size(26.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    if (isLiked.value && onShowSavedIn != null) {
                        // Already saved ” second tap opens the Spotify-style
                        // "Saved in" sheet (Liked Songs + playlists) instead of
                        // silently unliking.
                        onShowSavedIn()
                        return@clickable
                    }
                    // The heart changes only after Spotify confirms the change; the
                    // notice is shown then. While the change is pending the heart is dimmed.
                    val target = LikeToggle.target(isLiked.value)
                    com.music.spotui.data.api.SpotifySync.setLiked(context, songId, spotifyTrackId, target) { ok ->
                        if (ok) {
                            snackbarMessage = LikeToggle.message(target)
                            snackbarVisible = true
                        }
                    }
                },
            painter = if (isLiked.value){
                painterResource(id = R.drawable.added)
            }
            else{
                painterResource(id = R.drawable.ic_add)
            }
            ,
            tint = (if (isLiked.value){
                Color(AppPalette.toArgb())
            }
            else{
                Color.White
            }).copy(
                alpha = if (com.music.spotui.data.api.SpotifySync.isLikePending(songId.toString())) 0.4f else 1f,
            ),
            contentDescription = ""
        )
    }
    }



}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomSlider(
    modifier: Modifier = Modifier,
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    colors: SliderColors = SliderDefaults.colors(),
    enabled: Boolean = true,
) {
    val customSeek = SeekStyle.custom()
    Box(modifier = modifier.height(18.dp)) {
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            colors = colors,
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer { scaleY = 1.35f },
            thumb = { sliderState ->
                if (customSeek) {
                    SeekStyle.THUMB.invoke(sliderState, currentComposer, 0)
                } else {
                    val interactionSource = remember { MutableInteractionSource() }
                    SliderDefaults.Thumb( //androidx.compose.material3.SliderDefaults
                        interactionSource = interactionSource,
                        modifier = Modifier.align(Alignment.Center),
                        colors = colors,
                        thumbSize = DpSize(14.dp, 14.dp)
                    )
                }
            },
            track = {
                if (customSeek) {
                    SeekStyle.TRACK.invoke(it, currentComposer, 0)
                } else {
                    SliderDefaults.Track(sliderState = it, colors = colors)
                }
            },
        )
    }
}

@Composable
fun PlayerEndInfo() {
    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp)){
        Icon(
            modifier = Modifier
                .size(22.dp),
            painter = painterResource(id = R.drawable.ic_devices),
            tint = Color.White,
            contentDescription = "")
        Icon(
            modifier = Modifier
                .size(16.dp),
            painter = painterResource(id = R.drawable.ic_share),
            tint = Color.White,
            contentDescription = "")
    }
}

/**
 * Returns an active tint that stays clearly distinguishable from white inactive transport icons.
 * Themes whose accent is white or near-achromatic (such as Pure Black and Graphite) use the
 * theme's highlight color so toggled controls like Repeat and Shuffle remain unmistakable.
 */
internal fun activeControlTint(
    accent: Color = Color(AppPalette.toArgb()),
    highlight: Color = com.music.spotui.ui.theme.ZiroRed,
): Color {
    val argb = accent.toArgb()
    val r = ((argb shr 16) and 0xFF) / 255f
    val g = ((argb shr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val max = maxOf(r, maxOf(g, b))
    val min = minOf(r, minOf(g, b))
    val saturation = if (max == 0f) 0f else (max - min) / max
    return if (saturation < 0.18f && max > 0.70f) highlight else accent
}

@Composable
fun PlayerFull(
    songPlayingState: Boolean,
    spotifyPreparing: Boolean,
    spotifyPlaybackStarted: Boolean,
    playbackLoading: Boolean,
    spotifyShuffleAvailable: Boolean,
    spotifyShuffleMode: SpotifyShuffleMode,
    playerViewModel: PlayerViewModel,
    context: Context,
    isLiked: MutableState<Boolean>,
    shuffle: Boolean,
    repeat: TrackRepeat,
    queueSongs: List<SongsModel>,
    compact: Boolean = false,
) {
    val composer = currentComposer
    if (!Desk.controls(true)) return
    var showSpotifyShuffleMenu by remember { mutableStateOf(false) }
    val activeTint = activeControlTint()
    val shuffleActive = if (spotifyShuffleAvailable) spotifyShuffleMode.isEnabled() else shuffle
    val connectionWait by SongPlayer.connectionWait.collectAsState()
    val cancelWait = connectionWait.canCancel
    val showSpinner = cancelWait || (connectionWait == SongPlayer.ConnectionWait.NONE &&
        ((spotifyPreparing && !spotifyPlaybackStarted) || playbackLoading))
    val transportLabel = Lang.t(when {
        cancelWait -> "Cancel automatic resume"
        connectionWait == SongPlayer.ConnectionWait.RETRY_AVAILABLE -> "Retry playback"
        showSpinner -> "Cancel loading"
        songPlayingState -> "Pause"
        else -> "Play"
    })

    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = if (compact) 4.dp else 20.dp)
    ) {
        Box {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        if (spotifyShuffleAvailable) {
                            showSpotifyShuffleMenu = true
                        } else {
                            playerViewModel.updateShuffleState(!shuffle)
                        }
                    }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                Icon(
                    modifier = Modifier.size(25.dp),
                    tint = if (shuffleActive) activeTint else Color.White,
                    painter = painterResource(id = if (spotifyShuffleAvailable && spotifyShuffleMode == SpotifyShuffleMode.SMART_SHUFFLE) R.drawable.ic_player_smart_shuffle else R.drawable.ic_player_shuffle),
                    contentDescription = when {
                        spotifyShuffleMode == SpotifyShuffleMode.SMART_SHUFFLE -> "Spotify Smart Shuffle"
                        spotifyShuffleMode == SpotifyShuffleMode.SHUFFLE -> "Spotify Shuffle"
                        spotifyShuffleAvailable -> "Spotify shuffle options"
                        shuffleActive -> "Shuffle on"
                        else -> "Toggle shuffle"
                    },
                )
                Spacer(modifier = Modifier.height(3.dp))
                Box(
                    modifier = Modifier
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(if (shuffleActive) activeTint else Color.Transparent),
                )
            }
            if (showSpotifyShuffleMenu && spotifyShuffleAvailable) {
                DropdownMenu(
                    expanded = true,
                    onDismissRequest = { showSpotifyShuffleMenu = false },
                    modifier = LookUi.bgd(
                        Modifier,
                        Color(ZiroSurfaceRaised.toArgb()).value.toLong(),
                        null,
                        2,
                        null,
                    ),
                ) {
                    val options = listOf(
                        SpotifyShuffleMode.OFF to "Off",
                        SpotifyShuffleMode.SHUFFLE to "Shuffle",
                        SpotifyShuffleMode.SMART_SHUFFLE to "Smart Shuffle",
                    )
                    options.forEach { (mode, label) ->
                        DropdownMenuItem(
                            text = { Text(label, color = Color.White, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(id = if (mode == SpotifyShuffleMode.SMART_SHUFFLE) R.drawable.ic_player_smart_shuffle else R.drawable.ic_player_shuffle),
                                    tint = if (mode.isEnabled()) Color(AppPalette.toArgb()) else Color.LightGray,
                                    modifier = Modifier.size(20.dp),
                                    contentDescription = "",
                                )
                            },
                            onClick = {
                                // A Spotify mode replaces local shuffle, so local shuffle is
                                // switched off when it is on. Choosing a mode never switches it on.
                                if (shuffle) playerViewModel.updateShuffleState(false)
                                SpotifyWebPlayer.setSpotifyShuffleMode(mode)
                                showSpotifyShuffleMenu = false
                            },
                        )
                    }
                }
            }
        }
        Icon(
            modifier = Modifier
                .size(35.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    // The queue itself is already in shuffled order when shuffle
                    // is on (reordered once at toggle) ” never re-shuffle per tap.
                    playerViewModel.playPreviousSong(queueSongs, context)
                    isLiked.value =
                        isSongLiked(context, playerViewModel.currentSongId.value.toString())
                }
            ,
            tint = Color.White,
            painter = painterResource(id = R.drawable.ic_player_back),
            contentDescription = "Previous")
        androidx.compose.foundation.layout.Box(
            modifier = (LookUi.bgd(
                Modifier
                    // requiredSize forces an exact 64Ã—64 square even if the parent Column
                    // constrains height ” .size() alone let it get squished into an ellipse.
                    .requiredSize(64.dp)
                    .clip(CircleShape),
                Color.White.value.toLong(),
                null,
                2,
                null,
            ) as Modifier)
                .semantics { contentDescription = transportLabel }
                .clickable(role = Role.Button) {
                    if (showSpinner || (songPlayingState && connectionWait == SongPlayer.ConnectionWait.NONE)) {
                        SongPlayer.pause()
                    } else {
                        SongPlayer.play()
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            PlaybackTransportGlyph(
                loading = showSpinner,
                playing = songPlayingState && connectionWait == SongPlayer.ConnectionWait.NONE,
                tint = Color.Black,
                size = 28.dp,
                stroke = 3.dp,
            )
        }

        Icon(
            modifier = Modifier
                .size(35.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {

                    playerViewModel.playNextSongs(queueSongs, context)
                    isLiked.value =
                        isSongLiked(context, playerViewModel.currentSongId.value.toString())
                }
            ,
            tint = Color.White,
            painter = painterResource(id = R.drawable.ic_player_skip),
            contentDescription = "Next")
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    playerViewModel.cycleTrackRepeat()
                }
                .padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            Icon(
                modifier = Modifier.size(22.dp),
                tint = if (repeat != TrackRepeat.OFF) activeTint else Color.White,
                painter = painterResource(id = if (repeat == TrackRepeat.ONCE) R.drawable.ic_repeat_one else R.drawable.ic_repeat),
                contentDescription = repeat.label,
            )
            Spacer(modifier = Modifier.height(3.dp))
            Box(
                modifier = Modifier
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(if (repeat != TrackRepeat.OFF) activeTint else Color.Transparent),
            )
        }
    }
}

/** The current audio output route name for the Connect indicator (BT name if
 *  connected, else Headphones / This device). Uses AudioDeviceInfo.productName
 *  which needs no Bluetooth permission. */
internal fun currentAudioRoute(context: Context): String {
    return try {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        val outs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
        val bt = outs.firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }
        if (bt != null) return bt.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth"
        val wired = outs.firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
        }
        if (wired != null) "Headphones" else "This device"
    } catch (e: Exception) {
        "This device"
    }
}

@Composable
fun PlayerConnectRow(
    navController: NavController,
    context: Context,
    currentTrack: SongsModel?,
) {
    if (NowLayout.hideShare()) return
    // A paired TV that is the output is named here, as a Connect device is in the official app.
    val tvOutput by com.music.spotui.tvsync.TvCast.activeName.collectAsState()
    val localRoute = remember(currentTrack?.id) { currentAudioRoute(context) }
    val routeName = tvOutput?.let { "Playing on $it" } ?: localRoute
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 25.dp, vertical = 4.dp),
    ) {
        // Device / Spotify Connect indicator (green, like the official app). Tapping it opens the
        // device picker, where a paired TV or this phone can be chosen.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { com.music.spotui.connect.ConnectSheet.show(context) },
        ) {
            Icon(
                painter = painterResource(id = R.drawable.ic_devices),
                tint = Color(0xFF1ED760),
                modifier = Modifier.size(18.dp),
                contentDescription = "Device",
            )
            Text(
                text = routeName,
                color = Color(0xFF1ED760),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .widthIn(max = 170.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(id = R.drawable.ic_share),
                tint = Color.White,
                modifier = Modifier
                    .size(20.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        val link = currentTrack?.spotifyTrackId
                            ?.takeIf { it.isNotBlank() }
                            ?.let { "https://open.spotify.com/track/$it" }
                            ?: "${currentTrack?.title ?: ""} ${currentTrack?.singer ?: ""}".trim()
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, link)
                        }
                        context.startActivity(Intent.createChooser(send, "Share"))
                    },
                contentDescription = "Share",
            )
            Spacer(modifier = Modifier.width(22.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.List,
                tint = Color.White,
                modifier = Modifier
                    .size(23.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { QueueSheetState.visible = true },
                contentDescription = "Queue",
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun PlayerOptionsSheet(
    navController: NavController,
    playerViewModel: PlayerViewModel,
    context: Context,
    isLiked: MutableState<Boolean>,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showSleep by remember { mutableStateOf(false) }
    var showSavedIn by remember { mutableStateOf(false) }
    var showAlternativeStream by remember { mutableStateOf(false) }

    val title = playerViewModel.currentSongTitle.value
    val singer = playerViewModel.currentSongSinger.value
    val cover = playerViewModel.currentSongCoverUri.value
    val album = playerViewModel.currentSongAlbum.value
    val songId = playerViewModel.currentSongId.value
    // The full track model (spotify id, real album, stream url) ” the state above
    // only carries display strings, and `album` is the *context* name (playlist…).
    val currentSong = playerViewModel.queue.value.firstOrNull { it.id == songId }
    var downloaded by remember(songId) { mutableStateOf(com.music.spotui.data.preferences.isDownloaded(context, currentSong)) }
    var downloadingNow by remember(songId) { mutableStateOf(currentSong != null && SongPlayer.isDownloading(currentSong.url)) }
    val alternativeKey = currentSong?.let { alternativeStreamKey(it) }.orEmpty()
    var currentAlternative by remember(songId, alternativeKey) {
        mutableStateOf(alternativeKey.takeIf { it.isNotBlank() }?.let { getAlternativeStream(context, it) })
    }
    // Track downloads started elsewhere: the sheet polls the engine so a running
    // download shows its progress state and a finished one flips to "remove".
    LaunchedEffect(currentSong?.url) {
        while (true) {
            if (currentSong != null && SongPlayer.isDownloading(currentSong.url)) {
                downloadingNow = true
            } else {
                downloaded = com.music.spotui.data.preferences.isDownloaded(context, currentSong)
                downloadingNow = false
            }
            com.music.spotui.ui.components.visibleDelay(500)
        }
    }
    val localFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        val song = currentSong ?: return@rememberLauncherForActivityResult
        val picked = uri ?: return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                picked,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
        setLocalAlternativeStream(context, alternativeKey, picked, picked.lastPathSegment.orEmpty())
        SongPlayer.invalidateResolvedStream(song.url)
        currentAlternative = getAlternativeStream(context, alternativeKey)
        Lang.toast(context, "Alternative stream set to local file", Toast.LENGTH_SHORT)
    }

    if (showSavedIn && currentSong != null) {
        com.music.spotui.ui.components.SavedInSheet(
            song = currentSong,
            context = context,
            onDismiss = { showSavedIn = false; onDismiss() },
            onLikedChanged = { isLiked.value = it },
        )
        return
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ZiroSurface,
        dragHandle = null
    ) {
        Column(
            modifier = (Desk.noNavigationBarsPadding(Modifier
                .fillMaxWidth()) as Modifier)
                .padding(bottom = 12.dp)
        ) {
            if (showAlternativeStream) {
                AlternativeStreamEditor(
                    currentAlternative = currentAlternative,
                    enabled = currentSong != null,
                    onBack = { showAlternativeStream = false },
                    onUseYouTube = { text ->
                        val song = currentSong ?: return@AlternativeStreamEditor
                        val videoId = SongPlayer.videoIdFromYouTubeLink(text)
                        if (videoId == null) {
                            Lang.toast(context, "Paste a YouTube video link or video ID", Toast.LENGTH_SHORT)
                        } else {
                            setYouTubeAlternativeStream(context, alternativeKey, videoId)
                            SongPlayer.invalidateResolvedStream(song.url)
                            currentAlternative = getAlternativeStream(context, alternativeKey)
                            Lang.toast(context, "Alternative stream set to YouTube", Toast.LENGTH_SHORT)
                        }
                    },
                    onPickLocal = {
                        localFileLauncher.launch(arrayOf("audio/*"))
                    },
                    onClear = {
                        val song = currentSong ?: return@AlternativeStreamEditor
                        clearAlternativeStream(context, alternativeKey)
                        SongPlayer.invalidateResolvedStream(song.url)
                        currentAlternative = null
                        Lang.toast(context, "Alternative stream cleared", Toast.LENGTH_SHORT)
                    },
                )
            } else if (!showSleep) {
                // â”€â”€ Now-playing header â”€â”€
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    GlideImage(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(LookUi.round(4f)),
                        model = cover,
                        contentScale = ContentScale.Crop,
                        contentDescription = ""
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text(singer, color = Color.Gray, fontSize = 13.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
                androidx.compose.material3.HorizontalDivider(color = ZiroSurfaceRaised)

                PlayerMenuRow(
                    icon = Icons.Default.Share,
                    label = "Share"
                ) {
                    // Share the real Spotify track link when we know the id.
                    val shareText = currentSong?.spotifyTrackId?.takeIf { it.isNotBlank() }
                        ?.let { "https://open.spotify.com/track/$it" }
                        ?: "Listening to $title by $singer"
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }
                    context.startActivity(Intent.createChooser(send, "Share"))
                    onDismiss()
                }
                PlayerMenuRow(
                    icon = if (downloaded) Icons.Default.CheckCircle else ImageVector.vectorResource(R.drawable.ic_download),
                    iconTint = if (downloaded) Color(AppPalette.toArgb()) else Color.White,
                    label = when {
                        downloaded -> "Downloaded ” remove"
                        downloadingNow -> "Downloading…"
                        else -> "Download"
                    },
                    enabled = currentSong != null && !downloadingNow,
                ) {
                    val song = currentSong ?: return@PlayerMenuRow
                    if (downloaded) {
                        com.music.spotui.data.preferences.removeDownload(context, song.id.toString())
                        downloaded = false
                    } else {
                        downloadingNow = true
                        SongPlayer.downloadSong(song, context) { ok ->
                            downloadingNow = false
                            downloaded = ok
                        }
                    }
                }
                PlayerMenuRow(
                    icon = Icons.Default.PlayArrow,
                    iconTint = if (currentAlternative != null) Color(AppPalette.toArgb()) else Color.White,
                    label = if (currentAlternative == null) "Alternative stream" else "Alternative stream set",
                    enabled = currentSong != null,
                    trailingArrow = true,
                ) {
                    showAlternativeStream = true
                }
                PlayerMenuRow(
                    icon = if (isLiked.value) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    iconTint = (if (isLiked.value) Color(AppPalette.toArgb()) else Color.White).copy(
                        alpha = if (com.music.spotui.data.api.SpotifySync.isLikePending(songId.toString())) 0.4f else 1f,
                    ),
                    label = if (isLiked.value) "Remove from Liked Songs" else "Add to Liked Songs",
                    enabled = !com.music.spotui.data.api.SpotifySync.isLikePending(songId.toString()),
                ) {
                    // The sheet stays open while Spotify confirms the change, then closes.
                    val target = LikeToggle.target(isLiked.value)
                    com.music.spotui.data.api.SpotifySync.setLiked(
                        context, songId, currentSong?.spotifyTrackId.orEmpty(), target) { ok ->
                        if (ok) onDismiss()
                    }
                }
                PlayerMenuRow(
                    icon = Icons.Default.Add,
                    label = "Add to playlist",
                    enabled = currentSong != null,
                    trailingArrow = true,
                ) {
                    showSavedIn = true
                }
                PlayerMenuRow(
                    icon = Icons.AutoMirrored.Filled.List,
                    label = "View queue"
                ) {
                    onDismiss()
                    QueueSheetState.visible = true
                }
                // Use the track's REAL album (currentSongAlbum is the playing
                // context ” a playlist name would resolve to garbage).
                val realAlbum = currentSong?.album?.ifBlank { null } ?: album
                PlayerMenuRow(
                    icon = Icons.Default.PlayArrow,
                    label = "Go to album",
                    enabled = realAlbum.isNotBlank()
                ) {
                    onDismiss()
                    navController.navigate(albumRoute(realAlbum, singer))
                }
                PlayerMenuRow(
                    icon = Icons.Default.Person,
                    label = "Go to artist",
                    enabled = singer.isNotBlank()
                ) {
                    onDismiss()
                    playerViewModel.goToArtist(currentSong?.spotifyTrackId.orEmpty(), singer) { route ->
                        navController.navigate(route)
                    }
                }
                PlayerMenuRow(
                    icon = Icons.Default.Notifications,
                    label = "Sleep timer",
                    trailingArrow = true
                ) { showSleep = true }
            } else {
                Text(
                    "Sleep timer",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(16.dp)
                )
                androidx.compose.material3.HorizontalDivider(color = ZiroSurfaceRaised)
                val options = listOf(
                    "Off" to 0L,
                    "5 minutes" to 5L,
                    "15 minutes" to 15L,
                    "30 minutes" to 30L,
                    "45 minutes" to 45L,
                    "1 hour" to 60L
                )
                options.forEach { (label, minutes) ->
                    PlayerMenuRow(icon = Icons.Default.Notifications, label = label) {
                        // The same timer as the queue's Timer button (with its fade-out).
                        if (minutes == 0L) com.music.spotui.stream.SleepTimer.off(context)
                        else com.music.spotui.stream.SleepTimer.start(context, minutes.toInt())
                        onDismiss()
                    }
                }
            }
        }
    }
}

@Composable
fun AlternativeStreamEditor(
    currentAlternative: com.music.spotui.data.preferences.AlternativeStream?,
    enabled: Boolean,
    onBack: () -> Unit,
    onUseYouTube: (String) -> Unit,
    onPickLocal: () -> Unit,
    onClear: () -> Unit,
) {
    ProviderBridge.current().openSourcePicker(currentAlternative)
}

@Composable
fun PlayerMenuRow(
    icon: ImageVector,
    label: String,
    iconTint: Color = Color.White,
    enabled: Boolean = true,
    trailingArrow: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Icon(
            imageVector = icon,
            tint = if (enabled) iconTint else Color.Gray,
            modifier = Modifier.size(22.dp),
            contentDescription = null
        )
        Spacer(modifier = Modifier.width(20.dp))
        Text(
            text = label,
            color = if (enabled) Color.White else Color.Gray,
            fontSize = 15.sp,
            modifier = Modifier.weight(1f)
        )
        if (trailingArrow) {
            Icon(
                imageVector = Icons.Default.KeyboardArrowRight,
                tint = Color.Gray,
                modifier = Modifier.size(20.dp),
                contentDescription = null
            )
        }
    }
}
/** Holds the current track's prepared Canvas while the navigation shell is visible. */
internal class CanvasPreload {
    var player by mutableStateOf<ExoPlayer?>(null)
    var url by mutableStateOf<String?>(null)
    var resolved by mutableStateOf(false)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun rememberCanvasPreload(
    trackId: String,
    viewModel: PlayerViewModel,
    active: Boolean = true,
): CanvasPreload {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    com.music.spotui.stream.PlaybackOfflineSignal.currentVersion()
    val canLookAhead = com.music.spotui.cache.BackgroundBudget.unmetered(context)
    val enabledTrack = if (lifecycleState.isAtLeast(Lifecycle.State.STARTED) && (active || canLookAhead)) {
        NowLayout.canvas(Desk.canvas(trackId))?.takeIf { it.isNotBlank() }
    } else {
        null
    }
    val canvas = remember(enabledTrack) { CanvasPreload() }
    // Resolve only the Canvas URL while browsing other screens; avoid allocating a hardware
    // video decoder and graphic buffers until Now Playing is actually open.
    LaunchedEffect(canvas) {
        val url = try {
            enabledTrack?.let { viewModel.canvasUrl(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PlayerScreen", "Canvas lookup failed", e)
            null
        }
        canvas.url = url?.takeIf { it.isNotBlank() }
        canvas.resolved = true
    }
    val resolvedUrl = canvas.url
    LaunchedEffect(canvas, resolvedUrl, active) {
        if (!active || resolvedUrl.isNullOrBlank()) {
            canvas.player = null
            return@LaunchedEffect
        }
        val player = ExoPlayer.Builder(context)
            .setMediaSourceFactory(CanvasVideoCache.factory(context))
            .also { ResourceMedia.buffers(it, true) }
            .build()
        try {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
                .build()
            player.setMediaItem(MediaItem.fromUri(resolvedUrl))
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.volume = 0f
            player.prepare()
            canvas.player = player
            awaitCancellation()
        } finally {
            if (canvas.player === player) canvas.player = null
            ResourceMedia.dispose(player)
        }
    }
    return canvas
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun CanvasVideo(exo: ExoPlayer, modifier: Modifier = Modifier) {
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val lowRam = com.music.spotui.cache.BackgroundBudget.lowEndDevice(ctx)
            val layout = if (lowRam) R.layout.canvas_video_surface else R.layout.canvas_video
            (LayoutInflater.from(ctx).inflate(layout, null) as PlayerView).apply {
                if (lowRam) setEnableComposeSurfaceSyncWorkaround(true)
                useController = false
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                setArtworkDisplayMode(PlayerView.ARTWORK_DISPLAY_MODE_OFF)
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                ResourceMedia.bind(this, exo)
                player = exo
                if (exo.playerError != null) exo.prepare()
                exo.play()
            }
        },
        update = {},
        onRelease = { view ->
            if (ResourceMedia.unbind(exo)) exo.pause()
            view.player = null
        },
    )
}
