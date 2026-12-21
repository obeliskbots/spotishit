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
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.SavedInSheet
import com.music.spotui.ui.theme.AppPalette
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * The Previews feed: one song per screen, each playing its preview clip over its cover (or its
 * Canvas video). Swipe up for the next song; tap to pause; double-tap or the heart saves the song
 * to Liked Songs; the disc plays the whole song without leaving the feed. A ring at the top counts
 * the songs found towards the current goal.
 *
 * With [playlist] set, the feed shows the songs of the playlist handed over through
 * [PlaylistPreviews], in order, under the playlist's name, without the goal ring.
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
            !vm.playlistFeed -> navController.navigateUp()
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
    val accent = AppPalette
    val view = LocalView.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState { itemsState.value.size }
    var activePage by remember { mutableIntStateOf(-1) }
    var celebration by remember { mutableStateOf<PreviewViewModel.Event.Celebrate?>(null) }
    var exploring by remember { mutableStateOf<String?>(null) }
    var sheetFor by remember { mutableStateOf<ReelItem?>(null) }
    var menuFor by remember { mutableStateOf<ReelItem?>(null) }

    LaunchedEffect(vm) {
        vm.events.collect { event ->
            when (event) {
                is PreviewViewModel.Event.Celebrate -> {
                    celebration = event
                    reelHaptic(view, true)
                }
                is PreviewViewModel.Event.Exploring -> exploring = event.genre
                is PreviewViewModel.Event.ScrollTo -> if (event.index in 0 until itemsState.value.size) {
                    scope.launch { pager.animateScrollToPage(event.index) }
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

    Box(Modifier.fillMaxSize().background(Color(0xFF09080D))) {
        when {
            items.isNotEmpty() -> Reel(
                vm = vm,
                pager = pager,
                items = items,
                accent = accent,
                onActive = { activePage = it },
                onAdd = { item ->
                    vm.addingToPlaylist(item)
                    sheetFor = item
                },
                onMenu = { menuFor = it },
            )
            status == PreviewViewModel.Status.FAILED -> Failed(onRetry = vm::retry)
            else -> Loading(accent)
        }
        if (playlist) {
            PlaylistTopBar(vm.playlistTitle, onBack = { navController.navigateUp() })
        } else {
            TopBar(vm, accent, onBack = { navController.navigateUp() })
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 58.dp),
        ) {
            AnimatedVisibility(
                visible = exploring != null,
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it / 2 } + fadeOut(),
            ) {
                ReelPill(
                    Lang.t("Exploring {}").replace("{}", exploring.orEmpty()) + " · " + Lang.t("something new for you"),
                    icon = ReelIcons.Explore,
                    background = accent.copy(alpha = 0.32f),
                )
            }
            FullSongPill(vm, items, activePage, onReturn = { index -> scope.launch { pager.animateScrollToPage(index) } })
        }
        val hint by vm.hint.collectAsState()
        AnimatedVisibility(
            visible = hint && activePage == 0 && items.size > 1,
            enter = fadeIn(tween(600, delayMillis = 1_500)),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 250.dp),
        ) { SwipeHint() }
        celebration?.let { event -> Celebration(event, accent) { celebration = null } }
        menuFor?.let { item ->
            Options(
                item = item,
                onDismiss = { menuFor = null },
                onNotForMe = if (playlist) null else {
                    {
                        menuFor = null
                        reelHaptic(view, false)
                        vm.notForMe(item)
                    }
                },
                onFull = {
                    menuFor = null
                    vm.playFull(item)
                },
                onAdd = {
                    menuFor = null
                    vm.addingToPlaylist(item)
                    sheetFor = item
                },
            )
        }
        sheetFor?.let { item -> SavedInSheet(vm.songOf(item), context, onDismiss = { sheetFor = null }) }
    }
}

