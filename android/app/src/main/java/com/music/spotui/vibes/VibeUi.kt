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

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.SizeTransform
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.background
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.spotui.R
import com.music.spotui.di.SongPlayer
import com.music.spotui.lyrics.SpicyPerformance
import com.music.spotui.ui.components.DrawInvalidationSignal
import com.music.spotui.ui.components.FRAME_STEP_MS
import com.music.spotui.ui.components.accentOnDark
import com.music.spotui.ui.components.awaitDecorStep
import com.music.spotui.ui.components.awaitFrameStep
import com.music.spotui.ui.components.drawBehindSignal
import com.music.spotui.ui.components.haptic
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.theme.ZiroAccent
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

// ---------------------------------------------------------------------------------------------
// Full-screen particles and decorations
// ---------------------------------------------------------------------------------------------

/**
 * Draws the chosen particles and decoration over the app. It takes no touches, pauses while the
 * app is hidden, draws at the effect's own frame rate (lower on low-end phones and in Battery
 * Saver) and is left out entirely when the system asks for reduced motion. Falling effects are
 * only drawn while the listener has switched them on. [onPlayer] tells
 * whether Now Playing is the current screen, for the "Show on" choice.
 */
@Composable
fun VibeLayer(onPlayer: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val s = Vibes.effective
    val show = when (s.where) {
        Where.EVERYWHERE -> true
        Where.PLAYER -> onPlayer
        Where.TABS -> !onPlayer
    }
    val particles = if (show && s.falling) s.particles else Particles.OFF
    val decor = if (show) s.decor else Decor.NONE
    val density = LocalDensity.current
    val decorTop = with(density) { max(0f, WindowInsets.statusBars.getTop(this) - DECOR_OVER_STATUS_BAR.toPx()) }
    val topPart = with(density) { decorTop.toDp() }
    if (CustomizeMode.open) {
        Spacer(modifier.fillMaxWidth().height(topPart + decor.editedReach).customizePart(Part.DECOR))
    }
    if (particles == Particles.OFF && decor == Decor.NONE) return
    // Observe the battery mode so switching between Off and Battery saver hides or restores the
    // layer immediately without waiting for activity recreation.
    remember(context) { com.music.spotui.power.PowerMode.mode(context) }
    val powerMode by com.music.spotui.power.PowerMode.state.collectAsState()
    if (remember(powerMode) { Vibes.reducedMotion(context) }) return
    val playing = SongPlayer.currentState()?.playingState?.value ?: false
    VibeScene(
        particles = particles,
        amount = s.amount.scale,
        decor = decor,
        playing = playing,
        restWhenPaused = true,
        // The wire hangs just under the status bar icons, so the decorations stay clear of titles.
        decorTop = decorTop,
        // With only a decoration to draw, the layer is no taller than what hangs there, so a moving
        // decoration has only its own strip of the screen drawn again.
        modifier = if (particles == Particles.OFF) {
            modifier.fillMaxWidth().height(topPart + decor.reach)
        } else {
            modifier.fillMaxSize()
        },
        room = 0.dp,
    )
}

/** How far the wire of a decoration hangs over the lower edge of the status bar. */
private val DECOR_OVER_STATUS_BAR = 9.dp

/**
 * The space Now Playing leaves above its top row while a decoration hangs there, so that a chain
 * along the top edge stays clear of the row: as much as on a high screen, and more in a window
 * without a status bar, such as the lower half of a split screen. Zero without a decoration.
 */
@Composable
internal fun roomUnderDecor(): Dp {
    val context = LocalContext.current
    val s = Vibes.effective
    val powerMode by com.music.spotui.power.PowerMode.state.collectAsState()
    if (s.decor == Decor.NONE || s.where == Where.TABS || remember(context, powerMode) { Vibes.reducedMotion(context) }) return 0.dp
    val statusBar = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() }
    return 16.dp + (DECOR_OVER_STATUS_BAR - statusBar).coerceAtLeast(0.dp)
}

/**
 * Draws [particles] and [decor] in this element. With [animate] off a single settled frame is
 * drawn, which the studio uses for its vibe cards. [decorTop] is where decorations hang from and
 * [room] how far anything may be drawn past the edges of this element.
 * With [restWhenPaused] on and no particles, a decoration slows to a stop over a few seconds
 * after the music pauses and asks for no frames until it plays again, so an idle screen costs
 * nothing to keep decorated.
 */
