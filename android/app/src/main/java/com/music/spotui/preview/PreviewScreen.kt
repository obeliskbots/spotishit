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
package com.music.spotui.preview

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.navigation.NavController
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.SaveSheet
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.scrollingText
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.screens.OwnerPicture
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.window.uprightClip
import com.music.spotui.update.NoticePill
import com.music.spotui.video.rememberHeldPicture
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * The Previews feed: one song per card, each playing its preview clip over its Canvas video or a
 * living backdrop. Swipe up for the next song; tap to pause; double-tap or the plus saves the song
 * to Liked Songs; the song's row plays all of it without leaving the feed. The artists and tags
 * on a card lead to the artist's page and to a feed of songs with that tag.
 *
 * With [playlist] set, the feed shows the songs of the playlist, album or tag handed over through
 * [PlaylistPreviews] under its name, or songs like one of them, without the goal ring of the
 * discovery feed.
 */
@Composable
fun PreviewScreen(navController: NavController, playlist: Boolean = false) {
    val vm: PreviewViewModel = hiltViewModel()
    val request = remember { if (playlist) PlaylistPreviews.peek() else null }
    LaunchedEffect(Unit) {
        when {
            !playlist -> vm.start()
            request != null -> vm.startPlaylist(request)
            // The request is gone after the process was restored: there is nothing to show.
            !vm.started -> navController.navigateUp()
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> vm.setHidden(true)
                Lifecycle.Event.ON_START -> vm.setHidden(false)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val status by vm.status.collectAsState()
    val itemsState = vm.items.collectAsState()
    val items = itemsState.value
    val tags by vm.tags.collectAsState()
    val tagIndex by vm.tagIndex.collectAsState()
    val hint by vm.hint.collectAsState()
    val accent = AppPalette
    val view = LocalView.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = key(tagIndex) { rememberPagerState { itemsState.value.size } }
    val currentPager = androidx.compose.runtime.rememberUpdatedState(pager)
    var activePage by remember { mutableIntStateOf(-1) }
    var celebration by remember { mutableStateOf<PreviewViewModel.Event.Celebrate?>(null) }
    var exploring by remember { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<ReelItem?>(null) }
    var artistsOf by remember { mutableStateOf<List<SpotifyWatchFeed.Artist>>(emptyList()) }

    LaunchedEffect(vm) {
        vm.events.collect { event ->
            when (event) {
                is PreviewViewModel.Event.Celebrate -> {
                    celebration = event
                    reelHaptic(view, true)
                }
                is PreviewViewModel.Event.Exploring -> exploring = event.genre
                is PreviewViewModel.Event.ScrollTo -> if (event.index in 0 until itemsState.value.size) {
                    scope.launch { currentPager.value.animateScrollToPage(event.index) }
                }
                is PreviewViewModel.Event.Share -> share(context, event.text)
            }
        }
    }
    LaunchedEffect(exploring) {
        if (exploring != null) {
            delay(3_200)
            exploring = null
        }
    }
    // The save sheet can add or remove the like; the card shows the result once it is closed.
    var saving by remember { mutableStateOf<ReelItem?>(null) }
    val sheetOpen = SaveSheet.request != null
    LaunchedEffect(sheetOpen) {
        if (!sheetOpen) {
            saving?.let(vm::refreshLiked)
            saving = null
        }
    }
    val openArtist = { artist: SpotifyWatchFeed.Artist -> navController.navigate(artistRoute(artist.name, artist.id)) }
    val actions = remember(vm, playlist) {
        ReelActions(
            togglePlay = { if (!vm.dismissHint()) vm.togglePlaying() },
            like = vm::toggleLike,
            save = { item ->
                if (item.id in vm.liked.value) {
                    saving = item
                    vm.addingToPlaylist(item)
                    SaveSheet.tap(context, view, vm.songOf(item))
                } else {
                    vm.toggleLike(item)
                }
            },
            share = vm::share,
            menu = { menuFor = it },
            full = vm::playFull,
            artists = { item ->
                val known = vm.details.value[item.id]?.artists.orEmpty()
                when (known.size) {
                    0 -> navController.navigate(artistRoute(item.artist.substringBefore(',').trim()))
                    1 -> openArtist(known[0])
                    else -> artistsOf = known
                }
            },
            follow = vm::toggleFollow,
            tag = { tag -> if (tag.id != vm.tags.value.getOrNull(vm.tagIndex.value)?.id) PlaylistPreviews.openTag(navController, tag.id, tag.title, replace = vm.tagFeed) },
            notForMe = if (playlist && request?.like == null && vm.like == null) null else vm::notForMe,
        )
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().clipToBounds()) {
            val feed: @Composable () -> Unit = {
                when {
                    items.isNotEmpty() -> Reel(vm, pager, items, accent, actions) { activePage = it }
                    status == PreviewViewModel.Status.FAILED -> EmptyCard { Failed(vm::retry) }
                    else -> EmptyCard { EqualizerBars(true, Color.White, Modifier.size(34.dp)) }
                }
            }
            if (tags.size > 1) {
                val across = rememberPagerState(initialPage = tagIndex) { tags.size }
                LaunchedEffect(across) { snapshotFlow { across.settledPage }.distinctUntilChanged().collect(vm::showTag) }
                HorizontalPager(across, pageSpacing = 8.dp, key = { tags.getOrNull(it)?.id ?: it }) { page ->
                    if (page == tagIndex) feed() else EmptyCard {}
                }
            } else {
                feed()
            }
            Header(vm, playlist, accent, onBack = { navController.navigateUp() })
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 58.dp),
            ) {
                AnimatedVisibility(
                    visible = exploring != null,
                    enter = slideInVertically { -it } + fadeIn(),
                    exit = slideOutVertically { -it / 2 } + fadeOut(),
                ) {
                    ReelPill(
                        Lang.format("Exploring {}", exploring.orEmpty()),
                        icon = ReelIcons.Explore,
                        background = Color(0x66000000),
                    )
                }
                FullSongPill(vm, items, activePage, onReturn = { index -> scope.launch { pager.animateScrollToPage(index) } })
                NoticePill(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), fromTop = true)
            }
        }
        if (hint && activePage == 0 && items.size > 1) SwipeHint()
        celebration?.let { event -> Celebration(event, accent) { celebration = null } }
    }
    menuFor?.let { item ->
        SongOptionsSheet(
            song = remember(item.id) { vm.songOf(item) },
            navController = navController,
            context = context,
            onDismiss = {
                menuFor = null
                vm.refreshLiked(item)
            },
        )
    }
    if (artistsOf.isNotEmpty()) {
        ArtistsSheet(vm, artistsOf, onDismiss = { artistsOf = emptyList() }) { artist ->
            artistsOf = emptyList()
            openArtist(artist)
        }
    }
}

