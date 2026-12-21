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

package com.music.spotui.ui.components

import com.music.spotui.update.canCancel
import com.music.spotui.update.message
import com.music.spotui.update.playbackStatusAccent

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import com.music.spotui.vibes.Art
import com.music.spotui.vibes.ButtonStyle
import com.music.spotui.vibes.Skip
import com.music.spotui.vibes.VibeDecor
import com.music.spotui.vibes.Vibes
import com.music.spotui.vibes.drawFace
import com.music.spotui.vibes.glyphColor
import com.music.spotui.vibes.likeBurst
import com.music.spotui.vibes.miniFace
import com.music.spotui.vibes.rememberArtMotion
import com.music.spotui.vibes.rememberFaceClock
import com.music.spotui.vibes.rememberFaceColors
import com.music.spotui.vibes.rememberLikeBurst
import com.music.spotui.vibes.snowcap
import com.music.spotui.vibes.vibePress
import com.music.spotui.vibes.vinylGrooves
import com.music.spotui.vibes.vinylSpin
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.R
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.DjUi
import com.music.spotui.stream.Controls
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import kotlin.math.min

/**
 * Glide request change for the mini player's background glow. The cover is requested at 12x12
 * pixels on all Android versions; drawn scaled up with bilinear filtering it produces the same
 * soft color ambience without running a live GPU RenderEffect blur pass.
 */
private val MINI_AMBIENCE_TRANSFORM:
    (com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable>) -> com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> =
    { request -> request.override(12, 12) }

@Composable
fun Loader() {
    Column(
        LookUi.bgd(
            Modifier.fillMaxSize(),
            Color(AppBackground.toArgb()).value.toLong(),
            null,
            2,
            null,
        ) as Modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator(
            modifier = Modifier
                .size(45.dp),
            color = AppPalette
        )
    }

}

/** Delay before showing the loading spinner and "Loading playback" badge so fast starts stay seamless. */
internal const val PLAYBACK_LOADING_DELAY_MS = 500L

/**
 * Delays showing a playback loading indicator by [delayMs]. Returns false whenever [loading]
 * clears before the delay elapses or [resetKey] changes to another track.
 */
@Composable
internal fun rememberDelayedPlaybackLoading(
    loading: Boolean,
    resetKey: Any?,
    delayMs: Long = PLAYBACK_LOADING_DELAY_MS,
): Boolean {
    var visible by remember(resetKey) { mutableStateOf(false) }
    LaunchedEffect(loading, resetKey, delayMs) {
        if (!loading) {
            visible = false
        } else {
            kotlinx.coroutines.delay(delayMs)
            visible = true
        }
    }
    return loading && visible
}

/**
 * Renders the transport control's play, pause and cancellable loading states. [starting] shows
 * pause as soon as a start is asked for, before the delayed [loading] ring appears; [waiting]
 * selects the ring for a wait for a connection.
 */
