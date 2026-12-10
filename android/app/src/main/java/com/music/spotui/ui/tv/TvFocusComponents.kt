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

package com.music.spotui.ui.tv

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroSurfaceRaised

/*
 * Shared D-pad focus primitives for the TV interface.
 *
 * Each control is a single focus target (`clickable` with its own interaction source), so the
 * D-pad moves exactly one step per press. Focus scaling is applied in the graphics layer and
 * reads the animated value only while drawing, so an animating focus change redraws the control
 * without recomposing it. On low-end devices the scale is applied without animation.
 */

/**
 * Handles D-pad Center / Enter on elements that are not clickable themselves (for example a
 * custom seek bar). Auto-repeat events from a held button are ignored.
 */
fun Modifier.tvSelectKey(onSelect: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    val isSelect = event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter
    if (isSelect && event.type == KeyEventType.KeyDown) {
        if (event.nativeKeyEvent.repeatCount == 0) onSelect()
        true
    } else {
        false
    }
}

/** Returns the focus scale as a state that is only read while drawing. */
@Composable
private fun focusScale(focused: Boolean, target: Float): State<Float> {
    return if (TvPerf.animateFocus) {
        animateFloatAsState(
            targetValue = if (focused) target else 1f,
            animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing),
            label = "tv-focus-scale",
        )
    } else {
        rememberUpdatedState(if (focused) target else 1f)
    }
}

/** Scales the element in its graphics layer without recomposing on every animation frame. */
private fun Modifier.layerScale(scale: State<Float>): Modifier = graphicsLayer {
    val s = scale.value
    scaleX = s
    scaleY = s
}

/**
 * Focusable TV container with a scale-up, a white focus ring and an optional callback fired when
 * it gains focus (used to update the hero title and backdrop).
 */
@Composable
fun TvFocusableSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(TvDimens.cardCorner),
    containerColor: Color = ZiroSurfaceRaised.copy(alpha = 0.72f),
    focusedContainerColor: Color = ZiroSurfaceRaised.copy(alpha = 0.96f),
    focusedBorderColor: Color = TvColors.focusRing,
    unfocusedBorderColor: Color = Color.Transparent,
    focusedScale: Float = 1.04f,
    onFocused: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    val focused by interactionSource.collectIsFocusedAsState()
    val scale = focusScale(focused, focusedScale)
    val currentOnFocused by rememberUpdatedState(onFocused)
    LaunchedEffect(focused) {
        if (focused) currentOnFocused?.invoke()
    }
    val borderColor = if (focused) focusedBorderColor else unfocusedBorderColor
    Box(
        modifier = modifier
            .layerScale(scale)
            .clip(shape)
            .background(if (focused) focusedContainerColor else containerColor, shape)
            .then(
                if (borderColor.alpha > 0f) {
                    Modifier.border(if (focused) TvDimens.focusRingWidth else 1.dp, borderColor, shape)
                } else {
                    Modifier
                },
            )
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
    ) {
        content(focused)
    }
}

