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

package com.music.spotui.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.connect.ConnectManager
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.tvsync.TvSyncStore
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.viewmodel.LyricsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.layout
import kotlinx.coroutines.withContext

private enum class NowPlayingPanel { NONE, QUEUE, ABOUT, DEVICES }

/** Position and duration of the current track, sampled by [rememberPlaybackClock]. */
@Immutable
internal data class TvPlaybackClock(val positionMs: Long, val durationMs: Long)

/**
 * Samples the player position using a local extrapolating clock, re-reading [SongPlayer] on track,
 * playback-state, and [SongPlayer.positionMs] changes and every 8 s to correct drift. Stops
 * ticking while paused so TV Now Playing does not wake when idle.
 */
@Composable
internal fun rememberPlaybackClock(intervalMs: Long): State<TvPlaybackClock> {
    val currentState = SongPlayer.currentState()
    val playing = currentState?.playingState?.value ?: false
    val songId = currentState?.songId?.value ?: 0
    val clock = remember { com.music.spotui.ui.components.PlaybackProgressClock() }
    val state = remember { mutableStateOf(TvPlaybackClock(0L, 0L)) }
    val playingNow by androidx.compose.runtime.rememberUpdatedState(playing)
    fun publish(now: Long = android.os.SystemClock.uptimeMillis()) {
        val next = TvPlaybackClock(clock.positionAt(now), clock.durationMs)
        if (next != state.value) state.value = next
    }
    LaunchedEffect(clock) {
        SongPlayer.positionMs.collect {
            clock.syncFromPlayer(playingNow)
            publish()
        }
    }
    LaunchedEffect(intervalMs, playing, songId) {
        clock.syncFromPlayer(playing)
        publish()
        while (playing) {
            com.music.spotui.ui.components.visibleDelay(intervalMs)
            val now = android.os.SystemClock.uptimeMillis()
            if (clock.needsDriftResync(now)) {
                clock.syncFromPlayer(playing, now)
            }
            publish(now)
        }
    }
    return state
}

internal fun formatTvClock(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    return String.format(java.util.Locale.ROOT, "%d:%02d", totalSec / 60L, totalSec % 60L)
}

/**
 * Full-screen Now Playing.
 *
 * The background is the high-resolution header photo of the playing artist, faded towards the
 * bottom where the artwork, title, progress and controls sit. Lyrics open the full-screen
 * [TvLyricsStage]; Queue, Devices and About slide in from the right.
 */
