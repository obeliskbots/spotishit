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

import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.npv.EpisodeCaptions
import com.music.spotui.podcast.npv.Transcript
import com.music.spotui.stream.Controls
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.songLight
import com.music.spotui.ui.nowplaying.videoInWideWindow
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.vibes.Art
import com.music.spotui.vibes.ArtMotion
import com.music.spotui.vibes.CustomizeMode
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.Part
import com.music.spotui.vibes.Skip
import com.music.spotui.vibes.Vibes
import com.music.spotui.vibes.artGlow
import com.music.spotui.vibes.artMotion
import com.music.spotui.vibes.customizePart
import com.music.spotui.vibes.outline
import com.music.spotui.vibes.playEnter
import com.music.spotui.vibes.rememberArtMotion
import com.music.spotui.vibes.vinylGrooves
import com.music.spotui.vibes.vinylSpin
import com.music.spotui.video.MusicVideoMode
import kotlin.math.abs
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

// The large cover of Now Playing: the covers of the queue side by side, which follow the finger and the song.

/** The covers of the queue on Now Playing and the motion of the one that plays. */
internal class PlayerCovers(val pages: PagerState, val motion: ArtMotion) {
    /** The listener moved the covers and no song has followed yet. */
    var swiped = false

    /** How far the covers are from the one on [page], in covers. */
    fun away(page: Int): Float = pages.currentPage - page + pages.currentPageOffsetFraction
}

/**
 * The covers for [song], which keep to the song that plays, and play the one the listener swipes to.
 * After a Canvas ([afterCanvas]) the cover of the next song fades in at its place: a slide would first
 * bring back the large cover of the song before, which was not on screen.
 */
@Composable
internal fun rememberPlayerCovers(
    player: PlayerViewModel,
    song: PlayerSong,
    isLiked: MutableState<Boolean>,
    afterCanvas: Boolean,
): PlayerCovers {
    val context = LocalContext.current
    val pages = rememberPagerState(initialPage = song.page) { song.queue.size.coerceAtLeast(1) }
    // Vibes: the cover breathes, floats, turns or glows while playing and animates song changes.
    val motion = rememberArtMotion(CustomizeMode.showsPlaying(player.currentSongPlayingState.value))
    val covers = remember(pages, motion) { PlayerCovers(pages, motion) }
    LaunchedEffect(pages) {
        pages.interactionSource.interactions.collect { if (it is DragInteraction.Start) covers.swiped = true }
    }
    val reducedMotion = remember { Vibes.reducedMotion(context) }
    // The cover animation runs in its own scope so a queue refresh that restarts the effect
    // below cannot stop it half way.
    val motionScope = rememberCoroutineScope()
    // The Customize editor shows the chosen song change on this cover without changing the song.
    val skipDemo = CustomizeMode.skipDemo
    val firstSkipDemo = remember { skipDemo }
    LaunchedEffect(skipDemo) {
        if (skipDemo != firstSkipDemo && !reducedMotion) motion.playEnter(Vibes.current.skip, 1, slide = true)
    }
    // External track changes (auto-advance, prev/next buttons, queue edits) → snap the
    // pager to the new track. Guard on settled state so we don't fight an in-progress swipe.
    LaunchedEffect(song.page, song.queue.size) {
        val dragging = pages.isScrollInProgress && covers.swiped
        // A slide that was interrupted leaves the pager between two pages, which also counts.
        val offPage = pages.currentPage != song.page || pages.currentPageOffsetFraction != 0f
        if (song.page in 0 until song.queue.size && offPage && !dragging) {
            covers.swiped = false
            val step = song.page - pages.currentPage
            val skip = if (reducedMotion) Skip.INSTANT else Vibes.current.skip
            if (skip == Skip.SLIDE && abs(step) == 1 && !afterCanvas) {
                // The neighbouring cover slides in, as if the listener had swiped.
                pages.animateScrollToPage(song.page, animationSpec = spring(dampingRatio = 0.86f, stiffness = 340f))
            } else {
                pages.scrollToPage(song.page)
                if (step != 0) motionScope.launch { motion.playEnter(skip, if (step > 0) 1 else -1) }
            }
        }
    }
    // User settled the pager on a different page → play that track. Only act when the page
    // change came from an explicit user drag gesture on the pager so opening Now Playing or
    // programmatic page sync never triggers an unrequested track change or back-and-forth loop.
    LaunchedEffect(pages, song.queue) {
        snapshotFlow { pages.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                if (!covers.swiped) return@collect
                covers.swiped = false
                val target = song.queue.getOrNull(page) ?: return@collect
                if (target.id != player.currentSongId.value) {
                    SongPlayer.markNextPlayOrigin("user")
                    player.playSongAt(song.queue, page, context)
                    isLiked.value = isSongLiked(context, target.id.toString())
                }
            }
    }
    return covers
}

