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

import androidx.compose.foundation.gestures.animateScrollBy
import com.music.spotui.update.NoticePill
import com.music.spotui.podcast.npv.chapterGaps
import com.music.spotui.update.canCancel
import com.music.spotui.update.message
import com.music.spotui.update.playbackStatusAccent
import com.music.spotui.ui.components.PlaybackTransportGlyph
import com.music.spotui.vibes.Art
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextSecondary
import androidx.compose.animation.core.spring
import kotlin.math.abs
import com.music.spotui.vibes.ButtonStyle
import com.music.spotui.vibes.Skip
import com.music.spotui.vibes.VibeControl
import com.music.spotui.vibes.VibePlayButton
import com.music.spotui.vibes.Vibes
import com.music.spotui.vibes.artGlow
import com.music.spotui.vibes.artMotion
import com.music.spotui.vibes.likeBurst
import com.music.spotui.vibes.playEnter
import com.music.spotui.vibes.rememberArtMotion
import com.music.spotui.vibes.rememberLikeBurst
import com.music.spotui.vibes.vibePress
import com.music.spotui.vibes.vinylGrooves
import com.music.spotui.vibes.vinylSpin
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith

import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.LayoutInflater
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import com.music.spotui.ui.components.buttonNavigationPadding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.vectorResource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.music.spotui.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.LikeToggle
import com.music.spotui.data.preferences.isSongLiked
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
import com.music.spotui.stream.PlaybackStart
import com.music.spotui.stream.PlaybackVideo
import com.music.spotui.stream.PlayerContextLink
import com.music.spotui.stream.SeekStyle
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.collectLatest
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

/** Time full-screen lyrics stay open before the Canvas video under them is stopped. */
private const val CANVAS_PARK_DELAY_MS = 600L

/**
 * Whether the Canvas video view is mounted. It is not mounted when there is nothing to render,
 * while it is parked under full-screen lyrics, or while full-screen lyrics are open before it has
 * shown its first frame ([showCanvas] is null): the lyrics hide it, and a video mounted then would
 * decode for the whole lyrics session without the first-frame wait ever completing.
 */
internal fun canvasMountedFor(renderCanvas: Boolean, parked: Boolean, lyricsCover: Boolean, showCanvas: Boolean?): Boolean =
    renderCanvas && !parked && !(lyricsCover && showCanvas == null)

/** Longest time the kept Canvas frame waits for the restarted video before the cover is shown instead. */
private const val CANVAS_HELD_FRAME_MS = 4_000L

/** Wait before a failed copy of the Canvas frame is tried again. */
private const val CANVAS_CAPTURE_RETRY_MS = 250L

/** Longest edge of the kept Canvas frame, in pixels. */
private const val CANVAS_FRAME_MAX_EDGE = 1_280

/** Screens shorter than this (in dp) use the compact Now Playing layout with larger artwork. */
private const val COMPACT_PLAYER_HEIGHT_DP = 700

/**
 * Landscape screens shorter than this (in dp), such as car head units, put the artwork beside the
 * controls instead of above them.
 */