/** Focusable pill button used for filter chips and actions. */
@Composable
fun TvFocusPill(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable (tint: Color) -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val scale = focusScale(focused, 1.06f)
    val currentOnFocused by rememberUpdatedState(onFocused)
    LaunchedEffect(focused) {
        if (focused) currentOnFocused?.invoke()
    }
    // Selected: light grey fill. Focused: white fill with a white ring around it, so the two
    // states stay distinguishable when a selected chip is also the focused one.
    val bg = when {
        focused -> Color.White
        selected -> Color(0xFFCFD3D6)
        else -> Color.White.copy(alpha = 0.12f)
    }
    val fg = if (focused || selected) Color(0xFF0E1114) else Color.White
    Row(
        modifier = modifier
            .layerScale(scale)
            .border(2.dp, if (focused) Color.White else Color.Transparent, CircleShape)
            .padding(3.dp)
            .clip(CircleShape)
            .background(bg, CircleShape)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = if (compact) 14.dp else 20.dp, vertical = if (compact) 7.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (leadingIcon != null) {
            leadingIcon(fg)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = label,
            color = fg,
            fontFamily = AppSans,
            fontSize = if (compact) 13.sp else 15.sp,
            fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/**
 * Circular remote-control button (Play, Shuffle, Previous, Next, Repeat). Focus shows a white
 * ring with a small gap around the button.
 */
@Composable
fun TvFocusCircleButton(
    onClick: () -> Unit,
    size: Dp,
    modifier: Modifier = Modifier,
    containerColor: Color = Color.White.copy(alpha = 0.14f),
    focusedContainerColor: Color = Color.White,
    contentColor: Color = Color.White,
    focusedContentColor: Color = Color(0xFF0E1114),
    ringColor: Color = TvColors.focusRing,
    onFocused: (() -> Unit)? = null,
    content: @Composable BoxScope.(tint: Color, focused: Boolean) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val scale = focusScale(focused, 1.08f)
    val currentOnFocused by rememberUpdatedState(onFocused)
    LaunchedEffect(focused) {
        if (focused) currentOnFocused?.invoke()
    }
    Box(
        modifier = modifier
            .layerScale(scale)
            .size(size + 10.dp)
            .border(
                width = if (focused) 2.5.dp else 0.dp,
                color = if (focused) ringColor else Color.Transparent,
                shape = CircleShape,
            )
            .padding(5.dp)
            .clip(CircleShape)
            .background(if (focused) focusedContainerColor else containerColor, CircleShape)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content(if (focused) focusedContentColor else contentColor, focused)
    }
}

/** Compatibility wrapper for older call sites: draws [TvBackdropLayer] for a plain image URL. */
@Composable
fun TvAtmosphericBackdrop(
    imageUrl: String?,
    modifier: Modifier = Modifier,
    baseColor: Color = ZiroBackground,
    artworkAlpha: Float = 1f,
) {
    TvBackdropLayer(url = imageUrl.orEmpty(), modifier = modifier, artworkAlpha = artworkAlpha)
}

/** Liked Songs gradient tile with a centred heart. */
@Composable
fun TvLikedTile(
    modifier: Modifier = Modifier,
    iconSize: Dp = 28.dp,
    shape: Shape = RoundedCornerShape(8.dp),
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF4F38E6), Color(0xFF7B7FE8), Color(0xFFC4D8E8)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.Favorite,
            contentDescription = "Liked Songs",
            tint = Color.White,
            modifier = Modifier.size(iconSize),
        )
    }
}

/**
 * Playing indicator shown next to the playing track: the same five beat-reactive bars as the
 * phone app, driven by the live audio analyzer, the track's beat timeline or a synthetic pattern.
 * The bars rest while paused. With system animations off the indicator is drawn static, and on
 * low-end devices a lighter three-bar animation is used.
 */
@Composable
fun TvAnimatedEqualizer(
    playing: Boolean,
    color: Color = AppPalette,
    modifier: Modifier = Modifier.size(width = 20.dp, height = 18.dp),
) {
    // While the track is waiting for its first audio the indicator is a small spinner instead.
    val buffering by rememberTvBuffering()
    if (buffering) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            androidx.compose.material3.CircularProgressIndicator(
                color = color,
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp),
            )
        }
        return
    }
    if (TvPerf.reduceMotion || (!playing && TvPerf.lowEnd)) {
        Canvas(modifier = modifier) { drawBars(color, 0.45f, 0.85f, 0.6f) }
        return
    }
    if (TvPerf.lowEnd) {
        val transition = rememberInfiniteTransition(label = "tv-eq")
        val bar1 = transition.animateFloat(0.25f, 0.95f, infiniteRepeatable(tween(460), RepeatMode.Reverse), label = "eq-1")
        val bar2 = transition.animateFloat(0.9f, 0.25f, infiniteRepeatable(tween(380), RepeatMode.Reverse), label = "eq-2")
        val bar3 = transition.animateFloat(0.4f, 1.0f, infiniteRepeatable(tween(520), RepeatMode.Reverse), label = "eq-3")
        Canvas(modifier = modifier) { drawBars(color, bar1.value, bar2.value, bar3.value) }
        return
    }
    val state = com.music.spotui.di.SongPlayer.currentState()
    val songId = state?.songId?.value ?: 0
    val trackId = remember(songId, state?.queue?.value) {
        state?.queue?.value?.firstOrNull { it.id == songId }?.spotifyTrackId.orEmpty()
    }
    com.music.spotui.ui.components.BeatReactivePlayingBars(
        songId = songId,
        spotifyTrackId = trackId,
        isPlaying = playing,
        modifier = modifier,
        color = color,
    )
}

