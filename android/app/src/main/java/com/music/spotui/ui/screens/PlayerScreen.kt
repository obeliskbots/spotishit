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

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.NavController
import com.music.spotui.cache.BackgroundBudget
import com.music.spotui.di.ArtworkBackfill
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.dj.DjPlayerViews
import com.music.spotui.library.ServerLibrary
import com.music.spotui.lyrics.SpicyLyrics
import com.music.spotui.meaning.MeaningSheet
import com.music.spotui.meaning.SongMeanings
import com.music.spotui.nerd.NerdStatsPanel
import com.music.spotui.nerd.NerdStatsState
import com.music.spotui.orpheon.OrpheonTracks
import com.music.spotui.play.LikeBus
import com.music.spotui.podcast.EpisodePages
import com.music.spotui.podcast.PodcastExtras
import com.music.spotui.podcast.npv.ChaptersPill
import com.music.spotui.podcast.npv.EpisodeCards
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.stream.NowArtwork
import com.music.spotui.stream.NowLayout
import com.music.spotui.stream.PlaybackOfflineSignal
import com.music.spotui.stream.PlaybackStart
import com.music.spotui.ui.components.LocalSheetCover
import com.music.spotui.ui.components.SaveSheet
import com.music.spotui.ui.components.buttonNavigationPadding
import com.music.spotui.ui.components.rememberSettledFlingBehavior
import com.music.spotui.ui.extensions.OrpheonPlayerButtons
import com.music.spotui.ui.extensions.OrpheonTrackInfoBlocks
import com.music.spotui.ui.navigation.SongPages
import com.music.spotui.ui.navigation.audiobookRoute
import com.music.spotui.ui.navigation.localArtistRoute
import com.music.spotui.ui.nowplaying.NowPlayingPane
import com.music.spotui.ui.nowplaying.PageBehind
import com.music.spotui.ui.nowplaying.PlayerCardsWidth
import com.music.spotui.ui.nowplaying.WideControls
import com.music.spotui.ui.nowplaying.WideCoverSize
import com.music.spotui.ui.nowplaying.aboveGestureHandle
import com.music.spotui.ui.nowplaying.offGestureHandle
import com.music.spotui.ui.nowplaying.rememberLyricsOpen
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.windowLayout
import com.music.spotui.update.LocalNoticePill
import com.music.spotui.update.NoticePill
import com.music.spotui.vibes.CustomizeMode
import com.music.spotui.vibes.Part
import com.music.spotui.vibes.customizePart
import com.music.spotui.vibes.rememberStageFling
import com.music.spotui.vibes.roomUnderDecor
import com.music.spotui.video.MusicVideoMode
import kotlinx.coroutines.launch

/** Screens shorter than this (in dp) use the compact Now Playing layout with larger artwork. */
private const val COMPACT_PLAYER_HEIGHT_DP = 700

/** How much room the window gives Now Playing. */
@Immutable
internal data class PlayerRoom(
    val wide: Boolean,
    /**
     * Short screens (for example 480x800 phones) give the artwork the height that the fixed
     * controls block would otherwise leave empty: the controls take only the height they need
     * and the artwork keeps less padding. Taller screens keep the original layout.
     */
    val compact: Boolean,
    /** A window too low for the cover above the controls has them side by side. */
    val sideBySide: Boolean,
) {
    /** The largest cover, with the space around it. */
    val cover: Dp get() = if (wide) WideCoverSize else 385.dp
    val coverPadding: Dp get() = if (compact) 4.dp else 20.dp
}

@Composable
private fun playerRoom(): PlayerRoom {
    val window = windowLayout()
    return PlayerRoom(window.wide, LocalConfiguration.current.screenHeightDp < COMPACT_PLAYER_HEIGHT_DP, window.lowLandscape)
}

/** The lines the listener can switch on and off in the menu of Now Playing or in Settings > Appearance > Now Playing layout. */
private class PlayerLines {
    /** The lyrics under the cover, off until they are switched on. */
    var lyrics by mutableStateOf(NowLayout.showsLyricLine())

    /** The coloured line under the artist that names the source and audio quality, on until it is hidden. */
    var source by mutableStateOf(NowLayout.showsSource())
}

