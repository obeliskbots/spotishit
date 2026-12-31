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

import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.R
import com.music.spotui.connect.ConnectUi
import com.music.spotui.data.preferences.isSongLiked
import com.music.spotui.di.ArtworkBackfill
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.dj.DjUi
import com.music.spotui.play.LikeBus
import com.music.spotui.stream.Controls
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.Looks
import com.music.spotui.stream.PlaybackArtwork
import com.music.spotui.stream.PlaybackOfflineSignal
import com.music.spotui.stream.ProviderBridge
import com.music.spotui.tvsync.TvCast
import com.music.spotui.ui.navigation.MiniFrame
import com.music.spotui.ui.nowplaying.NowPlayingPane
import com.music.spotui.ui.screens.MiniMusicVideo
import com.music.spotui.ui.theme.AppFonts
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroAccent
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.update.canCancel
import com.music.spotui.update.message
import com.music.spotui.update.playbackStatusAccent
import com.music.spotui.vibes.Art
import com.music.spotui.vibes.ButtonStyle
import com.music.spotui.vibes.PulsingStatusDot
import com.music.spotui.vibes.Skip
import com.music.spotui.vibes.VibeAccent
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
import com.music.spotui.video.MusicVideoMode

/** What the mini player leaves below its row for the progress line, in dp. */
private const val MINI_PROGRESS_ROOM = 4f

/**
 * Glide request change for the mini player's background glow. The cover is requested at 12x12
 * pixels on all Android versions; drawn scaled up with bilinear filtering it produces the same
 * soft color ambience without running a live GPU RenderEffect blur pass.
 */
private val MINI_AMBIENCE_TRANSFORM:
    (com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable>) -> com.bumptech.glide.RequestBuilder<android.graphics.drawable.Drawable> =
    { request -> request.override(12, 12) }

/** What the engine says of the song in the mini player. Each song has its own, which begins with what is so now. */
@Stable
private class MiniEngine {
    var loading by mutableStateOf(SongPlayer.isBufferingOrLoading())
    var rebuffering by mutableStateOf(SongPlayer.isRebuffering())

    /** The song has been loading for long enough to show it. */
    val loadingLong = mutableStateOf(false)

    fun sync() {
        loading = SongPlayer.isBufferingOrLoading()
        rebuffering = SongPlayer.isRebuffering()
    }
}

/** What the mini player says beside the song: that it loads, waits for a connection or plays on a TV. */
private data class MiniStatus(
    /** The paired TV that plays. The phone then shows it as the output and never a loading spinner. */
    val tv: String?,
    val wait: SongPlayer.ConnectionWait,
    /** The song is being prepared or waits for its data. */
    val starting: Boolean,
    /** It has done so for long enough to show it. */
    val loading: Boolean,
    /** The data ran out while it played. */
    val rebuffering: Boolean,
) {
    val waiting: Boolean get() = tv == null && wait != SongPlayer.ConnectionWait.NONE
    val canCancel: Boolean get() = waiting && wait.canCancel
    val spinner: Boolean get() = loading || canCancel
    val message: String? get() = wait.message(rebuffering) ?: if (loading) "Loading playback" else null
}

/** The [MiniStatus] of the song [songId], for the parts that show it: only they run again when it changes. */
@Composable
private fun rememberMiniStatus(player: PlayerViewModel, songId: Int, engine: MiniEngine): State<MiniStatus> {
    val tv = TvCast.activeName.collectAsState()
    val wait = SongPlayer.connectionWait.collectAsState()
    return remember(songId) {
        derivedStateOf {
            val here = tv.value == null
            val starting = (player.currentSongPreparingState.value || engine.loading) && here && wait.value == SongPlayer.ConnectionWait.NONE
            val loading = starting && engine.loadingLong.value
            MiniStatus(tv.value, wait.value, starting, loading, engine.rebuffering && loading)
        }
    }
}

