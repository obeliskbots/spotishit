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

package com.music.spotui.vibes

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.music.spotui.R
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookPreview
import com.music.spotui.stream.Looks
import com.music.spotui.stream.PlaybackSettingsUi
import com.music.spotui.stream.SeekStudio
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The parts of the app the Customize editor can change, each with the name and the one-line
 * description its panel shows.
 */
internal enum class Part(val title: String, val blurb: String) {
    BACKGROUND("Background", "The glow behind Home and Your Library."),
    COLOURS("Colours", "The colours of the whole app."),
    SHAPES("Shapes and text", "Corners, cards and the font."),
    MINI("Mini player", "The bar that shows what is playing."),
    TABS("Tab bar", "The buttons at the bottom of the screen."),
    DECOR("Decorations", "Things that hang along the top or fall across the screen."),
    COVER("Cover", "How the album cover moves and changes."),
    LIKE("Like button", "What happens when you like a song."),
    SEEK("Seek bar", "The bar that shows how far into the song you are."),
    BUTTONS("Buttons", "The play button and how controls react to a tap."),
    LAYOUT("Home layout", "Move, hide and add the blocks on Home, or keep only the player."),
    CHIPS("Filter chips", "The buttons at the top of Home."),
}

/** The parts that can be picked on the Home preview, in the order the part chips list them. */
internal val HOME_PARTS = listOf(Part.COLOURS, Part.LAYOUT, Part.CHIPS, Part.BACKGROUND, Part.DECOR, Part.TABS, Part.MINI, Part.SHAPES)

/** The parts that can be picked on the Now Playing preview. */
internal val PLAYER_PARTS = listOf(Part.BUTTONS, Part.COVER, Part.SEEK, Part.LIKE, Part.DECOR, Part.COLOURS)

/** The width, in dp, of the phone the previews are drawn for before they are scaled down. */
private const val PHONE_WIDTH = 360f

/** Three made-up songs for the preview while nothing is queued, so skipping has something to change to. */
private val PREVIEW_SONGS = listOf(
    "Snowglobe Avenue" to "The Velvet Pixels",
    "Neon Lullaby" to "Midnight Arcade",
    "Glass Ocean" to "Coral Static",
)

/** The main colour of made-up cover [song], from the colours [palette]. */
internal fun coverColor(song: Int, palette: IntArray): Color = when (song % 3) {
    0 -> lerp(Color(palette[6]), Color(0xFF6C8CFF), 0.35f)
    1 -> lerp(Color(palette[8]), Color(0xFFFF4FD8), 0.4f)
    else -> lerp(Color(palette[6]), Color(0xFF2DD4BF), 0.5f)
}

/**
 * Lays [content] out on a phone [PHONE_WIDTH] dp wide and as tall as this element allows at that
 * scale, then draws it scaled down to fit, so effects and text keep the proportions they have on
 * a real screen. Taps are scaled the same way.
 */
@Composable
private fun PhoneScale(modifier: Modifier, content: @Composable (phoneHeight: Dp) -> Unit) {
    BoxWithConstraints(modifier) {
        val scale = maxWidth.value / PHONE_WIDTH
        val phoneHeight = (maxHeight.value / scale).dp
        Box(
            Modifier
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                .requiredSize(PHONE_WIDTH.dp, phoneHeight)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(0f, 0f)
                },
        ) {
            content(phoneHeight)
        }
    }
}

/**
 * The Home preview: the listener's Home ([content]: their greeting, shortcuts, sections and the
 * song that is playing) drawn in the current style, colours and glow, with the decorations and
 * falling effects over it. [regions] receives where each part sits, in pixels
 * from the top left corner of this element.
 */