@Composable
fun VibeScene(
    particles: Particles,
    amount: Float,
    decor: Decor,
    playing: Boolean,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    restWhenPaused: Boolean = false,
    decorTop: Float = 0f,
    seed: Long = 11L,
    accent: Color = ZiroAccent,
    highlight: Color = ZiroRed,
    room: Dp = 40.dp,
) {
    val context = LocalContext.current
    val powerMode by com.music.spotui.power.PowerMode.state.collectAsState()
    val lite = remember(context, powerMode) { Vibes.lite(context) }
    val density = LocalDensity.current.density
    val accentArgb = accent.toArgb()
    val highlightArgb = highlight.toArgb()
    val scaled = amount * (if (lite) 0.6f else 1f)
    val field = remember(particles, scaled, accentArgb, highlightArgb, seed) {
        if (particles == Particles.OFF) null else VibeField(particles, scaled, density, accentArgb, highlightArgb, seed)
    }
    val decorPainter = remember(density) { VibeDecor(density) }
    val drawSignal = remember { DrawInvalidationSignal() }
    val clock = remember { floatArrayOf(if (animate) 0f else 1.7f) }
    val warmed = remember(field) { booleanArrayOf(false) }
    val playingNow = rememberUpdatedState(playing)
    val decorCache = remember { DecorBitmapCache() }
    val resting = remember { mutableStateOf(!animate || (restWhenPaused && particles == Particles.OFF && !playing)) }
    androidx.compose.runtime.DisposableEffect(decorCache) {
        onDispose { decorCache.release() }
    }
    // With nothing chosen there is nothing to draw, so no frames are asked for.
    if (animate && (field != null || decor != Decor.NONE)) {
        LaunchedEffect(field, decor, lite, restWhenPaused) {
            val step = field?.frameMs ?: decorPainter.frameMs(decor)
            val rests = restWhenPaused && field == null
            var last = 0L
            var energy = 1f
            // How fast the decoration's clock runs: 1 while the music plays, easing to 0 after
            // it pauses when [rests] is on. Start settled when playback is already paused so
            // opening Home draws a single still frame instead of decaying for several seconds.
            var pace = if (rests && !playingNow.value) 0f else 1f
            resting.value = rests && pace == 0f
            while (true) {
                if (!SpicyPerformance.analyze()) {
                    last = 0L
                    com.music.spotui.ui.components.awaitVisible()
                    continue
                }
                if (rests && pace == 0f) {
                    resting.value = true
                    // Settled: the last frame stays on screen until the music plays again.
                    snapshotFlow { playingNow.value }.first { it }
                    resting.value = false
                    decorCache.release()
                    last = 0L
                }
                awaitDecorStep(step) { now ->
                    val dt = if (last == 0L) 0.016f else ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                    last = now
                    val playingFrame = playingNow.value
                    // Particles drift more slowly while the music is paused.
                    val target = if (playingFrame) 1f else 0.4f
                    energy += (target - energy) * min(1f, dt * 2f)
                    field?.step(dt, energy)
                    if (rests) {
                        val wanted = if (playingFrame) 1f else 0f
                        pace += (wanted - pace) * min(1f, dt * 1.5f)
                        if (wanted == 0f && pace < 0.01f) pace = 0f
                    }
                    clock[0] += dt * pace
                    drawSignal.invalidate()
                }
            }
        }
    }
    Spacer(
        modifier
            .redrawnAlone(room)
            .drawBehindSignal(drawSignal) {
                drawIntoCanvas { canvas ->
                    val native = canvas.nativeCanvas
                    field?.let {
                        it.resize(size.width, size.height)
                        if (!animate && !warmed[0]) {
                            // A still card shows the effect a few seconds in, with particles spread out.
                            warmed[0] = true
                            repeat(70) { _ -> it.step(0.05f, 1f) }
                        }
                        it.draw(native)
                    }
                    if (decor != Decor.NONE) {
                        if (field == null && (!animate || resting.value)) {
                            decorCache.draw(native, decorPainter, decor, size.width, size.height, decorTop, clock[0], accentArgb, highlightArgb)
                        } else {
                            decorCache.release()
                            decorPainter.draw(native, decor, size.width, decorTop, clock[0], accentArgb, highlightArgb)
                        }
                    }
                }
            },
    )
}

/**
 * Caches a settled top decoration into a tightly cropped bitmap so scrolling content underneath
 * composites one small textured quad instead of redrawing dozens of translucent shapes or blending
 * empty transparent pixels below the decoration on every frame.
 */
private class DecorBitmapCache {
    private var bitmap: android.graphics.Bitmap? = null
    private var key: String? = null
    private var offsetY: Float = 0f

    fun draw(
        target: android.graphics.Canvas,
        painter: VibeDecor,
        decor: Decor,
        width: Float,
        height: Float,
        top: Float,
        time: Float,
        accent: Int,
        highlight: Int,
    ) {
        val iw = kotlin.math.ceil(width).toInt()
        val ih = kotlin.math.ceil(height).toInt()
        if (iw <= 0 || ih <= 0 || iw > 2048 || ih > 1024) {
            painter.draw(target, decor, width, top, time, accent, highlight)
            return
        }
        val nextKey = "$iw:$ih:${decor.ordinal}:$top:$time:$accent:$highlight"
        var bmp = bitmap
        if (bmp == null || bmp.isRecycled || key != nextKey) {
            bmp?.recycle()
            bitmap = null
            val full = android.graphics.Bitmap.createBitmap(iw, ih, android.graphics.Bitmap.Config.ARGB_8888)
            val offscreen = android.graphics.Canvas(full)
            painter.draw(offscreen, decor, width, top, time, accent, highlight)
            val row = IntArray(iw)
            var minY = ih
            var maxY = -1
            for (y in 0 until ih) {
                full.getPixels(row, 0, iw, 0, y, iw, 1)
                var hasInk = false
                for (x in 0 until iw) {
                    if ((row[x] ushr 24) != 0) {
                        hasInk = true
                        break
                    }
                }
                if (hasInk) {
                    if (y < minY) minY = y
                    maxY = y
                }
            }
            if (maxY < minY) {
                full.recycle()
                key = nextKey
                offsetY = 0f
                return
            }
            val cropTop = max(0, minY - 1)
            val cropBottom = min(ih - 1, maxY + 1)
            val cropH = cropBottom - cropTop + 1
            bmp = if (cropTop == 0 && cropH == ih) {
                full
            } else {
                android.graphics.Bitmap.createBitmap(full, 0, cropTop, iw, cropH).also { full.recycle() }
            }
            bitmap = bmp
            offsetY = cropTop.toFloat()
            key = nextKey
        }
        if (!bmp.isRecycled) {
            target.drawBitmap(bmp, 0f, offsetY, null)
        }
    }

    fun release() {
        bitmap?.recycle()
        bitmap = null
        key = null
        offsetY = 0f
    }
}

// ---------------------------------------------------------------------------------------------
// Tap feel
// ---------------------------------------------------------------------------------------------

/**
 * Adds the chosen tap feel (bounce, jelly or ripple) and the optional haptic tick to a control
 * whose clickable uses [source]. The ripple ring is drawn in [ring].
 */