/** A card without a song: while the feed is filled, or when it could not be. */
@Composable
private fun EmptyCard(content: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.fillMaxSize().padding(bottom = PEEK).uprightClip().clip(ReelCardShape).background(ReelCardColor),
    ) { content() }
}

/** The space below a card, which shows the top of the next one. */
private val PEEK = 50.dp

@Composable
private fun Reel(
    vm: PreviewViewModel,
    pager: PagerState,
    items: List<ReelItem>,
    accent: Color,
    actions: ReelActions,
    onActive: (Int) -> Unit,
) {
    val dragged by pager.interactionSource.collectIsDraggedAsState()
    var active by remember(pager) { mutableIntStateOf(-1) }
    LaunchedEffect(pager) {
        // The song whose sound plays: the settled page, or as soon as a swipe is released, the
        // page it will settle on, so the next clip starts while the page is still moving.
        snapshotFlow {
            when {
                !pager.isScrollInProgress -> pager.settledPage
                !dragged -> pager.targetPage
                else -> -1
            }
        }.filter { it >= 0 }.distinctUntilChanged().collect { page ->
            active = page
            onActive(page)
            vm.show(page)
        }
    }
    val clips by vm.clips.collectAsState()
    val details by vm.details.collectAsState()
    val liked by vm.liked.collectAsState()
    val followed by vm.followed.collectAsState()
    val playing by vm.playing.collectAsState()
    val waiting by vm.waiting.collectAsState()
    val full by vm.full.collectAsState()
    val canvas by vm.canvas.collectAsState()
    val video by vm.video.collectAsState()
    val living = rememberReelLiving()
    val beat: (Long, FloatArray) -> Float = remember(vm) { vm::beat }
    val progress: (String) -> Float = remember(vm) { vm::progress }
    val fling = PagerDefaults.flingBehavior(pager, snapAnimationSpec = spring(dampingRatio = 1f, stiffness = 650f))
    VerticalPager(
        state = pager,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = PEEK),
        pageSpacing = 8.dp,
        beyondViewportPageCount = 1,
        flingBehavior = fling,
        key = { index -> items.getOrNull(index)?.id ?: index },
    ) { index ->
        val item = items.getOrNull(index) ?: return@VerticalPager
        val isActive = index == active
        val known = details[item.id]
        ReelCard(
            item = item,
            details = known,
            clip = clips[item.id],
            liked = item.id in liked,
            followed = known?.artists?.singleOrNull()?.let { followed[it.id] } == true,
            active = isActive,
            playing = playing,
            waiting = waiting && isActive,
            full = full?.takeIf { it.id == item.id },
            hasCanvas = item.id in canvas,
            canvasUrl = if (isActive) canvas[item.id] else null,
            video = video,
            living = living,
            accent = accent,
            beat = beat,
            progressOf = progress,
            actions = actions,
        )
    }
}