@Composable
internal fun PlaybackTransportGlyph(
    loading: Boolean,
    playing: Boolean,
    tint: Color,
    size: Dp,
    stroke: Dp,
    starting: Boolean = false,
    waiting: Boolean = false,
) {
    // The change between play and pause follows the animation chosen in Vibes.
    com.music.spotui.vibes.VibeTransportGlyph(
        loading = loading,
        playing = playing,
        tint = tint,
        size = size,
        stroke = stroke,
        starting = starting,
        waiting = waiting,
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun MiniPlayer(navController: NavHostController) {
    val miniPlayerViewModel : PlayerViewModel = hiltViewModel()
    val songTitle = miniPlayerViewModel.currentSongTitle.value
    val songSinger = miniPlayerViewModel.currentSongSinger.value
    val songCoverUri = miniPlayerViewModel.currentSongCoverUri.value
    val songPlayingState = miniPlayerViewModel.currentSongPlayingState.value
    val songId = miniPlayerViewModel.currentSongId.value
    // While a paired TV plays, the phone shows the TV as the output and never a loading spinner.
    val tvOutput by com.music.spotui.tvsync.TvCast.activeName.collectAsState()
    val connectionWait by SongPlayer.connectionWait.collectAsState()
    val waiting = tvOutput == null && connectionWait != SongPlayer.ConnectionWait.NONE
    var bufferingOrLoading by remember(songId) { mutableStateOf(SongPlayer.isBufferingOrLoading()) }
    var rebuffering by remember(songId) { mutableStateOf(SongPlayer.isRebuffering()) }
    val vmPreparing = miniPlayerViewModel.currentSongPreparingState.value
    LaunchedEffect(vmPreparing, songId) {
        if (!vmPreparing) {
            bufferingOrLoading = SongPlayer.isBufferingOrLoading()
            rebuffering = SongPlayer.isRebuffering()
        }
    }
    val rawSongPreparing = (vmPreparing || bufferingOrLoading) && tvOutput == null && !waiting
    val songPreparing = rememberDelayedPlaybackLoading(rawSongPreparing, resetKey = songId)
    val showSpinner = songPreparing || (waiting && connectionWait.canCancel)
    val statusMessage = connectionWait.message(rebuffering && songPreparing)
        ?: if (songPreparing) "Loading playback" else null
    LaunchedEffect(waiting) {
        if (waiting) {
            bufferingOrLoading = false
            rebuffering = false
        }
    }

    val currentRoute = navController.currentBackStackEntry?.destination?.route

    // Extrapolate playback progress locally from the last player anchor and invalidate only the
    // progress strip's DrawModifierNode on each tick (no per-second SongPlayer reads and no
    // Compose snapshot writes). Drift and buffering are re-checked on state changes or every 8 s.
    val progressClock = rememberSyncedProgressClock(
        playing = songPlayingState,
        songId = songId,
        preparing = rawSongPreparing,
        resyncKey = currentRoute,
        onDriftResync = {
            val nextBuffering = SongPlayer.isBufferingOrLoading()
            if (bufferingOrLoading != nextBuffering) bufferingOrLoading = nextBuffering
            val nextRebuffering = SongPlayer.isRebuffering()
            if (rebuffering != nextRebuffering) rebuffering = nextRebuffering
        },
    )

    val context = LocalContext.current

    var darkVibrantColor by remember {
        mutableStateOf(Color(GridBackground.toArgb()))
    }
    // Vibes: snow on the card, a bouncing or spinning cover, the play button face and the like burst.
    val vibe = Vibes.current
    val vibeFx = Vibes.effective
    val miniDensity = LocalDensity.current
    val snowDecor = remember(miniDensity) { VibeDecor(miniDensity.density) }
    val coverPop = remember { Animatable(1f) }
    val lastCoverSong = remember { arrayOf<Any?>(songId) }
    LaunchedEffect(songId) {
        if (lastCoverSong[0] == songId) return@LaunchedEffect
        lastCoverSong[0] = songId
        if (Vibes.current.skip == Skip.INSTANT) return@LaunchedEffect
        coverPop.snapTo(0.72f)
        coverPop.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 420f))
    }
    val miniSpin = if (vibe.art == Art.VINYL) rememberArtMotion(songPlayingState, frameMs = 33L) else null
    LaunchedEffect(songCoverUri) {
        Palette().extractTintColor(context = context, songCoverUri) { color ->
            darkVibrantColor = color
        }
    }

    var isLiked by remember {
        mutableStateOf(false)
    }
    val likeState = miniPlayerViewModel.likeState.value
    LaunchedEffect(likeState, songId) {
        isLiked = isSongLiked(context, songId.toString())
    }
    val miniConnectivityVersion = com.music.spotui.stream.PlaybackOfflineSignal.currentVersion()
    // The cover model checks the artwork store on disk, so it is worked out once per cover and
    // connection change instead of on every composition; an equal model also keeps Glide from
    // restarting the request.
    val miniArtModel = remember(songCoverUri, miniConnectivityVersion) {
        com.music.spotui.stream.PlaybackArtwork.model(songCoverUri, null)
    }
    LaunchedEffect(songId, songCoverUri, miniConnectivityVersion) {
        if (songCoverUri.isBlank() && songTitle.isNotBlank()) {
            val state = SongPlayer.currentState()
            if (state != null) {
                val track = miniPlayerViewModel.queue.value.firstOrNull { it.id == songId }
                val sid = com.music.spotui.di.ArtworkBackfill.extractSpotifyTrackId(track)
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
    var showSavedIn by remember { mutableStateOf(false) }
    if (showSavedIn) {
        val currentTrack = miniPlayerViewModel.queue.value.firstOrNull { it.id == songId }
        if (currentTrack != null) {
            SavedInSheet(
                song = currentTrack,
                context = context,
                onDismiss = { showSavedIn = false },
                onLikedChanged = {
                    isLiked = it
                    miniPlayerViewModel.updateLikeState(!likeState)
                },
            )
        }
    }

    // While a vibe effect is on, the AI DJ's border, tint and badge take the vibe's colours. They
    // are set before the tint below is read, so the first frame already uses them.
    val djVibe = remember(vibeFx) { com.music.spotui.vibes.VibeAccent.colours(vibeFx) }
    DjUi.setMiniVibe(djVibe)
    val shape = LookUi.miniShape(LookUi.round(10f)) as Shape
    val fill = LookUi.miniFill(GridBackground.value.toLong())
    val overlayBg = ZiroBackground
    val overlayTint = Color(LookUi.cover(DjUi.miniTint(darkVibrantColor.value.toLong())))
    val overlay = remember(overlayBg, overlayTint) {
        LookUi.miniOverlay(
            Brush.horizontalGradient(
                listOf(
                    overlayBg.copy(alpha = 0.88f),
                    overlayTint.copy(alpha = 0.62f),
                    overlayBg.copy(alpha = 0.82f),
                ),
            ),
        ) as Brush
    }
    val miniModifier = LookUi.mini(
        Controls.mini(
            Modifier
                .padding(
                    start = LookUi.miniSide(13f).dp,
                    top = 0.dp,
                    end = LookUi.miniSide(13f).dp,
                    bottom = LookUi.miniBottom(8f).dp,
                )
                .fillMaxWidth()
                .height(LookUi.miniHeight(56f).dp),
        ),
    ) as Modifier

    // Snow follows the mini player's own corners, so it fits round, pill and square players.
    val cappedModifier = if (vibeFx.snowcap) {
        miniModifier.snowcap(snowDecor, 3) { w, h -> LookUi.miniCornerPx(w, h, miniDensity.density) }
    } else {
        miniModifier
    }
    // The AI DJ's live border comes after the snow in the chain, so the snow is drawn over it.
    val framedModifier = DjUi.miniOuter(cappedModifier) as Modifier
    Box(
        modifier = LookUi.bgd(
            framedModifier.clip(shape),
            fill,
            null,
            2,
            null,
        ) as Modifier,
    ) {
        if (songCoverUri.isNotBlank()) {
            GlideImage(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = LookUi.miniArt(0.3f)
                        scaleX = 1.25f
                        scaleY = 1.25f
                        // The layer holds one image, so its alpha is applied to that draw
                        // directly; an offscreen pass would give the same pixels at extra cost.
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
                model = miniArtModel,
                requestBuilderTransform = MINI_AMBIENCE_TRANSFORM,
                contentScale = ContentScale.Crop,
                contentDescription = "",
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(overlay),
        )


        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = LookUi.miniInset(9f).dp,
                    vertical = 0.dp,
                ),
        ) {
            Row(horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(LookUi.miniRow(52f).dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        navController.navigate(Routes.Player.route)
                    }
            ) {

                Row(horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .clipToBounds()
                ) {
                    // While the music video plays, its picture covers the artwork here too, as in BitChord's mini player.
                    val miniVideo = com.music.spotui.video.MusicVideoMode.active
                        ?.takeIf { it.showsPicture && it.query == SongPlayer.currentRequest }
                    Box(contentAlignment = Alignment.Center) {
                        ResilientArtworkImage(
                            url = songCoverUri,
                            modifier = DjUi.miniBadge(
                                Modifier
                                    .size(40.dp)
                                    .graphicsLayer {
                                        scaleX = coverPop.value
                                        scaleY = coverPop.value
                                    }
                                    .let { cover ->
                                        if (miniSpin != null) {
                                            cover.vinylSpin(miniSpin).clip(CircleShape).vinylGrooves()
                                        } else {
                                            cover.clip(LookUi.round(6f))
                                        }
                                    },
                            ) as Modifier,
                            highRes = false,
                            compact = true,
                            contentDescription = "",
                        )
                        if (miniVideo != null) {
                            com.music.spotui.ui.screens.MusicVideoSurface(
                                priority = com.music.spotui.video.MusicVideoEngine.PRIORITY_MINI,
                                modifier = Modifier.size(40.dp).clip(LookUi.round(6f)),
                                crop = true,
                                spinner = false,
                            )
                        }
                    }
                    // The shipped mini player leaves 10 dp between the artwork and the title column.
                    Spacer(modifier = Modifier.width(10.dp))
                    // The title and artist are one accessibility node, as in the shipped mini player.
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .semantics(mergeDescendants = true) {}
                    ) {
                        // A connected Connect plugin may supply its own title and artist views.
                        // Without one, the plain title and artist text below is shown.
                        val connectTitle = remember(songTitle) {
                            ProviderBridge.current().miniConnectTitle(context, songTitle)
                        }
                        val connectArtist = remember(songSinger) {
                            ProviderBridge.current().miniConnectArtist(context, songSinger)
                        }
                        // Without a Connect plugin, the title and artist are drawn in the
                        // platform sans-serif (not the app's Montserrat), without letter
                        // spacing, and scroll when they do not fit, as the shipped mini
                        // player does. A generic family is set explicitly so the Look font
                        // hook leaves these two lines unchanged.
                        if (connectTitle != null) {
                            AndroidView(factory = { connectTitle }, modifier = Modifier.fillMaxWidth())
                        } else {
                            Text(
                                text = songTitle,
                                color = ZiroTextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.SansSerif,
                                letterSpacing = 0.sp,
                                lineHeight = 19.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.basicMarquee(iterations = if (songPlayingState) 3 else 0),
                            )
                        }
                        if (tvOutput != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_devices),
                                    tint = Color(0xFF1ED760),
                                    modifier = Modifier.size(12.dp),
                                    contentDescription = null,
                                )
                                Text(
                                    text = tvOutput.orEmpty(),
                                    color = Color(0xFF1ED760),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.SansSerif,
                                    letterSpacing = 0.sp,
                                    lineHeight = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                        } else {
                            val statusTint = playbackStatusAccent(connectionWait, rebuffering && songPreparing, AppPalette)
                            AnimatedContent(
                                targetState = statusMessage,
                                transitionSpec = {
                                    (fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 3 }) togetherWith
                                        fadeOut(tween(100))
                                },
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                label = "Playback status",
                            ) { message ->
                                if (message == null && connectArtist != null) {
                                    AndroidView(factory = { connectArtist }, modifier = Modifier.fillMaxWidth())
                                } else if (message != null) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        com.music.spotui.vibes.PulsingStatusDot(statusTint, pulsing = songPreparing || (waiting && connectionWait.canCancel))
                                        Text(
                                            text = com.music.spotui.stream.Lang.t(message),
                                            color = statusTint,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            fontFamily = FontFamily.SansSerif,
                                            letterSpacing = 0.sp,
                                            lineHeight = 15.sp,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                } else {
                                    Text(
                                        text = songSinger,
                                        color = ZiroTextSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        fontFamily = FontFamily.SansSerif,
                                        letterSpacing = 0.sp,
                                        lineHeight = 15.sp,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.basicMarquee(iterations = if (songPlayingState) 3 else 0),
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {

                    // Connect output glyph (core).
                    val connectIcon = remember {
                        com.music.spotui.connect.ConnectUi.miniIcon(
                            context,
                            ZiroTextPrimary.toArgb(),
                        )
                    }
                    AndroidView(factory = { connectIcon }, modifier = Modifier.size(22.dp))

                    // Plus = save; accent check = already saved. A second tap opens the
                    // "Saved in" sheet (Liked Songs + playlists) instead of unliking.
                    // A public-domain audiobook chapter and a song from the listener's own server are
                    // not catalog tracks, so they have nothing to save.
                    val currentTrack = miniPlayerViewModel.queue.value.firstOrNull { it.id == songId }
                    val savable = !com.music.spotui.audiobook.FreeAudiobooks.isChapter(currentTrack?.url) &&
                        !com.music.spotui.library.ServerLibrary.isServer(currentTrack?.url)
                    val miniBurst = rememberLikeBurst(isLiked, songId)
                    if (savable) Box(Modifier.likeBurst(miniBurst, AppPalette, ZiroRed, spread = 0.55f), contentAlignment = Alignment.Center) {
                    if (isLiked) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            tint = AppPalette,
                            modifier = Modifier
                                .size(22.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { showSavedIn = true },
                            contentDescription = "Saved",
                        )
                    } else {
                        Icon(
                            modifier = Modifier
                                .size(22.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    // This branch adds the song, so the target is true. The add
                                    // is shown only after Spotify confirms it.
                                    com.music.spotui.data.api.SpotifySync.setLiked(
                                        context, songId, currentTrack?.spotifyTrackId.orEmpty(), true) { ok ->
                                        if (ok) miniPlayerViewModel.updateLikeState(!likeState)
                                    }
                                },
                            painter = painterResource(id = R.drawable.ic_add),
                            tint = ZiroTextPrimary.copy(
                                alpha = if (com.music.spotui.data.api.SpotifySync.isLikePending(songId.toString())) 0.4f else 1f,
                            ),
                            contentDescription = "Add",
                        )
                    }
                    }

                    val transportLabel = com.music.spotui.stream.Lang.t(when {
                        waiting && connectionWait.canCancel -> "Cancel automatic resume"
                        waiting -> "Retry playback"
                        songPreparing -> "Cancel loading"
                        songPlayingState -> "Pause"
                        else -> "Play"
                    })
                    val miniSource = remember { MutableInteractionSource() }
                    val miniFace = vibe.button.miniFace()
                    val faceColors = rememberFaceColors(darkVibrantColor)
                    val faceClock = rememberFaceClock(miniFace && songPlayingState &&
                        (vibe.button == ButtonStyle.DISCO || vibe.button == ButtonStyle.CANDY))
                    Box(
                        modifier = Modifier.size(32.dp)
                            .vibePress(miniSource, ring = if (vibe.button == ButtonStyle.NEON) faceColors.accent else ZiroTextPrimary)
                            .drawBehind {
                                if (miniFace) drawFace(vibe.button, faceColors, faceClock.value, if (songPlayingState) 1f else 0.35f, small = true)
                            }
                            .semantics { contentDescription = transportLabel }
                            .clickable(
                                interactionSource = miniSource,
                                indication = null,
                                role = Role.Button,
                            ) {
                                if (showSpinner || (songPlayingState && !waiting)) {
                                    SongPlayer.pause()
                                } else {
                                    SongPlayer.play()
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        PlaybackTransportGlyph(
                            loading = showSpinner,
                            playing = songPlayingState && !waiting,
                            tint = if (miniFace) glyphColor(vibe.button, faceColors) else ZiroTextPrimary,
                            size = if (miniFace) 16.dp else 24.dp,
                            stroke = 2.dp,
                            starting = rawSongPreparing,
                            waiting = waiting && !songPreparing,
                        )
                    }
                }


            }

            MiniProgress(
                progressProvider = { progressClock.fractionAt() },
                onProgressChange = { progressClock.setScrubFraction(it) },
                onSeekFinished = {
                    val targetMs = progressClock.commitSeek(progressClock.fractionAt())
                    SongPlayer.seekTo(targetMs)
                },
                drawSignal = progressClock.signal,
                onWidthPx = progressClock::recordWidthPx,
            )
        }
    }
}

/**
 * The mini player's progress bar. It reads [progressProvider] inside the draw phase so progress
 * ticks repaint the isolated layer directly without recomposing or re-measuring.
 */
@Composable
internal fun MiniProgress(
    progressProvider: () -> Float,
    onProgressChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    drawSignal: DrawInvalidationSignal? = null,
    onWidthPx: ((Float) -> Unit)? = null,
) {
    CustomSlider(
        valueProvider = progressProvider,
        onValueChange = onProgressChange,
        onValueChangeFinished = onSeekFinished,
        valueRange = 0f..1f,
        steps = 0,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        activeColor = AppPalette,
        inactiveColor = ZiroOutline.copy(alpha = 0.58f),
        drawSignal = drawSignal,
        onWidthPx = onWidthPx,
    )
}



/**
 * A bar that follows the finger horizontally. The track is drawn on a canvas:
 * an inactive line across the width, an active line up to the played fraction,
 * and a small dot only while dragging.
 */
@Composable
fun CustomSlider(
    modifier: Modifier = Modifier,
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    activeColor: Color = AppPalette,
    inactiveColor: Color = ZiroOutline.copy(alpha = 0.58f),
) {
    CustomSlider(
        modifier = modifier,
        valueProvider = { value },
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = valueRange,
        steps = steps,
        activeColor = activeColor,
        inactiveColor = inactiveColor,
    )
}

/** Draw-phase variant of [CustomSlider] that reads [valueProvider] inside the draw pass. */
@Composable
fun CustomSlider(
    modifier: Modifier = Modifier,
    valueProvider: () -> Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit = {},
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    activeColor: Color = AppPalette,
    inactiveColor: Color = ZiroOutline.copy(alpha = 0.58f),
) {
    CustomSlider(
        modifier = modifier,
        valueProvider = valueProvider,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        valueRange = valueRange,
        steps = steps,
        activeColor = activeColor,
        inactiveColor = inactiveColor,
        drawSignal = null,
        onWidthPx = null,
    )
}

@Composable
private fun CustomSlider(
    modifier: Modifier = Modifier,
    valueProvider: () -> Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    activeColor: Color,
    inactiveColor: Color,
    drawSignal: DrawInvalidationSignal?,
    onWidthPx: ((Float) -> Unit)?,
) {
    val draggingState = remember { mutableStateOf(false) }
    val span = valueRange.endInclusive - valueRange.start
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)

    // Single non-zero-height node in its own display-list layer: progress ticks read valueProvider
    // strictly inside the draw pass, so nothing recomposes or re-measures and dirty bounds stay tight.
    Spacer(
        modifier = modifier
            .height(4.dp)
            .graphicsLayer()
            .pointerInput(valueRange) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fun updateFromX(x: Float) {
                        val fraction = (x / size.width.toFloat()).coerceIn(0f, 1f)
                        currentOnValueChange(valueRange.start + fraction * span)
                    }
                    down.consume()
                    draggingState.value = true
                    updateFromX(down.position.x)
                    drag(down.id) { change ->
                        change.consume()
                        updateFromX(change.position.x)
                    }
                    draggingState.value = false
                    currentOnValueChangeFinished()
                }
            }
            .drawBehindOptionalSignal(drawSignal) {
                onWidthPx?.invoke(size.width)
                val fraction = ((valueProvider() - valueRange.start) / span).coerceIn(0f, 1f)
                val y = min(0.75.dp.toPx(), size.height)
                val x = size.width * fraction
                drawLine(
                    color = inactiveColor,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 0.65.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = activeColor,
                    start = Offset(0f, y),
                    end = Offset(x, y),
                    strokeWidth = 0.85.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                if (draggingState.value) {
                    drawCircle(
                        color = activeColor,
                        radius = 1.5.dp.toPx(),
                        center = Offset(x, y),
                    )
                }
            },
    )
}


@Composable
fun Snackbar(showMessage : String) {
    Box(
        modifier = LookUi.bgd(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(LookUi.round(4f)),
            Color.White.value.toLong(),
            null,
            2,
            null,
        ) as Modifier,
        contentAlignment = Alignment.Center
    ){
        Text(
            fontWeight = FontWeight.W500,
            fontSize = 14.sp,
            color = Color.Black,
            text = showMessage
        )
    }
}
