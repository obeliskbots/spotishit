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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.connect.ConnectManager
import com.music.spotui.connect.connectId
import com.music.spotui.data.api.AlbumPageCache
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PlayerContextLink
import com.music.spotui.tvsync.TvSyncStore
import com.music.spotui.update.AppNotice
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.viewmodel.LyricsViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.withContext

private enum class NowPlayingPanel { NONE, QUEUE, ABOUT, DEVICES }

/** Position and duration of the current track, sampled by [rememberPlaybackClock]. */
@Immutable
internal data class TvPlaybackClock(val positionMs: Long, val durationMs: Long)

/**
 * Samples the player position using a local extrapolating clock, re-reading [SongPlayer] on track,
 * playback-state, and [SongPlayer.positionMs] changes and every 8 s to correct drift. Stops
 * ticking while paused, and while what shows it is not [shown], so TV Now Playing does not wake
 * when idle.
 */
@Composable
internal fun rememberPlaybackClock(intervalMs: Long, shown: Boolean = true): State<TvPlaybackClock> {
    val currentState = SongPlayer.currentState()
    val playing = currentState?.playingState?.value ?: false
    val songId = currentState?.songId?.value ?: 0
    val clock = remember { com.music.spotui.ui.components.PlaybackProgressClock() }
    val state = remember { mutableStateOf(TvPlaybackClock(0L, 0L)) }
    val playingNow by androidx.compose.runtime.rememberUpdatedState(playing)
    val shownNow by androidx.compose.runtime.rememberUpdatedState(shown)
    fun publish(now: Long = android.os.SystemClock.uptimeMillis()) {
        val next = TvPlaybackClock(clock.positionAt(now), clock.durationMs)
        if (next != state.value) state.value = next
    }
    LaunchedEffect(clock) {
        SongPlayer.positionMs.collect {
            clock.syncFromPlayer(playingNow)
            if (shownNow) publish()
        }
    }
    LaunchedEffect(intervalMs, playing, songId, shown) {
        if (!shown) return@LaunchedEffect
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

/** The keys that do their work in the player or the system, whatever control has the focus. */
private val PLAYER_KEYS = setOf(
    Key.MediaNext, Key.MediaPrevious, Key.MediaSkipForward, Key.MediaSkipBackward, Key.MediaStepForward, Key.MediaStepBackward,
    Key.MediaStop, Key.HeadsetHook, Key.VolumeUp, Key.VolumeDown, Key.VolumeMute,
)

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
    onSelectHome: () -> Unit,
    onSelectSearch: () -> Unit,
    onSelectLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenArtist: (name: String, id: String) -> Unit,
    onOpenAlbum: (name: String, artist: String, id: String) -> Unit,
    onOpenShow: (id: String, name: String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val title by playerViewModel.currentSongTitle
    val singer by playerViewModel.currentSongSinger
    val coverUri by playerViewModel.currentSongCoverUri
    val startedFrom by playerViewModel.currentSongAlbum
    val album by playerViewModel.songAlbum
    val songId by playerViewModel.currentSongId
    val isPlaying by playerViewModel.currentSongPlayingState
    val isPreparing by playerViewModel.currentSongPreparingState
    val shuffleMode by com.music.spotui.play.ShuffleModeState.wire
    val shuffleOn = shuffleMode != "off"
    // The same modes the phone's shuffle menu offers, one after the other.
    val cycleShuffle = {
        com.music.spotui.play.LocalShuffle.set(SpotifyShuffleMode.fromWireValue(shuffleMode).next(context).wireValue)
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
    // An opened side panel takes the remote's focus, so its rows can be used at once. A closed one
    // gives it back to its button; left alone, it would go to the first control of the page.
    val panelFocus = remember { FocusRequester() }
    val panelButtons = remember { NowPlayingPanel.entries.associateWith { FocusRequester() } }
    var lastPanel by remember { mutableStateOf(NowPlayingPanel.NONE) }
    LaunchedEffect(activePanel) {
        val closed = lastPanel
        lastPanel = activePanel
        if (activePanel != NowPlayingPanel.NONE) {
            delay(80L)
            runCatching { panelFocus.requestFocus() }
        } else if (closed != NowPlayingPanel.NONE) {
            runCatching { panelButtons.getValue(closed).requestFocus() }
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
    val selectedRow by playerViewModel.currentSongIndex
    LaunchedEffect(songId, queue, selectedRow) {
        val index = selectedRow.takeIf { queue.getOrNull(it)?.id == songId } ?: -1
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
    // brings the controls back; it does not act on the focused control. A key that acts on none,
    // such as Next or the volume, does its work as well.
    var idle by remember { mutableStateOf(false) }
    var inputTick by remember { mutableIntStateOf(0) }
    var wakeKey by remember { mutableStateOf<Key?>(null) }
    LaunchedEffect(inputTick, TvMediaKeys.presses, activePanel) {
        idle = false
        if (activePanel != NowPlayingPanel.NONE) return@LaunchedEffect
        delay(2_000L)
        idle = true
    }
    val chrome = androidx.compose.animation.core.animateFloatAsState(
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
                    // Not left to the effect above: the next key can come before it runs.
                    if (wasIdle) idle = false
                    if (wasIdle && event.key !in PLAYER_KEYS) {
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
                modifier = Modifier.graphicsLayer { alpha = chrome.value },
                activeTab = TvTopTab.NONE,
                nowPlayingTitle = title,
                nowPlayingArtist = singer,
                nowPlayingCover = coverUri,
                isPlaying = isPlaying,
                account = account,
                phoneOnline = phoneOnline,
                isNowPlayingScreen = true,
                playingFrom = PlayerContextLink.title(startedFrom),
                onOpenNowPlaying = onBack,
                onSelectHome = onSelectHome,
                onSelectSearch = onSelectSearch,
                onSelectLibrary = onSelectLibrary,
                onOpenSettings = onOpenSettings,
            )
            Spacer(Modifier.weight(1f))

            // Messages appear above the artwork and the controls, not on them.
            DisposableEffect(Unit) { onDispose { AppNotice.hostInsetPx = 0 } }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .onSizeChanged { AppNotice.hostInsetPx = it.height }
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
                            text = if (title.isBlank()) "Nothing playing" else Lang.name(title),
                            fontFamily = AppTitle,
                            color = Color.White,
                            fontSize = 36.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = Lang.name(singer),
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
                            modifier = Modifier.graphicsLayer { alpha = chrome.value },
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
                    TvLikeButton(
                        song = currentSong,
                        liked = isLiked,
                        onLost = { playFocus.requestFocus() },
                        modifier = Modifier.graphicsLayer { alpha = chrome.value },
                    ) { track ->
                        SpotifySync.setLiked(context, track.id, track.spotifyTrackId, !isLiked, track) { ok ->
                            if (ok) likeRevision++
                        }
                    }
                }

                // The controls stay composed while hidden (folded to no height), so the remote's
                // focus is kept and returns to the same control.
                Column(modifier = Modifier.foldTo(chrome)) {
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
                    // Time runs from left to right in every language: the Left key goes back in the song.
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        TvSeekBar(
                            fallbackDurationMs = currentSong?.durationMs?.toLong() ?: 0L,
                            shown = !idle,
                            downFocus = transportFocus,
                            modifier = Modifier.weight(1f),
                        )
                    }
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
                    // Follows the focus where the five names need more room than there is, as in Russian or
                    // with larger text. The padding leaves room for the ring of the button at the edge.
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .offset(x = 6.dp)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.focusRequester(lyricsFocus)) {
                            TvActionPill(TvGlyphs.Mic, "Lyrics", selected = false) {
                                returnToLyrics = true
                                lyricsOpen = true
                            }
                        }
                        TvActionPill(TvGlyphs.Queue, "Queue", activePanel == NowPlayingPanel.QUEUE, panelButtons.getValue(NowPlayingPanel.QUEUE)) {
                            activePanel = if (activePanel == NowPlayingPanel.QUEUE) NowPlayingPanel.NONE else NowPlayingPanel.QUEUE
                        }
                        TvActionPill(TvGlyphs.Devices, "Devices", activePanel == NowPlayingPanel.DEVICES, panelButtons.getValue(NowPlayingPanel.DEVICES)) {
                            activePanel = if (activePanel == NowPlayingPanel.DEVICES) NowPlayingPanel.NONE else NowPlayingPanel.DEVICES
                        }
                        TvActionPill(TvIcons.Info, "Details", activePanel == NowPlayingPanel.ABOUT, panelButtons.getValue(NowPlayingPanel.ABOUT)) {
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
                        currentIndex = if (currentSong == null) -1 else playerViewModel.currentPositionIn(queue),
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
                        url = currentSong?.url,
                        onGoToArtist = {
                            activePanel = NowPlayingPanel.NONE
                            playerViewModel.mainArtist(currentSong?.spotifyTrackId.orEmpty(), singer, onOpenArtist)
                        },
                        onGoToAlbum = {
                            activePanel = NowPlayingPanel.NONE
                            if (album.isNotBlank()) onOpenAlbum(album, singer, AlbumPageCache.ofSong(currentSong?.spotifyTrackId))
                        },
                        onGoToShow = {
                            activePanel = NowPlayingPanel.NONE
                            EpisodeNow.episodeId(currentSong?.url)?.let { playerViewModel.showOf(it, onOpenShow) }
                        },
                    )
                    NowPlayingPanel.DEVICES -> TvDevicesSidePanel(
                        currentTrackId = currentSong?.connectId.orEmpty(),
                        focus = panelFocus,
                    )
                    NowPlayingPanel.NONE -> Unit
                }
            }
        }
    }
}

/**
 * The Liked Songs button of [song]. A song that cannot be saved, such as an episode or a song of
 * an extension, has none; [onLost] is called when the button goes while the remote is on it.
 */
@Composable
internal fun TvLikeButton(
    song: SongsModel?,
    liked: Boolean,
    onLost: () -> Unit,
    modifier: Modifier = Modifier,
    onToggle: (SongsModel) -> Unit,
) {
    var held by remember { mutableStateOf(false) }
    if (!com.music.spotui.ui.components.SaveSheet.canSave(song?.url)) {
        // Read before the button leaves the window, which also takes the focus from it.
        val wasHeld = held
        LaunchedEffect(Unit) {
            held = false
            if (wasHeld) runCatching { onLost() }
        }
        return
    }
    TvFocusCircleButton(
        onClick = { song?.let(onToggle) },
        size = 44.dp,
        containerColor = if (liked) TvColors.accent() else Color.White.copy(alpha = 0.12f),
        contentColor = if (liked) TvColors.onAccent() else Color.White,
        modifier = modifier.onFocusChanged { held = it.hasFocus },
    ) { tint, _ ->
        Icon(
            imageVector = if (liked) TvIcons.Check else TvGlyphs.HeartOutline,
            contentDescription = if (liked) "Remove from Liked Songs" else "Save to Liked Songs",
            tint = tint,
            modifier = Modifier.size(if (liked) 24.dp else 22.dp),
        )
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
private fun TvActionPill(icon: ImageVector, label: String, selected: Boolean, focus: FocusRequester? = null, onClick: () -> Unit) {
    TvFocusPill(
        modifier = if (focus != null) Modifier.focusRequester(focus) else Modifier,
        label = label,
        selected = selected,
        compact = true,
        leadingIcon = { tint -> Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp)) },
        onClick = onClick,
    )
}

/**
 * Focusable seek bar. Left and Right seek ten seconds; holding the key keeps seeking. The bar is
 * drawn from the playback clock in the draw phase, so it never recomposes while playing. It rests
 * while the controls are not [shown].
 */
@Composable
private fun TvSeekBar(
    fallbackDurationMs: Long,
    shown: Boolean,
    downFocus: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val rawClock = rememberPlaybackClock(if (TvPerf.lowEnd) 1_000L else 500L, shown)
    // Before the player has prepared the track its duration is unknown; the catalog length is shown.
    val clock = remember(rawClock, fallbackDurationMs) {
        androidx.compose.runtime.derivedStateOf {
            val c = rawClock.value
            if (c.durationMs > 0L) c else c.copy(durationMs = fallbackDurationMs)
        }
    }
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val currentSongId = SongPlayer.currentState()?.songId?.value ?: 0
    var pendingMs by remember(currentSongId) { mutableStateOf<Long?>(null) }
    val accent = TvColors.accent()

    LaunchedEffect(pendingMs, currentSongId) {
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
                // The knob, 9 dp around the end of the line, reaches past the bar at both ends of a song.
                .redrawnAlone(room = 9.dp)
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
            val elapsed by remember(clock) { derivedStateOf { formatTvClock(pendingMs ?: clock.value.positionMs) } }
            val left by remember(clock) {
                derivedStateOf {
                    val c = clock.value
                    if (c.durationMs > 0L) "-" + formatTvClock((c.durationMs - (pendingMs ?: c.positionMs)).coerceAtLeast(0L)) else "0:00"
                }
            }
            Text(
                elapsed,
                modifier = Modifier.redrawnAlone(),
                color = Color.White.copy(alpha = 0.85f),
                fontFamily = AppSans,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                left,
                modifier = Modifier.redrawnAlone(),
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
    currentIndex: Int,
    isPlaying: Boolean,
    focus: FocusRequester,
    onSelectIndex: (Int) -> Unit,
) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0))
    Column(modifier = Modifier.fillMaxSize()) {
        TvPanelTitle("Queue")
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f),
        ) {
            itemsIndexed(queue, key = { idx, s -> "q:$idx:${s.id}" }) { idx, song ->
                // The selected copy counts when the queue holds the playing song more than once.
                val active = idx == currentIndex
                TvFocusableSurface(
                    onClick = { onSelectIndex(idx) },
                    shape = RoundedCornerShape(8.dp),
                    containerColor = if (active) Color.White.copy(alpha = 0.10f) else Color.Transparent,
                    focusedContainerColor = Color.White.copy(alpha = 0.18f),
                    focusedScale = 1.02f,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (idx == currentIndex.coerceAtLeast(0)) Modifier.focusRequester(focus) else Modifier),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TvImage(model = song.coverUri, size = 40.dp, shape = RoundedCornerShape(4.dp), modifier = Modifier.size(40.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = Lang.name(song.title),
                                color = if (active) TvColors.accent() else Color.White,
                                fontFamily = AppSans,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = Lang.name(song.singer),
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
    url: String?,
    onGoToArtist: () -> Unit,
    onGoToAlbum: () -> Unit,
    onGoToShow: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TvPanelTitle("About this track")
        Text(Lang.name(title), color = Color.White, fontFamily = AppSans, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(Lang.name(artist), color = Color.White.copy(alpha = 0.72f), fontFamily = AppSans, fontSize = 14.sp)
        // An episode names its show as the artist and as the album.
        if (album.isNotBlank() && EpisodeNow.episodeId(url) == null) {
            Text(Lang.name(album), color = Color.White.copy(alpha = 0.6f), fontFamily = AppSans, fontSize = 14.sp)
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
        TvPagesOfSong(url, album, Modifier.focusRequester(focus), onGoToArtist, onGoToAlbum, onGoToShow)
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
                TvDialogActionRow(Lang.format("Play on {}", phone.phoneName)) {
                    feedback = Lang.format("Moving playback to {}…", phone.phoneName)
                    com.music.spotui.tvsync.TvPhoneLink.handoffToPhone(context) { ok ->
                        feedback = if (ok) Lang.format("Playing on {}", phone.phoneName) else Lang.format("{} is not reachable on Wi-Fi", phone.phoneName)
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
                itemsIndexed(devices, key = { _, d -> d.deviceId }) { index, dev ->
                    // Without a paired phone the first device is the panel's first control.
                    Box(if (phone == null && index == 0) Modifier.focusRequester(focus) else Modifier) {
                        TvDialogActionRow("${dev.name} (${dev.deviceType})") {
                            // The transfer is a network request, so it runs off the main thread; on
                            // success this TV stops playing, as the phone does when it hands over.
                            feedback = Lang.format("Moving playback to {}…", dev.name)
                            val position = com.music.spotui.podcast.InsertedAds.toCatalogMs(SongPlayer.getCurrentPosition())
                            transferScope.launch {
                                val res = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    ConnectManager.transferToRemote(dev.deviceId, currentTrackId, position)
                                }
                                if (res.isSuccess && SongPlayer.playsOrWaits()) SongPlayer.pause()
                                feedback = if (res.isSuccess) Lang.format("Playing on {}", dev.name) else res.message.ifBlank { Lang.format("Couldn't reach {}", dev.name) }
                            }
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

/**
 * Shows the content at [fraction] of its height and as faint as that, keeping it composed and
 * focusable. The fraction is read when the content is laid out and drawn, so a fold does not build
 * the page again in every frame.
 */
private fun Modifier.foldTo(fraction: State<Float>): Modifier = this
    .graphicsLayer {
        alpha = fraction.value
        // Clipping only while folding: fully shown, focus rings and focus scaling may extend past
        // the row and must not be cut off.
        clip = fraction.value < 1f
    }
    .layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        val height = (placeable.height * fraction.value.coerceIn(0f, 1f)).toInt()
        layout(placeable.width, height) { placeable.place(0, 0) }
    }