@Composable
fun Modifier.vibePress(source: MutableInteractionSource, ring: Color = Color.White, strength: Float = 1f): Modifier {
    val s = Vibes.current
    val press = s.press
    val haptics = s.haptics
    if (press == Press.OFF && !haptics) return this
    val view = LocalView.current
    val sx = remember { Animatable(1f) }
    val sy = remember { Animatable(1f) }
    val wave = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(source, press, haptics, strength) {
        source.interactions.collect { interaction ->
            val inX = when (press) { Press.JELLY -> 1f + 0.12f * strength; Press.OFF -> 1f; else -> 1f - 0.13f * strength }
            val inY = when (press) { Press.JELLY -> 1f - 0.14f * strength; Press.OFF -> 1f; else -> 1f - 0.13f * strength }
            val back = if (press == Press.JELLY) spring<Float>(dampingRatio = 0.28f, stiffness = 380f)
            else spring(dampingRatio = 0.38f, stiffness = 620f)
            when (interaction) {
                is PressInteraction.Press -> if (press != Press.OFF) {
                    scope.launch { sx.animateTo(inX, tween(100, easing = FastOutSlowInEasing)) }
                    scope.launch { sy.animateTo(inY, tween(100, easing = FastOutSlowInEasing)) }
                }
                is PressInteraction.Release -> {
                    if (haptics) view.haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                    if (press != Press.OFF) {
                        // A quick tap releases before the squeeze shows, so the squeeze runs first.
                        scope.launch { sx.animateTo(inX, tween(70)); sx.animateTo(1f, back) }
                        scope.launch { sy.animateTo(inY, tween(70)); sy.animateTo(1f, back) }
                    }
                    if (press == Press.RIPPLE) scope.launch { wave.snapTo(0f); wave.animateTo(1f, tween(560, easing = FastOutSlowInEasing)) }
                }
                is PressInteraction.Cancel -> {
                    scope.launch { sx.animateTo(1f, spring()) }
                    scope.launch { sy.animateTo(1f, spring()) }
                }
            }
        }
    }
    return this
        .drawBehind {
            val p = wave.value
            if (p < 1f) {
                val r = size.minDimension / 2f
                drawCircle(ring.copy(alpha = 0.55f * (1f - p)), radius = r * (1f + 0.75f * p), style = Stroke(width = (2.5f * (1f - p) + 0.6f) * density))
            }
        }
        .graphicsLayer { scaleX = sx.value; scaleY = sy.value }
}

// ---------------------------------------------------------------------------------------------
// Play and pause symbol
// ---------------------------------------------------------------------------------------------

/**
 * The play, pause and loading symbol with the chosen change animation. [glyph] FADE keeps the
 * original drawables; MORPH draws the shapes and blends one into the other.
 *
 * [starting] is true from the moment a start is asked for, before [loading] (which callers show
 * only after a short delay) turns on: the symbol changes to pause at once, so a tap is answered
 * even when the first audio takes a while. Loading draws [LoadingGlyph]; when it ends the ring
 * closes, widens and fades while the symbol springs back in. [waiting] selects the ring for an
 * open-ended wait for a connection.
 */
@OptIn(androidx.compose.animation.ExperimentalAnimationApi::class)
@Composable
fun VibeTransportGlyph(
    loading: Boolean,
    playing: Boolean,
    tint: Color,
    size: Dp,
    stroke: Dp,
    glyph: Glyph = Vibes.current.glyph,
    starting: Boolean = false,
    waiting: Boolean = false,
) {
    AnimatedContent(
        targetState = loading,
        transitionSpec = {
            if (targetState) {
                // The ring grows in from the middle.
                (fadeIn(tween(200)) + scaleIn(tween(280, easing = FastOutSlowInEasing), initialScale = 0.7f)) togetherWith
                    fadeOut(tween(140)) using SizeTransform(clip = false)
            } else {
                // The audio started: the closed ring widens and fades, and the symbol springs in.
                (fadeIn(tween(180, delayMillis = 110)) +
                    scaleIn(spring(dampingRatio = 0.55f, stiffness = 520f), initialScale = 0.55f)) togetherWith
                    (fadeOut(tween(240, delayMillis = 170)) + scaleOut(tween(420, delayMillis = 90), targetScale = 1.35f)) using
                    SizeTransform(clip = false)
            }
        },
        label = "Playback control",
    ) { busy ->
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            if (busy) {
                LoadingGlyph(
                    tint = tint,
                    size = size,
                    stroke = stroke,
                    waiting = waiting,
                    done = transition.targetState == androidx.compose.animation.EnterExitState.PostExit,
                )
            } else when (glyph) {
                Glyph.MORPH -> MorphGlyph(playing || starting, tint, Modifier.fillMaxSize())
                Glyph.FADE -> AnimatedContent(
                    targetState = playing || starting,
                    transitionSpec = { fadeIn(tween(170)) togetherWith fadeOut(tween(120)) },
                    label = "Play pause",
                ) { on -> TransportIcon(on, tint, Modifier.fillMaxSize()) }
                else -> TurningGlyph(playing || starting, tint, glyph)
            }
        }
    }
}

@Composable
private fun TransportIcon(playing: Boolean, tint: Color, modifier: Modifier) {
    Icon(
        painterResource(if (playing) R.drawable.ic_playing else R.drawable.play_svgrepo_com),
        contentDescription = null,
        modifier = modifier,
        tint = tint,
    )
}

/** Swaps the symbol with a spin, a flip or a pop. */
@Composable
private fun TurningGlyph(playing: Boolean, tint: Color, glyph: Glyph) {
    val turn = remember { Animatable(0f) }
    var shown by remember { mutableStateOf(playing) }
    LaunchedEffect(playing) {
        if (playing == shown) return@LaunchedEffect
        shown = playing
        turn.snapTo(1f)
        turn.animateTo(0f, if (glyph == Glyph.POP) spring(dampingRatio = 0.42f, stiffness = 520f) else spring(dampingRatio = 0.7f, stiffness = 420f))
    }
    TransportIcon(
        shown, tint,
        Modifier.fillMaxSize().graphicsLayer {
            val t = turn.value
            when (glyph) {
                Glyph.SPIN -> { rotationZ = -180f * t; val sc = 1f - 0.35f * abs(t); scaleX = sc; scaleY = sc }
                Glyph.FLIP -> { rotationY = 90f * t; cameraDistance = 14f * density }
                Glyph.POP -> { val sc = 1f - 0.7f * t; scaleX = sc; scaleY = sc; alpha = (1f - t).coerceIn(0f, 1f) }
                else -> Unit
            }
        },
    )
}

/** A play triangle that morphs into two pause bars and back. */
@Composable
private fun MorphGlyph(playing: Boolean, tint: Color, modifier: Modifier) {
    val progress by animateFloatAsState(
        targetValue = if (playing) 1f else 0f,
        animationSpec = tween(280, easing = FastOutSlowInEasing),
        label = "Morph",
    )
    val path = remember { Path() }
    Canvas(modifier) { drawPlayPause(progress, tint, path) }
}