/**
 * The song's Canvas: a short silent video that loops behind the text. One [player] owned by the
 * screen's model serves every page, so moving between songs never builds or releases a player on
 * the main thread.
 *
 * The video has a surface of its own below the app's window. The system shows the decoder's frames
 * on it, so they are neither copied to the app's graphics memory nor drawn into its window, which
 * stays still while a video plays. The surface has no transparency: the card draws its backdrop
 * above and fades that out once [onShown] reports a frame. When the app comes back into view, the
 * last frame covers the new surface until the player has drawn on it.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun CanvasVideo(player: ExoPlayer, url: String, onShown: (Boolean) -> Unit) {
    var videoSize by remember(url) { mutableStateOf(IntSize.Zero) }
    var shown by remember(url) { mutableStateOf(false) }
    var surface by remember { mutableStateOf<SurfaceView?>(null) }
    // Where the video stood when a player was let go, so that the next one goes on from there.
    val stoppedAt = remember(url) { longArrayOf(0L) }
    DisposableEffect(player, url) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0 && size.height > 0) videoSize = IntSize(size.width, size.height)
            }

            override fun onRenderedFirstFrame() {
                shown = true
            }
        }
        player.addListener(listener)
        player.setMediaItem(MediaItem.Builder().setUri(url).setMediaId(url).build(), stoppedAt[0])
        player.prepare()
        player.playWhenReady = true
        onDispose {
            player.removeListener(listener)
            // Only the page whose video is loaded stops it; the next page may have started its own.
            // Stopping also returns the player's buffer memory.
            if (player.currentMediaItem?.mediaId == url) {
                stoppedAt[0] = player.currentPosition
                player.stop()
                player.clearMediaItems()
            }
        }
    }
    DisposableEffect(Unit) { onDispose { onShown(false) } }
    val held = rememberHeldPicture(surface, shown, url)
    val covered = shown || held != null
    LaunchedEffect(covered) { onShown(covered) }
    val filling = Modifier
        .fillMaxSize()
        .clipToBounds()
        .layout { measurable, constraints ->
            val w = constraints.maxWidth
            val h = constraints.maxHeight
            val vs = videoSize
            val (cw, ch) = if (vs.width > 0 && vs.height > 0) {
                val scale = max(w / vs.width.toFloat(), h / vs.height.toFloat())
                (vs.width * scale).roundToInt() to (vs.height * scale).roundToInt()
            } else {
                w to h
            }
            val placeable = measurable.measure(Constraints.fixed(cw, ch))
            layout(w, h) { placeable.place((w - cw) / 2, (h - ch) / 2) }
        }
    // The model lets its player go while the feed is out of sight; the next one gets a view of its own.
    key(player) {
        AndroidView(
            factory = { ctx ->
                SurfaceView(ctx).apply {
                    surface = this
                    // The system takes the surface away while the app is hidden.
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = Unit
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            shown = false
                        }
                    })
                    player.setVideoSurfaceView(this)
                }
            },
            onRelease = { view -> player.clearVideoSurfaceView(view) },
            modifier = filling,
        )
    }
    if (held != null) Image(held, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = filling)
}

/**
 * The bar over the cards, in the official app's layout: back, the name of the list and the sound
 * switch. The discovery feed adds the ring that counts the songs found towards the current goal;
 * a tag's feed adds a dot for each neighbouring tag.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Header(vm: PreviewViewModel, playlist: Boolean, accent: Color, onBack: () -> Unit) {
    val listTitle by vm.title.collectAsState()
    val muted by vm.muted.collectAsState()
    val tags by vm.tags.collectAsState()
    val tagIndex by vm.tagIndex.collectAsState()
    Box(Modifier.fillMaxWidth().height(54.dp)) {
        GlyphButton(Icons.AutoMirrored.Filled.ArrowBack, "Back", 25.dp, Modifier.align(Alignment.CenterStart).padding(start = 8.dp), onBack)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.align(Alignment.Center).padding(start = 62.dp, end = if (playlist) 62.dp else 104.dp),
        ) {
            if (tags.size > 1) {
                TagDots(tags.size, tagIndex)
                Spacer(Modifier.height(7.dp))
            }
            Crossfade(if (playlist) Lang.name(listTitle) else Lang.t("Previews"), label = "title") { title ->
                Text(
                    title,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.redrawnAlone(room = 4.dp).scrollingText(title, rounds = Int.MAX_VALUE, restMs = 1_600L),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.align(Alignment.CenterEnd).padding(end = 7.dp)) {
            if (!playlist) Goals(vm, accent)
            GlyphButton(if (muted) ReelIcons.Muted else ReelIcons.Sound, if (muted) "Unmute" else "Mute", 25.dp, onClick = vm::toggleMuted)
        }
    }
}

/** One dot for each tag of the feed; the one shown is long. */
@Composable
private fun TagDots(count: Int, index: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        repeat(min(count, 6)) { i ->
            val here = i == min(index, 5)
            Box(Modifier.size(width = if (here) 22.dp else 5.dp, height = 5.dp).clip(CircleShape).background(Color.White.copy(alpha = if (here) 1f else 0.4f)))
        }
    }
}