private fun DrawScope.drawBars(color: Color, a: Float, b: Float, c: Float) {
    val barWidth = size.width / 5f
    var x = 0f
    for (h in floatArrayOf(a, b, c)) {
        val bh = size.height * h
        drawRoundRect(
            color = color,
            topLeft = Offset(x, size.height - bh),
            size = Size(barWidth, bh),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
        )
        x += barWidth * 2f
    }
}

/** Explicit badge shown beside explicit tracks. */
@Composable
fun TvExplicitBadge() {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(3.dp))
            .background(Color.White.copy(alpha = 0.72f))
            .padding(horizontal = 4.dp),
    ) {
        Text(
            text = "E",
            color = Color(0xFF0E1114),
            fontSize = 10.sp,
            fontWeight = FontWeight.Black,
        )
    }
}

/** Badge for tracks the paired phone can stream to the TV over Wi-Fi. */
@Composable
fun TvPhoneStreamBadge(label: String = "Phone") {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(AppPalette.copy(alpha = 0.18f))
            .border(1.dp, AppPalette.copy(alpha = 0.45f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = TvIcons.Phone,
            contentDescription = null,
            tint = AppPalette,
            modifier = Modifier.size(12.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            color = AppPalette,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** Lightweight custom vector icons for TV controls without adding icon-pack APK bloat. */
object TvIcons {
    val Home: ImageVector get() = Icons.Filled.Home
    val Search: ImageVector get() = Icons.Filled.Search
    val Play: ImageVector get() = Icons.Filled.PlayArrow
    val Check: ImageVector get() = Icons.Filled.Check
    val Info: ImageVector get() = Icons.Filled.Info
    val Settings: ImageVector get() = Icons.Filled.Settings
    val Refresh: ImageVector get() = Icons.Filled.Refresh

    val Pause: ImageVector by lazy {
        ImageVector.Builder("TvPause", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(6f, 5f); lineTo(10f, 5f); lineTo(10f, 19f); lineTo(6f, 19f); close()
                moveTo(14f, 5f); lineTo(18f, 5f); lineTo(18f, 19f); lineTo(14f, 19f); close()
            }
        }.build()
    }

    val Next: ImageVector by lazy {
        ImageVector.Builder("TvNext", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(6f, 6f); lineTo(14.5f, 12f); lineTo(6f, 18f); close()
                moveTo(16f, 6f); lineTo(18.5f, 6f); lineTo(18.5f, 18f); lineTo(16f, 18f); close()
            }
        }.build()
    }

    val Previous: ImageVector by lazy {
        ImageVector.Builder("TvPrevious", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(5.5f, 6f); lineTo(8f, 6f); lineTo(8f, 18f); lineTo(5.5f, 18f); close()
                moveTo(18f, 6f); lineTo(9.5f, 12f); lineTo(18f, 18f); close()
            }
        }.build()
    }

    val More: ImageVector by lazy {
        ImageVector.Builder("TvMore", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(6f, 10.2f); arcTo(1.8f, 1.8f, 0f, true, true, 5.99f, 10.2f); close()
                moveTo(12f, 10.2f); arcTo(1.8f, 1.8f, 0f, true, true, 11.99f, 10.2f); close()
                moveTo(18f, 10.2f); arcTo(1.8f, 1.8f, 0f, true, true, 17.99f, 10.2f); close()
            }
        }.build()
    }

    val Library: ImageVector by lazy {
        ImageVector.Builder("TvLibrary", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(4f, 4f); lineTo(7f, 4f); lineTo(7f, 20f); lineTo(4f, 20f); close()
                moveTo(9.5f, 4f); lineTo(12.5f, 4f); lineTo(12.5f, 20f); lineTo(9.5f, 20f); close()
                moveTo(15f, 4.8f); lineTo(17.9f, 4f); lineTo(21.5f, 19.2f); lineTo(18.6f, 20f); close()
            }
        }.build()
    }

    val Lyrics: ImageVector by lazy {
        ImageVector.Builder("TvLyrics", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12f, 3f); lineTo(12f, 3f)
                moveTo(9f, 6f); lineTo(15f, 6f); lineTo(15f, 12f); lineTo(9f, 12f); close()
                moveTo(6f, 11f); quadTo(6f, 16f, 12f, 16f); quadTo(18f, 16f, 18f, 11f)
                moveTo(12f, 16f); lineTo(12f, 20f)
                moveTo(9f, 20f); lineTo(15f, 20f)
            }
        }.build()
    }

    val Queue: ImageVector by lazy {
        ImageVector.Builder("TvQueue", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2.1f,
                strokeLineCap = StrokeCap.Round,
            ) {
                moveTo(4f, 6f); lineTo(20f, 6f)
                moveTo(4f, 12f); lineTo(20f, 12f)
                moveTo(4f, 18f); lineTo(14f, 18f)
            }
        }.build()
    }

    val Moon: ImageVector by lazy {
        ImageVector.Builder("TvMoon", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(19.5f, 14.5f)
                curveTo(18.1f, 15.1f, 16.6f, 15.4f, 15f, 15.4f)
                curveTo(10.3f, 15.4f, 6.6f, 11.7f, 6.6f, 7f)
                curveTo(6.6f, 5.4f, 7f, 3.9f, 7.7f, 2.6f)
                curveTo(4.4f, 4.1f, 2.2f, 7.4f, 2.2f, 11.3f)
                curveTo(2.2f, 16.5f, 6.4f, 20.8f, 11.7f, 20.8f)
                curveTo(15.5f, 20.8f, 18.8f, 18.6f, 20.3f, 15.3f)
                close()
            }
        }.build()
    }

    val Tv: ImageVector by lazy {
        ImageVector.Builder("TvScreen", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(3f, 5f); lineTo(21f, 5f); lineTo(21f, 16f); lineTo(3f, 16f); close()
                moveTo(8f, 20f); lineTo(16f, 20f)
            }
        }.build()
    }

    val Phone: ImageVector by lazy {
        ImageVector.Builder("TvPhone", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7f, 3f); lineTo(17f, 3f); lineTo(17f, 21f); lineTo(7f, 21f); close()
                moveTo(11f, 18f); lineTo(13f, 18f)
            }
        }.build()
    }

    val Pin: ImageVector by lazy {
        ImageVector.Builder("TvPin", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(14f, 4f); lineTo(20f, 10f); lineTo(18f, 12f); lineTo(16f, 11f)
                lineTo(12f, 15f); lineTo(13f, 18f); lineTo(11f, 20f); lineTo(8f, 16f)
                lineTo(4f, 20f); lineTo(8f, 12f); lineTo(4f, 9f); lineTo(6f, 7f)
                lineTo(9f, 8f); lineTo(13f, 4f); close()
            }
        }.build()
    }
}