/** Keeps [engine] as the player has it while the mini player is shown. */
@Composable
private fun FollowMiniStatus(player: PlayerViewModel, songId: Int, engine: MiniEngine, status: State<MiniStatus>) {
    val preparing = player.currentSongPreparingState.value
    LaunchedEffect(preparing, songId) {
        if (!preparing) engine.sync()
    }
    LoadingDelay(status.value.starting, engine.loadingLong)
    val waiting = status.value.waiting
    LaunchedEffect(waiting) {
        if (waiting) {
            engine.loading = false
            engine.rebuffering = false
        }
    }
}

/**
 * The bar over the tabs with the song that plays: its cover, title and artist, the output, the save
 * and the play button and a line for its progress. A tap opens Now Playing.
 */
@Composable
fun MiniPlayer(navController: NavHostController, frame: MiniFrame = MiniFrame.ofLook()) {
    val player: PlayerViewModel = hiltViewModel()
    val coverUri = player.currentSongCoverUri.value
    val songId = player.currentSongId.value
    val engine = remember(songId) { MiniEngine() }
    val status = rememberMiniStatus(player, songId, engine)
    FollowMiniStatus(player, songId, engine, status)
    val tint = rememberMiniTint(coverUri)
    LookForMissingCover(player, songId, coverUri)

    // While a vibe effect is on, the AI DJ's border, tint and badge take the vibe's colours. They
    // are set before the tint below is read, so the first frame already uses them.
    val vibeFx = Vibes.effective
    val djVibe = remember(vibeFx) { VibeAccent.colours(vibeFx) }
    DjUi.setMiniVibe(djVibe)
    val shape = LookUi.miniShape(LookUi.round(10f))
    val fill = Color(LookUi.miniFill(GridBackground.value.toLong()).toULong())
    val overlayTint = Color(LookUi.cover(DjUi.miniTint(tint.value.toLong())).toULong())
    Box(
        modifier = Modifier.miniFrame(frame, vibeFx.snowcap).miniSongGlow(overlayTint).clip(shape).themedBackground(fill, shape),
    ) {
        if (coverUri.isNotBlank()) MiniAmbience(coverUri)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .miniSongTint(overlayTint, ZiroBackground),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = LookUi.miniInset(9f).dp,
                    vertical = 0.dp,
                ),
        ) {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .height((frame.height - MINI_PROGRESS_ROOM).dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) {
                        NowPlayingPane.show(navController)
                    },
            ) {
                Row(
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .clipToBounds(),
                ) {
                    MiniCover(player, songId, coverUri, status)
                    // The shipped mini player leaves 10 dp between the artwork and the title column.
                    Spacer(modifier = Modifier.width(10.dp))
                    // The title and artist are one accessibility node, as in the shipped mini player.
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp)
                            .semantics(mergeDescendants = true) {},
                    ) {
                        MiniTexts(player, status, fit = miniTextFit(frame.height, LocalDensity.current.fontScale))
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ConnectMark()
                    MiniSaveButton(player, songId)
                    MiniPlayButton(player, status, tint)
                }
            }
            MiniProgressLine(navController, player, songId, engine, status)
        }
    }
}

/** The colour of the song's [cover]; the last one stays until that of a new cover is known. */
@Composable
private fun rememberMiniTint(cover: String): Color {
    val context = LocalContext.current
    var tint by remember {
        mutableStateOf(Palette.known(cover) ?: Color(GridBackground.toArgb()))
    }
    LaunchedEffect(cover) {
        Palette().extractTintColor(context = context, cover) { color ->
            tint = color
        }
    }
    return tint
}

/** Looks for the cover of a song that came without one. */
@Composable
private fun LookForMissingCover(player: PlayerViewModel, songId: Int, cover: String) {
    val context = LocalContext.current
    val title = player.currentSongTitle.value
    val singer = player.currentSongSinger.value
    LaunchedEffect(songId, cover, PlaybackOfflineSignal.currentVersion()) {
        if (cover.isBlank() && title.isNotBlank()) {
            val state = SongPlayer.currentState()
            if (state != null) {
                val track = player.queue.value.firstOrNull { it.id == songId }
                ArtworkBackfill.resolveIfMissing(
                    context = context,
                    state = state,
                    songId = songId,
                    spotifyTrackId = ArtworkBackfill.extractSpotifyTrackId(track),
                    title = title,
                    singer = singer,
                )
            }
        }
    }
}