private const val SIDE_PLAYER_HEIGHT_DP = 600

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
    // Whether full-screen lyrics are open is part of the saved state, so the screen can be released
    // while the app is hidden and comes back with the lyrics open. The lyrics follow the playback
    // position and hold no other state of their own.
    val showLyricsState = androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showSavedIn by remember { mutableStateOf(false) }
    var spotifyPreparing by remember { mutableStateOf(SongPlayer.isPreparingSpotifyPlayback()) }
    var spotifyPlaybackStarted by remember { mutableStateOf(SpotifyWebPlayer.hasStartedRequestedRoutePlayback) }
    var playbackLoading by remember { mutableStateOf(SongPlayer.isBufferingOrLoading()) }
    var playbackRebuffering by remember { mutableStateOf(SongPlayer.isRebuffering()) }
    var spotifyShuffleAvailable by remember { mutableStateOf(SpotifyWebPlayer.canUseSpotifyShuffle) }
    var spotifyShuffleMode by remember { mutableStateOf(SpotifyWebPlayer.displayedSpotifyShuffleMode) }
    // The polling loop below stops while playback is paused, so a shuffle change made then (from
    // the menu, the notification or another device) is taken from the shuffle mode state.
    val shuffleWire = com.music.spotui.play.ShuffleModeState.wire.value
    LaunchedEffect(shuffleWire) { spotifyShuffleMode = SpotifyWebPlayer.displayedSpotifyShuffleMode }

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
    // search results, liked songs) — stored when the song was tapped. Falling back
    // to the global top-tracks feed used to crash / be empty (it's rate-limited).
    val queueSongs = playerViewModel.queue.value

    // ── Now-playing swipe pager ──
    // Index of the playing track in the queue (fallback to 0 so the pager is valid
    // even before the queue/current id line up).
    // The selected copy counts when the queue holds the playing song more than once.
    val selectedIndex = playerViewModel.currentSongIndex.value
    val queueIndex = remember(queueSongs, songId, selectedIndex) {
        selectedIndex.takeIf { it in queueSongs.indices && queueSongs[it].id == songId }
            ?: queueSongs.indexOfFirst { it.id == songId }
    }
    val currentIndex = queueIndex.coerceAtLeast(0)
    val currentTrack = queueSongs.getOrNull(queueIndex)
    // A podcast episode gets the official app's episode layout: captions, chapters, podcast
    // transport buttons and the comment and about cards. Its extras load on their own.
    val episodeId = com.music.spotui.podcast.npv.EpisodeNow.episodeId(currentTrack?.url)
    LaunchedEffect(episodeId) {
        if (episodeId != null) com.music.spotui.podcast.npv.EpisodeNow.show(context, episodeId)
    }
    val episodeExtras = com.music.spotui.podcast.npv.EpisodeNow.current?.takeIf { episodeId != null && it.episodeId == episodeId }
    // A chapter of a public-domain audiobook gets the spoken-word buttons and names its book.
    val audiobookRef = remember(currentTrack?.url) {
        com.music.spotui.audiobook.FreeAudiobooks.refFor(context, currentTrack?.url)
    }
    val spoken = episodeId != null || com.music.spotui.audiobook.FreeAudiobooks.isChapter(currentTrack?.url)
    // The catalog track of the playing song, for the lyrics strip and the music video; empty for
    // local files, episodes and other entries without one.
    val nowTrackId = currentTrack.resolvedSpotifyTrackId()
    val nowTrackMs = currentTrack?.durationMs?.toLong()?.takeIf { it > 0L } ?: 0L
    val nowAlbum = playerViewModel.currentSongAlbum.value
    // The lyrics strip is off until the listener switches it on (the Now Playing menu or
    // Settings > Appearance > Now Playing layout); read again whenever Now Playing comes back to
    // the front, and set at once by the menu row.
    val nowLifecycle = LocalLifecycleOwner.current.lifecycle
    val nowResumed = nowLifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)
    val nowStarted = nowLifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.STARTED)
    var showLyricLine by remember(nowResumed) { mutableStateOf(NowLayout.showsLyricLine()) }
    // The coloured line under the artist that names the source and audio quality; shown unless
    // the listener hides it from the menu or Settings > Appearance > Now Playing layout.
    var showSourceLine by remember(nowResumed) { mutableStateOf(NowLayout.showsSource()) }

    if (showMenu) {
        PlayerOptionsSheet(
            navController = navController,
            playerViewModel = playerViewModel,
            context = context,
            isLiked = isLiked,
            lyricLineShown = showLyricLine,
            onLyricLineChanged = { showLyricLine = it },
            sourceLineShown = showSourceLine,
            onSourceLineChanged = { showSourceLine = it },
            onDismiss = { showMenu = false }
        )
    }
    // The music video of the playing song while video mode is on (see MusicVideoMode), switched
    // from the Now Playing menu.
    val videoMode = com.music.spotui.video.MusicVideoMode.active?.takeIf { nowTrackId.isNotBlank() && it.trackId == nowTrackId }
    // The picture shows while the video's sound starts, plays and blends back to the song.
    val videoOn = showsVideoFor(videoMode, nowTrackId, SongPlayer.currentRequest)
    // The lyrics strip follows the song's timeline, which a video with another timeline does not share.
    val songTimeline = !videoOn || videoMode?.sameTimeline != false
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
    // Vibes: the cover breathes, floats, turns or glows while playing and animates song changes.
    val vibe = Vibes.current
    val artMotion = rememberArtMotion(songPlayingState)
    val reducedMotion = remember { Vibes.reducedMotion(context) }
    // The cover animation runs in its own scope so a queue refresh that restarts the effect
    // below cannot stop it half way.
    val artScope = rememberCoroutineScope()
    LaunchedEffect(currentIndex, queueSongs.size) {
        val dragging = artworkPagerState.isScrollInProgress && userSwipedPager
        // A slide that was interrupted leaves the pager between two pages, which also counts.
        val offPage = artworkPagerState.currentPage != currentIndex ||
            artworkPagerState.currentPageOffsetFraction != 0f
        if (currentIndex in 0 until queueSongs.size && offPage && !dragging) {
            userSwipedPager = false
            val step = currentIndex - artworkPagerState.currentPage
            val skip = if (reducedMotion) Skip.INSTANT else Vibes.current.skip
            if (skip == Skip.SLIDE && abs(step) == 1) {
                // The neighbouring cover slides in, as if the listener had swiped.
                artworkPagerState.animateScrollToPage(
                    currentIndex,
                    animationSpec = spring(dampingRatio = 0.86f, stiffness = 340f),
                )
            } else {
                artworkPagerState.scrollToPage(currentIndex)
                if (step != 0) artScope.launch { artMotion.playEnter(skip, if (step > 0) 1 else -1) }
            }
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

    val vmPreparing = playerViewModel.currentSongPreparingState.value
    val playerClock = remember { com.music.spotui.ui.components.PlaybackProgressClock() }
    val playingNow by androidx.compose.runtime.rememberUpdatedState(songPlayingState)
    fun syncPlayerSnapshot(now: Long = android.os.SystemClock.uptimeMillis()) {
        val pos = activePositionMs()
        val dur = activeDurationMs()
        val rate = runCatching { SongPlayer.getPlaybackSpeed() }.getOrDefault(1f)
        playerClock.sync(pos, dur, rate, playingNow, now)
        if (position.longValue != pos) position.longValue = pos
        if (duration.longValue != dur) duration.longValue = dur
        val nextSource = SongPlayer.currentSource
        if (playbackSource != nextSource) playbackSource = nextSource
        val nextQuality = SongPlayer.currentQuality
        if (playbackQuality != nextQuality) playbackQuality = nextQuality
        val nextPreparing = SongPlayer.isPreparingSpotifyPlayback()
        if (spotifyPreparing != nextPreparing) spotifyPreparing = nextPreparing
        val nextStarted = SpotifyWebPlayer.hasStartedRequestedRoutePlayback
        if (spotifyPlaybackStarted != nextStarted) spotifyPlaybackStarted = nextStarted
        val nextLoading = SongPlayer.isBufferingOrLoading()
        if (playbackLoading != nextLoading) playbackLoading = nextLoading
        val nextRebuffering = SongPlayer.isRebuffering()
        if (playbackRebuffering != nextRebuffering) playbackRebuffering = nextRebuffering
        val nextShuffleAvail = SpotifyWebPlayer.canUseSpotifyShuffle
        if (spotifyShuffleAvailable != nextShuffleAvail) spotifyShuffleAvailable = nextShuffleAvail
        val nextShuffleMode = SpotifyWebPlayer.displayedSpotifyShuffleMode
        if (spotifyShuffleMode != nextShuffleMode) spotifyShuffleMode = nextShuffleMode
    }
    LaunchedEffect(playerClock) {
        SongPlayer.positionMs.collect { syncPlayerSnapshot() }
    }
    // Playback ticker: refreshes progress, duration, and playback state immediately on track or
    // playback-state changes, extrapolates position locally every 300 ms while playing steadily,
    // and resyncs authoritative engine state every 3 s (or every 300 ms while preparing/buffering).
    LaunchedEffect(songId, songPlayingState, vmPreparing) {
        syncPlayerSnapshot()
        while (true) {
            val loadingNow = vmPreparing || playbackLoading || playbackRebuffering ||
                (spotifyPreparing && !spotifyPlaybackStarted)
            if (!songPlayingState && !loadingNow) break
            com.music.spotui.ui.components.visibleDelay(300L)
            val now = android.os.SystemClock.uptimeMillis()
            if (loadingNow || playerClock.needsDriftResync(now, 3_000L)) {
                syncPlayerSnapshot(now)
            } else {
                val extrapolated = playerClock.positionAt(now)
                if (position.longValue != extrapolated) position.longValue = extrapolated
            }
        }
    }

    LaunchedEffect(vmPreparing, songId) {
        if (!vmPreparing) {
            playbackLoading = SongPlayer.isBufferingOrLoading()
            playbackRebuffering = SongPlayer.isRebuffering()
        }
    }
    val rawPlaybackLoading = playbackLoading || vmPreparing || (spotifyPreparing && !spotifyPlaybackStarted)
    val showPlaybackLoading = com.music.spotui.ui.components.rememberDelayedPlaybackLoading(
        loading = rawPlaybackLoading,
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
    val canvasUrl = if (videoOn) null else NowLayout.canvas(canvas.url)
    val canvasVisible = PlaybackVideo.visible(canvasUrl, currentComposer)
    var showCanvas by remember(songId, canvasUrl) { mutableStateOf<Boolean?>(null) }
    val lowEndDevice = remember { com.music.spotui.cache.BackgroundBudget.lowEndDevice(context) }
    // A Canvas whose URL is known is about to render its first frame: keep the cover and backdrop
    // hidden briefly so the cover never flashes over the opening video frame.
    // The waits below count only while the screen is resumed, so time with the screen off or
    // another screen in front does not use them up; each resume starts a fresh wait.
    val screenResumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
        .isAtLeast(Lifecycle.State.RESUMED)
    // Set when a Canvas that has not rendered its first frame has been waited for as long as the
    // first-frame wait while the screen was not resumed (for example under a translucent screen).
    // The cover then stands in until the video renders, without ending the wait for it.
    var firstFrameOverdue by remember(songId, canvasUrl) { mutableStateOf(false) }
    val canvasExpected = canvasUrl != null && showCanvas == null && !firstFrameOverdue
    // On slow phones the animated backdrop is built after the opening transition has run.
    var backdropReady by remember { mutableStateOf(!lowEndDevice) }
    LaunchedEffect(Unit) {
        if (!backdropReady) {
            delay(LOW_END_BACKDROP_DELAY_MS)
            backdropReady = true
        }
    }
    val firstFrameMs = if (lowEndDevice) LOW_END_CANVAS_FIRST_FRAME_MS else STANDARD_CANVAS_FIRST_FRAME_MS
    // This wait is the only first-frame deadline for the Canvas. It is held while the screen is
    // not resumed and while full-screen lyrics cover Now Playing, because the video cannot be
    // seen then.
    val firstFrameHeld = !screenResumed || showLyricsState.value
    LaunchedEffect(songId, canvasUrl, canvasPlayer, firstFrameHeld) {
        if (canvasUrl == null) {
            if (canvas.resolved) showCanvas = false
            return@LaunchedEffect
        }
        if (showCanvas != null) return@LaunchedEffect
        if (canvasPlayer == null) return@LaunchedEffect
        // A video the player cannot open (an unsupported file, a refused address) renders no
        // frame, so the cover is shown as soon as the error is reported rather than after the
        // first-frame wait, during which Now Playing would show neither the video nor the cover.
        if (canvasPlayer.playerError != null) {
            showCanvas = false
            canvas.decline()
            return@LaunchedEffect
        }
        if (firstFrameHeld) {
            // Under full-screen lyrics the video is not mounted (see canvasMounted), so there is no
            // frame to wait for; the wait starts afresh when the lyrics close.
            if (showLyricsState.value) return@LaunchedEffect
            // The wait for the first frame is held. While no frame is on screen for as long as
            // that wait, the cover stands in; the video still replaces it once it renders.
            launch {
                canvasErrors(canvasPlayer).first()
                showCanvas = false
                canvas.decline()
            }
            snapshotFlow { PlaybackVideo.visible(NowLayout.canvas(canvas.url), null) }
                .collectLatest { shown ->
                    if (!shown) {
                        delay(firstFrameMs)
                        firstFrameOverdue = true
                    }
                }
            return@LaunchedEffect
        }
        // Wait for the Canvas surface to render frame 1. Once frame 1 appears, lock Canvas mode
        // so transient decoder buffering never flashes the cover. If it fails to render in time,
        // or the player reports an error first, release CanvasView and its player and fall back
        // cleanly to the cover.
        val appeared = withTimeoutOrNull(firstFrameMs) {
            merge(
                snapshotFlow {
                    PlaybackVideo.visible(NowLayout.canvas(canvas.url), null)
                }.filter { it },
                canvasErrors(canvasPlayer).map { false },
            ).first()
        } == true
        val shown = appeared ||
            (canvasPlayer.playerError == null && PlaybackVideo.visible(NowLayout.canvas(canvas.url), null))
        showCanvas = shown
        if (!shown) canvas.decline()
    }
    val renderCanvas = showCanvas != false && canvasUrl != null && canvasPlayer != null
    // Full-screen lyrics are opaque and cover the whole of Now Playing. While they are open, the
    // Canvas video is stopped and its view removed, which frees the video decoder, its output
    // buffers and the video layer. The frame on screen is kept as a picture at half size and shown
    // in the video's place when the lyrics close, until the video, which resumes from the same
    // position, renders again. Now Playing keeps its Canvas look throughout.
    val lyricsCover = showLyricsState.value
    val canvasHold = remember(canvasPlayer) { CanvasHold() }
    val parkCanvas = lyricsCover && renderCanvas && showCanvas == true
    val canvasParked = parkCanvas && canvasHold.parked
    // A Canvas that has not yet shown a frame is not mounted while full-screen lyrics cover Now
    // Playing, so no video decoder runs behind them; it is mounted when the lyrics close.
    val canvasMounted = canvasMountedFor(renderCanvas, canvasParked, lyricsCover, showCanvas)
    val heldFrame = canvasHold.frame
    // A Canvas that was showing has no frame on screen: after the lyrics close, after its surface
    // was replaced, or while it is prepared again after the app was hidden. The kept frame stands
    // in for it; without one the cover does, so Now Playing never shows the gradient alone. The
    // stand-in does not depend on the screen's lifecycle, because a paused screen can still be
    // visible. The recovery time below is only counted while the screen is resumed (canvasLost).
    val canvasMissing = renderCanvas && showCanvas == true && !canvasVisible && !lyricsCover &&
        !canvasParked
    val canvasLost = canvasMissing && screenResumed
    val coverStandIn = canvasMissing && heldFrame == null
    val canvasShowing = renderCanvas && (canvasVisible || (showCanvas == true && !coverStandIn))
    val captionTranscript = episodeExtras?.transcript?.takeIf {
        it.spoken.isNotEmpty() && com.music.spotui.podcast.PodcastExtras.showCaptions(context)
    }
    val showCover = !canvasShowing && !canvasExpected && captionTranscript == null
    LaunchedEffect(canvasHold, parkCanvas) {
        if (!parkCanvas) {
            canvasHold.parked = false
            return@LaunchedEffect
        }
        // A quick look at the lyrics keeps the video running.
        delay(CANVAS_PARK_DELAY_MS)
        // A frame still waiting for a restarted video to render stays; it is what was last seen.
        val videoShown = PlaybackVideo.visible(NowLayout.canvas(canvas.url), null)
        var frame = canvasHold.frame?.takeIf { !videoShown } ?: canvasHold.capture()
        if (frame == null) {
            // A copy can fail while the surface briefly has no buffer; it is tried once more.
            delay(CANVAS_CAPTURE_RETRY_MS)
            frame = canvasHold.capture()
        }
        // The video is parked even without a picture. The cover then stands in for it when the
        // lyrics close, until the video renders again (see canvasLost).
        canvasHold.frame = frame
        canvasPlayer.stop()
        canvasHold.parked = true
    }
    LaunchedEffect(canvasHold, canvasLost) {
        if (!canvasLost) {
            // The video renders again, so the kept frame is no longer needed. A frame kept for the
            // lyrics, or while the screen is not resumed, stays.
            if (canvasVisible && !lyricsCover) canvasHold.frame = null
            return@LaunchedEffect
        }
        // The kept frame or the cover stays until the video renders. If it does not render in time
        // (for example when the video cannot be loaded again), Now Playing falls back to the cover,
        // as it does when a Canvas fails to start.
        val rendered = withTimeoutOrNull(CANVAS_HELD_FRAME_MS) {
            snapshotFlow { PlaybackVideo.visible(NowLayout.canvas(canvas.url), null) }.first { it }
        } == true
        if (!rendered) {
            showCanvas = false
            canvasHold.frame = null
            canvas.decline()
        }
    }
    // Extreme battery mode keeps Now Playing pure black: no cover colour and no backdrop.
    val blackPlayer = remember { com.music.spotui.power.PowerMode.extreme(context) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(if (blackPlayer) AppBackground else dominentColor, AppBackground),
                    startY = 100f
                )
            ),
    ) {
        if (renderCanvas && heldFrame != null && !lyricsCover) {
            // The frame kept while full-screen lyrics were open, beneath the video until it renders.
            androidx.compose.foundation.Image(
                bitmap = heldFrame,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (canvasMounted && canvasPlayer != null) {
            key(canvasPlayer) {
                CanvasVideo(
                    canvasPlayer,
                    hold = canvasHold,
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
        } else if (showCover && backdropReady && !blackPlayer) {
            SpicyBackdropHook.render()
        }
        // The bottom row (device, share, queue) stays above the navigation buttons when the phone
        // uses three-button navigation. With gesture navigation the tappable inset is zero, so the
        // layout keeps reaching the bottom edge under the gesture handle.
        Box(
            modifier = Modifier.fillMaxSize().statusBarsPadding().buttonNavigationPadding(),
        ) {
        // Short screens (for example 480x800 phones) give the artwork the height that the fixed
        // controls block would otherwise leave empty: the controls take only the height they need
        // and the artwork keeps less padding. Taller screens keep the original layout.
        val playerConfiguration = androidx.compose.ui.platform.LocalConfiguration.current
        val compactPlayer = playerConfiguration.screenHeightDp < COMPACT_PLAYER_HEIGHT_DP
        val sidePlayer = playerConfiguration.screenWidthDp > playerConfiguration.screenHeightDp &&
            playerConfiguration.screenHeightDp < SIDE_PLAYER_HEIGHT_DP
        val artworkPadding = if (compactPlayer) 4.dp else 20.dp
        // A Now Playing card that opens near the bottom of the screen asks the list to scroll so
        // that what opened is visible (NowLayout.revealOnNextLayout).
        val nowListState = androidx.compose.foundation.lazy.rememberLazyListState()
        val nowListScope = rememberCoroutineScope()
        DisposableEffect(nowListState) {
            val reveal = java.util.function.IntConsumer { px ->
                nowListScope.launch {
                    nowListState.animateScrollBy(px.toFloat())
                }
            }
            com.music.spotui.stream.NowLayout.setRevealer(reveal)
            onDispose { com.music.spotui.stream.NowLayout.clearRevealer(reveal) }
        }
        androidx.compose.foundation.lazy.LazyColumn(
            state = nowListState,
            // Full-screen lyrics are drawn over this list and hide all of it, so it is not drawn
            // while they are open. It stays composed, which keeps its scroll position and the
            // inline lyrics card, and it is drawn again in the frame in which the lyrics close.
            modifier = Modifier.fillMaxSize().drawWithContent { if (!lyricsCover) drawContent() },
            horizontalAlignment = Alignment.CenterHorizontally,
            // The fling ends when the list looks still, so the next tap (for example on the
            // lyrics card's full-screen button) reaches the card instead of stopping the list.
            flingBehavior = com.music.spotui.ui.components.rememberSettledFlingBehavior(),
        ) {
        item {
        // The artwork and the controls are shared by the stacked layout and the side-by-side
        // layout of short landscape screens.
        val playerArtwork: @Composable (Modifier) -> Unit = { artworkModifier ->
            //Spacer(modifier = Modifier.padding(16.dp))
            // Swipe the artwork left/right to skip to the next/previous track. Using a
            // HorizontalPager makes the artwork follow the finger and snap, syncing the
            // change with the track (Spotify's now-playing gesture) instead of an abrupt
            // swipe-then-switch. When the queue is empty fall back to a static image.
            // When a Canvas is playing it fills the screen behind this column, so the
            // artwork is hidden (alpha 0) rather than removed — the pager stays in
            // the layout so the swipe-to-skip gesture keeps working over the video.
            // The artwork is the FLEXIBLE part of the screen (weight), capped at its
            // old 385dp size. On short/scaled displays the fixed-size version pushed
            // the slider and playback buttons off the bottom of the screen; now the
            // artwork shrinks instead and the controls always fit.
            Box(
                contentAlignment = Alignment.Center,
                modifier = artworkModifier
                    .let { if (vibe.art == Art.GLOW && showCover) it.artGlow(artMotion, dominentColor) else it },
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
                        modifier = Controls.artwork(Modifier
                            .sizeIn(maxWidth = 385.dp, maxHeight = 385.dp)
                            .aspectRatio(1f)) as Modifier,
                    ) { page ->
                        val pageCoverUri = queueSongs.getOrNull(page)?.coverUri?.ifBlank { songCoverUri } ?: songCoverUri
                        val current = page == currentIndex
                        val pictureHere = current && videoOn && !lyricsCover && nowStarted
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        com.music.spotui.ui.components.ResilientArtworkImage(
                            url = pageCoverUri,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(artworkPadding)
                                .let { if (current) it.artMotion(artMotion, vibe.art) else it }
                                .let { art ->
                                    // Vinyl draws every cover as a record; only the playing one turns.
                                    if (vibe.art == Art.VINYL) {
                                        (if (current) art.vinylSpin(artMotion) else art).clip(CircleShape).vinylGrooves()
                                    } else {
                                        art.clip(LookUi.round(10f))
                                    }
                                }
                                .alpha(if (showCover && !pictureHere) 1f else 0f),
                            highRes = true,
                            compact = false,
                            contentDescription = "",
                        )
                        // The music video takes the cover's place at its own shape, across the
                        // page; inside the page, a swipe over it still moves to another song.
                        if (pictureHere && videoMode != null) {
                            MusicVideoStage(videoMode, Modifier.padding(horizontal = 4.dp))
                        }
                        }
                    }
                }
                if (captionTranscript != null) {
                    com.music.spotui.podcast.npv.EpisodeCaptions(
                        captionTranscript,
                        songPlayingState,
                        Modifier.fillMaxSize(),
                    )
                }
            }
        }
        val playerControls: @Composable ColumnScope.() -> Unit = {
            episodeExtras?.chapters?.takeIf { it.isNotEmpty() }?.let { chapters ->
                com.music.spotui.podcast.npv.ChaptersPill(
                    chapters,
                    Modifier.align(Alignment.Start).padding(start = 25.dp, top = 6.dp),
                )
            }
            DjUi.art(currentComposer)
            if (episodeId == null && !spoken) {
                NowLyricStrip(
                    trackId = nowTrackId,
                    title = songTitle,
                    artist = songSinger,
                    album = nowAlbum,
                    durationMs = nowTrackMs,
                    playing = songPlayingState,
                    enabled = showLyricLine && songTimeline,
                    active = !lyricsCover,
                    position = { activePositionMs() },
                    onOpen = { showLyricsState.value = true },
                )
            }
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
                // the current engine — Spotify vs Lossless vs YouTube.
                val effectiveTrackId = currentTrack.resolvedSpotifyTrackId()
                PlayerInfo(
                    songTitle, songSinger, songId, context, isLiked,
                    source = if (showSourceLine) playbackSource else "",
                    quality = if (showSourceLine) playbackQuality else "",
                    playing = songPlayingState,
                    onArtistClick = {
                        // A chapter's author line opens the book page; a song's opens the artist.
                        val book = audiobookRef
                        if (book != null) {
                            navController.navigate(
                                com.music.spotui.ui.navigation.audiobookRoute(book.id, book.title, book.author, book.cover),
                            )
                        } else if (!com.music.spotui.audiobook.FreeAudiobooks.isChapter(currentTrack?.url) &&
                            !com.music.spotui.library.ServerLibrary.isServer(currentTrack?.url)
                        ) {
                            playerViewModel.goToArtist(effectiveTrackId, songSinger) { route ->
                                navController.navigate(route)
                            }
                        }
                    },
                    spotifyTrackId = effectiveTrackId,
                    onShowSavedIn = { showSavedIn = true },
                    savable = !com.music.spotui.audiobook.FreeAudiobooks.isChapter(currentTrack?.url) &&
                        !com.music.spotui.library.ServerLibrary.isServer(currentTrack?.url),
                    // While a Canvas video replaces the artwork, a small cover beside the title
                    // keeps the release visible, as in the official app.
                    coverUrl = songCoverUri,
                    showCoverThumb = canvasShowing,
                )

                PlayerPlaybackProgress(
                    position = position,
                    duration = duration,
                    songPlayingState = songPlayingState,
                    playbackLoading = showPlaybackLoading,
                    playbackRebuffering = playbackRebuffering && showPlaybackLoading,
                    playerViewModel = playerViewModel,
                    chapters = episodeExtras?.chapters.orEmpty(),
                    onSeekFraction = { fraction ->
                        val targetMs = playerClock.commitSeek(fraction)
                        position.longValue = targetMs
                        SongPlayer.seekTo(targetMs)
                    },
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
                    coverColor = dominentColor,
                    episode = spoken,
                    playbackStarting = rawPlaybackLoading,
                )
            }

            // Spotify-style bottom row: current audio device (Connect) on the left,
            // share + queue on the right.
            PlayerConnectRow(
                navController = navController,
                context = context,
                currentTrack = currentTrack,
            )
        }
        val playerTopBar: @Composable (Boolean) -> Unit = { compact ->
            PlayerTopBar(
                navController,
                onMenuClick = { showMenu = true },
                contextName = playerViewModel.currentSongAlbum.value,
                compact = compact,
                podcastShow = if (episodeId != null) episodeExtras?.show else null,
                podcast = episodeId != null,
                audiobook = audiobookRef,
            )
        }
        if (sidePlayer) {
            Row(
                modifier = Modifier
                    .fillParentMaxHeight()
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                playerArtwork(
                    Modifier
                        .weight(0.46f)
                        .fillMaxHeight()
                        .padding(start = 12.dp, top = 8.dp, bottom = 8.dp),
                )
                BoxWithConstraints(Modifier.weight(0.54f).fillMaxHeight()) {
                    val viewport = maxHeight
                    Column(
                        verticalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .heightIn(min = viewport),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        playerTopBar(true)
                        playerControls()
                    }
                }
            }
        } else {
            Column(
                verticalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillParentMaxHeight().fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                playerTopBar(compactPlayer)
                playerArtwork(Modifier.weight(1f).fillMaxWidth())
                playerControls()
            }
        }
        }
        item {
            if (episodeId != null) {
                episodeExtras?.let { com.music.spotui.podcast.npv.EpisodeCards(it, navController) }
            } else {
                InlineLyrics(
                    title = songTitle,
                    artist = songSinger,
                    album = playerViewModel.currentSongAlbum.value,
                    accentColor = dominentColor,
                    onExpand = { showLyricsState.value = true },
                )
                // Buttons and details that Orpheon extensions add for the playing song.
                val extensionTrack = remember(currentTrack?.url) {
                    currentTrack?.let { com.music.spotui.orpheon.OrpheonTracks.forSong(context, it) }
                }
                com.music.spotui.ui.extensions.OrpheonPlayerButtons(
                    extensionTrack,
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
                Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                    com.music.spotui.ui.extensions.OrpheonTrackInfoBlocks(extensionTrack, navController)
                }
            }
        }
        }

        val showLyrics: Boolean = showLyricsState.value
        if (showLyrics) {
            LyricsScreen(
                title = songTitle,
                artist = songSinger,
                album = playerViewModel.currentSongAlbum.value,
                accentColor = dominentColor,
                onClose = { showLyricsState.value = false }
            )
        }
        // Back closes the full screen lyrics and returns to Now Playing, as their close button does.
        // Sheets opened over the lyrics register their own handlers later and close first.
        androidx.activity.compose.BackHandler(enabled = showLyrics) { showLyricsState.value = false }
        // Close overlay sheets owned by Now Playing when leaving this screen.
        com.music.spotui.meaning.SongMeanings.request?.let { meaningRequest ->
            com.music.spotui.meaning.MeaningSheet(meaningRequest) { com.music.spotui.meaning.SongMeanings.close() }
        }
        if (com.music.spotui.nerd.NerdStatsState.visible) {
            com.music.spotui.nerd.NerdStatsPanel { com.music.spotui.nerd.NerdStatsState.visible = false }
        }
        DisposableEffect(Unit) {
            onDispose {
                QueueSheetState.visible = false
                com.music.spotui.meaning.SongMeanings.close()
                com.music.spotui.nerd.NerdStatsState.visible = false
            }
        }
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
    chapters: List<com.music.spotui.podcast.npv.Chapter> = emptyList(),
    onSeekFraction: (Float) -> Unit,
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
    // A live radio stream has no length to seek in: the bar stays full and reads "Live".
    val liveStream = com.music.spotui.radio.RadioDirectory.isRadio(SongPlayer.currentRequest)
    val liveFraction = if (liveStream) 1f else if (durationMillis > 0) {
        (elapsedMillis.toFloat() / durationMillis).coerceIn(0f, 1f)
    } else 0f
    CustomSlider(
        value = if (isDragging) dragValue else liveFraction,
        onValueChange = { newValue ->
            isDragging = true
            dragValue = newValue
        },
        onValueChangeFinished = {
            onSeekFraction(dragValue)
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
        enabled = connectionWait == SongPlayer.ConnectionWait.NONE && !liveStream,
        trackModifier = Modifier.chapterGaps(chapters, durationMillis),
        modifier = Modifier
            .fillMaxWidth()
            .padding(28.dp, 14.dp, 28.dp, 0.dp),
        colors = SliderDefaults.colors(
            thumbColor = Color.White,
            activeTrackColor = Color.White,
            inactiveTrackColor = Color.Gray
        )
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(25.dp, 0.dp),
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
                // An episode with chapters names the chapter being played between the times, as
                // long as no notice or playback status needs the space.
                val chapterTitle = com.music.spotui.podcast.npv.chapterAt(chapters, com.music.spotui.podcast.InsertedAds.toCatalogMs(elapsedMillis))?.title
                if (message == null && chapterTitle != null && com.music.spotui.update.LocalNoticePill.current.spec == null) {
                    Text(
                        chapterTitle,
                        color = Color(0xFFB3B3B3),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                } else if (message == null) {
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
                        com.music.spotui.vibes.PulsingStatusDot(statusTint, pulsing = playbackLoading || connectionWait.canCancel)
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
            text = if (liveStream) Lang.t("Live") else durationLabel,
            color = if (liveStream) AppPalette else Color.Gray,
            fontSize = 11.sp,
            fontWeight = if (liveStream) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
fun PlayerTopBar(
    navController: NavController,
    onMenuClick: () -> Unit,
    contextName: String = "",
    compact: Boolean = false,
    podcastShow: com.music.spotui.podcast.ShowInfo? = null,
    podcast: Boolean = false,
    audiobook: com.music.spotui.audiobook.BookRef? = null,
) {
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
                navController.navigateUp()
            },
            painter = painterResource(id = R.drawable.ic_down),
            tint = Color.White,
            contentDescription = "")

        // Spotify shows the source context here (album/playlist), not a generic label.
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = Lang.t(when {
                    podcast -> "PLAYING FROM PODCAST"
                    audiobook != null -> "PLAYING FROM AUDIOBOOK"
                    else -> "PLAYING FROM"
                }),
                color = Color(0xFFB3B3B3),
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium,
            )
            val (titleText, titleModifier) = when {
                audiobook != null -> audiobook.title.ifBlank { Lang.t("Audiobook") } to Modifier
                    .widthIn(max = 200.dp)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        navController.navigate(
                            com.music.spotui.ui.navigation.audiobookRoute(audiobook.id, audiobook.title, audiobook.author, audiobook.cover),
                        )
                    }
                podcast -> (podcastShow?.name?.ifBlank { null } ?: contextName.ifBlank { Lang.t("Podcast") }) to Modifier
                    .widthIn(max = 200.dp)
                    .clickable(enabled = podcastShow != null, interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        podcastShow?.let { navController.navigate(com.music.spotui.ui.navigation.showRoute(it.id, it.name)) }
                    }
                else -> PlayerContextLink.title(contextName).ifBlank { "Now Playing" } to (PlayerContextLink.clickable(
                    Modifier.widthIn(max = 200.dp),
                    navController,
                    onMenuClick,
                ) as Modifier)
            }
            Text(
                text = titleText,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = titleModifier,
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

/** The decoded format as the quality badge reads it; [sample] is null while it is unknown. */
private data class FormatFacts(val sample: String?, val bits: Int, val rate: Int, val kbps: Int)

private fun formatFacts(): FormatFacts =
    com.music.spotui.stream.PlaybackSourceLabel.facts()?.let { FormatFacts(it.sample, it.bits, it.rate, it.kbps) }
        ?: FormatFacts(null, 0, 0, 0)

/** How often, and how many times, the badge reads the player's format after the source changes. */
private const val FORMAT_READ_MS = 1_000L
private const val FORMAT_READS = 10

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PlayerInfo(
    songTitle: String,
    songSinger: String,
    songId: Int,
    context: Context,
    isLiked: MutableState<Boolean>,
    source: String = "",
    /** The quality text the source gave; used for the badge only until the player's format is known. */
    quality: String = "",
    onArtistClick: (() -> Unit)? = null,
    spotifyTrackId: String = "",
    onShowSavedIn: (() -> Unit)? = null,
    savable: Boolean = true,
    playing: Boolean = false,
    coverUrl: String = "",
    showCoverThumb: Boolean = false,
) {


    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(25.dp, 10.dp)
    ) {

        // The text block's measured height. The small cover takes exactly this height, so its top
        // lines up with the title and its bottom with the last line, as in the official layout.
        var textBlockPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }
        val thumbSize = if (textBlockPx > 0) {
            with(androidx.compose.ui.platform.LocalDensity.current) { textBlockPx.toDp() }.coerceIn(44.dp, 64.dp)
        } else {
            48.dp
        }
        Row(
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            // The small cover shown while a Canvas plays, at the start of the title row.
            // It is decoded at its shown size and is not composed while the artwork is on screen.
            androidx.compose.animation.AnimatedVisibility(
                visible = showCoverThumb && coverUrl.isNotBlank(),
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)) +
                    androidx.compose.animation.expandHorizontally(androidx.compose.animation.core.tween(220)),
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)) +
                    androidx.compose.animation.shrinkHorizontally(androidx.compose.animation.core.tween(200)),
            ) {
                com.music.spotui.ui.components.ResilientArtworkImage(
                    url = coverUrl,
                    modifier = Modifier
                        .padding(end = 14.dp)
                        .size(thumbSize)
                        .clip(RoundedCornerShape(4.dp)),
                    highRes = false,
                    compact = true,
                    contentDescription = "",
                )
            }
            Column(
                Modifier.onSizeChanged { textBlockPx = it.height },
            ) {
                Text(
                    modifier = Modifier.basicMarquee(iterations = if (playing) Int.MAX_VALUE else 0),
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
                    // One glyph and one word for the quality, then the source in its colour
                    // (QualityBadge). Codec, bit depth and the lossless check's details are in
                    // Stats for nerds.
                    val label = NbStream.label(source) ?: source
                    val verdict = com.music.spotui.lossless.LosslessCheck.current.value
                    // The player's format is read again for a few seconds after the source
                    // changes, because it becomes known only once the first audio is decoded.
                    var format by remember(source, quality) { mutableStateOf(formatFacts()) }
                    LaunchedEffect(source, quality) {
                        repeat(FORMAT_READS) {
                            com.music.spotui.ui.components.visibleDelay(FORMAT_READ_MS)
                            val next = formatFacts()
                            if (next != format) format = next
                        }
                    }
                    val tier = com.music.spotui.quality.QualityBadges.tier(
                        format.sample, format.bits, format.rate, format.kbps, quality, verdict,
                    )
                    val chosen by com.music.spotui.quality.SourceColors.chosen.collectAsState()
                    val sources by com.music.spotui.quality.SourceColors.sources.collectAsState()
                    com.music.spotui.quality.QualityBadge(
                        tier = tier,
                        mark = com.music.spotui.quality.QualityBadges.mark(tier, verdict),
                        source = if (label == "YouTube") "Streamed" else label,
                        color = Color(com.music.spotui.quality.SourceColors.forSource(label, chosen, sources)),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }

        val likeBurst = rememberLikeBurst(isLiked.value, songId)
        // A public-domain audiobook chapter is not a catalog track, so it has nothing to save.
        if (savable) Icon(
            modifier = Modifier
                .size(26.dp)
                .likeBurst(likeBurst, Color(AppPalette.toArgb()), ZiroRed)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    if (isLiked.value && onShowSavedIn != null) {
                        // Already saved — second tap opens the Spotify-style
                        // "Saved in" sheet (Liked Songs + playlists) instead of
                        // silently unliking.
                        onShowSavedIn()
                        return@clickable
                    }
                    // The heart changes only after Spotify confirms the change; the
                    // notice is shown then. While the change is pending the heart is dimmed.
                    val target = LikeToggle.target(isLiked.value)
                    com.music.spotui.data.api.SpotifySync.setLiked(context, songId, spotifyTrackId, target) { ok ->
                        // The confirmation appears in the shared notice pill, so the title stays in place.
                        if (ok) com.music.spotui.update.AppNotice.success(LikeToggle.message(target))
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
    trackModifier: Modifier = Modifier,
) {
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
                SeekStyle.THUMB.invoke(sliderState, currentComposer, 0)
            },
            track = {
                Box(trackModifier) { SeekStyle.TRACK.invoke(it, currentComposer, 0) }
            },
        )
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
    coverColor: Color = Color.Gray,
    episode: Boolean = false,
    playbackStarting: Boolean = false,
) {
    val vibe = Vibes.current
    val shuffleSource = remember { MutableInteractionSource() }
    val repeatSource = remember { MutableInteractionSource() }
    val playSource = remember { MutableInteractionSource() }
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
        // An episode has the podcast buttons in place of shuffle, previous, next and repeat:
        // speed, back and forward by the chosen length, and the sleep timer.
        if (episode) com.music.spotui.podcast.npv.EpisodeSpeedButton() else Box {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .vibePress(shuffleSource, strength = 0.8f)
                    .clickable(
                        interactionSource = shuffleSource,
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
                    // While shuffle is on, the songs after the current one can be put in a new
                    // random order.
                    if (spotifyShuffleMode.isEnabled()) {
                        DropdownMenuItem(
                            text = { Text(com.music.spotui.stream.Lang.t("Shuffle again"), color = Color.White, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_player_shuffle),
                                    tint = Color(AppPalette.toArgb()),
                                    modifier = Modifier.size(20.dp),
                                    contentDescription = "",
                                )
                            },
                            onClick = {
                                showSpotifyShuffleMenu = false
                                if (com.music.spotui.play.LocalShuffle.reshuffle()) {
                                    com.music.spotui.stream.Lang.toast(context, "Shuffled again", 0).show()
                                }
                            },
                        )
                    }
                }
            }
        }
        if (episode) com.music.spotui.podcast.npv.EpisodeSkipButton(forward = false) else VibeControl(
            painter = painterResource(id = R.drawable.ic_player_back),
            contentDescription = "Previous",
            iconSize = 35.dp,
            tint = Color.White,
            direction = -1,
            cover = coverColor,
            onClick = {
                // The queue itself is already in shuffled order when shuffle
                // is on (reordered once at toggle) — never re-shuffle per tap.
                playerViewModel.playPreviousSong(queueSongs, context)
                isLiked.value =
                    isSongLiked(context, playerViewModel.currentSongId.value.toString())
            },
        )
        val togglePlayback = {
            if (showSpinner || (songPlayingState && connectionWait == SongPlayer.ConnectionWait.NONE)) {
                SongPlayer.pause()
            } else {
                SongPlayer.play()
            }
        }
        if (vibe.button == ButtonStyle.CLASSIC) {
            androidx.compose.foundation.layout.Box(
                modifier = (LookUi.bgd(
                    Modifier
                        .vibePress(playSource)
                        // requiredSize forces an exact 64×64 square even if the parent Column
                        // constrains height — .size() alone let it get squished into an ellipse.
                        .requiredSize(64.dp)
                        .clip(CircleShape),
                    Color.White.value.toLong(),
                    null,
                    2,
                    null,
                ) as Modifier)
                    .semantics { contentDescription = transportLabel }
                    .clickable(
                        interactionSource = playSource,
                        indication = androidx.compose.foundation.LocalIndication.current,
                        role = Role.Button,
                    ) { togglePlayback() },
                contentAlignment = Alignment.Center,
            ) {
                PlaybackTransportGlyph(
                    loading = showSpinner,
                    playing = songPlayingState && connectionWait == SongPlayer.ConnectionWait.NONE,
                    tint = Color.Black,
                    size = 28.dp,
                    stroke = 3.dp,
                    starting = playbackStarting && connectionWait == SongPlayer.ConnectionWait.NONE,
                    waiting = cancelWait,
                )
            }
        } else {
            // A Vibes button face: liquid glass, neon, album colour, gradient and more.
            VibePlayButton(
                style = vibe.button,
                playing = songPlayingState && connectionWait == SongPlayer.ConnectionWait.NONE,
                loading = showSpinner,
                label = transportLabel,
                cover = coverColor,
                onClick = { togglePlayback() },
                modifier = Modifier.requiredSize(64.dp),
                starting = playbackStarting && connectionWait == SongPlayer.ConnectionWait.NONE,
                waiting = cancelWait,
            )
        }

        if (episode) com.music.spotui.podcast.npv.EpisodeSkipButton(forward = true) else VibeControl(
            painter = painterResource(id = R.drawable.ic_player_skip),
            contentDescription = "Next",
            iconSize = 35.dp,
            tint = Color.White,
            direction = 1,
            cover = coverColor,
            onClick = {
                playerViewModel.playNextSongs(queueSongs, context)
                isLiked.value =
                    isSongLiked(context, playerViewModel.currentSongId.value.toString())
            },
        )
        if (episode) com.music.spotui.podcast.npv.EpisodeSleepButton() else Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .vibePress(repeatSource, strength = 0.8f)
                .clickable(
                    interactionSource = repeatSource,
                    indication = null
                ) {
                    playerViewModel.cycleTrackRepeat()
                }
                .padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            Icon(
                modifier = Modifier.size(22.dp),
                tint = if (repeat != TrackRepeat.OFF) activeTint else Color.White,
                painter = painterResource(id = repeatIcon(repeat)),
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
            // Song meaning from Genius (the light bulb); hidden in Settings > Now Playing layout.
            if (currentTrack != null && !com.music.spotui.stream.NowLayout.hideMeaning() && !currentTrack.url.startsWith("episode:") &&
                !com.music.spotui.audiobook.FreeAudiobooks.isChapter(currentTrack.url)) {
                Icon(
                    imageVector = com.music.spotui.meaning.MeaningIcon,
                    tint = Color.White,
                    modifier = Modifier
                        .size(22.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            com.music.spotui.meaning.SongMeanings.open(
                                currentTrack.title,
                                currentTrack.singer,
                                currentTrack.spotifyTrackId.orEmpty(),
                                currentTrack.album.orEmpty(),
                                currentTrack.durationMs.toLong(),
                            )
                        },
                    contentDescription = "Song meaning",
                )
                Spacer(modifier = Modifier.width(22.dp))
            }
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
    lyricLineShown: Boolean = false,
    onLyricLineChanged: (Boolean) -> Unit = {},
    sourceLineShown: Boolean = true,
    onSourceLineChanged: (Boolean) -> Unit = {},
    onDismiss: () -> Unit
) {
    var showSavedIn by remember { mutableStateOf(false) }

    val title = playerViewModel.currentSongTitle.value
    val singer = playerViewModel.currentSongSinger.value
    val cover = playerViewModel.currentSongCoverUri.value
    val album = playerViewModel.currentSongAlbum.value
    val songId = playerViewModel.currentSongId.value
    // The full track model (spotify id, real album, stream url) — the state above
    // only carries display strings, and `album` is the *context* name (playlist…).
    val currentSong = playerViewModel.queue.value.firstOrNull { it.id == songId }
    var downloaded by remember(songId) { mutableStateOf(com.music.spotui.data.preferences.isDownloaded(context, currentSong)) }
    var downloadingNow by remember(songId) { mutableStateOf(currentSong != null && SongPlayer.isDownloading(currentSong.url)) }
    // Poll the engine only while a download is actively running for this track.
    LaunchedEffect(currentSong?.url, downloadingNow) {
        if (!downloadingNow || currentSong == null) {
            downloaded = com.music.spotui.data.preferences.isDownloaded(context, currentSong)
            return@LaunchedEffect
        }
        while (SongPlayer.isDownloading(currentSong.url)) {
            com.music.spotui.ui.components.visibleDelay(500)
        }
        downloaded = com.music.spotui.data.preferences.isDownloaded(context, currentSong)
        downloadingNow = false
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

    com.music.spotui.ui.components.OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            com.music.spotui.ui.components.MenuSheetHeader(cover = cover, title = title, subtitle = singer)
        },
    ) {
        run {
            // A public-domain audiobook chapter is not a catalog track: the rows for saving,
            // downloading, other sources and catalog pages are left out, and the book page is offered.
            val chapter = com.music.spotui.audiobook.FreeAudiobooks.isChapter(currentSong?.url)
            val book = if (chapter) com.music.spotui.audiobook.FreeAudiobooks.refFor(context, currentSong?.url) else null
            if (book != null) PlayerMenuRow(
                icon = ImageVector.vectorResource(R.drawable.ic_library_big),
                label = "Go to book",
            ) {
                onDismiss()
                navController.navigate(com.music.spotui.ui.navigation.audiobookRoute(book.id, book.title, book.author, book.cover))
            }
            PlayerMenuRow(
                icon = com.music.spotui.ui.components.MenuGlyphs.Share,
                label = "Share"
            ) {
                // Share the real Spotify track link when we know the id.
                val shareText = currentSong?.spotifyTrackId?.takeIf { it.isNotBlank() }
                    ?.let { "https://open.spotify.com/track/$it" }
                    ?: book?.takeIf { !it.id.startsWith(com.music.spotui.audiobook.BookRef.LV) }
                        ?.let { "https://open.spotify.com/show/${it.id}" }
                    ?: "Listening to $title by $singer"
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, shareText)
                }
                context.startActivity(Intent.createChooser(send, "Share"))
                onDismiss()
            }
            if (!chapter) PlayerMenuRow(
                icon = if (downloaded) com.music.spotui.ui.components.MenuGlyphs.Downloaded else com.music.spotui.ui.components.MenuGlyphs.Download,
                iconTint = if (downloaded) ZiroRed else null,
                label = when {
                    downloaded -> "Downloaded — remove"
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
            // Song and Video: plays the song's music video from YouTube in place of the song.
            val sheetTrackId = currentSong.resolvedSpotifyTrackId()
            val sheetVideo = com.music.spotui.video.MusicVideoMode.active?.takeIf { sheetTrackId.isNotBlank() && it.trackId == sheetTrackId }
            val videoCandidate = !chapter && sheetTrackId.isNotBlank() && com.music.spotui.podcast.npv.EpisodeNow.episodeId(currentSong?.url) == null
            // The video is looked up as the menu opens, so the switch can start at once.
            LaunchedEffect(sheetTrackId, videoCandidate) {
                if (videoCandidate && sheetVideo == null && title.isNotBlank()) {
                    com.music.spotui.video.MusicVideoMode.prefetch(
                        context,
                        com.music.spotui.youtube.YouTubeTrackMatch.Target(sheetTrackId, title, singer, currentSong?.durationMs?.toLong() ?: 0L),
                    )
                }
            }
            val videoAvailability = com.music.spotui.video.MusicVideoMode.availability(sheetTrackId)
            if (videoCandidate) PlayerMenuRow(
                icon = ImageVector.vectorResource(R.drawable.ic_music_video),
                label = when (sheetVideo?.phase) {
                    com.music.spotui.video.MusicVideoMode.Phase.ON -> "Switch to song"
                    com.music.spotui.video.MusicVideoMode.Phase.FINDING -> "Getting the video ready…"
                    com.music.spotui.video.MusicVideoMode.Phase.STARTING -> "Starting the video…"
                    com.music.spotui.video.MusicVideoMode.Phase.LEAVING -> "Going back to the song…"
                    null -> if (videoAvailability == com.music.spotui.video.MusicVideoMode.Availability.NONE) "No music video found" else "Switch to video"
                },
                enabled = when (sheetVideo?.phase) {
                    com.music.spotui.video.MusicVideoMode.Phase.ON -> true
                    null -> videoAvailability != com.music.spotui.video.MusicVideoMode.Availability.NONE
                    else -> false
                },
            ) {
                onDismiss()
                val query = SongPlayer.currentRequest
                if (sheetVideo != null) {
                    com.music.spotui.video.MusicVideoMode.switchOff(context, sheetVideo.query)
                } else {
                    val target = com.music.spotui.youtube.YouTubeTrackMatch.Target(
                        sheetTrackId, title, singer, currentSong?.durationMs?.toLong() ?: 0L,
                    )
                    // The lookup outlives the sheet, which closes at once.
                    com.music.spotui.video.MusicVideoMode.launchSwitchOn(context, query, target)
                }
            }
            // Best part: looked up when the menu opens, unless it is already known for the song.
            // Left out while a video of another length plays, since its moments differ from the song's.
            val catalogSong = !chapter && sheetTrackId.isNotBlank() &&
                com.music.spotui.podcast.npv.EpisodeNow.episodeId(currentSong?.url) == null
            if (catalogSong && (sheetVideo == null || sheetVideo.sameTimeline)) {
                val bestPart by produceState(com.music.spotui.bestpart.BestPartFinder.known(sheetTrackId), sheetTrackId) {
                    if (value != null) return@produceState
                    if (title.isBlank()) {
                        value = Result.success(null)
                        return@produceState
                    }
                    val track = com.music.spotui.bestpart.BestPartFinder.Track(
                        sheetTrackId, title, singer, currentSong?.album.orEmpty(), currentSong?.durationMs?.toLong() ?: 0L,
                    )
                    value = Result.success(com.music.spotui.bestpart.BestPartFinder.startFor(context, track))
                }
                val start = bestPart?.getOrNull()
                PlayerMenuRow(
                    icon = BestPartIcon,
                    label = when {
                        start != null -> "Skip to the best part"
                        bestPart == null -> "Finding the best part…"
                        else -> "No best part found"
                    },
                    enabled = start != null,
                ) {
                    val best = start ?: return@PlayerMenuRow
                    onDismiss()
                    SongPlayer.seekTo(best.startMs)
                }
            }
            if (!chapter) PlayerMenuRow(
                icon = LyricLineIcon,
                label = if (lyricLineShown) "Hide lyrics under the cover" else "Show lyrics under the cover",
            ) {
                val on = !lyricLineShown
                com.music.spotui.stream.NowLayout.setLyricLine(context, on)
                onLyricLineChanged(on)
                onDismiss()
            }
            PlayerMenuRow(
                icon = SourceLineIcon,
                label = if (sourceLineShown) "Hide source and quality" else "Show source and quality",
            ) {
                val on = !sourceLineShown
                com.music.spotui.stream.NowLayout.setSource(context, on)
                onSourceLineChanged(on)
                onDismiss()
            }
            if (!chapter) PlayerMenuRow(
                icon = if (isLiked.value) com.music.spotui.ui.components.MenuGlyphs.Checked else com.music.spotui.ui.components.MenuGlyphs.PlusCircle,
                iconTint = if (isLiked.value) ZiroRed else null,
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
            if (!chapter) PlayerMenuRow(
                icon = com.music.spotui.ui.components.MenuGlyphs.PlusCircle,
                label = "Add to playlist",
                enabled = currentSong != null,
                trailingArrow = true,
            ) {
                showSavedIn = true
            }
            // Podcast episodes: the podcast settings (speed, headset buttons, captions, comments, ads and
            // sponsor segments) open from here, where they matter, instead of from Settings > Playback.
            if (com.music.spotui.podcast.npv.EpisodeNow.episodeId(currentSong?.url) != null) PlayerMenuRow(
                icon = Icons.Default.Settings,
                label = Lang.t("Podcast settings"),
                trailingArrow = true,
            ) {
                onDismiss()
                if (!com.music.spotui.stream.SettingsHome.openPodcastSettings()) {
                    com.music.spotui.update.AppNotice.error(Lang.t("Couldn't open podcast settings"))
                }
            }
            PlayerMenuRow(
                icon = com.music.spotui.ui.components.MenuGlyphs.Info,
                label = "Stats for nerds",
            ) {
                onDismiss()
                com.music.spotui.nerd.NerdStatsState.visible = true
            }
            if (!chapter) PlayerMenuRow(
                icon = com.music.spotui.ui.components.MenuGlyphs.Code,
                label = "Spotify Code",
                enabled = !currentSong?.spotifyTrackId.isNullOrBlank(),
            ) {
                onDismiss()
                com.music.spotui.codes.SpotifyCodeState.show(
                    "spotify:track:" + currentSong?.spotifyTrackId.orEmpty(),
                    title,
                    singer,
                    currentSong?.coverUri?.ifBlank { null } ?: cover,
                )
            }
            // Song radio: Spotify's station playlist seeded by the song, opened as a playlist page.
            if (catalogSong) PlayerMenuRow(
                icon = com.music.spotui.ui.components.MenuGlyphs.Radio,
                label = "Go to song radio",
            ) {
                onDismiss()
                playerViewModel.goToSongRadio(
                    sheetTrackId,
                    title,
                    navigate = { route -> navController.navigate(route) },
                    onFailed = { com.music.spotui.update.AppNotice.error("Song radio isn't available for this song") },
                )
            }
            // Use the track's REAL album (currentSongAlbum is the playing
            // context — a playlist name would resolve to garbage).
            val realAlbum = currentSong?.album?.ifBlank { null } ?: album
            if (!chapter) PlayerMenuRow(
                icon = com.music.spotui.ui.components.MenuGlyphs.Album,
                label = "Go to album",
                enabled = realAlbum.isNotBlank()
            ) {
                onDismiss()
                navController.navigate(albumRoute(realAlbum, singer))
            }
        }
    }
}

/** One row of the Now Playing menu, in the shared option-row layout ([com.music.spotui.ui.components.MenuOptionRow]). */
@Composable
fun PlayerMenuRow(
    icon: ImageVector,
    label: String,
    iconTint: Color? = null,
    enabled: Boolean = true,
    trailingArrow: Boolean = false,
    onClick: () -> Unit
) {
    com.music.spotui.ui.components.MenuOptionRow(
        icon = icon,
        label = label,
        tint = iconTint,
        enabled = enabled,
        trailing = if (trailingArrow) {
            {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    tint = ZiroTextSecondary,
                    modifier = Modifier.size(20.dp),
                    contentDescription = null
                )
            }
        } else {
            null
        },
        onClick = onClick,
    )
}

private fun SongsModel?.resolvedSpotifyTrackId(): String =
    this?.spotifyTrackId?.takeIf { it.isNotBlank() }
        ?: this?.url?.takeIf { it.startsWith("spotify:track:") }
            ?.removePrefix("spotify:track:")?.substringBefore('|')?.substringBefore('?')
            .orEmpty()
/** Holds the current track's prepared Canvas while the navigation shell is visible. */
internal class CanvasPreload {
    var player by mutableStateOf<ExoPlayer?>(null)
    var url by mutableStateOf<String?>(null)
    var resolved by mutableStateOf(false)

    /** True while the last lookup failed (as opposed to finding no Canvas); it is tried again. */
    var failed = false

    /**
     * The Canvas URL for which Now Playing fell back to the cover for good because no frame
     * rendered in time. Its player is released and not prepared again until the track changes or
     * Now Playing is opened again.
     */
    var declined by mutableStateOf<String?>(null)

    /** Records that Now Playing gave up on the current Canvas, which releases its player. */
    fun decline() {
        if (url != null) declined = url
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun rememberCanvasPreload(
    trackId: String,
    viewModel: PlayerViewModel,
    active: Boolean = true,
    playing: Boolean = false,
): CanvasPreload {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    com.music.spotui.stream.PlaybackOfflineSignal.currentVersion()
    val canLookAhead = playing && com.music.spotui.cache.BackgroundBudget.unmetered(context)
    val enabledTrack = if (lifecycleState.isAtLeast(Lifecycle.State.STARTED) && (active || canLookAhead)) {
        NowLayout.canvas(trackId)?.takeIf { it.isNotBlank() }
    } else {
        null
    }
    val canvas = remember(enabledTrack) { CanvasPreload() }
    val offline = com.music.spotui.stream.PlaybackOfflineNetwork.offline()
    // Resolve only the Canvas URL while browsing other screens; avoid allocating a hardware
    // video decoder and graphic buffers until Now Playing is actually open.
    // A lookup that failed is asked again when Now Playing opens or the connection returns; a URL
    // or a confirmed absence is kept for this preload.
    LaunchedEffect(canvas, active, offline) {
        if (canvas.resolved && (!canvas.failed || offline)) return@LaunchedEffect
        var failed = false
        val url = try {
            enabledTrack?.let { viewModel.canvasUrl(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PlayerScreen", "Canvas lookup failed", e)
            failed = true
            null
        }
        canvas.failed = failed
        canvas.url = url?.takeIf { it.isNotBlank() }
        canvas.resolved = true
    }
    val resolvedUrl = canvas.url
    val declined = resolvedUrl != null && canvas.declined == resolvedUrl
    LaunchedEffect(canvas, resolvedUrl, active, declined) {
        // Leaving Now Playing ends a fallback, so the Canvas is tried again on the next opening.
        if (!active) canvas.declined = null
        if (!active || resolvedUrl.isNullOrBlank() || declined) {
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

/**
 * Emits once for each error [player] reports from now on, starting with one already reported.
 * Collected on the main thread, where the player's listeners are called.
 */
private fun canvasErrors(player: Player): kotlinx.coroutines.flow.Flow<Unit> = callbackFlow {
    val listener = object : Player.Listener {
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            trySend(Unit)
        }
    }
    if (player.playerError != null) trySend(Unit)
    player.addListener(listener)
    awaitClose { player.removeListener(listener) }
}

/**
 * The Canvas video's view and the frame kept while full-screen lyrics cover Now Playing.
 *
 * [parked] is true while the video is stopped and its view removed; [frame] holds the picture
 * that stands in for the video until it renders again.
 */
private class CanvasHold {
    var view: PlayerView? = null
    var frame by mutableStateOf<ImageBitmap?>(null)
    var parked by mutableStateOf(false)

    /**
     * Copies the video frame on screen at half size, with the longest edge at most
     * [CANVAS_FRAME_MAX_EDGE] (a zoomed video surface can be larger than the screen), or returns
     * null when it cannot be read or the view changed while it was read. Called on the main thread.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun capture(): ImageBitmap? {
        val player = view ?: return null
        val surface = player.videoSurfaceView ?: return null
        var width = surface.width / 2
        var height = surface.height / 2
        if (width <= 0 || height <= 0) return null
        val longest = maxOf(width, height)
        if (longest > CANVAS_FRAME_MAX_EDGE) {
            width = maxOf(1, width * CANVAS_FRAME_MAX_EDGE / longest)
            height = maxOf(1, height * CANVAS_FRAME_MAX_EDGE / longest)
        }
        return try {
            val bitmap = when (surface) {
                is android.view.TextureView -> surface.getBitmap(width, height)
                is android.view.SurfaceView -> copySurface(surface, width, height)
                else -> null
            }
            if (view !== player) null else bitmap?.asImageBitmap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("PlayerScreen", "Canvas frame not kept", e)
            null
        }
    }

    /**
     * Reads the last frame shown by a video surface, scaled to the given size. The surface is
     * taken on the main thread; the bitmap is allocated and the copy requested on a worker,
     * because before Android 14 the request performs the copy on the calling thread. The surface
     * belongs to the view's holder and is not released here.
     */
    private suspend fun copySurface(view: android.view.SurfaceView, width: Int, height: Int): android.graphics.Bitmap? {
        val source = view.holder.surface
        if (source == null || !source.isValid) return null
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
            kotlinx.coroutines.suspendCancellableCoroutine { done ->
                android.view.PixelCopy.request(source, bitmap, { result ->
                    if (done.isActive) done.resumeWith(Result.success(if (result == android.view.PixelCopy.SUCCESS) bitmap else null))
                }, android.os.Handler(android.os.Looper.getMainLooper()))
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun CanvasVideo(exo: ExoPlayer, hold: CanvasHold, modifier: Modifier = Modifier) {
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = modifier,
        factory = { ctx ->
            // The video is shown in a SurfaceView, so the system compositor presents the decoder's
            // frames directly. A TextureView imports every decoder output buffer into the app's GPU
            // context and draws the frame into the window each vsync; on a Pixel 7a that held about
            // 38 MB more graphics memory while Now Playing showed a Canvas. The video sits under the
            // window, so the scrim and controls drawn above it composite as before. PlaybackVideo.bind
            // keeps the view at alpha 0 until the first frame has rendered; until then no hole is
            // cut in the window, and the kept frame beneath the view stays visible.
            (LayoutInflater.from(ctx).inflate(R.layout.canvas_video_surface, null) as PlayerView).apply {
                setEnableComposeSurfaceSyncWorkaround(true)
                useController = false
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                setArtworkDisplayMode(PlayerView.ARTWORK_DISPLAY_MODE_OFF)
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                ResourceMedia.bind(this, exo)
                player = exo
                hold.view = this
                // A video stopped while full-screen lyrics were open is prepared again here and
                // resumes from the position at which it stopped.
                if (exo.playerError != null || exo.playbackState == Player.STATE_IDLE) exo.prepare()
                exo.play()
            }
        },
        update = {},
        onRelease = { view ->
            if (hold.view === view) hold.view = null
            if (ResourceMedia.unbind(exo)) exo.pause()
            view.player = null
        },
    )
}

/** The repeat button icon: a loop for Repeat list and repeat off, a "1" for Repeat once, a loop with an infinity sign for Repeat track. */
internal fun repeatIcon(repeat: TrackRepeat): Int = when (repeat) {
    TrackRepeat.ONCE -> R.drawable.ic_repeat_one
    TrackRepeat.ON -> R.drawable.ic_repeat_track
    TrackRepeat.OFF, TrackRepeat.LIST -> R.drawable.ic_repeat
}