@Composable
fun TvNowPlayingScreen(
    playerViewModel: PlayerViewModel,
    lyricsViewModel: LyricsViewModel,
    account: AccountModel,
    phoneOnline: Boolean,
    playingFromContext: String,
    onSelectHome: () -> Unit,
    onSelectSearch: () -> Unit,
    onSelectLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenArtist: (name: String, id: String) -> Unit,
    onOpenAlbum: (name: String, artist: String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val title by playerViewModel.currentSongTitle
    val singer by playerViewModel.currentSongSinger
    val coverUri by playerViewModel.currentSongCoverUri
    val album by playerViewModel.currentSongAlbum
    val songId by playerViewModel.currentSongId
    val isPlaying by playerViewModel.currentSongPlayingState
    val isPreparing by playerViewModel.currentSongPreparingState
    val shuffleMode by com.music.spotui.play.ShuffleModeState.wire
    val shuffleOn = shuffleMode != "off"
    // Off, then shuffle, then smart shuffle, the same modes the phone's shuffle menu offers.
    val cycleShuffle = {
        com.music.spotui.play.LocalShuffle.set(
            when (shuffleMode) {
                "off" -> "shuffle"
                "shuffle" -> "smart_shuffle"
                else -> "off"
            },
        )
        Unit
    }
    val repeat by playerViewModel.trackRepeat
    val queue by playerViewModel.queue

    val currentSong = remember(queue, songId) { queue.firstOrNull { it.id == songId } }

    var darkMode by remember { mutableStateOf(TvSyncStore.isTvDarkModeDefault(context)) }
    var lyricsOpen by remember { mutableStateOf(false) }
    var activePanel by remember { mutableStateOf(NowPlayingPanel.NONE) }
    var likeRevision by remember { mutableIntStateOf(0) }
    // Every change of the liked state (a refusal, a confirmation, an account change) is read
    // again, so the heart and the next requested state follow the stored value (M52).
    val likeChanges by com.music.spotui.play.LikeBus.REVISION.collectAsState()
    var activeSource by remember { mutableStateOf(SongPlayer.currentSource) }
    var activeQuality by remember { mutableStateOf(SongPlayer.currentQuality) }

    val isLiked = remember(songId, currentSong, likeRevision, likeChanges) { tvIsLiked(context, currentSong) }

    LaunchedEffect(songId) {
        while (true) {
            activeSource = SongPlayer.currentSource
            activeQuality = SongPlayer.currentQuality
            com.music.spotui.ui.components.visibleDelay(1_500L)
        }
    }

    BackHandler(enabled = activePanel != NowPlayingPanel.NONE) { activePanel = NowPlayingPanel.NONE }
    // An opened side panel takes the remote's focus, so its rows can be used at once.
    val panelFocus = remember { FocusRequester() }
    LaunchedEffect(activePanel) {
        if (activePanel != NowPlayingPanel.NONE) {
            delay(80L)
            runCatching { panelFocus.requestFocus() }
        }
    }
    BackHandler(enabled = lyricsOpen) { lyricsOpen = false }

    // After the lyrics close, the remote's focus returns to the Lyrics button.
    val lyricsFocus = remember { FocusRequester() }
    var returnToLyrics by remember { mutableStateOf(false) }
    if (lyricsOpen) {
        TvLyricsStage(
            title = title,
            artist = singer,
            album = album,
            coverUri = coverUri,
            isPlaying = isPlaying,
            shuffleOn = shuffleOn,
            smartShuffle = shuffleMode == "smart_shuffle",
            repeat = repeat,
            onPrevious = { playerViewModel.playPreviousSong(queue, context) },
            onNext = { playerViewModel.playNextSongs(queue, context) },
            onShuffle = cycleShuffle,
            onRepeat = playerViewModel::cycleTrackRepeat,
            onClose = { lyricsOpen = false },
        )
        return
    }

    val backdropKey = remember(currentSong?.spotifyTrackId, singer) {
        if (singer.isBlank() && currentSong?.spotifyTrackId.isNullOrBlank()) null
        else TvBackdropKey.Track(currentSong?.spotifyTrackId.orEmpty(), singer)
    }
    val backdrop by rememberTvBackdrop(backdropKey, coverUri)
    // The next tracks' artist photos are resolved and downloaded ahead, so the backdrop changes
    // with the track instead of after a lookup.
    LaunchedEffect(songId, queue) {
        val index = queue.indexOfFirst { it.id == songId }
        if (index >= 0) {
            val upcoming = queue.drop(index + 1).take(3).map { TvBackdropKey.Track(it.spotifyTrackId, it.singer) }
            TvBackdrops.prefetch(context, upcoming)
        }
    }

    val sourceLine = when {
        isPreparing && activeSource.isBlank() -> "Preparing playback…"
        activeSource.isNotBlank() -> tvSourceLine(activeSource, activeQuality)
        else -> "Spotishit TV"
    }
    val playFocus = remember { FocusRequester() }
    val transportFocus = remember { FocusRequester() }
    val buffering by rememberTvBuffering()

    // After two seconds without remote input the screen shows only the backdrop, the artwork, the
    // title and the artist, as large-screen players do. The first key press afterwards only
    // brings the controls back; it does not act on the focused control.
    var idle by remember { mutableStateOf(false) }
    var inputTick by remember { mutableIntStateOf(0) }
    var wakeKey by remember { mutableStateOf<Key?>(null) }
    LaunchedEffect(inputTick, activePanel) {
        idle = false
        if (activePanel != NowPlayingPanel.NONE) return@LaunchedEffect
        delay(2_000L)
        idle = true
    }
    val chrome by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (idle) 0f else 1f,
        animationSpec = tween(if (TvPerf.animateFocus) 450 else 1),
        label = "np-chrome",
    )

    LaunchedEffect(Unit) {
        if (returnToLyrics) {
            returnToLyrics = false
            runCatching { lyricsFocus.requestFocus() }.onFailure { runCatching { playFocus.requestFocus() } }
        } else {
            runCatching { playFocus.requestFocus() }
        }
    }

    TvBackdropLayer(
        url = backdrop,
        widthFraction = 1f,
        leftFade = if (idle) 0.12f else 0.30f,
        bottomFade = if (idle) 0.40f else 0.62f,
        artworkAlpha = if (darkMode) 0.22f else 1f,
        modifier = Modifier.onPreviewKeyEvent { event ->
            when {
                event.type == KeyEventType.KeyDown -> {
                    val wasIdle = idle
                    inputTick++
                    if (wasIdle) {
                        wakeKey = event.key
                        true
                    } else {
                        false
                    }
                }
                event.type == KeyEventType.KeyUp && wakeKey == event.key -> {
                    wakeKey = null
                    true
                }
                else -> false
            }
        },
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            TvTopBar(
                modifier = Modifier.graphicsLayer { alpha = chrome },
                activeTab = TvTopTab.NONE,
                nowPlayingTitle = title,
                nowPlayingArtist = singer,
                nowPlayingCover = coverUri,
                isPlaying = isPlaying,
                account = account,
                phoneOnline = phoneOnline,
                isNowPlayingScreen = true,
                playingFromContext = playingFromContext.ifBlank { album.ifBlank { singer } },
                onOpenNowPlaying = onBack,
                onSelectHome = onSelectHome,
                onSelectSearch = onSelectSearch,
                onSelectLibrary = onSelectLibrary,
                onOpenSettings = onOpenSettings,
            )
            Spacer(Modifier.weight(1f))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = TvDimens.screenPadding)
                    .padding(bottom = 28.dp),
            ) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    TvImage(
                        model = coverUri,
                        size = 116.dp,
                        shape = RoundedCornerShape(8.dp),
                        contentDescription = title,
                        modifier = Modifier.size(116.dp),
                    )
                    Spacer(Modifier.width(22.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title.ifBlank { "Nothing playing" },
                            fontFamily = AppTitle,
                            color = Color.White,
                            fontSize = 36.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = singer,
                            fontFamily = AppSans,
                            color = Color.White.copy(alpha = 0.86f),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.graphicsLayer { alpha = chrome },
                        ) {
                            Icon(
                                imageVector = if (activeSource.startsWith("Phone")) TvIcons.Phone else TvIcons.Tv,
                                contentDescription = null,
                                tint = TvColors.accent(),
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = sourceLine,
                                color = TvColors.accent(),
                                fontFamily = AppSans,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(16.dp))
                    TvFocusCircleButton(
                        onClick = {
                            val track = currentSong ?: return@TvFocusCircleButton
                            SpotifySync.setLiked(context, track.id, track.spotifyTrackId, !isLiked) { ok ->
                                if (ok) likeRevision++
                            }
                        },
                        size = 44.dp,
                        containerColor = if (isLiked) TvColors.accent() else Color.White.copy(alpha = 0.12f),
                        contentColor = if (isLiked) TvColors.onAccent() else Color.White,
                        modifier = Modifier.graphicsLayer { alpha = chrome },
                    ) { tint, _ ->
                        Icon(
                            imageVector = if (isLiked) TvIcons.Check else TvGlyphs.HeartOutline,
                            contentDescription = if (isLiked) "Remove from Liked Songs" else "Save to Liked Songs",
                            tint = tint,
                            modifier = Modifier.size(if (isLiked) 24.dp else 22.dp),
                        )
                    }
                }

                // The controls stay composed while hidden (folded to no height), so the remote's
                // focus is kept and returns to the same control.
                Column(modifier = Modifier.foldTo(chrome).graphicsLayer { alpha = chrome }) {
                Spacer(Modifier.height(20.dp))

                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(modifier = Modifier.focusRequester(playFocus)) {
                        TvFocusCircleButton(
                            onClick = { if (isPlaying) SongPlayer.pause() else SongPlayer.play() },
                            size = 56.dp,
                            containerColor = Color.White,
                            focusedContainerColor = Color.White,
                            contentColor = Color(0xFF0E1114),
                            focusedContentColor = Color(0xFF0E1114),
                        ) { tint, _ ->
                            Icon(
                                imageVector = if (isPlaying) TvIcons.Pause else TvIcons.Play,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = tint,
                                modifier = Modifier.size(30.dp),
                            )
                            // A ring turns around the button while the track's audio is loading.
                            if (buffering) {
                                CircularProgressIndicator(
                                    color = tint,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(52.dp),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(20.dp))
                    TvSeekBar(
                        fallbackDurationMs = currentSong?.durationMs?.toLong() ?: 0L,
                        downFocus = transportFocus,
                        modifier = Modifier.weight(1f),
                    )
                }

                Spacer(Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.focusRequester(transportFocus)) {
                            TvTransportButton(TvIcons.Previous, "Previous") { playerViewModel.playPreviousSong(queue, context) }
                        }
                        TvTransportButton(TvIcons.Next, "Next") { playerViewModel.playNextSongs(queue, context) }
                        TvTransportButton(
                            TvGlyphs.shuffle(smart = shuffleMode == "smart_shuffle"),
                            when (shuffleMode) {
                                "shuffle" -> "Shuffle on"
                                "smart_shuffle" -> "Smart shuffle on"
                                else -> "Shuffle off"
                            },
                            active = shuffleOn,
                            onClick = cycleShuffle,
                        )
                        TvTransportButton(TvGlyphs.repeat(repeat), repeat.label, active = repeat != com.music.spotui.di.TrackRepeat.OFF) {
                            playerViewModel.cycleTrackRepeat()
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.focusRequester(lyricsFocus)) {
                            TvActionPill(TvGlyphs.Mic, "Lyrics", selected = false) {
                                returnToLyrics = true
                                lyricsOpen = true
                            }
                        }
                        TvActionPill(TvGlyphs.Queue, "Queue", selected = activePanel == NowPlayingPanel.QUEUE) {
                            activePanel = if (activePanel == NowPlayingPanel.QUEUE) NowPlayingPanel.NONE else NowPlayingPanel.QUEUE
                        }
                        TvActionPill(TvGlyphs.Devices, "Devices", selected = activePanel == NowPlayingPanel.DEVICES) {
                            activePanel = if (activePanel == NowPlayingPanel.DEVICES) NowPlayingPanel.NONE else NowPlayingPanel.DEVICES
                        }
                        TvActionPill(TvIcons.Info, "About", selected = activePanel == NowPlayingPanel.ABOUT) {
                            activePanel = if (activePanel == NowPlayingPanel.ABOUT) NowPlayingPanel.NONE else NowPlayingPanel.ABOUT
                        }
                        TvActionPill(TvIcons.Moon, "Dim", selected = darkMode) {
                            darkMode = !darkMode
                            TvSyncStore.setTvDarkModeDefault(context, darkMode)
                        }
                    }
                }
                }
            }
        }

        AnimatedVisibility(
            visible = activePanel != NowPlayingPanel.NONE,
            enter = if (TvPerf.animateFocus) slideInHorizontally(tween(220)) { it / 3 } + fadeIn(tween(220)) else fadeIn(tween(1)),
            exit = if (TvPerf.animateFocus) slideOutHorizontally(tween(180)) { it / 3 } + fadeOut(tween(180)) else fadeOut(tween(1)),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(400.dp)
                    .padding(top = 20.dp, bottom = 20.dp, end = 20.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(TvColors.surface().copy(alpha = 0.97f))
                    .padding(20.dp),
            ) {
                when (activePanel) {
                    NowPlayingPanel.QUEUE -> TvQueueSidePanel(
                        queue = queue,
                        currentSongId = songId,
                        isPlaying = isPlaying,
                        focus = panelFocus,
                        onSelectIndex = { idx -> playerViewModel.playSongAt(queue, idx, context) },
                    )
                    NowPlayingPanel.ABOUT -> TvAboutSidePanel(
                        focus = panelFocus,
                        title = title,
                        artist = singer,
                        album = album,
                        source = activeSource.ifBlank { "Spotishit TV" },
                        quality = activeQuality,
                        onGoToArtist = {
                            activePanel = NowPlayingPanel.NONE
                            onOpenArtist(singer.substringBefore(',').trim(), "")
                        },
                        onGoToAlbum = {
                            activePanel = NowPlayingPanel.NONE
                            if (album.isNotBlank()) onOpenAlbum(album, singer)
                        },
                    )
                    NowPlayingPanel.DEVICES -> TvDevicesSidePanel(
                        currentTrackId = currentSong?.spotifyTrackId.orEmpty(),
                        focus = panelFocus,
                    )
                    NowPlayingPanel.NONE -> Unit
                }
            }
        }
    }
}