/** Draws the morph between play (p = 0) and pause (p = 1). */
fun DrawScope.drawPlayPause(p: Float, color: Color, path: Path) {
    val w = size.width
    val h = size.height
    fun mix(a: Float, b: Float) = a + (b - a) * p
    // The shapes match the play and pause drawables once the round stroke below is added.
    // Play: a triangle split into two quads at its middle so it can become two bars.
    val left = 0.285f * w; val right = 0.83f * w; val top = 0.175f * h; val bottom = 0.825f * h; val mid = 0.5f * h
    val split = (left + right) / 2f
    val splitTop = top + (mid - top) * 0.5f
    val splitBottom = bottom - (bottom - mid) * 0.5f
    // Pause: two bars.
    val barTop = 0.243f * h; val barBottom = 0.757f * h
    val x0 = 0.285f * w; val x1 = 0.382f * w; val x2 = 0.618f * w; val x3 = 0.715f * w
    path.reset()
    path.moveTo(mix(left, x0), mix(top, barTop))
    path.lineTo(mix(split, x1), mix(splitTop, barTop))
    path.lineTo(mix(split, x1), mix(splitBottom, barBottom))
    path.lineTo(mix(left, x0), mix(bottom, barBottom))
    path.close()
    path.moveTo(mix(split, x2), mix(splitTop, barTop))
    path.lineTo(mix(right, x3), mix(mid, barTop))
    path.lineTo(mix(right, x3), mix(mid, barBottom))
    path.lineTo(mix(split, x2), mix(splitBottom, barBottom))
    path.close()
    drawPath(path, color)
    // A round stroke softens the corners like the drawn icons.
    drawPath(path, color, style = Stroke(width = 0.07f * w, join = StrokeJoin.Round, cap = StrokeCap.Round))
}

// ---------------------------------------------------------------------------------------------
// Button faces
// ---------------------------------------------------------------------------------------------

/** Colours a button face needs from the theme and the playing song. */
@Stable
class FaceColors(val cover: Color, val accent: Color, val highlight: Color, val text: Color, val background: Color)

@Composable
fun rememberFaceColors(cover: Color): FaceColors =
    FaceColors(cover, ZiroAccent, ZiroRed, ZiroTextPrimary, ZiroBackground)

/** The face colours of Now Playing's controls. Its page is dark in every theme, so the text colour is white there. */
@Composable
private fun playerFaceColors(cover: Color): FaceColors =
    FaceColors(cover, accentOnDark(ZiroAccent), accentOnDark(ZiroRed), Color.White, if (ZiroBackground.luminance() > 0.3f) Color(0xFF101010) else ZiroBackground)

private fun lum(c: Color): Float = VibeField.luminance(c.toArgb())

/** The symbol colour that reads best on the face of [style]. */
fun glyphColor(style: ButtonStyle, c: FaceColors): Color = when (style) {
    ButtonStyle.CLASSIC -> Color.Black
    ButtonStyle.GLASS, ButtonStyle.MINIMAL -> Color.White
    ButtonStyle.NEON -> c.accent
    ButtonStyle.RING -> c.text
    ButtonStyle.CANDY -> Color(0xFFD62839)
    ButtonStyle.DISCO -> Color(0xFF111116)
    ButtonStyle.COVER -> if (lum(coverFace(c.cover)) > 0.62f) Color(0xFF111111) else Color.White
    ButtonStyle.GRADIENT -> if ((lum(c.accent) + lum(c.highlight)) / 2f > 0.62f) Color(0xFF111111) else Color.White
    ButtonStyle.SQUARE -> if (lum(c.accent) > 0.6f) c.background else Color.White
}

private fun coverFace(cover: Color): Color {
    // Very dark covers are lifted so the face still reads as a colour.
    val l = lum(cover)
    return if (l < 0.42f) lerp(cover, Color.White, (0.42f - l) * 1.1f) else cover
}

/** True for styles that put a small bubble behind the previous, next, shuffle and repeat icons. */
fun ButtonStyle.sideBubble(): Boolean = this == ButtonStyle.GLASS || this == ButtonStyle.NEON || this == ButtonStyle.RING

/**
 * Draws the face of a round control in [style]. [time] drives the moving styles (candy stripes
 * and the disco ball) and [glow] (0 to 1) brightens neon and disco with the music.
 */
fun DrawScope.drawFace(style: ButtonStyle, c: FaceColors, time: Float, glow: Float, small: Boolean = false) {
    val r = size.minDimension / 2f
    val center = Offset(size.width / 2f, size.height / 2f)
    when (style) {
        ButtonStyle.CLASSIC -> drawCircle(Color.White, r, center)
        ButtonStyle.MINIMAL -> Unit
        ButtonStyle.GLASS -> drawGlass(center, r, c.cover, small)
        ButtonStyle.NEON -> {
            drawCircle(c.background.copy(alpha = 0.55f), r, center)
            val g = 0.65f + 0.35f * glow
            for (k in 3 downTo 1) {
                drawCircle(c.accent.copy(alpha = 0.09f * g * (4 - k)), r - 1.dp.toPx() + k * 1.6.dp.toPx(), center, style = Stroke(width = k * 2.6.dp.toPx()))
            }
            drawCircle(c.accent, r - 1.2.dp.toPx(), center, style = Stroke(width = (if (small) 1.4f else 2f).dp.toPx()))
        }
        ButtonStyle.COVER -> drawCircle(coverFace(c.cover), r, center)
        ButtonStyle.GRADIENT -> drawCircle(
            Brush.linearGradient(listOf(c.accent, c.highlight), start = center - Offset(r, r), end = center + Offset(r, r)), r, center,
        )
        ButtonStyle.RING -> drawCircle(c.text, r - 1.dp.toPx(), center, style = Stroke(width = (if (small) 1.5f else 2.2f).dp.toPx()))
        ButtonStyle.SQUARE -> drawRoundRect(c.accent, topLeft = center - Offset(r, r), size = Size(r * 2, r * 2), cornerRadius = CornerRadius(r * 0.62f))
        ButtonStyle.CANDY -> drawCandy(center, r, time)
        ButtonStyle.DISCO -> drawDisco(center, r, time, glow, c)
    }
}