/** The goal ring; a tap names the goal. */
@Composable
private fun Goals(vm: PreviewViewModel, accent: Color) {
    val goal by vm.goal.collectAsState()
    val context = LocalContext.current
    GoalRing(
        goal.progress,
        goal.target,
        accent,
        Modifier.clip(CircleShape).clickable {
            Lang.toast(context, Lang.format("Discover {} songs you like", goal.target), 0).show()
        },
    )
}

@Composable
private fun FullSongPill(vm: PreviewViewModel, items: List<ReelItem>, activePage: Int, onReturn: (Int) -> Unit) {
    val full by vm.full.collectAsState()
    val index = full?.let { f -> items.indexOfFirst { it.id == f.id } } ?: -1
    AnimatedVisibility(
        visible = index >= 0 && index != activePage,
        enter = fadeIn() + slideInVertically { -it },
        exit = fadeOut(),
    ) {
        val item = items.getOrNull(index)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .padding(top = 6.dp)
                .clip(RoundedCornerShape(50))
                .background(Color(0x99000000))
                .clickable { if (index >= 0) onReturn(index) }
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                Lang.format("Back to “{}”", item?.title.orEmpty()),
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 240.dp),
            )
        }
    }
}

/**
 * Shows how to move on, as the official app does: the page is dimmed, a hand presses, swipes up
 * and comes back, over and over, until the listener swipes.
 */
@Composable
private fun SwipeHint() {
    val dim = remember { Animatable(0f) }
    val clock = remember { mutableFloatStateOf(0f) }
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        delay(500)
        dim.animateTo(1f, tween(250))
        if (com.music.spotui.vibes.Vibes.reducedMotion(context)) {
            clock.floatValue = 1_000f
            return@LaunchedEffect
        }
        var start = 0L
        while (true) withFrameNanos { now ->
            if (start == 0L) start = now
            clock.floatValue = ((now - start) / 1_000_000L % HINT_LOOP_MS).toFloat()
        }
    }
    val hand = rememberVectorPainter(ReelIcons.Hand)
    Box(
        Modifier.fillMaxSize().drawBehind {
            if (dim.value <= 0f) return@drawBehind
            drawRect(Color.Black.copy(alpha = 0.72f * dim.value))
            val ms = clock.floatValue
            val lift = when {
                ms < 1_700f -> 0f
                ms < 2_100f -> Swipe.transform((ms - 1_700f) / 400f)
                ms < 2_500f -> 1f - Swipe.transform((ms - 2_100f) / 400f)
                else -> 0f
            }
            val press = (ms / 300f).coerceIn(0f, 1f) * if (ms > 2_600f) (1f - (ms - 2_600f) / 300f).coerceIn(0f, 1f) else 1f
            val ring = ((ms - 800f) / 300f).coerceIn(0f, 1f) * if (ms > 1_700f) (1f - (ms - 1_700f) / 200f).coerceIn(0f, 1f) else 1f
            val centre = Offset(size.width / 2f, size.height * 0.59f - 74.dp.toPx() * lift)
            drawCircle(Color.White.copy(alpha = 0.35f * dim.value), 19.dp.toPx() * press, centre)
            if (ring > 0f) drawCircle(Color.White.copy(alpha = 0.6f * ring * dim.value), 19.dp.toPx() + 5.dp.toPx() * ring, centre, style = Stroke(1.5.dp.toPx()))
            val side = 44.dp.toPx()
            // The fingertip of the icon is at 48% of its width and 25% of its height.
            translate(centre.x - side * 0.48f, centre.y - side * 0.25f) {
                with(hand) { draw(androidx.compose.ui.geometry.Size(side, side), alpha = dim.value) }
            }
        },
    ) {
        Text(
            Lang.t("Swipe up to see more"),
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().layout { measurable, constraints ->
                val placed = measurable.measure(constraints.copy(minHeight = 0))
                layout(constraints.maxWidth, constraints.maxHeight) { placed.place(0, (constraints.maxHeight * 0.656f).roundToInt() - placed.height / 2) }
            }.graphicsLayer { alpha = dim.value },
        )
    }
}

