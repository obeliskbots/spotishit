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

import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.di.TrackRepeat
import com.music.spotui.podcast.npv.chapterGaps
import com.music.spotui.stream.Lang
import com.music.spotui.stream.SeekStyle
import com.music.spotui.ui.components.PlaybackTransportGlyph
import com.music.spotui.ui.components.accentOnDark
import com.music.spotui.ui.components.label
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.update.NoticePill
import com.music.spotui.update.canCancel
import com.music.spotui.update.message
import com.music.spotui.update.playbackStatusAccent
import com.music.spotui.vibes.ButtonStyle
import com.music.spotui.vibes.Part
import com.music.spotui.vibes.VibeControl
import com.music.spotui.vibes.VibePlayButton
import com.music.spotui.vibes.Vibes
import com.music.spotui.vibes.customizePart
import com.music.spotui.vibes.vibePress

// The seek bar of Now Playing and the row of playback buttons below it.

private fun trackTime(milliseconds: Long): String {
    val seconds = milliseconds / 1000
    return String.format("%d:%02d", seconds / 60, seconds % 60)
}

/**
 * The seek bar of Now Playing with the times and the playback status below it. A seek leaves a
 * paused song paused, as in the mini player and in the lyrics.
 */
@Composable
internal fun PlayerPlaybackProgress(
    position: LongState,
    duration: LongState,
    playbackLoading: Boolean,
    playbackRebuffering: Boolean,
    chapters: List<com.music.spotui.podcast.npv.Chapter> = emptyList(),
    onShown: (Boolean) -> Unit,
    onSeekFraction: (Float) -> Unit,
) {
    // The list takes the row away once it is scrolled far enough.
    DisposableEffect(Unit) { onDispose { onShown(false) } }
    val connectionWait by SongPlayer.connectionWait.collectAsState()
    // Follow the finger while dragging and send a single seek on release.
    var isDragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf(0f) }
    val durationMillis = duration.longValue
    val elapsedMillis = if (isDragging) (dragValue * durationMillis).toLong() else position.longValue
    val elapsedSeconds = elapsedMillis / 1000
    val durationSeconds = durationMillis / 1000
    val elapsedLabel = remember(elapsedSeconds) { trackTime(elapsedMillis) }
    val durationLabel = remember(durationSeconds) { trackTime(durationMillis) }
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
        },
        valueRange = 0f..1f,
        steps = 0,
        enabled = connectionWait == SongPlayer.ConnectionWait.NONE && !liveStream,
        trackModifier = Modifier.chapterGaps(chapters, durationMillis),
        modifier = Modifier
            .fillMaxWidth()
            .customizePart(Part.SEEK)
            // The handle and some seek bar styles are drawn past the slider's own height.
            .redrawnAlone(room = 24.dp)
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
            .onGloballyPositioned { onShown(it.boundsInWindow().height > 0f) }
            // A notice between the times has a shadow, and slides in from below the row.
            .redrawnAlone(room = 32.dp)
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
        val statusTint = playbackStatusAccent(connectionWait, playbackRebuffering, accentOnDark(AppPalette))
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
                        Lang.name(chapterTitle),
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
            color = if (liveStream) accentOnDark(AppPalette) else Color.Gray,
            fontSize = 11.sp,
            fontWeight = if (liveStream) FontWeight.Bold else FontWeight.Medium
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
                .semantics { contentDescription = "Seek bar" }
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
    accent: Color = accentOnDark(AppPalette),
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
            .customizePart(Part.BUTTONS)
            .padding(horizontal = 20.dp, vertical = if (compact) 4.dp else 12.dp)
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
                    modifier = Modifier.themedBackground(ZiroSurfaceRaised),
                ) {
                    SpotifyShuffleMode.offered(context).forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(mode.label, color = Color.White, fontSize = 14.sp) },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(id = if (mode == SpotifyShuffleMode.SMART_SHUFFLE) R.drawable.ic_player_smart_shuffle else R.drawable.ic_player_shuffle),
                                    tint = if (mode.isEnabled()) accentOnDark(AppPalette) else Color.LightGray,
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
                                    tint = accentOnDark(AppPalette),
                                    modifier = Modifier.size(20.dp),
                                    contentDescription = "",
                                )
                            },
                            onClick = {
                                showSpotifyShuffleMenu = false
                                com.music.spotui.play.LocalShuffle.reshuffle()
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
                modifier = Modifier
                    .vibePress(playSource)
                    // requiredSize forces an exact 64×64 square even if the parent Column
                    // constrains height — .size() alone let it get squished into an ellipse.
                    .requiredSize(64.dp)
                    .clip(CircleShape)
                    .themedBackground(Color.White)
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

/** The repeat button icon: a loop for Repeat list and repeat off, a "1" for Repeat once, a loop with an infinity sign for Repeat track. */
internal fun repeatIcon(repeat: TrackRepeat): Int = when (repeat) {
    TrackRepeat.ONCE -> R.drawable.ic_repeat_one
    TrackRepeat.ON -> R.drawable.ic_repeat_track
    TrackRepeat.OFF, TrackRepeat.LIST -> R.drawable.ic_repeat
}