private fun DrawScope.drawGlass(center: Offset, r: Float, cover: Color, small: Boolean) {
    // A soft shadow under the bubble.
    drawCircle(
        Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.26f), Color.Transparent), center = center + Offset(0f, r * 0.14f), radius = r * 1.22f),
        r * 1.22f, center + Offset(0f, r * 0.14f),
    )
    // The body: a clear tint of the cover with a brighter top.
    drawCircle(
        Brush.radialGradient(
            listOf(Color.White.copy(alpha = 0.2f), lerp(Color.White, cover, 0.5f).copy(alpha = 0.1f), Color.White.copy(alpha = 0.06f)),
            center = center - Offset(0f, r * 0.35f), radius = r * 1.35f,
        ),
        r, center,
    )
    // Light gathered at the bottom, as thick glass does.
    drawCircle(
        Brush.radialGradient(listOf(Color.White.copy(alpha = 0.22f), Color.Transparent), center = center + Offset(0f, r * 0.62f), radius = r * 0.72f),
        r, center,
    )
    // The rim: bright top-left, dim sides, a second shine bottom-right.
    drawCircle(
        Brush.linearGradient(
            listOf(Color.White.copy(alpha = 0.8f), Color.White.copy(alpha = 0.08f), Color.White.copy(alpha = 0.06f), Color.White.copy(alpha = 0.45f)),
            start = center - Offset(r, r), end = center + Offset(r, r),
        ),
        r - 0.7.dp.toPx(), center, style = Stroke(width = (if (small) 1f else 1.4f).dp.toPx()),
    )
    // The specular highlight across the top.
    drawOval(
        Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.5f), Color.White.copy(alpha = 0f)), startY = center.y - r * 0.9f, endY = center.y - r * 0.15f),
        topLeft = Offset(center.x - r * 0.6f, center.y - r * 0.86f), size = Size(r * 1.2f, r * 0.66f),
    )
}

private val candyRing = Path()

private fun DrawScope.drawCandy(center: Offset, r: Float, time: Float) {
    drawCircle(Color.White, r, center)
    candyRing.reset()
    candyRing.addOval(androidx.compose.ui.geometry.Rect(center, r))
    candyRing.addOval(androidx.compose.ui.geometry.Rect(center, r * 0.74f))
    candyRing.fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
    val stripe = r * 0.24f
    // The stripes turn slowly, like a candy cane being twisted.
    val shift = (time * r * 0.35f) % (stripe * 2f)
    clipPath(candyRing) {
        rotate(-35f, center) {
            var x = center.x - r * 1.6f + shift
            while (x < center.x + r * 1.6f) {
                drawRect(Color(0xFFD62839), topLeft = Offset(x, center.y - r * 1.6f), size = Size(stripe, r * 3.2f))
                x += stripe * 2f
            }
        }
    }
    drawCircle(Color(0x33000000), r * 0.74f, center, style = Stroke(width = 0.8.dp.toPx()))
    drawCircle(Color(0x22000000), r - 0.5.dp.toPx(), center, style = Stroke(width = 1.dp.toPx()))
}

/** The sphere outline that the mirror ball's facets are clipped to; drawing happens on the main thread only. */
private val discoClip = Path()

private fun DrawScope.drawDisco(center: Offset, r: Float, time: Float, glow: Float, c: FaceColors) {
    drawCircle(
        Brush.radialGradient(listOf(Color(0xFFF4F5F8), Color(0xFFA9ADB8), Color(0xFF4A4D57)), center = center - Offset(r * 0.3f, r * 0.35f), radius = r * 1.5f),
        r, center,
    )
    val rows = 7
    val cols = 9
    val step = PI.toFloat() / cols
    val turn = time * 0.7f
    val whole = floor(turn / step)
    val offset = turn - whole * step
    val gap = 0.6.dp.toPx()
    discoClip.reset()
    discoClip.addOval(androidx.compose.ui.geometry.Rect(center, r - 0.5.dp.toPx()))
    // Facets are flat rectangles, so they are clipped to the sphere's outline.
    clipPath(discoClip) {
    for (m in 0 until rows) {
        val lat0 = -PI.toFloat() / 2f + m * PI.toFloat() / rows
        val lat1 = lat0 + PI.toFloat() / rows
        val y0 = center.y + r * sin(lat0)
        val y1 = center.y + r * sin(lat1)
        val ring = cos((lat0 + lat1) / 2f)
        for (k in -1..cols) {
            var lon0 = -PI.toFloat() / 2f + k * step + offset
            var lon1 = lon0 + step
            if (lon1 <= -PI.toFloat() / 2f || lon0 >= PI.toFloat() / 2f) continue
            lon0 = max(lon0, -PI.toFloat() / 2f); lon1 = min(lon1, PI.toFloat() / 2f)
            val x0 = center.x + r * ring * sin(lon0)
            val x1 = center.x + r * ring * sin(lon1)
            if (x1 - x0 < gap * 2f || y1 - y0 < gap * 2f) continue
            // Facets facing the light are brighter; a few sparkle as the ball turns.
            val face = (cos((lon0 + lon1) / 2f + 0.5f) * 0.5f + 0.5f) * (1f - (m.toFloat() / rows) * 0.5f)
            val id = (k - whole.toInt()) * 31 + m * 17
            val sparkle = ((sin(id * 12.9898f + time * 3f) * 43758.547f) % 1f).let { abs(it) }
            val bright = (0.35f + 0.55f * face + if (sparkle > 0.93f) 0.6f * glow.coerceAtLeast(0.4f) else 0f).coerceIn(0f, 1f)
            val tint = when {
                sparkle > 0.985f -> c.accent
                sparkle > 0.97f -> c.highlight
                else -> Color(bright, bright, bright * 1.02f)
            }
            drawRect(tint.copy(alpha = 0.92f), topLeft = Offset(x0 + gap, y0 + gap), size = Size(x1 - x0 - gap * 2f, y1 - y0 - gap * 2f))
        }
    }
    }
    drawCircle(Color.White.copy(alpha = 0.35f), r * 0.16f, center - Offset(r * 0.42f, r * 0.46f))
    drawCircle(Color.Black.copy(alpha = 0.18f), r - 0.5.dp.toPx(), center, style = Stroke(width = 1.dp.toPx()))
}