private const val HINT_LOOP_MS = 3_000L
private val Swipe = CubicBezierEasing(0.3f, 0f, 0.2f, 1f)

/** The artists of a song by several: each with followers and a Follow button; a tap opens the artist. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ArtistsSheet(vm: PreviewViewModel, artists: List<SpotifyWatchFeed.Artist>, onDismiss: () -> Unit, onOpen: (SpotifyWatchFeed.Artist) -> Unit) {
    val followed by vm.followed.collectAsState()
    val view = LocalView.current
    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = com.music.spotui.ui.theme.ZiroSurface) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 10.dp)) {
            artists.forEach { artist ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { onOpen(artist) }.padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    OwnerPicture(artist.image, artist.name, 48.dp)
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(Lang.name(artist.name), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (artist.followers.isNotBlank()) Text(artist.followers, color = Color(0xB3FFFFFF), fontSize = 13.sp, maxLines = 1)
                    }
                    FollowPill(followed[artist.id] == true) {
                        reelHaptic(view, false)
                        vm.toggleFollow(artist)
                    }
                }
            }
        }
    }
}

@Composable
private fun Celebration(event: PreviewViewModel.Event.Celebrate, accent: Color, onDone: () -> Unit) {
    val appear = remember { Animatable(0f) }
    LaunchedEffect(event) {
        // The card stays a little longer than the confetti, then fades out; a tap closes it early.
        appear.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 260f))
        delay(3_600)
        appear.animateTo(0f, tween(260))
        onDone()
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .drawBehind { drawRect(Color.Black.copy(alpha = 0.4f * appear.value.coerceIn(0f, 1f))) }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDone),
    ) {
        Confetti(seed = event.hashCode(), accent = accent, durationMs = 3_000, onDone = {})
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .padding(36.dp)
                .graphicsLayer {
                    val s = 0.6f + 0.4f * appear.value
                    scaleX = s
                    scaleY = s
                    alpha = appear.value.coerceIn(0f, 1f)
                }
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xF0141219))
                .padding(horizontal = 28.dp, vertical = 26.dp),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(72.dp).clip(CircleShape).background(accent)) {
                Icon(Icons.Filled.Favorite, contentDescription = null, tint = Color(0xFF141219), modifier = Modifier.size(38.dp))
            }
            Spacer(Modifier.height(16.dp))
            Text(Lang.t("Goal reached!"), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                Lang.format("You discovered {} songs you like.", event.found),
                color = Color(0xE6FFFFFF),
                fontSize = 15.sp,
                textAlign = TextAlign.Center,
            )
            if (event.streak >= 2) {
                Spacer(Modifier.height(6.dp))
                Text(Lang.format("{}-day streak", event.streak), color = accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                Lang.format("Next goal: discover {} more", event.next),
                color = Color(0xB3FFFFFF),
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun Failed(onRetry: () -> Unit) {
    Text(
        Lang.t("Try again"),
        color = Color.Black,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Color.White).clickable(onClick = onRetry)
            .padding(horizontal = 20.dp, vertical = 10.dp),
    )
}

private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    val chooser = Intent.createChooser(send, null)
    if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(chooser) }
}