/**
 * Navigation and transport glyphs drawn on a 24 unit grid in two weights: an outline used while
 * a tab is idle and a filled form used for the active tab, as large-screen music clients do.
 */
object TvGlyphs {
    private fun stroked(name: String, width: Float = 2f, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = block,
            )
        }.build()

    private fun filled(name: String, block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White), pathBuilder = block)
        }.build()

    val HomeOutline: ImageVector by lazy {
        stroked("TvHomeOutline") {
            moveTo(4f, 10.6f); lineTo(12f, 4f); lineTo(20f, 10.6f); lineTo(20f, 20f)
            lineTo(14.6f, 20f); lineTo(14.6f, 14.4f); lineTo(9.4f, 14.4f); lineTo(9.4f, 20f)
            lineTo(4f, 20f); close()
        }
    }
    val HomeFilled: ImageVector by lazy {
        filled("TvHomeFilled") {
            moveTo(12f, 2.7f); lineTo(21f, 10.1f); lineTo(21f, 21f); lineTo(14.6f, 21f)
            lineTo(14.6f, 15.2f); lineTo(9.4f, 15.2f); lineTo(9.4f, 21f); lineTo(3f, 21f)
            lineTo(3f, 10.1f); close()
        }
    }
    val SearchOutline: ImageVector by lazy {
        stroked("TvSearchOutline") {
            moveTo(17f, 10.5f); arcTo(6.5f, 6.5f, 0f, true, true, 4f, 10.5f); arcTo(6.5f, 6.5f, 0f, true, true, 17f, 10.5f); close()
            moveTo(15.4f, 15.4f); lineTo(20.5f, 20.5f)
        }
    }
    val SearchBold: ImageVector by lazy {
        stroked("TvSearchBold", width = 3f) {
            moveTo(17f, 10.5f); arcTo(6.5f, 6.5f, 0f, true, true, 4f, 10.5f); arcTo(6.5f, 6.5f, 0f, true, true, 17f, 10.5f); close()
            moveTo(15.4f, 15.4f); lineTo(20.5f, 20.5f)
        }
    }
    val LibraryOutline: ImageVector by lazy {
        stroked("TvLibraryOutline") {
            moveTo(4.5f, 4f); lineTo(4.5f, 20f)
            moveTo(9f, 4f); lineTo(9f, 20f)
            moveTo(13.2f, 5.2f); lineTo(16.1f, 4.4f); lineTo(20.2f, 19.2f); lineTo(17.3f, 20f); close()
        }
    }
    val LibraryFilled: ImageVector by lazy {
        filled("TvLibraryFilled") {
            moveTo(3.3f, 3.5f); lineTo(5.9f, 3.5f); lineTo(5.9f, 20.5f); lineTo(3.3f, 20.5f); close()
            moveTo(7.8f, 3.5f); lineTo(10.4f, 3.5f); lineTo(10.4f, 20.5f); lineTo(7.8f, 20.5f); close()
            moveTo(12.4f, 4.6f); lineTo(16.6f, 3.4f); lineTo(21.2f, 19.6f); lineTo(17f, 20.8f); close()
        }
    }
    val Mic: ImageVector by lazy {
        stroked("TvMic") {
            moveTo(9f, 6f); arcTo(3f, 3f, 0f, false, true, 15f, 6f); lineTo(15f, 11f)
            arcTo(3f, 3f, 0f, false, true, 9f, 11f); close()
            moveTo(5.5f, 10.5f); quadTo(5.5f, 17f, 12f, 17f); quadTo(18.5f, 17f, 18.5f, 10.5f)
            moveTo(12f, 17f); lineTo(12f, 21f)
        }
    }
    val Queue: ImageVector by lazy {
        stroked("TvQueueGlyph") {
            moveTo(4f, 6f); lineTo(20f, 6f)
            moveTo(4f, 12f); lineTo(20f, 12f)
            moveTo(4f, 18f); lineTo(13f, 18f)
            moveTo(16f, 15.5f); lineTo(20.5f, 18f); lineTo(16f, 20.5f); close()
        }
    }
    val Devices: ImageVector by lazy {
        stroked("TvDevicesGlyph") {
            moveTo(3f, 5f); lineTo(16f, 5f); lineTo(16f, 14f); lineTo(3f, 14f); close()
            moveTo(6f, 18f); lineTo(12f, 18f)
            moveTo(18f, 9f); lineTo(21f, 9f); lineTo(21f, 19f); lineTo(18f, 19f); close()
        }
    }
    val HeartOutline: ImageVector by lazy {
        stroked("TvHeartOutline") {
            moveTo(12f, 20f); curveTo(5f, 15.5f, 3f, 12.2f, 3f, 8.8f); curveTo(3f, 6.1f, 5.1f, 4f, 7.7f, 4f)
            curveTo(9.5f, 4f, 11f, 5f, 12f, 6.6f); curveTo(13f, 5f, 14.5f, 4f, 16.3f, 4f)
            curveTo(18.9f, 4f, 21f, 6.1f, 21f, 8.8f); curveTo(21f, 12.2f, 19f, 15.5f, 12f, 20f); close()
        }
    }
    val CheckCircle: ImageVector by lazy {
        ImageVector.Builder("TvCheckCircle", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(22f, 12f); arcTo(10f, 10f, 0f, true, true, 2f, 12f); arcTo(10f, 10f, 0f, true, true, 22f, 12f); close()
            }
            path(
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 2.2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7.5f, 12.3f); lineTo(10.6f, 15.3f); lineTo(16.6f, 9f)
            }
        }.build()
    }
    val Shuffle: ImageVector by lazy {
        stroked("TvShuffleGlyph") {
            moveTo(3f, 7f); lineTo(7f, 7f); curveTo(11f, 7f, 13f, 17f, 17f, 17f); lineTo(20.5f, 17f)
            moveTo(3f, 17f); lineTo(7f, 17f); curveTo(8.6f, 17f, 9.7f, 15.4f, 10.6f, 13.6f)
            moveTo(13.4f, 10.4f); curveTo(14.3f, 8.6f, 15.4f, 7f, 17f, 7f); lineTo(20.5f, 7f)
            moveTo(18f, 4.5f); lineTo(20.5f, 7f); lineTo(18f, 9.5f)
            moveTo(18f, 14.5f); lineTo(20.5f, 17f); lineTo(18f, 19.5f)
        }
    }
    /** Smart shuffle: the shuffle arrows with a small four-point sparkle at the top left. */
    val SmartShuffle: ImageVector by lazy {
        stroked("TvSmartShuffleGlyph") {
            moveTo(3f, 7f); lineTo(7f, 7f); curveTo(11f, 7f, 13f, 17f, 17f, 17f); lineTo(20.5f, 17f)
            moveTo(3f, 17f); lineTo(7f, 17f); curveTo(8.6f, 17f, 9.7f, 15.4f, 10.6f, 13.6f)
            moveTo(13.4f, 10.4f); curveTo(14.3f, 8.6f, 15.4f, 7f, 17f, 7f); lineTo(20.5f, 7f)
            moveTo(18f, 4.5f); lineTo(20.5f, 7f); lineTo(18f, 9.5f)
            moveTo(18f, 14.5f); lineTo(20.5f, 17f); lineTo(18f, 19.5f)
            moveTo(5f, 1.5f); lineTo(5f, 4.5f)
            moveTo(3.5f, 3f); lineTo(6.5f, 3f)
        }
    }

    /** The shuffle glyph for plain or smart shuffle. */
    fun shuffle(smart: Boolean): ImageVector = if (smart) SmartShuffle else Shuffle

    private val repeat by lazy { repeatGlyph(once = false) }
    private val repeatOnce by lazy { repeatGlyph(once = true) }

    fun repeat(mode: com.music.spotui.di.TrackRepeat): ImageVector =
        if (mode == com.music.spotui.di.TrackRepeat.ONCE) repeatOnce else repeat

    private fun repeatGlyph(once: Boolean): ImageVector =
        stroked(if (once) "TvRepeatOnceGlyph" else "TvRepeatGlyph") {
            moveTo(4f, 12f); lineTo(4f, 10f); curveTo(4f, 8.3f, 5.3f, 7f, 7f, 7f); lineTo(19.5f, 7f)
            moveTo(17f, 4.5f); lineTo(19.5f, 7f); lineTo(17f, 9.5f)
            moveTo(20f, 12f); lineTo(20f, 14f); curveTo(20f, 15.7f, 18.7f, 17f, 17f, 17f); lineTo(4.5f, 17f)
            moveTo(7f, 14.5f); lineTo(4.5f, 17f); lineTo(7f, 19.5f)
            if (once) {
                moveTo(10.5f, 11f); lineTo(12.5f, 9.8f); lineTo(12.5f, 14.2f)
            }
        }
    val Back: ImageVector by lazy {
        stroked("TvBackGlyph", width = 2.4f) {
            moveTo(15f, 5f); lineTo(8f, 12f); lineTo(15f, 19f)
        }
    }
}

/**
 * True while the player waits for the first audio of the requested track (the source is being
 * resolved or its data has not arrived yet). Polled five times a second.
 */
@Composable
fun rememberTvBuffering(): State<Boolean> {
    val state = remember { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            val preparing = com.music.spotui.di.SongPlayer.currentState()?.preparingState?.value == true
            val waiting = com.music.spotui.di.SongPlayer.awaitingStart
            if (state.value != (preparing || waiting)) state.value = preparing || waiting
            kotlinx.coroutines.delay(200L)
        }
    }
    return state
}