/** A clock in seconds that runs only while [running], for the moving button faces. */
@Composable
fun rememberFaceClock(running: Boolean): androidx.compose.runtime.State<Float> {
    val clock = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running) {
        if (!running) return@LaunchedEffect
        var last = 0L
        while (true) {
            if (!SpicyPerformance.analyze()) {
                last = 0L
                com.music.spotui.ui.components.awaitVisible()
                continue
            }
            // The shared 30 a second steps are plenty for a slowly turning face.
            awaitFrameStep { now ->
                if (last != 0L) clock.floatValue += ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                last = now
            }
        }
    }
    return clock
}

/**
 * The large Now Playing play button in [style]. It keeps the content description and click
 * handling of the original button and adds the chosen tap feel.
 */
@Composable
fun VibePlayButton(
    style: ButtonStyle,
    playing: Boolean,
    loading: Boolean,
    label: String,
    cover: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    starting: Boolean = false,
    waiting: Boolean = false,
) {
    val colors = playerFaceColors(cover)
    val source = remember { MutableInteractionSource() }
    val moving = (style == ButtonStyle.DISCO || style == ButtonStyle.CANDY) && playing
    val clock = rememberFaceClock(moving)
    val glow = if (playing) 1f else 0.35f
    val tint = glyphColor(style, colors)
    Box(
        modifier = modifier
            .size(size)
            .vibePress(source, ring = if (style == ButtonStyle.NEON) colors.accent else Color.White)
            // Neon and glass faces draw a little past the button.
            .redrawnAlone(room = size / 4)
            .drawBehind { drawFace(style, colors, clock.value, glow) }
            .semantics { contentDescription = label }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        VibeTransportGlyph(
            loading = loading,
            playing = playing,
            tint = tint,
            size = if (style == ButtonStyle.MINIMAL) size * 0.62f else size * 0.44f,
            stroke = 3.dp,
            starting = starting,
            waiting = waiting,
        )
    }
}

/**
 * A previous, next, shuffle or repeat control. Styles with side bubbles draw a small face
 * behind the icon. [direction] (-1 or 1) makes previous and next dash sideways when tapped.
 */
@Composable
fun VibeControl(
    painter: Painter,
    contentDescription: String,
    iconSize: Dp,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    direction: Int = 0,
    cover: Color = Color.Gray,
) {
    val s = Vibes.current
    val colors = playerFaceColors(cover)
    val source = remember { MutableInteractionSource() }
    val dash = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val bubble = s.button.sideBubble()
    val box = if (bubble) iconSize + 14.dp else iconSize
    val glyph = if (bubble) iconSize * 0.7f else iconSize
    Box(
        modifier = modifier
            .size(box)
            .vibePress(source, ring = if (s.button == ButtonStyle.NEON) colors.accent else Color.White, strength = 0.8f)
            .drawBehind { if (bubble) drawFace(s.button, colors, 0f, 0.5f, small = true) }
            .clickable(interactionSource = source, indication = null, role = Role.Button) {
                if (direction != 0 && s.press != Press.OFF) {
                    scope.launch {
                        dash.animateTo(1f, tween(110, easing = FastOutLinearInEasing))
                        dash.snapTo(-1f)
                        dash.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium))
                    }
                }
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painter,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(glyph).graphicsLayer {
                translationX = dash.value * 14.dp.toPx() * direction
                alpha = 1f - abs(dash.value) * 0.85f
            },
        )
    }
}

/**
 * The face behind the mini player's play button. Classic, Ring and Minimal keep the plain
 * symbol; the others draw a small face.
 */
fun ButtonStyle.miniFace(): Boolean = this != ButtonStyle.CLASSIC && this != ButtonStyle.MINIMAL

// ---------------------------------------------------------------------------------------------
// Like burst and tab bounce
// ---------------------------------------------------------------------------------------------

/** What flies out of the like button when a song is saved (see [LikeEffect]). */
@Stable
class LikeBurst internal constructor(private val scope: kotlinx.coroutines.CoroutineScope) {
    internal val progress = Animatable(1f)
    internal val pop = Animatable(1f)

    /** Starts the burst when the listener turned like bursts on. */
    fun fire() {
        if (!Vibes.current.likeBurst) return
        scope.launch { progress.snapTo(0f); progress.animateTo(1f, tween(760, easing = LinearEasing)) }
        scope.launch {
            pop.snapTo(0.6f)
            pop.animateTo(1f, spring(dampingRatio = 0.35f, stiffness = 500f))
        }
    }
}

@Composable
fun rememberLikeBurst(): LikeBurst {
    val scope = rememberCoroutineScope()
    return remember(scope) { LikeBurst(scope) }
}

/**
 * A like burst that fires by itself when [liked] turns true for the same [song], so a song that
 * was already saved does not burst when it starts playing.
 */
@Composable
fun rememberLikeBurst(liked: Boolean, song: Any?): LikeBurst {
    val burst = rememberLikeBurst()
    val last = remember { arrayOfNulls<Any>(2) }
    LaunchedEffect(liked, song) {
        val sameSong = last[0] == song && last[1] != null
        if (sameSong && liked && last[1] == false) burst.fire()
        last[0] = song
        last[1] = liked
    }
    return burst
}

/**
 * Draws [burst] around this element and pops it when the burst starts. [spread] scales how far
 * the pieces fly, for buttons in small cards.
 */
fun Modifier.likeBurst(burst: LikeBurst, colorA: Color, colorB: Color, spread: Float = 1f): Modifier = this
    .graphicsLayer { val s = burst.pop.value; scaleX = s; scaleY = s }
    .drawWithContent {
        drawContent()
        val p = burst.progress.value
        if (p >= 1f) return@drawWithContent
        drawLikeEffect(Vibes.current.likeEffect, p, colorA, colorB, Offset(size.width / 2f, size.height / 2f), size.minDimension / 2f, spread)
    }

private val burstPiece = Path()

/**
 * Draws one moment of a like effect around [center]: [p] runs from 0 to 1, and [base] is half the
 * size of the button it comes out of. [spread] scales how far the pieces fly.
 */