/** Now Playing: the page of the song that plays, over the whole window or [inPane] beside another page. */
@Composable
internal fun PlayerScreen(navController: NavController, canvas: CanvasPreload, inPane: Boolean = false) {
    val player: PlayerViewModel = hiltViewModel()
    val context = LocalContext.current
    val room = playerRoom()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val song = rememberPlayerSong(player)
    val isLiked = remember(song.id) { mutableStateOf(LikeBus.expect(context, song.id.toString())) }.also { LikeBus.bind(it) }
    // Whether full-screen lyrics are open is part of the saved state, so the screen can be released
    // while the app is hidden and comes back with the lyrics open. The lyrics follow the playback
    // position and hold no other state of their own.
    val lyricsOpen = rememberLyricsOpen(inPane)
    val seekRowShown = remember { mutableStateOf(false) }
    val playback = remember { PlayerPlayback(player) }
    val progress = remember(song.id) { SongProgress() }
    val coverColour = rememberCoverColour(player, song.cover)
    LaunchedEffect(song.episodeId) {
        if (song.episodeId != null) EpisodeNow.show(context, song.episodeId)
    }
    // Read again whenever Now Playing comes back to the front, and set at once by the menu.
    val lines = remember(resumed) { PlayerLines() }
    var showMenu by remember { mutableStateOf(false) }
    if (showMenu) PlayerOptionsSheet(
        navController = navController,
        playerViewModel = player,
        context = context,
        isLiked = isLiked,
        lyricLineShown = lines.lyrics,
        onLyricLineChanged = { lines.lyrics = it },
        sourceLineShown = lines.source,
        onSourceLineChanged = { lines.source = it },
        onDismiss = { showMenu = false },
    )
    // The music video of the playing song while video mode is on (see MusicVideoMode), switched
    // from the Now Playing menu.
    val video = MusicVideoMode.active?.takeIf { song.trackId.isNotBlank() && it.trackId == song.trackId }
    // The picture shows while the video's sound starts, plays and blends back to the song.
    val videoOn = showsVideoFor(video, song.trackId, playback.request)
    val look = remember { LastLook() }
    val afterCanvas = remember(song.id) { look.canvas }
    val covers = rememberPlayerCovers(player, song, isLiked, afterCanvas)
    // Prewarm only the single next track in the queue and preload 640 px artwork for current and next.
    LaunchedEffect(song.id, song.cover, song.queue) {
        val next = if (song.row >= 0) song.queue.getOrNull(song.row + 1) else null
        NowArtwork.preload(context, song.cover, next?.coverUri)
        if (song.row >= 0) PlaybackStart.next(context, song.queue, song.id)
    }
    FollowPlayback(player, song.id, playback, progress)
    FillMissingCover(song)
    val lowEndDevice = remember { BackgroundBudget.lowEndDevice(context) }
    val captions = song.episode?.transcript?.takeIf { it.spoken.isNotEmpty() && PodcastExtras.showCaptions(context) }
    val stage = rememberCanvasStage(
        canvas, song.id, videoOn, captioned = captions != null, lyricsOpen, resumed, lowEndDevice, look, afterCanvas,
    )
    val ground = rememberPlayerGround(coverColour)
    val leave = { if (inPane) NowPlayingPane.close() else navController.navigateUp() }
    val pull = rememberPlayerPull(
        enabled = !CustomizeMode.open,
        opening = if (inPane) NowPlayingPane.openings else 0,
        below = remember(inPane, navController) { if (inPane) PageBelow.Present else PageBehind.of(navController) },
        close = leave,
    )
    Box(Modifier.fillMaxSize().pulledBy(pull).customizePart(Part.BACKDROP).then(ground.still)) {
        PlayerLayers(stage, ground, song.cover, room.wide, inPane, lowEndDevice, alone = resumed && !videoOn)
        // The bottom row (device, share, queue) stays above the navigation buttons when the phone
        // uses three-button navigation. With gesture navigation the tappable inset is zero, so the
        // layout keeps reaching the bottom edge under the gesture handle.
        Box(Modifier.fillMaxSize().besideSystemBars()) {
            PlayerList(
                room, pull, lyricsOpen,
                topBar = { compact ->
                    PlayerTopBar(
                        navController,
                        onClose = { if (inPane) leave() else pull.leave() },
                        onUncover = { if (inPane) NowPlayingPane.uncover() else leave() },
                        resizable = inPane,
                        onMenuClick = { showMenu = true },
                        contextName = player.currentSongAlbum.value,
                        track = song.track,
                        compact = compact,
                        topRoom = roomUnderDecor(),
                        podcastShow = song.episode?.show,
                        podcast = song.episodeId != null,
                        audiobook = song.book,
                    )
                },
                artwork = { place ->
                    val seen = !lyricsOpen.value && lifecycle.isAtLeast(Lifecycle.State.STARTED) && !CustomizeMode.open
                    PlayerArtwork(
                        player, song, covers, coverColour, room, stage.cover, stage.coverAlpha,
                        picture = video.takeIf { videoOn && seen }, captions, place,
                    )
                },
                controls = {
                    song.episode?.chapters?.takeIf { it.isNotEmpty() }?.let { chapters ->
                        ChaptersPill(chapters, Modifier.align(Alignment.Start).padding(start = 25.dp, top = 6.dp))
                    }
                    DjPlayerViews()
                    if (!song.spoken) {
                        // The lyrics strip follows the song's timeline, which a video with another timeline does not share.
                        val songTimeline = !videoOn || video?.sameTimeline != false
                        NowLyricStrip(
                            trackId = song.trackId,
                            title = song.title,
                            artist = song.singer,
                            album = song.album,
                            durationMs = song.durationMs,
                            playing = player.currentSongPlayingState.value,
                            enabled = lines.lyrics && songTimeline,
                            active = !lyricsOpen.value,
                            position = { activePositionMs() },
                            onOpen = { lyricsOpen.value = true },
                        )
                    }
                    ControlsBlock(room) {
                        SongTitle(player, navController, song, isLiked, progress, lines.source, smallCover = stage.look)
                        SongSeekBar(song, playback, progress, onShown = { seekRowShown.value = it })
                        if (!room.compact) Spacer(Modifier.padding(5.dp))
                        SongButtons(player, song, isLiked, playback, progress, coverColour, room.compact)
                    }
                    // Spotify-style bottom row: current audio device (Connect) on the left,
                    // share + queue on the right.
                    PlayerConnectRow(
                        navController = navController,
                        context = context,
                        currentTrack = song.track,
                        modifier = if (room.wide || room.sideBySide || room.compact) Modifier else Modifier.offGestureHandle(),
                    )
                },
                cards = { PlayerCards(navController, song, coverColour, onLyrics = { lyricsOpen.value = true }) },
            )
        }
        if (lyricsOpen.value) FullScreenLyrics(song, coverColour, onClose = { lyricsOpen.value = false })
        Box(Modifier.fillMaxSize().besideSystemBars()) {
            PlayerNoticeOnTop(Modifier.align(Alignment.TopCenter)) { lyricsOpen.value || !seekRowShown.value }
            if (NerdStatsState.visible) NerdStatsPanel { NerdStatsState.visible = false }
        }
        SongMeanings.request?.let { request -> MeaningSheet(request) { SongMeanings.close() } }
        // Close overlay sheets owned by Now Playing when leaving this screen.
        DisposableEffect(Unit) {
            onDispose {
                SongMeanings.close()
                NerdStatsState.visible = false
            }
        }
    }
}