@Composable
private fun Reel(
    vm: PreviewViewModel,
    pager: PagerState,
    items: List<ReelItem>,
    accent: Color,
    onActive: (Int) -> Unit,
    onAdd: (ReelItem) -> Unit,
    onMenu: (ReelItem) -> Unit,
) {
    val dragged by pager.interactionSource.collectIsDraggedAsState()
    var active by remember { mutableIntStateOf(-1) }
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
    val liked by vm.liked.collectAsState()
    val playing by vm.playing.collectAsState()
    val waiting by vm.waiting.collectAsState()
    val full by vm.full.collectAsState()
    val canvas by vm.canvas.collectAsState()
    val fling = PagerDefaults.flingBehavior(pager, snapAnimationSpec = spring(dampingRatio = 1f, stiffness = 650f))
    VerticalPager(
        state = pager,
        modifier = Modifier.fillMaxSize(),
        beyondViewportPageCount = 1,
        flingBehavior = fling,
        key = { index -> items.getOrNull(index)?.id ?: index },
    ) { index ->
        val item = items.getOrNull(index) ?: return@VerticalPager
        val isActive = index == active
        ReelPage(
            item = item,
            clip = clips[item.id],
            liked = item.id in liked,
            active = isActive,
            playing = playing,
            waiting = waiting && isActive,
            full = full?.takeIf { it.id == item.id },
            canvasUrl = if (isActive) canvas[item.id] else null,
            canvasPlayer = vm::canvasPlayer,
            accent = accent,
            progressOf = vm::progress,
            onTogglePlay = { if (isActive) vm.togglePlaying() },
            onLike = { vm.toggleLike(item) },
            onAdd = { onAdd(item) },
            onShare = { vm.share(item) },
            onMenu = { onMenu(item) },
            onFull = { vm.playFull(item) },
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ReelPage(
    item: ReelItem,
    clip: PreviewViewModel.ClipState?,
    liked: Boolean,
    active: Boolean,
    playing: Boolean,
    waiting: Boolean,
    full: PreviewViewModel.Full?,
    canvasUrl: String?,
    canvasPlayer: () -> ExoPlayer,
    accent: Color,
    progressOf: (String) -> Float,
    onTogglePlay: () -> Unit,
    onLike: () -> Unit,
    onAdd: () -> Unit,
    onShare: () -> Unit,
    onMenu: () -> Unit,
    onFull: () -> Unit,
) {
    val view = LocalView.current
    val bursts = remember { mutableStateListOf<HeartBurst>() }
    val found = (clip as? PreviewViewModel.ClipState.Found)?.clip
    val base = found?.color?.takeIf { it != 0 }?.let { Color(it) } ?: Color(0xFF2C2540)
    val isFull = full != null
    val sounding = if (full != null) full.playing else active && playing
    val currentLiked by rememberUpdatedState(liked)
    val tap by rememberUpdatedState(onTogglePlay)
    val like by rememberUpdatedState(onLike)
    val menu by rememberUpdatedState(onMenu)
    var canvasShown by remember(item.id) { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .pointerInput(item.id) {
                detectTapGestures(
                    onTap = { tap() },
                    onDoubleTap = { offset ->
                        bursts += HeartBurst(System.nanoTime(), offset.x, offset.y, (-16..16).random().toFloat())
                        reelHaptic(view, true)
                        if (!currentLiked) like()
                    },
                    onLongPress = {
                        reelHaptic(view, true)
                        menu()
                    },
                )
            },
    ) {
        Backdrop(item.cover, base)
        if (canvasUrl != null) CanvasVideo(canvasPlayer(), canvasUrl, onShown = { canvasShown = it })
        val coverScale by animateFloatAsState(if (sounding || !active) 1f else 0.9f, spring(dampingRatio = 0.65f, stiffness = 320f), label = "cover")
        val coverAlpha by animateFloatAsState(if (canvasShown) 0f else 1f, tween(450), label = "coverAlpha")
        // The cover sits above the side rail and the song's name, as large as the space allows.
        BoxWithConstraints(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(top = 100.dp, bottom = 460.dp),
        ) {
            val side = minOf(maxWidth * 0.8f, maxHeight, 420.dp)
            if (item.cover.isNotBlank()) {
                GlideImage(
                    model = item.cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                    modifier = Modifier
                        .size(side)
                        .graphicsLayer {
                            scaleX = coverScale
                            scaleY = coverScale
                            alpha = coverAlpha
                            shadowElevation = 28.dp.toPx()
                            shape = RoundedCornerShape(16.dp)
                            this.clip = true
                        },
                )
            }
            if (waiting && playing) {
                var showSpinner by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    delay(350)
                    showSpinner = true
                }
                if (showSpinner) CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(30.dp))
            }
            AnimatedVisibility(
                visible = active && !playing && !isFull,
                enter = fadeIn(tween(120)) + scaleIn(initialScale = 0.6f),
                exit = fadeOut(tween(120)) + scaleOut(targetScale = 1.25f),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(84.dp).clip(CircleShape).background(Color(0x66000000))) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = Lang.t("Play preview"), tint = Color.White, modifier = Modifier.size(54.dp))
                }
            }
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to Color(0x59000000), 0.16f to Color.Transparent, 0.58f to Color.Transparent, 1f to Color(0xD9000000)),
            ),
        )
        Info(item, found, clip, isFull, full?.playing == true, accent, Modifier.align(Alignment.BottomStart))
        Rail(item, liked, isFull, full?.playing == true, accent, onLike, onAdd, onShare, onMenu, onFull, Modifier.align(Alignment.BottomEnd))
        ProgressLine(
            active = active || isFull,
            id = item.id,
            full = isFull,
            progressOf = progressOf,
            accent = accent,
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
        )
        HeartBursts(bursts, accent)
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Backdrop(cover: String, base: Color) {
    val top = base.scaled(0.62f)
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to top, 0.6f to base.scaled(0.3f), 1f to Color(0xFF060509))))
    if (cover.isNotBlank()) {
        // A tiny copy of the cover, stretched over the screen, gives a soft wash of its colours
        // for almost nothing: no blur pass runs while pages move.
        GlideImage(
            model = cover,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = 0.5f,
            modifier = Modifier.fillMaxSize(),
            requestBuilderTransform = { it.override(12, 12) },
        )
    }
    Box(Modifier.fillMaxSize().background(Color(0x40000000)))
}