internal fun DrawScope.drawLikeEffect(effect: LikeEffect, p: Float, colorA: Color, colorB: Color, center: Offset, base: Float, spread: Float = 1f) {
    val ease = 1f - (1f - p) * (1f - p)
    val fade = (1f - p).coerceIn(0f, 1f)
    fun out(angle: Float, far: Float) = center + Offset(cos(angle) * far, sin(angle) * far)
    when (effect) {
        LikeEffect.HEARTS -> for (i in 0 until 9) {
            val angle = (-PI / 2 + (i - 4) * 0.42).toFloat()
            val pos = out(angle, base * (0.7f + 1.9f * ease * spread) * (if (i % 2 == 0) 1f else 0.82f)) - Offset(0f, base * 0.6f * p * spread)
            val s = base * (if (i % 2 == 0) 0.34f else 0.26f) * (1f - 0.4f * p)
            burstPiece.reset()
            burstPiece.moveTo(pos.x, pos.y + s * 0.72f)
            burstPiece.cubicTo(pos.x - s * 1.1f, pos.y + s * 0.04f, pos.x - s * 0.72f, pos.y - s * 1.04f, pos.x, pos.y - s * 0.48f)
            burstPiece.cubicTo(pos.x + s * 0.72f, pos.y - s * 1.04f, pos.x + s * 1.1f, pos.y + s * 0.04f, pos.x, pos.y + s * 0.72f)
            burstPiece.close()
            drawPath(burstPiece, (if (i % 3 == 0) colorB else colorA).copy(alpha = fade))
        }
        LikeEffect.STARS -> for (i in 0 until 8) {
            val angle = (-PI / 2 + i * PI / 4).toFloat()
            val pos = out(angle, base * (0.7f + 1.8f * ease * spread) * (if (i % 2 == 0) 1f else 0.74f))
            val s = base * (if (i % 2 == 0) 0.4f else 0.26f) * (1f - 0.55f * p)
            burstPiece.reset()
            // Five points that turn as they fly.
            for (k in 0 until 10) {
                val turn = (-PI / 2 + k * PI / 5).toFloat() + p * 2.2f
                val r = if (k % 2 == 0) s else s * 0.45f
                val x = pos.x + cos(turn) * r
                val y = pos.y + sin(turn) * r
                if (k == 0) burstPiece.moveTo(x, y) else burstPiece.lineTo(x, y)
            }
            burstPiece.close()
            drawPath(burstPiece, (if (i % 2 == 0) colorA else colorB).copy(alpha = fade))
        }
        LikeEffect.SPARKS -> for (i in 0 until 14) {
            val angle = (i * 2 * PI / 14).toFloat() + 0.2f
            val reach = if (i % 2 == 0) 1f else 0.7f
            val from = base * (0.9f + 1.7f * ease * spread * reach)
            val length = base * 0.55f * fade * reach
            drawLine((if (i % 2 == 0) colorA else colorB).copy(alpha = fade), out(angle, from), out(angle, from + length), base * 0.11f, StrokeCap.Round)
        }
        LikeEffect.CONFETTI -> for (i in 0 until 16) {
            val angle = (-PI / 2 + (i - 7.5) * 0.23).toFloat()
            val pace = 0.75f + (i * 7 % 5) * 0.12f
            // The pieces are thrown up and fall back down.
            val pos = out(angle, base * (0.6f + 2.5f * ease * spread * pace)) + Offset(0f, base * 1.5f * p * p * spread)
            val piece = base * 0.2f
            val shade = when (i % 3) { 0 -> colorA; 1 -> colorB; else -> lerp(colorA, Color.White, 0.6f) }
            rotate(i * 47f + p * 420f * (if (i % 2 == 0) 1f else -1f), pos) {
                drawRect(shade.copy(alpha = fade), pos - Offset(piece, piece * 0.55f), Size(piece * 2f, piece * 1.1f))
            }
        }
        LikeEffect.RINGS -> for (i in 0 until 3) {
            val own = ((p - i * 0.16f) / 0.68f).coerceIn(0f, 1f)
            if (own <= 0f || own >= 1f) continue
            val grow = 1f - (1f - own) * (1f - own)
            drawCircle((if (i == 1) colorB else colorA).copy(alpha = 0.85f * (1f - own)), base * (0.8f + 1.9f * grow * spread), center, style = Stroke(width = base * 0.2f * (1f - own)))
        }
    }
    // A ring spreads out from the button.
    if (effect == LikeEffect.HEARTS || effect == LikeEffect.STARS) {
        drawCircle(colorA.copy(alpha = 0.5f * fade), base * (1f + 1.2f * ease), center, style = Stroke(width = 2.dp.toPx() * (1f - p)))
    }
}