@Composable
internal fun HomeMock(
    revision: Int,
    palette: IntArray,
    look: Looks.Look,
    glow: Int,
    content: LookPreview.Content?,
    regions: MutableMap<Part, Rect>,
    modifier: Modifier = Modifier,
    chips: ChipStyle = ChipStyle.GLASS,
    chipPick: Int = 0,
    onChipPick: (Int) -> Unit = {},
) {
    val context = LocalContext.current
    val fonts = remember { PlaybackSettingsUi.font(context, 0) to PlaybackSettingsUi.font(context, 1) }
    val fx = Vibes.effective
    BoxWithConstraints(modifier.clip(RoundedCornerShape(22.dp))) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        LaunchedEffect(revision, widthPx, heightPx, look) {
            regions.clear()
            val ids = listOf(
                LookPreview.PART_DECOR to Part.DECOR, LookPreview.PART_HEADER to Part.BACKGROUND,
                LookPreview.PART_TILES to Part.COLOURS, LookPreview.PART_CARDS to Part.SHAPES,
                LookPreview.PART_MINI to Part.MINI, LookPreview.PART_NAV to Part.TABS,
                LookPreview.PART_CHIPS to Part.CHIPS,
            )
            for ((id, part) in ids) {
                val r = LookPreview.part(look, id, widthPx, heightPx) ?: continue
                regions[part] = Rect(r.left, r.top, r.right, r.bottom)
            }
        }
        AndroidView(
            factory = {
                LookPreview(it, look, palette, false, 1.62f, fonts.first, fonts.second).apply {
                    setGlow(glow)
                    // The real filter chips are drawn over the picture below, in the chosen style.
                    setChips(false)
                }
            },
            update = {
                it.setLook(look, palette)
                it.setGlow(glow)
                it.setContent(content)
            },
            modifier = Modifier.fillMaxSize(),
        )
        // The filter chips as Home draws them, where the picture leaves room for them (86 dp from
        // the top, less the bar's own 8 dp gutter). They answer taps once their part is chosen,
        // so the style's motion can be tried.
        val chipItems = remember { com.music.spotui.home.filterChipItems(previewFacets()) }
        PhoneScale(Modifier.fillMaxSize()) {
            com.music.spotui.home.FilterChipBar(
                items = chipItems,
                selected = chipPick.coerceIn(0, chipItems.size - 1),
                onSelect = onChipPick,
                style = chips,
                colors = com.music.spotui.home.ChipColors.of(palette),
                modifier = Modifier.padding(top = 78.dp).fillMaxWidth(),
                edgePadding = 18.dp,
            )
        }
        PhoneScale(Modifier.fillMaxSize()) {
            val shown = fx.where != Where.PLAYER
            VibeScene(
                particles = if (shown) fx.particles else Particles.OFF,
                amount = fx.amount.scale,
                decor = if (shown) fx.decor else Decor.NONE,
                playing = true,
                accent = Color(palette[6]),
                highlight = Color(palette[8]),
                modifier = Modifier.fillMaxSize(),
            )
        }
        // Snow on the mini player, drawn at the preview's scale so it keeps its real proportions.
        val mini = regions[Part.MINI]
        if (fx.snowcap && mini != null) {
            val scale = widthPx / with(density) { PHONE_WIDTH.dp.toPx() }
            val decor = remember(scale) { VibeDecor(density.density * scale) }
            val shape = look.i(Looks.MINI_SHAPE)
            val corner = with(density) { 10.dp.toPx() } * scale * look.f(Looks.CORNERS)
            Box(
                Modifier
                    .offset { IntOffset(mini.left.roundToInt(), mini.top.roundToInt()) }
                    .size(with(density) { mini.width.toDp() }, with(density) { mini.height.toDp() })
                    .snowcap(decor, 3) { _, h ->
                        when (shape) {
                            Looks.PILL -> h / 2
                            Looks.DOCK -> 0f
                            else -> minOf(h / 2, corner)
                        }
                    },
            )
        }
    }
}