/** The place and size of the bar, with the snow of a vibe ([snow]) and the AI DJ's border around it. */
@Composable
private fun Modifier.miniFrame(frame: MiniFrame, snow: Boolean): Modifier {
    val density = LocalDensity.current
    val snowDecor = remember(density) { VibeDecor(density.density) }
    val bar = LookUi.mini(
        Controls.mini(
            padding(start = frame.side.dp, end = frame.side.dp, bottom = frame.bottom.dp)
                .fillMaxWidth()
                .height(frame.height.dp),
        ),
    )
    // Snow follows the mini player's own corners, so it fits round, pill and square players.
    val capped = if (snow) {
        bar.snowcap(snowDecor, 3) { w, h -> LookUi.miniCornerPx(w, h, density.density) }
    } else {
        bar
    }
    // The AI DJ's live border comes after the snow in the chain, so the snow is drawn over it.
    return DjUi.miniOuter(capped)
}

/** The cover drawn large and soft behind the bar. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun MiniAmbience(cover: String) {
    val connectivity = PlaybackOfflineSignal.currentVersion()
    // The cover model checks the artwork store on disk, so it is worked out once per cover and
    // connection change instead of on every composition; an equal model also keeps Glide from
    // restarting the request.
    val model = remember(cover, connectivity) { PlaybackArtwork.model(cover) }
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
        model = model,
        requestBuilderTransform = MINI_AMBIENCE_TRANSFORM,
        contentScale = ContentScale.Crop,
        contentDescription = "",
    )
}

@Composable
private fun MiniCover(player: PlayerViewModel, songId: Int, cover: String, status: State<MiniStatus>) {
    val pop = rememberCoverPop(songId)
    val playing = player.currentSongPlayingState.value
    val spin = if (Vibes.current.art == Art.VINYL) rememberArtMotion(playing, frameMs = 33L) else null
    // While the music video plays, its picture covers the artwork here too, as in BitChord's mini player.
    // The address that plays is no state, so it is looked at again whenever the playback state changes.
    status.value
    val video = MusicVideoMode.active?.takeIf { it.showsPicture && it.query == SongPlayer.currentRequest }
    Box(contentAlignment = Alignment.Center) {
        ResilientArtworkImage(
            url = cover,
            modifier = DjUi.miniBadge(
                Modifier
                    .size(40.dp)
                    .graphicsLayer {
                        scaleX = pop.value
                        scaleY = pop.value
                    }
                    .let { art ->
                        if (spin != null) {
                            art.vinylSpin(spin).clip(CircleShape).vinylGrooves()
                        } else {
                            art.clip(LookUi.round(6f))
                        }
                    },
            ),
            highRes = false,
            compact = true,
            contentDescription = "",
        )
        if (video != null) {
            MiniMusicVideo(Modifier.size(40.dp).clip(LookUi.round(6f)))
        }
    }
}

/** The size of the cover, which springs up when the song [songId] follows another one. */
@Composable
private fun rememberCoverPop(songId: Int): Animatable<Float, AnimationVector1D> {
    val pop = remember { Animatable(1f) }
    val lastSong = remember { arrayOf<Any?>(songId) }
    LaunchedEffect(songId) {
        if (lastSong[0] == songId) return@LaunchedEffect
        lastSong[0] = songId
        if (Vibes.current.skip == Skip.INSTANT) return@LaunchedEffect
        pop.snapTo(0.72f)
        pop.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 420f))
    }
    return pop
}