/** Makes a tab icon bounce when it becomes the selected tab. */
@Composable
fun Modifier.tabBounce(selected: Boolean): Modifier {
    if (!Vibes.current.tabBounce) return this
    val scale = remember { Animatable(1f) }
    val tilt = remember { Animatable(0f) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(selected) {
        if (first) { first = false; return@LaunchedEffect }
        if (!selected) return@LaunchedEffect
        launch { scale.snapTo(0.72f); scale.animateTo(1f, spring(dampingRatio = 0.36f, stiffness = 560f)) }
        launch { tilt.snapTo(-12f); tilt.animateTo(0f, spring(dampingRatio = 0.3f, stiffness = 420f)) }
    }
    return graphicsLayer { scaleX = scale.value; scaleY = scale.value; rotationZ = tilt.value }
}

// ---------------------------------------------------------------------------------------------
// Cover motion
// ---------------------------------------------------------------------------------------------

/** The moving state of the Now Playing cover. */
@Stable
class ArtMotion internal constructor() {
    internal val phase = mutableFloatStateOf(0f)
    internal val amp = Animatable(0f)
    internal val shrink = Animatable(1f)
    internal val enter = Animatable(0f)
    internal var enterKind by mutableStateOf(Skip.INSTANT)
    internal var enterDirection = 1
    internal val spin = mutableFloatStateOf(0f)
}

/**
 * Runs the chosen cover motion while [playing]: breathing, floating or turning like a record,
 * and shrinking while paused when that is on. The motion pauses with the music.
 */
@Composable
fun rememberArtMotion(playing: Boolean, frameMs: Long = 0L): ArtMotion {
    val s = Vibes.current
    val context = LocalContext.current
    val reduced = remember { Vibes.reducedMotion(context) }
    val lite = remember { Vibes.lite(context) }
    val motion = remember { ArtMotion() }
    val moving = playing && !reduced && s.art != Art.STILL
    LaunchedEffect(moving, s.art) {
        motion.amp.animateTo(if (moving) 1f else 0f, tween(if (moving) 900 else 600))
    }
    LaunchedEffect(moving, s.art, frameMs) {
        if (!moving) return@LaunchedEffect
        var last = 0L
        // The motions follow the shared clock; [frameMs] can ask for a slower rate.
        val pace = max(frameMs, if (lite) 2 * FRAME_STEP_MS else FRAME_STEP_MS)
        while (true) {
            if (!SpicyPerformance.analyze()) {
                last = 0L
                com.music.spotui.ui.components.awaitVisible()
                continue
            }
            awaitFrameStep(pace) { now ->
                if (last != 0L) {
                    val dt = ((now - last) / 1e9f).coerceIn(0f, 0.1f)
                    motion.phase.floatValue += dt
                    // A record turns once every eight seconds.
                    if (s.art == Art.VINYL) motion.spin.floatValue = (motion.spin.floatValue + dt * 45f) % 360f
                }
                last = now
            }
        }
    }
    LaunchedEffect(playing, s.shrink) {
        motion.shrink.animateTo(
            if (s.shrink && !playing) 0.84f else 1f,
            spring(dampingRatio = if (playing) 0.55f else 0.8f, stiffness = 260f),
        )
    }
    return motion
}

/**
 * Starts the song-change animation on the cover; [direction] is 1 for next and -1 for previous.
 * Now Playing slides with its pager, so Slide is drawn here only when [slide] is set (the
 * studio preview has no pager).
 */
suspend fun ArtMotion.playEnter(kind: Skip, direction: Int, slide: Boolean = false) {
    if (kind == Skip.INSTANT || (kind == Skip.SLIDE && !slide)) return
    enterKind = kind
    enterDirection = direction
    enter.snapTo(1f)
    enter.animateTo(
        0f,
        when (kind) {
            Skip.DROP -> spring(dampingRatio = 0.42f, stiffness = 300f)
            Skip.ZOOM -> spring(dampingRatio = 0.6f, stiffness = 340f)
            Skip.FADE -> tween(380)
            else -> spring(dampingRatio = 0.72f, stiffness = 260f)
        },
    )
}

/** Applies [motion] (breathing, floating, shrinking and the song-change animation) to the cover. */
fun Modifier.artMotion(motion: ArtMotion, art: Art): Modifier = graphicsLayer {
    val t = motion.phase.floatValue
    val a = motion.amp.value
    var scale = motion.shrink.value
    when (art) {
        Art.BREATHE -> scale *= 1f + 0.025f * a * sin(t * 2f * PI.toFloat() / 3.2f)
        Art.FLOAT -> {
            translationY = 6.dp.toPx() * a * sin(t * 2f * PI.toFloat() / 4.6f)
            rotationZ = 0.8f * a * sin(t * 2f * PI.toFloat() / 6.4f)
        }
        Art.GLOW -> scale *= 1f + 0.012f * a * sin(t * 2f * PI.toFloat() / 1.6f)
        else -> Unit
    }
    val e = motion.enter.value
    if (e != 0f) {
        val d = motion.enterDirection
        when (motion.enterKind) {
            Skip.ZOOM -> { scale *= 1f - 0.22f * e; alpha = (1f - e * 1.2f).coerceIn(0f, 1f) }
            Skip.FLIP -> { rotationY = 90f * e * d; cameraDistance = 18f * density }
            Skip.SPIN -> { rotationZ += -110f * e * d; scale *= 1f - 0.3f * abs(e) }
            Skip.DROP -> { translationY += -90.dp.toPx() * e; alpha = (1f - e * 1.4f).coerceIn(0f, 1f) }
            Skip.FADE -> { alpha = 1f - e; scale *= 1f + 0.04f * e }
            Skip.SLIDE -> { translationX = size.width * 1.15f * e * d; alpha = (1f - abs(e) * 0.6f).coerceIn(0f, 1f) }
            else -> Unit
        }
    }
    scaleX = scale
    scaleY = scale
}

/** Turns a cover drawn as a record while the music plays. */
fun Modifier.vinylSpin(motion: ArtMotion): Modifier =
    redrawnAlone(room = 1.dp).graphicsLayer { rotationZ = motion.spin.floatValue }

/** Draws record grooves and a label hole over a round cover. */
fun Modifier.vinylGrooves(): Modifier = drawWithContent {
    drawContent()
    val r = size.minDimension / 2f
    val center = Offset(size.width / 2f, size.height / 2f)
    var k = 0.42f
    while (k < 0.98f) {
        drawCircle(Color.Black.copy(alpha = 0.13f), r * k, center, style = Stroke(width = 0.8.dp.toPx()))
        k += 0.07f
    }
    drawCircle(Color.White.copy(alpha = 0.08f), r * 0.98f, center, style = Stroke(width = 1.dp.toPx()))
    drawCircle(Color.Black.copy(alpha = 0.55f), r * 0.16f, center)
    drawCircle(Color(0xFF15151A), r * 0.05f, center)
    drawCircle(Color.White.copy(alpha = 0.18f), r * 0.16f, center, style = Stroke(width = 1.dp.toPx()))
}

/** A soft pulsing glow in [color] behind the cover, for the Glow motion. */
fun Modifier.artGlow(motion: ArtMotion, color: Color): Modifier = drawBehind {
    val a = motion.amp.value
    if (a <= 0.01f) return@drawBehind
    val pulse = 0.5f + 0.5f * sin(motion.phase.floatValue * 2f * PI.toFloat() / 1.6f)
    val r = size.minDimension * (0.62f + 0.05f * pulse)
    drawCircle(
        Brush.radialGradient(listOf(color.copy(alpha = (0.42f + 0.25f * pulse) * a), Color.Transparent), center = center, radius = r),
        r, center,
    )
}

/**
 * Paints snow resting on top of a card that follows its outline; used by the mini player.
 * [radius] gives the card's corner radius in pixels for its width and height.
 */
fun Modifier.snowcap(decor: VibeDecor, seed: Int, radius: (Float, Float) -> Float): Modifier = drawWithContent {
    drawContent()
    drawIntoCanvas { decor.snowcap(it.nativeCanvas, size.width, size.height, radius(size.width, size.height), seed) }
}