/**
 * The Now Playing preview: the song the player has selected, with its cover, the colour the cover
 * gives the page, where it plays from and how far into it the player is, in the current colours
 * and decorations. While nothing is queued a made-up song stands in. The play button, the cover
 * and the heart answer taps on the preview only, so their animations can be tried without
 * touching the music: a skip shows the next song in the queue.
 */
@Composable
internal fun PlayerMock(
    ui: EditorUi,
    revision: Int,
    palette: IntArray,
    regions: MutableMap<Part, Rect>,
    modifier: Modifier = Modifier,
) {
    val s = Vibes.current
    val fx = Vibes.effective
    val scope = rememberCoroutineScope()
    val now = rememberNowSong()
    // The preview starts playing or paused as the player is, and liked as the song is.
    LaunchedEffect(now?.title) {
        if (now != null) {
            ui.playing = now.playing
            ui.liked = now.liked
            ui.song = 0
        }
    }
    val song = if (now == null) null else if (ui.song == 0) now else queuedSong(ui.song) ?: now
    val (position, duration) = rememberSongClock()
    val progress = if (song === now && duration > 0) position.toFloat() / duration else 0.42f
    val art = rememberArtMotion(ui.playing)
    val fakeCover = coverColor(ui.song, palette)
    val bg = Color(palette[0])
    val cover = if (song != null) rememberCoverColour(song.cover, lerp(Color(palette[1]), fakeCover, 0.5f)) else fakeCover
    val picture = rememberPicture(song?.cover, 640)
    val burst = rememberLikeBurst()
    val text = Color.White
    val text2 = Color(0xFFB3B3B3)
    val accent = Color(palette[6])
    val highlight = Color(palette[8])
    val origin = remember { arrayOf<LayoutCoordinates?>(null) }
    val coords = remember { HashMap<Part, LayoutCoordinates>() }
    // Only changed places are written, because each write makes the part overlay draw again.
    fun report() {
        val root = origin[0] ?: return
        if (!root.isAttached) return
        val base = root.boundsInRoot().topLeft
        for ((part, c) in coords) {
            if (!c.isAttached) continue
            val r = c.boundsInRoot().translate(-base)
            if (regions[part] != r) regions[part] = r
        }
        regions.keys.retainAll(coords.keys)
    }
    fun Modifier.part(part: Part): Modifier = onGloballyPositioned { coords[part] = it; report() }
    fun skip(direction: Int) {
        ui.song = if (now == null) Math.floorMod(ui.song + direction, PREVIEW_SONGS.size) else ui.song + direction
        scope.launch { art.playEnter(Vibes.current.skip, direction, slide = true) }
    }
    ui.skipPreview = ::skip

    Box(
        modifier
            .clip(RoundedCornerShape(22.dp))
            .background(bg)
            .onGloballyPositioned { origin[0] = it; report() },
    ) {
        PhoneScale(Modifier.fillMaxSize()) { phoneHeight ->
            Box(
                Modifier
                    .fillMaxSize()
                    .background(if (song != null) Brush.verticalGradient(0f to cover, 0.62f to bg) else Brush.verticalGradient(0f to cover, 0.72f to bg)),
            ) {
                val shown = fx.where != Where.TABS
                VibeScene(
                    particles = if (shown) fx.particles else Particles.OFF,
                    amount = fx.amount.scale,
                    decor = if (shown) fx.decor else Decor.NONE,
                    playing = ui.playing,
                    accent = accent,
                    highlight = highlight,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(Modifier.fillMaxWidth().height(40.dp).part(Part.DECOR))
                Column(Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 40.dp)) {
                    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_down), contentDescription = null, tint = text, modifier = Modifier.size(22.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            KitText(Lang.t("PLAYING FROM"), 9.sp, color = text2, weight = FontWeight.Medium)
                            KitText(now?.context?.ifBlank { null } ?: Lang.t("Now Playing"), 12.sp, color = text, weight = FontWeight.Bold)
                        }
                        Canvas(Modifier.size(22.dp)) {
                            for (k in 0 until 3) drawCircle(text, size.width * 0.08f, Offset(size.width * (0.2f + k * 0.3f), size.height / 2))
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    val coverSize = (phoneHeight - 340.dp).coerceIn(120.dp, 312.dp)
                    Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .size(coverSize)
                            .part(Part.COVER)
                            .let { if (s.art == Art.GLOW) it.artGlow(art, cover) else it }
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { skip(1) },
                        contentAlignment = Alignment.Center,
                    ) {
                        val motion = Modifier
                            .fillMaxSize()
                            .artMotion(art, s.art)
                            .let { if (s.art == Art.VINYL) it.vinylSpin(art).clip(CircleShape).vinylGrooves() else it.clip(RoundedCornerShape(8.dp)) }
                        when {
                            song == null -> FakeCover(ui.song, palette, motion)
                            picture != null -> Image(picture.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = motion)
                            else -> Box(motion.background(lerp(cover, bg, 0.35f)))
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            val (title, artist) = if (song != null) song.title to song.artist else PREVIEW_SONGS[Math.floorMod(ui.song, PREVIEW_SONGS.size)]
                            KitText(title, 19.sp, color = text, weight = FontWeight.Bold)
                            KitText(artist, 13.sp, color = text.copy(alpha = 0.75f))
                        }
                        Box(
                            Modifier
                                .size(44.dp)
                                .part(Part.LIKE)
                                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button) {
                                    ui.liked = !ui.liked
                                    if (ui.liked) burst.fire()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(if (ui.liked) R.drawable.added else R.drawable.ic_add),
                                contentDescription = Lang.t(if (ui.liked) "Saved" else "Add"),
                                tint = if (ui.liked) accent else text,
                                modifier = Modifier.size(28.dp).likeBurst(burst, accent, highlight),
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Column(Modifier.fillMaxWidth().part(Part.SEEK)) {
                        androidx.compose.runtime.key(revision) {
                            AndroidView(
                                factory = { SeekStudio.styleView(it, -1, progress) },
                                update = { SeekStudio.setPosition(it, progress) },
                                modifier = Modifier.fillMaxWidth().height(30.dp).padding(horizontal = 0.dp),
                            )
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
                            val real = song === now && duration > 0
                            KitText(if (real) clock(position) else "1:24", 11.sp, color = text2, modifier = Modifier.weight(1f))
                            KitText(if (real) clock(duration) else "3:41", 11.sp, color = text2)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        Modifier.fillMaxWidth().part(Part.BUTTONS),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(painterResource(R.drawable.ic_player_shuffle), contentDescription = null, tint = text2, modifier = Modifier.size(24.dp))
                        VibeControl(
                            painter = painterResource(R.drawable.ic_player_back),
                            contentDescription = Lang.t("Previous"),
                            iconSize = 34.dp,
                            tint = text,
                            direction = -1,
                            cover = cover,
                            onClick = { skip(-1) },
                        )
                        if (s.button == ButtonStyle.CLASSIC) {
                            val source = remember { MutableInteractionSource() }
                            Box(
                                Modifier
                                    .size(66.dp)
                                    .vibePress(source)
                                    .clip(CircleShape)
                                    .background(Color.White)
                                    .clickable(interactionSource = source, indication = null, role = Role.Button) { ui.playing = !ui.playing },
                                contentAlignment = Alignment.Center,
                            ) {
                                VibeTransportGlyph(loading = false, playing = ui.playing, tint = Color.Black, size = 28.dp, stroke = 3.dp)
                            }
                        } else {
                            VibePlayButton(
                                style = s.button,
                                playing = ui.playing,
                                loading = false,
                                label = Lang.t(if (ui.playing) "Pause" else "Play"),
                                cover = cover,
                                onClick = { ui.playing = !ui.playing },
                                size = 66.dp,
                            )
                        }
                        VibeControl(
                            painter = painterResource(R.drawable.ic_player_skip),
                            contentDescription = Lang.t("Next"),
                            iconSize = 34.dp,
                            tint = text,
                            direction = 1,
                            cover = cover,
                            onClick = { skip(1) },
                        )
                        Icon(painterResource(R.drawable.ic_repeat), contentDescription = null, tint = text2, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
    }
}

/** [ms] as minutes and seconds, as the seek bar shows times. */
private fun clock(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

/** Draws a made-up album cover for preview song [song] in colours that go with [palette]. */
@Composable
internal fun FakeCover(song: Int, palette: IntArray, modifier: Modifier) {
    val base = coverColor(song, palette)
    val second = when (song % 3) {
        0 -> Color(0xFF1B1F4B)
        1 -> Color(0xFF3A0B2E)
        else -> Color(0xFF06343A)
    }
    val note = remember { Path() }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(Brush.linearGradient(listOf(base, second), start = Offset(0f, 0f), end = Offset(w, h)))
        when (song % 3) {
            0 -> {
                drawCircle(Color.White.copy(alpha = 0.85f), w * 0.2f, Offset(w * 0.7f, h * 0.3f))
                for (k in 0 until 4) {
                    drawRect(Color.White.copy(alpha = 0.12f + k * 0.05f), Offset(0f, h * (0.62f + k * 0.09f)), Size(w, h * 0.04f))
                }
            }
            1 -> {
                for (k in 0 until 5) {
                    drawCircle(Color.White.copy(alpha = 0.5f - k * 0.08f), w * (0.12f + k * 0.08f), Offset(w * 0.5f, h * 0.55f), style = Stroke(width = w * 0.02f))
                }
            }
            else -> {
                for (k in 0 until 3) {
                    val y = h * (0.45f + k * 0.14f)
                    note.reset()
                    note.moveTo(0f, y)
                    note.cubicTo(w * 0.3f, y - h * 0.12f, w * 0.6f, y + h * 0.12f, w, y)
                    drawPath(note, Color.White.copy(alpha = 0.55f - k * 0.13f), style = Stroke(width = w * 0.03f))
                }
                drawCircle(Color(0xFFFFE08A), w * 0.12f, Offset(w * 0.25f, h * 0.25f))
            }
        }
        val r = w * 0.055f
        val nx = w * 0.16f
        val ny = h * 0.84f
        drawCircle(Color.White.copy(alpha = 0.9f), r, Offset(nx, ny))
        drawRect(Color.White.copy(alpha = 0.9f), Offset(nx + r * 0.7f, ny - r * 3.4f), Size(r * 0.32f, r * 3.4f))
    }
}

/**
 * The layer over a preview that turns its parts into buttons. With nothing chosen, a softly
 * pulsing dot marks each part; once a part is chosen, the rest of the preview dims and a green
 * frame outlines it. The chosen part gets no button of its own, so taps reach the preview and its
 * animation can be tried. While [tour] is on, each part is outlined in turn, to show new
 * listeners what can be tapped.
 */
@Composable
internal fun PartOverlay(
    regions: Map<Part, Rect>,
    selected: Part?,
    onSelect: (Part) -> Unit,
    modifier: Modifier = Modifier,
    tour: Boolean = false,
) {
    val density = LocalDensity.current
    val target = selected?.let { regions[it] }
    val frame = remember { Animatable(Rect.Zero, Rect.VectorConverter) }
    val shown by animateFloatAsState(if (target != null) 1f else 0f, tween(220), label = "Spotlight")
    LaunchedEffect(target) {
        if (target == null) return@LaunchedEffect
        if (frame.value == Rect.Zero) frame.snapTo(target)
        else frame.animateTo(target, spring(dampingRatio = 0.82f, stiffness = 420f))
    }
    // The dots and the tour move only while no part is chosen. With a part open they are not
    // drawn, so the overlay stays still and asks for no frames.
    val hints = if (selected == null) hintMotion(regions.size.coerceAtLeast(1)) else null
    Box(modifier) {
        regions.forEach { (part, r) ->
            if (part == selected) return@forEach
            Box(
                Modifier
                    .offset { IntOffset(r.left.roundToInt(), r.top.roundToInt()) }
                    .size(with(density) { r.width.toDp() }, with(density) { r.height.toDp() })
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(part) }
                    .semantics {
                        contentDescription = Lang.t("Change") + " " + Lang.t(part.title)
                        role = Role.Button
                    },
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            val pad = 3.dp.toPx()
            val corner = 12.dp.toPx()
            if (shown > 0f && frame.value != Rect.Zero) {
                val r = frame.value.inflate(pad)
                val spotlight = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRoundRect(RoundRect(Rect(Offset.Zero, size), CornerRadius(22.dp.toPx())))
                    addRoundRect(RoundRect(r, CornerRadius(corner)))
                }
                drawPath(spotlight, Color.Black.copy(alpha = 0.55f * shown))
                drawRoundRect(Kit.Accent.copy(alpha = shown), r.topLeft, r.size, CornerRadius(corner), style = Stroke(width = 2.dp.toPx()))
            }
            val wave = hints?.wave?.value ?: 0f
            if (hints != null && tour && regions.isNotEmpty()) {
                val step = hints.step.value
                val list = regions.values.toList()
                val r = list[step.toInt().coerceIn(0, list.size - 1)].inflate(pad)
                val fade = kotlin.math.sin(Math.PI * (step - step.toInt())).toFloat()
                drawRoundRect(Kit.Accent.copy(alpha = 0.14f * fade), r.topLeft, r.size, CornerRadius(corner))
                drawRoundRect(Kit.Accent.copy(alpha = 0.9f * fade), r.topLeft, r.size, CornerRadius(corner), style = Stroke(width = 2.dp.toPx()))
            }
            if (hints != null) {
                regions.values.forEach { r ->
                    val c = Offset(r.right - 12.dp.toPx(), r.top + 12.dp.toPx())
                    drawCircle(Kit.Accent.copy(alpha = 0.45f * (1f - wave)), 4.dp.toPx() + 8.dp.toPx() * wave, c)
                    drawCircle(Color.Black.copy(alpha = 0.35f), 5.5f.dp.toPx(), c)
                    drawCircle(Color.White, 3.5f.dp.toPx(), c)
                }
            }
        }
    }
}

/** The motion of [PartOverlay]'s hints: the dots' growing ring and the tour's position. */
private class HintMotion(val wave: State<Float>, val step: State<Float>)

/**
 * Runs the hint motion while it is composed. The tour moves through [stops] parts, 1.4 seconds
 * each: the whole number of [HintMotion.step] is the part, the fraction how far its outline has
 * faded in and out.
 */
@Composable
private fun hintMotion(stops: Int): HintMotion {
    val active = com.music.spotui.ui.components.rememberAnimationsActive()
    if (!active) {
        val still = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
        return remember(still) { HintMotion(still, still) }
    }
    val pulse = rememberInfiniteTransition(label = "Hints")
    val wave = pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "Hint")
    val step = pulse.animateFloat(0f, stops.toFloat(), infiniteRepeatable(tween(1400 * stops, easing = LinearEasing), RepeatMode.Restart), label = "Tour")
    return remember(wave, step) { HintMotion(wave, step) }
}

/** The filters the previews show: all of Home's, with Wrapped while Home shows it. */
internal fun previewFacets(): List<com.music.spotui.ui.screens.HomeFacet> =
    com.music.spotui.ui.screens.HomeFacet.entries.filter {
        it != com.music.spotui.ui.screens.HomeFacet.WRAPPED || com.music.spotui.home.wrappedChipShown()
    }

/** A frame around a preview, as the edge of a phone. */
internal fun Modifier.phoneEdge(): Modifier = border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(22.dp))