/**
 * Backfill missing artwork when the current track arrived without a cover URL (for example,
 * history-seeded DJ tracks), retrying automatically if connectivity recovers.
 */
@Composable
private fun FillMissingCover(song: PlayerSong) {
    val context = LocalContext.current
    val connection = PlaybackOfflineSignal.currentVersion()
    LaunchedEffect(song.id, song.cover, connection) {
        if (song.cover.isNotBlank() || song.title.isBlank()) return@LaunchedEffect
        val state = SongPlayer.currentState() ?: return@LaunchedEffect
        ArtworkBackfill.resolveIfMissing(
            context = context,
            state = state,
            songId = song.id,
            spotifyTrackId = ArtworkBackfill.extractSpotifyTrackId(song.track),
            title = song.title,
            singer = song.singer,
        )
    }
}

/**
 * The scrolling page: the [topBar], the [artwork] and the [controls] fill the window, and the
 * [cards] follow below. On a short landscape screen the artwork stands beside the other two.
 */
@Composable
private fun PlayerList(
    room: PlayerRoom,
    pull: PlayerPull,
    lyricsOpen: State<Boolean>,
    topBar: @Composable (compact: Boolean) -> Unit,
    artwork: @Composable (Modifier) -> Unit,
    controls: @Composable ColumnScope.() -> Unit,
    cards: @Composable () -> Unit,
) {
    // A Now Playing card that opens near the bottom of the screen asks the list to scroll so
    // that what opened is visible (NowLayout.revealOnNextLayout).
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    DisposableEffect(state) {
        val reveal = java.util.function.IntConsumer { px -> scope.launch { state.animateScrollBy(px.toFloat()) } }
        NowLayout.setRevealer(reveal)
        onDispose { NowLayout.clearRevealer(reveal) }
    }
    LazyColumn(
        state = state,
        // Full-screen lyrics are drawn over this list and hide all of it, so it is not drawn
        // while they are open. It stays composed, which keeps its scroll position and the
        // inline lyrics card, and it is drawn again in the frame in which the lyrics close.
        modifier = Modifier.fillMaxSize().pullsDown(pull).drawWithContent { if (!lyricsOpen.value) drawContent() },
        horizontalAlignment = Alignment.CenterHorizontally,
        // The fling ends when the list looks still, so the next tap (for example on the
        // lyrics card's full-screen button) reaches the card instead of stopping the list.
        flingBehavior = rememberStageFling(rememberSettledFlingBehavior()),
    ) {
        item {
            if (room.sideBySide) {
                Row(Modifier.fillParentMaxHeight().fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    artwork(Modifier.weight(0.46f).fillMaxHeight().padding(start = 12.dp, top = 8.dp, bottom = 8.dp))
                    BoxWithConstraints(Modifier.weight(0.54f).fillMaxHeight()) {
                        val viewport = maxHeight
                        Column(
                            verticalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = viewport),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            topBar(true)
                            controls()
                        }
                    }
                }
            } else {
                WindowHighPage {
                    Column(
                        verticalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth().then(if (room.wide) Modifier.aboveGestureHandle() else Modifier),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        topBar(room.compact)
                        artwork(Modifier.weight(1f).fillMaxWidth())
                        if (room.wide) WideControls(controls) else controls()
                    }
                }
            }
        }
        item {
            Column(Modifier.widthIn(max = if (room.wide) PlayerCardsWidth else Dp.Unspecified)) { cards() }
        }
    }
}