@Composable
private fun TvTransportButton(icon: ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
    TvFocusCircleButton(
        onClick = onClick,
        size = 44.dp,
        containerColor = if (active) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.12f),
        contentColor = if (active) TvColors.accent() else Color.White,
    ) { tint, _ ->
        Box(contentAlignment = Alignment.BottomCenter) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun TvActionPill(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    TvFocusPill(
        label = label,
        selected = selected,
        compact = true,
        leadingIcon = { tint -> Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp)) },
        onClick = onClick,
    )
}

/**
 * Focusable seek bar. Left and Right seek ten seconds; holding the key keeps seeking. The bar is
 * drawn from the playback clock in the draw phase, so it never recomposes while playing.
 */
@Composable
private fun TvSeekBar(fallbackDurationMs: Long, downFocus: FocusRequester? = null, modifier: Modifier = Modifier) {
    val rawClock = rememberPlaybackClock(if (TvPerf.lowEnd) 1_000L else 500L)
    // Before the player has prepared the track its duration is unknown; the catalog length is shown.
    val clock = remember(rawClock, fallbackDurationMs) {
        androidx.compose.runtime.derivedStateOf {
            val c = rawClock.value
            if (c.durationMs > 0L) c else c.copy(durationMs = fallbackDurationMs)
        }
    }
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    var pendingMs by remember { mutableStateOf<Long?>(null) }
    val accent = TvColors.accent()

    LaunchedEffect(pendingMs) {
        val target = pendingMs ?: return@LaunchedEffect
        delay(220L)
        SongPlayer.seekTo(target)
        delay(400L)
        pendingMs = null
    }

    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val step = when (event.key) {
                        Key.DirectionLeft -> -10_000L
                        Key.DirectionRight -> 10_000L
                        else -> return@onPreviewKeyEvent false
                    }
                    val c = clock.value
                    val base = pendingMs ?: c.positionMs
                    val max = if (c.durationMs > 0L) c.durationMs - 1_000L else Long.MAX_VALUE
                    pendingMs = (base + step).coerceIn(0L, max.coerceAtLeast(0L))
                    true
                }
                // Down leads to the transport buttons. The bar is much wider than the buttons below
                // it, so the default focus search did not find them from most positions.
                .focusProperties { if (downFocus != null) down = downFocus }
                .focusable(interactionSource = interactionSource)
                .drawWithCache {
                    val trackColor = Color.White.copy(alpha = 0.26f)
                    onDrawBehind {
                        val c = clock.value
                        val position = pendingMs ?: c.positionMs
                        val fraction = if (c.durationMs > 0L) (position.toFloat() / c.durationMs).coerceIn(0f, 1f) else 0f
                        val barHeight = if (focused) 8.dp.toPx() else 5.dp.toPx()
                        val top = (size.height - barHeight) / 2f
                        val radius = CornerRadius(barHeight / 2f)
                        drawRoundRect(trackColor, topLeft = Offset(0f, top), size = size.copy(height = barHeight), cornerRadius = radius)
                        drawRoundRect(
                            if (focused) accent else Color.White,
                            topLeft = Offset(0f, top),
                            size = size.copy(width = size.width * fraction, height = barHeight),
                            cornerRadius = radius,
                        )
                        if (focused) {
                            drawCircle(Color.White, radius = 9.dp.toPx(), center = Offset(size.width * fraction, size.height / 2f))
                        }
                    }
                },
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val c = clock.value
            val shown = pendingMs ?: c.positionMs
            Text(formatTvClock(shown), color = Color.White.copy(alpha = 0.85f), fontFamily = AppSans, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (c.durationMs > 0L) "-" + formatTvClock((c.durationMs - shown).coerceAtLeast(0L)) else "0:00",
                color = Color.White.copy(alpha = 0.85f),
                fontFamily = AppSans,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun TvPanelTitle(text: String) {
    Text(
        text,
        color = Color.White,
        fontFamily = AppTitle,
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(bottom = 14.dp),
    )
}

@Composable
private fun TvQueueSidePanel(
    queue: List<SongsModel>,
    currentSongId: Int,
    isPlaying: Boolean,
    focus: FocusRequester,
    onSelectIndex: (Int) -> Unit,
) {
    val current = queue.indexOfFirst { it.id == currentSongId }.coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = current)
    Column(modifier = Modifier.fillMaxSize()) {
        TvPanelTitle("Queue")
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f),
        ) {
            itemsIndexed(queue, key = { idx, s -> "q:$idx:${s.id}" }) { idx, song ->
                val active = song.id == currentSongId
                TvFocusableSurface(
                    onClick = { onSelectIndex(idx) },
                    shape = RoundedCornerShape(8.dp),
                    containerColor = if (active) Color.White.copy(alpha = 0.10f) else Color.Transparent,
                    focusedContainerColor = Color.White.copy(alpha = 0.18f),
                    focusedScale = 1.02f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (idx == current) Modifier.focusRequester(focus) else Modifier),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TvImage(model = song.coverUri, size = 40.dp, shape = RoundedCornerShape(4.dp), modifier = Modifier.size(40.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = song.title,
                                color = if (active) TvColors.accent() else Color.White,
                                fontFamily = AppSans,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = song.singer,
                                color = Color.White.copy(alpha = 0.62f),
                                fontFamily = AppSans,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (active) TvAnimatedEqualizer(playing = isPlaying, color = TvColors.accent())
                    }
                }
            }
        }
    }
}