private fun Color.scaled(f: Float) = Color(red * f, green * f, blue * f, alpha)

@Composable
private fun Info(
    item: ReelItem,
    found: PreviewClips.Clip?,
    clip: PreviewViewModel.ClipState?,
    isFull: Boolean,
    fullPlaying: Boolean,
    accent: Color,
    modifier: Modifier,
) {
    Column(modifier.fillMaxWidth().navigationBarsPadding().padding(start = 18.dp, end = 86.dp, bottom = 34.dp)) {
        if (item.reason.isNotBlank()) {
            ReelPill(
                reasonText(item.reason),
                icon = if (item.kind == LaneKind.GENRE) ReelIcons.Explore else null,
                background = if (item.kind == LaneKind.GENRE) accent.copy(alpha = 0.3f) else Color(0x2EFFFFFF),
            )
            Spacer(Modifier.height(10.dp))
        }
        Text(item.title, color = Color.White, fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(3.dp))
        Text(item.artist, color = Color(0xE6FFFFFF), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (isFull) {
                EqualizerBars(fullPlaying, accent)
                Spacer(Modifier.width(8.dp))
                Text(if (fullPlaying) Lang.t("Playing the full song") else Lang.t("Full song paused"), color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            } else {
                val label = when (clip) {
                    PreviewViewModel.ClipState.Missing -> Lang.t("No preview for this song")
                    is PreviewViewModel.ClipState.Found -> listOfNotNull(Lang.t("Preview"), found?.year?.takeIf { it > 0 }?.toString()).joinToString(" · ")
                    else -> Lang.t("Finding the preview…")
                }
                Text(label, color = Color(0x99FFFFFF), fontSize = 12.sp)
            }
        }
    }
}

/** The reason on a card, translated: a template with "{}" for the song it mentions, or plain text. */
private fun reasonText(reason: String): String {
    val sep = reason.indexOf(PreviewViewModel.REASON_SEP)
    return if (sep < 0) Lang.t(reason) else Lang.t(reason.substring(0, sep)).replace("{}", reason.substring(sep + 1))
}

@Composable
private fun Rail(
    item: ReelItem,
    liked: Boolean,
    isFull: Boolean,
    fullPlaying: Boolean,
    accent: Color,
    onLike: () -> Unit,
    onAdd: () -> Unit,
    onShare: () -> Unit,
    onMenu: () -> Unit,
    onFull: () -> Unit,
    modifier: Modifier,
) {
    val view = LocalView.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.navigationBarsPadding().padding(end = 8.dp, bottom = 30.dp),
    ) {
        LikeButton(liked, accent, if (liked) Lang.t("Liked") else Lang.t("Like")) {
            reelHaptic(view, !liked)
            onLike()
        }
        RailButton(Lang.t("Add"), onClick = onAdd) {
            RailCircle { Icon(ReelIcons.PlaylistAdd, contentDescription = Lang.t("Add to playlist"), tint = Color.White, modifier = Modifier.size(24.dp)) }
        }
        RailButton(Lang.t("Share"), onClick = onShare) {
            RailCircle { Icon(Icons.Filled.Share, contentDescription = Lang.t("Share"), tint = Color.White, modifier = Modifier.size(22.dp)) }
        }
        RailButton(Lang.t("More"), onClick = onMenu) {
            RailCircle { Icon(Icons.Filled.MoreVert, contentDescription = Lang.t("More options"), tint = Color.White, modifier = Modifier.size(24.dp)) }
        }
        RailButton(if (isFull) Lang.t("Full song") else Lang.t("Play song"), onClick = {
            reelHaptic(view, false)
            onFull()
        }) { Disc(item.cover, isFull, fullPlaying, accent) }
    }
}