/** The title, the seek bar and the buttons under each other. */
@Composable
private fun ControlsBlock(room: PlayerRoom, content: @Composable ColumnScope.() -> Unit) {
    Column(
        verticalArrangement = if (room.compact) Arrangement.spacedBy(2.dp) else Arrangement.SpaceBetween,
        modifier = if (room.compact) {
            Modifier.padding(0.dp, 0.dp, 0.dp, 6.dp)
        } else {
            // With a larger text size the block grows and the artwork gives way; at a
            // fixed height the row of buttons, measured last, was pressed flat.
            Modifier.heightIn(min = 300.dp).padding(0.dp, 0.dp, 0.dp, if (room.wide) 28.dp else 50.dp)
        },
        content = content,
    )
}

/** The title and the artist of [song], with what plays it and the save button. */
@Composable
private fun SongTitle(
    player: PlayerViewModel,
    navController: NavController,
    song: PlayerSong,
    isLiked: MutableState<Boolean>,
    progress: SongProgress,
    sourceShown: Boolean,
    smallCover: Boolean,
) {
    PlayerInfo(
        song.title, song.singer, song.id, LocalContext.current, isLiked,
        source = progress.source,
        sourceShown = sourceShown,
        quality = progress.quality,
        playing = player.currentSongPlayingState.value,
        // An episode's title opens its page and the line under it the show's.
        onTitleClick = song.episodeId?.let { { song.track?.let { EpisodePages.open(navController, it) } } },
        onArtistClick = {
            // A chapter's author line opens the book page; a song's opens the artist.
            if (SongPages.isPhoneFile(song.track?.url)) {
                navController.navigate(localArtistRoute(song.singer))
            } else if (song.episodeId != null) {
                player.goToShow(song.episodeId) { route -> navController.navigate(route) }
            } else if (song.book != null) {
                navController.navigate(audiobookRoute(song.book.id, song.book.title, song.book.author, song.book.cover))
            } else if (!song.chapter && !ServerLibrary.isServer(song.track?.url)) {
                player.goToArtist(song.trackId, song.singer) { route -> navController.navigate(route) }
            }
        },
        spotifyTrackId = song.trackId,
        saveSong = song.track?.takeIf { it.id == song.id } ?: song.queue.firstOrNull { it.id == song.id },
        savable = SaveSheet.canSave(song.track?.url),
        // While a Canvas video replaces the artwork, a small cover beside the title
        // keeps the release visible, as in the official app.
        coverUrl = song.cover,
        showCoverThumb = smallCover,
    )
}