/** The title and, under it, the TV that plays, what playback waits for, or the artist. [fit] makes both smaller. */
@Composable
private fun MiniTexts(player: PlayerViewModel, status: State<MiniStatus>, fit: Float) {
    val context = LocalContext.current
    val title = player.currentSongTitle.value
    val singer = player.currentSongSinger.value
    val playing = player.currentSongPlayingState.value
    // A connected Connect plugin may supply its own title and artist views.
    // Without one, the plain title and artist text below is shown.
    val connectTitle = remember(title) {
        ProviderBridge.current().miniConnectTitle(context, title)
    }
    val connectArtist = remember(singer) {
        ProviderBridge.current().miniConnectArtist(context, singer)
    }
    // Without a Connect plugin, the title and artist are drawn in the
    // platform sans-serif while the app uses its default font, without
    // letter spacing, and scroll when they do not fit. Any other font
    // the listener picks is used here as well.
    if (connectTitle != null) {
        key(connectTitle) { AndroidView(factory = { connectTitle }, modifier = Modifier.fillMaxWidth()) }
    } else {
        Text(
            text = Lang.name(title),
            color = ZiroTextPrimary,
            fontSize = 13.sp * fit,
            fontWeight = FontWeight.Bold,
            fontFamily = AppFonts.compact,
            letterSpacing = 0.sp,
            lineHeight = 19.sp * fit,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.redrawnAlone(room = 4.dp).scrollingText(Lang.name(title), rounds = if (playing) 3 else 0),
        )
    }
    val tv = status.value.tv
    if (tv != null) TvName(tv, fit) else MiniStatusLine(status.value, singer, connectArtist, playing, fit)
}