/** The song's cover as a record: it turns while the whole song plays. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun Disc(cover: String, isFull: Boolean, fullPlaying: Boolean, accent: Color) {
    val angle = remember { Animatable(0f) }
    LaunchedEffect(fullPlaying) {
        while (fullPlaying) {
            angle.animateTo(angle.value + 360f, tween(6_000, easing = LinearEasing))
        }
    }
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(50.dp)) {
        Box(
            Modifier.size(50.dp).graphicsLayer { rotationZ = angle.value }.clip(CircleShape).background(Color(0xFF15131A)),
            contentAlignment = Alignment.Center,
        ) {
            if (cover.isNotBlank()) {
                GlideImage(
                    model = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(34.dp).clip(CircleShape),
                    requestBuilderTransform = { it.override(96, 96) },
                )
            }
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(24.dp).clip(CircleShape).background(if (isFull) accent else Color.White),
        ) {
            if (isFull && fullPlaying) {
                Icon(ReelIcons.Pause, contentDescription = Lang.t("Pause"), tint = Color.Black, modifier = Modifier.size(16.dp))
            } else {
                Icon(Icons.Filled.PlayArrow, contentDescription = Lang.t("Play the full song"), tint = Color.Black, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/**
 * A thin line showing how far the clip (or the whole song) has played. It is redrawn from the
 * player's position on every frame without recomposing anything.
 */
@Composable
private fun ProgressLine(active: Boolean, id: String, full: Boolean, progressOf: (String) -> Float, accent: Color, modifier: Modifier) {
    val value = remember(id) { mutableFloatStateOf(0f) }
    var times by remember(id) { mutableStateOf("") }
    LaunchedEffect(active, id, full) {
        if (!active) {
            value.floatValue = 0f
            return@LaunchedEffect
        }
        var last = 0L
        var lastText = 0L
        while (true) {
            if (!com.music.spotui.lyrics.SpicyPerformance.analyze()) {
                last = 0L
                com.music.spotui.ui.components.awaitVisible()
                continue
            }
            withFrameMillis { now ->
                if (now - last >= 32) {
                    last = now
                    value.floatValue = progressOf(id)
                }
                if (full && now - lastText >= 500) {
                    lastText = now
                    times = "${clock(SongPlayer.getCurrentPosition())} / ${clock(SongPlayer.getDuration())}"
                }
            }
        }
    }
    Column(modifier, horizontalAlignment = Alignment.End) {
        if (full && times.isNotEmpty()) {
            Text(times, color = Color(0xB3FFFFFF), fontSize = 11.sp)
            Spacer(Modifier.height(4.dp))
        }
        Box(
            Modifier.fillMaxWidth().height(3.dp).graphicsLayer().drawBehind {
                val r = CornerRadius(size.height / 2f)
                drawRoundRect(Color(0x33FFFFFF), cornerRadius = r)
                val w = size.width * value.floatValue
                if (w > 0f) drawRoundRect(if (full) accent else Color.White, size = Size(w, size.height), cornerRadius = r)
            },
        )
    }
}

private fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

/**
 * The song's Canvas: a short silent video that loops behind the text, faded in once its first
 * frame is drawn. One [player] owned by the screen's model serves every page, so moving between
 * songs never builds or releases a player on the main thread.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun CanvasVideo(player: ExoPlayer, url: String, onShown: (Boolean) -> Unit) {
    var videoSize by remember(url) { mutableStateOf(IntSize.Zero) }
    var shown by remember(url) { mutableStateOf(false) }
    val alpha = remember(url) { Animatable(0f) }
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
        player.setMediaItem(MediaItem.Builder().setUri(url).setMediaId(url).build())
        player.prepare()
        player.playWhenReady = true
        onDispose {
            player.removeListener(listener)
            // Only the page whose video is loaded stops it; the next page may have started its own.
            // Stopping also returns the player's buffer memory.
            if (player.currentMediaItem?.mediaId == url) {
                player.stop()
                player.clearMediaItems()
            }
            onShown(false)
        }
    }
    LaunchedEffect(shown) {
        if (shown) {
            onShown(true)
            alpha.animateTo(1f, tween(450))
        }
    }
    AndroidView(
        factory = { ctx -> TextureView(ctx).also { player.setVideoTextureView(it) } },
        onRelease = { view -> player.clearVideoTextureView(view) },
        modifier = Modifier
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
            .graphicsLayer { this.alpha = alpha.value },
    )
}

@Composable
private fun TopBar(vm: PreviewViewModel, accent: Color, onBack: () -> Unit) {
    val goal by vm.goal.collectAsState()
    var expanded by remember { mutableStateOf(true) }
    var lastProgress by remember { mutableIntStateOf(-1) }
    LaunchedEffect(goal.progress, goal.level) {
        // The goal's text shows when the feed opens and after each like, then folds away.
        if (lastProgress != -1 && lastProgress == goal.progress) return@LaunchedEffect
        lastProgress = goal.progress
        expanded = true
        delay(if (goal.total == 0) 5_000 else 2_600)
        expanded = false
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(start = 8.dp, end = 12.dp, top = 6.dp),
    ) {
        Icon(
            Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = Lang.t("Back"),
            tint = Color.White,
            modifier = Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onBack).padding(10.dp),
        )
        Text(Lang.t("Previews"), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.weight(1f))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color(0x47000000))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { expanded = !expanded }
                .padding(4.dp),
        ) {
            AnimatedVisibility(visible = expanded, enter = expandHorizontally(expandFrom = Alignment.End) + fadeIn(), exit = shrinkHorizontally(shrinkTowards = Alignment.End) + fadeOut()) {
                Column(Modifier.padding(start = 10.dp, end = 8.dp), horizontalAlignment = Alignment.End) {
                    Text(
                        Lang.t("Discover {} songs you like").replace("{}", goal.target.toString()),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    if (goal.total > 0) {
                        val total = Lang.t("{} found in Previews").replace("{}", goal.total.toString())
                        val streak = if (goal.streak >= 2) " · " + Lang.t("{}-day streak").replace("{}", goal.streak.toString()) else ""
                        Text(total + streak, color = Color(0xB3FFFFFF), fontSize = 10.sp, maxLines = 1)
                    }
                }
            }
            GoalRing(goal.progress, goal.target, accent)
        }
    }
}

/** The top bar of a playlist's feed: a back arrow and the playlist's name, centred. */
@Composable
private fun PlaylistTopBar(title: String, onBack: () -> Unit) {
    Box(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 6.dp).height(48.dp)) {
        Icon(
            Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = Lang.t("Back"),
            tint = Color.White,
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 8.dp)
                .size(44.dp)
                .clip(CircleShape)
                .clickable(onClick = onBack)
                .padding(10.dp),
        )
        Text(
            title,
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 64.dp),
        )
    }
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
                Lang.t("Back to “{}”").replace("{}", item?.title.orEmpty()),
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