/** The seek bar of [song] with its times and how its start gets on. */
@Composable
private fun SongSeekBar(song: PlayerSong, playback: PlayerPlayback, progress: SongProgress, onShown: (Boolean) -> Unit) {
    val loading = playback.starting && progress.loadingLong.value
    PlayerPlaybackProgress(
        position = progress.position,
        duration = progress.duration,
        playbackLoading = loading,
        playbackRebuffering = playback.rebuffering && loading,
        chapters = song.episode?.chapters.orEmpty(),
        onShown = onShown,
        onSeekFraction = { playback.seek(progress, it) },
    )
}

/** Play and pause with the buttons beside it. */
@Composable
private fun SongButtons(
    player: PlayerViewModel,
    song: PlayerSong,
    isLiked: MutableState<Boolean>,
    playback: PlayerPlayback,
    progress: SongProgress,
    colour: State<Color>,
    compact: Boolean,
) {
    val starting = playback.starting
    val loading = starting && progress.loadingLong.value
    PlayerFull(
        player.currentSongPlayingState.value,
        playback.spotifyPreparing && loading,
        playback.spotifyStarted,
        loading,
        SpotifyWebPlayer.canUseSpotifyShuffle,
        playback.shuffleMode,
        player, LocalContext.current, isLiked, player.shuffleState.value, player.trackRepeat.value, song.queue,
        compact = compact,
        coverColor = colour.value,
        episode = song.spoken,
        playbackStarting = starting,
    )
}

/** What follows below the controls: the lyrics and what extensions know of the song, or the cards of an episode. */
@Composable
private fun PlayerCards(navController: NavController, song: PlayerSong, colour: State<Color>, onLyrics: () -> Unit) {
    if (song.episodeId != null) {
        song.episode?.let { EpisodeCards(it, navController) }
        return
    }
    val context = LocalContext.current
    InlineLyrics(
        title = song.title,
        artist = song.singer,
        album = song.album,
        accentColor = colour.value,
        onExpand = onLyrics,
    )
    // Buttons and details that Orpheon extensions add for the playing song.
    val track = remember(song.track?.url) { song.track?.let { OrpheonTracks.forSong(context, it) } }
    OrpheonPlayerButtons(track, Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
    Box(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) { OrpheonTrackInfoBlocks(track, navController) }
}

/** The lyrics of [song] over the whole page. */
@Composable
private fun FullScreenLyrics(song: PlayerSong, colour: State<Color>, onClose: () -> Unit) {
    LyricsScreen(title = song.title, artist = song.singer, album = song.album, accentColor = colour.value, onClose = onClose)
    // Back closes the full screen lyrics and returns to Now Playing, as their close button does.
    // Sheets opened over the lyrics register their own handlers later and close first.
    BackHandler { if (!SpicyLyrics.back()) onClose() }
}

/**
 * Keeps clear of the status bar, and of the navigation buttons of a phone that has them. The full-screen lyrics
 * hide the status bar; its room stays, so Now Playing does not move beneath them or when they close.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Modifier.besideSystemBars(): Modifier =
    windowInsetsPadding(WindowInsets.statusBarsIgnoringVisibility).buttonNavigationPadding()

/**
 * Makes [page] as high as the list's window. In a window too low for its controls, such as a part of a split
 * screen, the page becomes higher instead, so the list scrolls to its last row; the artwork has no height left there.
 */
@Composable
private fun LazyItemScope.WindowHighPage(page: @Composable () -> Unit) {
    Layout({ Spacer(Modifier.fillParentMaxHeight()); page() }) { (window, controls), constraints ->
        val least = window.measure(constraints).height
        val placed = controls.measure(constraints.copy(minHeight = least, maxHeight = Constraints.Infinity))
        layout(placed.width, placed.height) { placed.place(0, 0) }
    }
}

/**
 * Draws the brief messages at the top while [away] says that the row between the times, their
 * usual place, is scrolled off or behind the full-screen lyrics.
 */
@Composable
private fun PlayerNoticeOnTop(modifier: Modifier, away: () -> Boolean) {
    val underSheet = LocalSheetCover.current?.open == true
    val spec = LocalNoticePill.current.briefSpec
    NoticePill(spec.takeIf { away() && !underSheet }, modifier.padding(horizontal = 16.dp, vertical = 6.dp), fromTop = true)
}