/**
 * The cover of [song] at the size [room] leaves it. A swipe to the left or right moves to the next
 * or the previous song: the covers follow the finger and snap, and the song changes with them.
 * While [shown] is off (a Canvas or captions take its place) the cover is only transparent, so
 * the swipe keeps working over the video.
 *
 * It is the flexible part of the page: on a short or scaled display it shrinks, and the controls
 * always fit. [picture] is the music video that stands in its place.
 */
@Composable
internal fun PlayerArtwork(
    player: PlayerViewModel,
    song: PlayerSong,
    covers: PlayerCovers,
    colour: State<Color>,
    room: PlayerRoom,
    shown: Boolean,
    alpha: State<Float>,
    picture: MusicVideoMode.Active?,
    captions: Transcript?,
    modifier: Modifier,
) {
    val vibe = Vibes.current
    val style = PageStyles.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .customizePart(Part.COVER)
            .let { if (vibe.art == Art.GLOW && shown) it.artGlow(covers.motion, songLight(colour.value)) else it },
    ) {
        val shape = style.playerCover.outline(10f)
        // On short screens the cover already reaches the edges, so it is not enlarged there.
        val scale = style.coverSize.scale.let { if (room.compact) minOf(it, 1f) else it }
        if (song.queue.isEmpty()) {
            ResilientArtworkImage(
                url = song.cover,
                modifier = Modifier
                    .sizeIn(maxWidth = room.cover, maxHeight = room.cover)
                    .aspectRatio(1f)
                    .padding(room.coverPadding)
                    .graphicsLayer { scaleX = scale; scaleY = scale }
                    .clip(shape)
                    .graphicsLayer { this.alpha = alpha.value },
                highRes = true,
                compact = false,
                contentDescription = "",
            )
        } else {
            if (style.coverShadow && shown && picture == null) {
                CoverShadow(covers, song.page, room, vibe.art, scale, if (vibe.art == Art.VINYL) CircleShape else shape)
            }
            val widePicture = room.wide && picture != null
            HorizontalPager(
                state = covers.pages,
                beyondViewportPageCount = 1,
                modifier = Controls.artwork(
                    if (widePicture) Modifier.videoInWideWindow() else Modifier.sizeIn(maxWidth = room.cover, maxHeight = room.cover).aspectRatio(1f),
                ),
            ) { page ->
                val current = page == song.page
                val pictureHere = picture.takeIf { current }
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ResilientArtworkImage(
                        url = song.queue.getOrNull(page)?.coverUri?.ifBlank { song.cover } ?: song.cover,
                        modifier = (if (widePicture) Modifier.fillMaxHeight().aspectRatio(1f) else Modifier.fillMaxSize())
                            .padding(room.coverPadding)
                            .graphicsLayer { scaleX = scale; scaleY = scale }
                            .let { if (current) it.artMotion(covers.motion, vibe.art) else it }
                            .let { art ->
                                // Vinyl draws every cover as a record; only the playing one turns.
                                if (vibe.art == Art.VINYL) {
                                    (if (current) art.vinylSpin(covers.motion) else art).clip(CircleShape).vinylGrooves()
                                } else {
                                    art.clip(shape)
                                }
                            }
                            .graphicsLayer { this.alpha = if (pictureHere != null) 0f else alpha.value },
                        highRes = true,
                        compact = false,
                        contentDescription = "",
                    )
                    // The music video takes the cover's place at its own shape, across the
                    // page; inside the page, a swipe over it still moves to another song.
                    if (pictureHere != null) MusicVideoStage(pictureHere, Modifier.padding(horizontal = 4.dp))
                }
            }
        }
        if (captions != null) EpisodeCaptions(captions, player.currentSongPlayingState.value, Modifier.fillMaxSize())
    }
}

/**
 * The shadow of the cover on [page]. It reaches past the pager, which would cut it off in a straight
 * line, so it lies behind the pager and follows the cover during a swipe.
 */
@Composable
private fun CoverShadow(covers: PlayerCovers, page: Int, room: PlayerRoom, art: Art, scale: Float, outline: Shape) {
    val towardsStart = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    Box(
        Modifier
            .sizeIn(maxWidth = room.cover, maxHeight = room.cover)
            .aspectRatio(1f)
            .graphicsLayer { translationX = towardsStart * covers.away(page) * size.width }
            .padding(room.coverPadding)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .artMotion(covers.motion, art)
            .graphicsLayer {
                shape = outline
                shadowElevation = 28.dp.toPx() * (1f - 4f * abs(covers.away(page))).coerceIn(0f, 1f)
            },
    )
}