@Composable
private fun SwipeHint() {
    val active = com.music.spotui.ui.components.rememberAnimationsActive()
    val lift = if (active) {
        rememberInfiniteTransition(label = "hint").animateFloat(0f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "lift")
    } else null
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.graphicsLayer { translationY = -(lift?.value ?: 0f) * 18f }) {
        Icon(Icons.Filled.KeyboardArrowUp, contentDescription = null, tint = Color.White, modifier = Modifier.size(36.dp))
        ReelPill(Lang.t("Swipe up for the next song"), background = Color(0x66000000))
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
                Lang.t("You discovered {} songs you like.").replace("{}", event.found.toString()),
                color = Color(0xE6FFFFFF),
                fontSize = 15.sp,
                textAlign = TextAlign.Center,
            )
            if (event.streak >= 2) {
                Spacer(Modifier.height(6.dp))
                Text(Lang.t("{}-day streak").replace("{}", event.streak.toString()), color = accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                Lang.t("Next goal: discover {} more").replace("{}", event.next.toString()),
                color = Color(0xB3FFFFFF),
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun Options(item: ReelItem, onDismiss: () -> Unit, onNotForMe: (() -> Unit)?, onFull: () -> Unit, onAdd: () -> Unit) {
    val appear = remember { Animatable(0f) }
    LaunchedEffect(item.id) { appear.animateTo(1f, spring(dampingRatio = 0.85f, stiffness = 600f)) }
    Box(
        contentAlignment = Alignment.BottomCenter,
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x80000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .graphicsLayer { translationY = (1f - appear.value) * 400f }
                .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
                .background(Color(0xFF17151D))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .navigationBarsPadding()
                .padding(vertical = 14.dp),
        ) {
            Text(item.title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 22.dp))
            Text(item.artist, color = Color(0x99FFFFFF), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 22.dp))
            Spacer(Modifier.height(8.dp))
            if (onNotForMe != null) OptionRow(ReelIcons.ThumbDown, Lang.t("Not for me"), Lang.t("Show fewer songs like this"), onNotForMe)
            OptionRow(Icons.Filled.PlayArrow, Lang.t("Play the full song"), null, onFull)
            OptionRow(ReelIcons.PlaylistAdd, Lang.t("Add to playlist"), null, onAdd)
        }
    }
}

@Composable
private fun OptionRow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, detail: String?, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 22.dp, vertical = 13.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(18.dp))
        Column {
            Text(label, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if (detail != null) Text(detail, color = Color(0x99FFFFFF), fontSize = 12.sp)
        }
    }
}

@Composable
private fun Loading(accent: Color) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().padding(32.dp),
    ) {
        EqualizerBars(true, accent, Modifier.size(40.dp))
        Spacer(Modifier.height(18.dp))
        Text(Lang.t("Tuning your feed…"), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(Lang.t("Picking songs from what you play and like"), color = Color(0x99FFFFFF), fontSize = 13.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Failed(onRetry: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().padding(32.dp),
    ) {
        Text(
            Lang.t("Couldn't find songs to preview. Check your connection and try again."),
            color = Color(0xFFB3B3B3),
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            Lang.t("Try again"),
            color = Color.Black,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(Color.White).clickable(onClick = onRetry)
                .padding(horizontal = 20.dp, vertical = 10.dp),
        )
    }
}

private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    val chooser = Intent.createChooser(send, null)
    if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(chooser) }
}
