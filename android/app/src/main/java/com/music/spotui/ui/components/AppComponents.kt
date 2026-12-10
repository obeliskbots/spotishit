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
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.DjUi
import com.music.spotui.lyrics.MiniPlayerDelay
import com.music.spotui.lyrics.SpicyPerformance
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
import kotlin.math.abs
import kotlin.coroutines.suspendCoroutine
import kotlin.math.cos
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

/** Renders the transport control's play, pause and cancellable loading states. */
@Composable
internal fun PlaybackTransportGlyph(
    loading: Boolean,
    playing: Boolean,
    tint: Color,
    size: Dp,
    stroke: Dp,
) {
    val icon = when {
        loading -> null
        playing -> R.drawable.ic_playing
        else -> R.drawable.play_svgrepo_com
    }
    AnimatedContent(
        targetState = icon,
        transitionSpec = { fadeIn(tween(170)) togetherWith fadeOut(tween(120)) },
        label = "Playback control",
    ) { image ->
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            if (image == null) {
                CircularProgressIndicator(
                    modifier = Modifier.fillMaxSize(),
                    color = tint,
                    trackColor = tint.copy(alpha = 0.15f),
                    strokeWidth = stroke,
                )
                Box(Modifier.size(size / 4).background(tint, RoundedCornerShape(1.dp)))
            } else {
                Icon(painterResource(image), contentDescription = null, modifier = Modifier.fillMaxSize(), tint = tint)
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun MiniPlayer(navController: NavHostController) {
    val miniPlayerViewModel : PlayerViewModel = hiltViewModel()
    val songTitle = miniPlayerViewModel.currentSongTitle.value
    val songSinger = miniPlayerViewModel.currentSongSinger.value
    val songCoverUri = miniPlayerViewModel.currentSongCoverUri.value
    var songPlayingState = miniPlayerViewModel.currentSongPlayingState.value
    val songId = miniPlayerViewModel.currentSongId.value
    val songIndex = miniPlayerViewModel.currentSongIndex.value
    val songAlbum = miniPlayerViewModel.currentSongAlbum.value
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

    var songProgress by remember { mutableFloatStateOf(0f) }

    songProgress = if (SongPlayer.getDuration() > 0) {
        SongPlayer.getCurrentPosition().toFloat() / SongPlayer.getDuration().toFloat()
    } else {
        0f
    }

    val currentRoute = navController.currentBackStackEntry?.destination?.route

    LaunchedEffect(songPlayingState, rawSongPreparing, currentRoute, navController) {
        while (songPlayingState || rawSongPreparing) {
            if (SpicyPerformance.analyze()) {
                songProgress = SongPlayer.getDuration().toFloat().let { dur ->
                    if (dur > 0f) (SongPlayer.getCurrentPosition().toFloat() / dur).coerceIn(0f, 1f) else 0f
                }
                bufferingOrLoading = SongPlayer.isBufferingOrLoading()
                rebuffering = SongPlayer.isRebuffering()
            }
            suspendCoroutine<Any?> { continuation -> MiniPlayerDelay.delay(300L, continuation) }
        }
    }

    // Second progress state: drives the drawn edge sweep around the mini player.
    var edgeProgress by remember { mutableFloatStateOf(0f) }
    val edgeSweepActive = songPlayingState && LookUi.miniEdgeShown() && !DjUi.isMiniLive()
    LaunchedEffect(edgeSweepActive, songId) {
        if (!edgeSweepActive) return@LaunchedEffect
        val beatsPerSecond = (((abs(songId.toLong()) % 28L) + 84L).toInt()) / 60f
        var previousFrameNanos = 0L
        while (true) {
            if (!SpicyPerformance.analyze()) {
                previousFrameNanos = 0L
                suspendCoroutine<Any?> { continuation -> MiniPlayerDelay.awaitShown(continuation) }
                continue
            }
            withFrameNanos { frameNanos ->
                if (previousFrameNanos != 0L) {
                    val delta = ((frameNanos - previousFrameNanos).toFloat() / 1_000_000_000f)
                        .coerceIn(0f, 0.05f)
                    edgeProgress = (edgeProgress + delta * beatsPerSecond / 10f) % 1f
                }
                previousFrameNanos = frameNanos
            }
            // The sweep takes several seconds per lap, so about 30 updates per second look the
            // same as every display frame and let the screen drop to a lower refresh rate.
            kotlinx.coroutines.delay(33L)
        }
    }

    val context = LocalContext.current

    var darkVibrantColor by remember {
        mutableStateOf(Color(GridBackground.toArgb()))
    }
    LaunchedEffect(songCoverUri) {
        Palette().extractFirstColorFromImageUrl(context = context, songCoverUri) { color ->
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
    val currentTrack = miniPlayerViewModel.queue.value.firstOrNull { it.id == songId }
    val miniConnectivityVersion = com.music.spotui.stream.PlaybackOfflineSignal.currentVersion()
    LaunchedEffect(songId, songCoverUri, miniConnectivityVersion) {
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
    var showSavedIn by remember { mutableStateOf(false) }
    if (showSavedIn && currentTrack != null) {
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

    val shape = LookUi.miniShape(LookUi.round(10f)) as Shape
    val fill = LookUi.miniFill(GridBackground.value.toLong())
    val overlay = LookUi.miniOverlay(
        Brush.horizontalGradient(
            listOf(
                ZiroBackground.copy(alpha = 0.88f),
                Color(LookUi.cover(DjUi.miniTint(darkVibrantColor.value.toLong()))).copy(alpha = 0.62f),
                ZiroBackground.copy(alpha = 0.82f),
            ),
        ),
    ) as Brush
    // The sweep hook hides the node it is attached to when the look's edge sweep
    // is off, so it belongs on the drawn progress canvas, not on the player.
    val miniModifier = LookUi.mini(
        Controls.mini(
            DjUi.miniOuter(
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
        ),
    ) as Modifier

    Box(
        modifier = LookUi.bgd(
            miniModifier.clipToBounds().clip(shape),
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
                    },
                model = com.music.spotui.stream.PlaybackArtwork.model(songCoverUri, null),
                requestBuilderTransform = MINI_AMBIENCE_TRANSFORM,
                contentScale = ContentScale.Crop,
                failure = placeholder(R.drawable.placeholder),
                loading = placeholder(R.drawable.placeholder),
                contentDescription = "",
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(overlay),
        )

        Canvas(
            modifier = LookUi.miniEdge(DjUi.miniEdge(Modifier.fillMaxSize())) as Modifier,
        ) {
            val inset = 1.5.dp.toPx()
            val inset2 = inset * 2f
            val width = (size.width - inset2).coerceAtLeast(1f)
            val height = (size.height - inset2).coerceAtLeast(1f)
            val radius = 9.dp.toPx().coerceAtMost(min(width, height) / 2f)
            val total = (((width + height) - 4f * radius) * 2f + (6.2831855f * radius))
                .coerceAtLeast(1f)
            val pulse = (((cos(edgeProgress * 3.1415927f * 2f) + 1f) / 2f)).coerceIn(0f, 1f)
            val glow = if (songPlayingState) {
                (pulse * pulse * (3f - (pulse * 2f)) * 0.72f) + 0.28f
            } else {
                0.12f
            }
            val dash = total * 0.042f
            val gap = total * 0.014f
            val colors = listOf(
                Color(0x2B710B17),
                Color(0x667F0C1A),
                Color(0xA3B9172C),
                ZiroRed.copy(alpha = 0.88f),
                Color(0xFFFFB5BE),
            )
            colors.forEachIndexed { index, color ->
                drawRoundRect(
                    color = color.copy(
                        alpha = color.alpha * (if (songPlayingState) (0.26f * glow) + 0.74f else 0.28f),
                    ),
                    topLeft = Offset(inset, inset),
                    size = Size(width, height),
                    cornerRadius = CornerRadius(radius),
                    style = Stroke(
                        width = ((index * 0.12f) + 0.8f + (0.18f * glow)).dp.toPx(),
                        cap = StrokeCap.Round,
                        pathEffect = PathEffect.dashPathEffect(
                            floatArrayOf(dash, (total - dash).coerceAtLeast(1f)),
                            (-edgeProgress * total) + ((colors.lastIndex - index) * gap),
                        ),
                    ),
                )
            }
        }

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
                    ResilientArtworkImage(
                        url = songCoverUri,
                        modifier = DjUi.miniBadge(
                            Modifier
                                .size(40.dp)
                                .clip(LookUi.round(6f)),
                        ) as Modifier,
                        highRes = false,
                        compact = true,
                        contentDescription = "",
                    )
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
                                modifier = Modifier.basicMarquee(iterations = 3),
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
                                        Box(Modifier.size(6.dp).background(statusTint, CircleShape))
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
                                        modifier = Modifier.basicMarquee(iterations = 3),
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

                    val transportLabel = com.music.spotui.stream.Lang.t(when {
                        waiting && connectionWait.canCancel -> "Cancel automatic resume"
                        waiting -> "Retry playback"
                        songPreparing -> "Cancel loading"
                        songPlayingState -> "Pause"
                        else -> "Play"
                    })
                    Box(
                        modifier = Modifier.size(32.dp).semantics { contentDescription = transportLabel }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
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
                            tint = ZiroTextPrimary,
                            size = 24.dp,
                            stroke = 2.dp,
                        )
                    }
                }


            }

            CustomSlider(
                value = songProgress,
                onValueChange = { newValue -> songProgress = newValue },
                onValueChangeFinished = {
                    SongPlayer.seekTo((songProgress * SongPlayer.getDuration()).toLong())
                },
                valueRange = 0f..1f,
                steps = 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                activeColor = AppPalette,
                inactiveColor = ZiroOutline.copy(alpha = 0.58f),
            )
        }
    }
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
    var dragging by remember { mutableStateOf(false) }
    val span = valueRange.endInclusive - valueRange.start
    val currentOnValueChange by rememberUpdatedState(onValueChange)

    Box(modifier = modifier.height(4.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(valueRange) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        fun updateFromX(x: Float) {
                            val fraction = (x / size.width.toFloat()).coerceIn(0f, 1f)
                            currentOnValueChange(valueRange.start + fraction * span)
                        }
                        down.consume()
                        dragging = true
                        updateFromX(down.position.x)
                        drag(down.id) { change ->
                            change.consume()
                            updateFromX(change.position.x)
                        }
                        dragging = false
                        onValueChangeFinished()
                    }
                },
        ) {
            val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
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
            if (dragging) {
                drawCircle(
                    color = activeColor,
                    radius = 1.5.dp.toPx(),
                    center = Offset(x, y),
                )
            }
        }
    }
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