@Composable
private fun TvName(name: String, fit: Float) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            painter = painterResource(id = R.drawable.ic_devices),
            tint = ZiroAccent,
            modifier = Modifier.size(12.dp),
            contentDescription = null,
        )
        Text(
            text = name,
            color = ZiroAccent,
            fontSize = 12.sp * fit,
            fontWeight = FontWeight.SemiBold,
            fontFamily = AppFonts.compact,
            letterSpacing = 0.sp,
            lineHeight = 15.sp * fit,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/** What playback waits for or, when there is nothing to say, the artist. */
@Composable
private fun MiniStatusLine(status: MiniStatus, singer: String, connectArtist: View?, playing: Boolean, fit: Float) {
    val statusTint = playbackStatusAccent(status.wait, status.rebuffering, AppPalette)
    AnimatedContent(
        targetState = status.message,
        transitionSpec = {
            (fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 3 }) togetherWith
                fadeOut(tween(100))
        },
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        label = "Playback status",
    ) { message ->
        if (message == null && connectArtist != null) {
            key(connectArtist) { AndroidView(factory = { connectArtist }, modifier = Modifier.fillMaxWidth()) }
        } else if (message != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                PulsingStatusDot(statusTint, pulsing = status.spinner)
                Text(
                    text = Lang.t(message),
                    color = statusTint,
                    fontSize = 12.sp * fit,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = AppFonts.compact,
                    letterSpacing = 0.sp,
                    lineHeight = 15.sp * fit,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else if (singer.isNotBlank()) {
            Text(
                text = Lang.name(singer),
                // Grey text is hard to read on a bar filled with the song's colour.
                color = if (LookUi.songColour() == Looks.SONG_FULL) ZiroTextPrimary.copy(alpha = 0.8f) else ZiroTextSecondary,
                fontSize = 12.sp * fit,
                fontWeight = FontWeight.Medium,
                fontFamily = AppFonts.compact,
                letterSpacing = 0.sp,
                lineHeight = 15.sp * fit,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.redrawnAlone(room = 4.dp).scrollingText(Lang.name(singer), rounds = if (playing) 3 else 0),
            )
        }
    }
}

/** The mark of the output (Connect), which opens the devices. */
@Composable
private fun ConnectMark() {
    val context = LocalContext.current
    val connectIcon = remember(ZiroTextPrimary, ZiroAccent) {
        ConnectUi.miniIcon(
            context,
            ZiroTextPrimary.toArgb(),
            ZiroAccent.toArgb(),
        )
    }
    key(connectIcon) { AndroidView(factory = { connectIcon }, modifier = Modifier.size(22.dp)) }
}

/**
 * The plus saves the song to Liked Songs and shows where it is saved; the check of
 * a saved song shows the same sheet (Liked Songs and playlists).
 */
@Composable
private fun MiniSaveButton(player: PlayerViewModel, songId: Int) {
    val context = LocalContext.current
    // Read with the song, so the save mark never shows the previous song's state for a frame.
    var isLiked by remember(songId) {
        mutableStateOf(LikeBus.expect(context, songId.toString())).also { LikeBus.bind(it) }
    }
    val likeState = player.likeState.value
    LaunchedEffect(likeState, songId) {
        isLiked = isSongLiked(context, songId.toString())
    }
    val track = player.queue.value.firstOrNull { it.id == songId }
    val burst = rememberLikeBurst(isLiked, songId)
    val view = LocalView.current
    if (SaveSheet.canSave(track?.url)) SaveButton(
        saved = isLiked,
        item = songId,
        size = 22.dp,
        touch = 32.dp,
        modifier = Modifier.likeBurst(burst, AppPalette, ZiroRed, spread = 0.55f),
        off = ZiroTextPrimary,
    ) { SaveSheet.tap(context, view, track) }
}

/** Plays, pauses, or cancels what is being loaded; its face follows the vibe and the song's colour [tint]. */
@Composable
private fun MiniPlayButton(player: PlayerViewModel, state: State<MiniStatus>, tint: Color) {
    val status = state.value
    val playing = player.currentSongPlayingState.value
    val vibe = Vibes.current
    val transportLabel = Lang.t(when {
        status.canCancel -> "Cancel automatic resume"
        status.waiting -> "Retry playback"
        status.loading -> "Cancel loading"
        playing -> "Pause"
        else -> "Play"
    })
    val source = remember { MutableInteractionSource() }
    val face = vibe.button.miniFace()
    val faceColors = rememberFaceColors(tint)
    val faceClock = rememberFaceClock(face && playing &&
        (vibe.button == ButtonStyle.DISCO || vibe.button == ButtonStyle.CANDY))
    Box(
        modifier = Modifier.size(32.dp)
            .vibePress(source, ring = if (vibe.button == ButtonStyle.NEON) faceColors.accent else ZiroTextPrimary)
            // Neon and glass faces draw a little past the button.
            .redrawnAlone(room = 10.dp)
            .drawBehind {
                if (face) drawFace(vibe.button, faceColors, faceClock.value, if (playing) 1f else 0.35f, small = true)
            }
            .semantics { contentDescription = transportLabel }
            .clickable(
                interactionSource = source,
                indication = null,
                role = Role.Button,
            ) {
                if (status.spinner || (playing && !status.waiting)) {
                    SongPlayer.pause()
                } else {
                    SongPlayer.play()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        PlaybackTransportGlyph(
            loading = status.spinner,
            playing = playing && !status.waiting,
            tint = if (face) glyphColor(vibe.button, faceColors) else ZiroTextPrimary,
            size = if (face) 16.dp else 24.dp,
            stroke = 2.dp,
            starting = status.starting,
            waiting = status.waiting && !status.loading,
        )
    }
}

/**
 * The line of the song's progress. It is worked out from the last position the player gave and only
 * drawn again on each tick, without reading the player or running a composable. Drift and buffering are
 * checked again on state changes, on another page ([route]) or every 8 s.
 */
@Composable
private fun MiniProgressLine(
    navController: NavHostController,
    player: PlayerViewModel,
    songId: Int,
    engine: MiniEngine,
    status: State<MiniStatus>,
) {
    val page by navController.currentBackStackEntryAsState()
    val clock = rememberSyncedProgressClock(
        playing = player.currentSongPlayingState.value,
        songId = songId,
        preparing = status.value.starting,
        // The page is asked for as well, because the state above is empty the first time.
        resyncKey = (page?.destination ?: navController.currentDestination)?.route,
        onDriftResync = engine::sync,
    )
    MiniProgress(
        progressProvider = { clock.fractionAt() },
        onProgressChange = { clock.setScrubFraction(it) },
        onSeekFinished = { SongPlayer.seekTo(clock.commitSeek(clock.fractionAt())) },
        drawSignal = clock.signal,
        onWidthPx = clock::recordWidthPx,
    )
}

/**
 * How far the texts of a mini player that is [height] dp high are drawn smaller, so that its two
 * lines (34 sp together) fit into it with large text.
 */
internal fun miniTextFit(height: Float, fontScale: Float): Float = minOf(1f, (height - 6f) / (34f * fontScale))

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
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        activeColor = AppPalette,
        inactiveColor = ZiroOutline.copy(alpha = 0.58f),
        drawSignal = drawSignal,
        onWidthPx = onWidthPx,
    )
}