@Composable
private fun TvAboutSidePanel(
    focus: FocusRequester,
    title: String,
    artist: String,
    album: String,
    source: String,
    quality: String,
    onGoToArtist: () -> Unit,
    onGoToAlbum: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TvPanelTitle("About this track")
        Text(title, color = Color.White, fontFamily = AppSans, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(artist, color = Color.White.copy(alpha = 0.72f), fontFamily = AppSans, fontSize = 14.sp)
        if (album.isNotBlank()) {
            Text(album, color = Color.White.copy(alpha = 0.6f), fontFamily = AppSans, fontSize = 14.sp)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color.White.copy(alpha = 0.06f))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Playing from", color = Color.White.copy(alpha = 0.6f), fontFamily = AppSans, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(source, color = TvColors.accent(), fontFamily = AppSans, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            if (quality.isNotBlank()) Text(quality, color = Color.White, fontFamily = AppSans, fontSize = 13.sp)
        }
        Spacer(Modifier.height(4.dp))
        Box(modifier = Modifier.focusRequester(focus)) { TvDialogActionRow("Go to artist", onGoToArtist) }
        if (album.isNotBlank()) TvDialogActionRow("Go to album", onGoToAlbum)
    }
}

@Composable
private fun TvDevicesSidePanel(currentTrackId: String, focus: FocusRequester) {
    val context = LocalContext.current
    val transferScope = androidx.compose.runtime.rememberCoroutineScope()
    var devices by remember { mutableStateOf(ConnectManager.getRemoteDevices()) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val phone = remember { TvSyncStore.pairedPhone(context) }

    LaunchedEffect(Unit) {
        devices = withContext(Dispatchers.IO) { ConnectManager.getRemoteDevices() }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TvPanelTitle("Devices")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(TvColors.accent().copy(alpha = 0.14f))
                .border(1.dp, TvColors.accent().copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(TvIcons.Tv, contentDescription = null, tint = TvColors.accent(), modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text("This TV", color = Color.White, fontFamily = AppSans, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                Text("Listening on Spotishit TV", color = TvColors.accent(), fontFamily = AppSans, fontSize = 12.sp)
            }
        }
        feedback?.let { Text(it, color = TvColors.accent(), fontFamily = AppSans, fontSize = 13.sp) }
        // The paired phone continues the track from this TV's position; the TV pauses.
        if (phone != null) {
            Box(modifier = Modifier.focusRequester(focus)) {
                TvDialogActionRow("Play on ${phone.phoneName}") {
                    feedback = "Moving playback to ${phone.phoneName}…"
                    com.music.spotui.tvsync.TvPhoneLink.handoffToPhone(context) { ok ->
                        feedback = if (ok) "Playing on ${phone.phoneName}" else "${phone.phoneName} is not reachable on Wi-Fi"
                    }
                }
            }
        }
        if (devices.isEmpty()) {
            Text(
                "No Spotify Connect devices are active. Your paired phone controls this TV from its player's device picker.",
                color = Color.White.copy(alpha = 0.62f),
                fontFamily = AppSans,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(devices, key = { _, d -> d.deviceId }) { _, dev ->
                    TvDialogActionRow("${dev.name} (${dev.deviceType})") {
                        // The transfer is a network request, so it runs off the main thread; on
                        // success this TV stops playing, as the phone does when it hands over.
                        feedback = "Moving playback to ${dev.name}…"
                        val position = SongPlayer.getCurrentPosition()
                        transferScope.launch {
                            val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                ConnectManager.transferToRemote(dev.deviceId, currentTrackId, position)
                            }
                            if (res.isSuccess && SongPlayer.isPlaying()) SongPlayer.pause()
                            feedback = if (res.isSuccess) "Playing on ${dev.name}" else res.message.ifBlank { "Couldn't reach ${dev.name}" }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The short source line under the title. The icon beside it shows whether the phone or the TV
 * plays, so the device name is left out; repeated parts are dropped, and a long quality line keeps
 * the source name and its last two details (for example bit depth and sample rate), plus "Cached".
 */
internal fun tvSourceLine(source: String, quality: String): String {
    val parts = ArrayList<String>()
    if (!source.startsWith("Phone")) parts += source.split(" · ")
    parts += quality.split(" · ")
    val distinct = parts.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
    val cached = distinct.any { it.equals("Cached", ignoreCase = true) }
    val details = distinct.filterNot { it.equals("Cached", ignoreCase = true) }
    val short = if (details.size > 3) listOf(details.first()) + details.takeLast(2) else details
    return (short + if (cached) listOf("Cached") else emptyList()).joinToString(" · ").ifEmpty { "Your phone" }
}

/** Lays the content out at [fraction] of its height (clipped), keeping it composed and focusable. */
private fun Modifier.foldTo(fraction: Float): Modifier = this
    // Clipping only while folding: fully shown, focus rings and focus scaling may extend past
    // the row and must not be cut off.
    .then(if (fraction < 1f) Modifier.clipToBounds() else Modifier)
    .layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val height = (placeable.height * fraction.coerceIn(0f, 1f)).toInt()
        layout(placeable.width, height) { placeable.place(0, 0) }
    }
