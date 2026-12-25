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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.BeatReactivePlayingBars
import com.music.spotui.ui.components.redrawnAlone
import com.music.spotui.ui.components.rememberStepClock
import com.music.spotui.ui.components.sway
import com.music.spotui.ui.components.visibleDelay
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.ZiroSurfaceRaised

/*
 * Shared D-pad focus primitives for the TV interface.
 *
 * Each control is a single focus target (`clickable` with its own interaction source), so the
 * D-pad moves exactly one step per press. Focus scaling is applied in the graphics layer and
 * reads the animated value only while drawing, so an animating focus change redraws the control
 * without recomposing it. On low-end devices the scale is applied without animation.
 */

/** Text and icons on a white or light grey control. */
private val Ink = Color(0xFF0E1114)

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
    val factor = scale.value
    scaleX = factor
    scaleY = factor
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
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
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
            .then(rememberFocusReturn())
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
    ) {
        content(focused)
    }
}

/** Buttons beside each other; those that do not fit, as in a language with long words, begin another line. */
@Composable
fun TvPillRow(modifier: Modifier = Modifier, spacing: Dp = 12.dp, content: @Composable FlowRowScope.() -> Unit) = FlowRow(
    modifier = modifier,
    horizontalArrangement = Arrangement.spacedBy(spacing),
    verticalArrangement = Arrangement.spacedBy(spacing),
    content = content,
)

/**
 * Focusable pill button used for filter chips and actions. [leadingIcon] is given the colour of the
 * text, and [compact] makes the pill smaller, for a row of many.
 */
@Composable
fun TvFocusPill(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable (tint: Color) -> Unit)? = null,
    compact: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val scale = focusScale(focused, 1.06f)
    // Selected: light grey fill. Focused: white fill with a white ring around it, so the two
    // states stay distinguishable when a selected chip is also the focused one.
    val background = when {
        focused -> Color.White
        selected -> Color(0xFFCFD3D6)
        else -> Color.White.copy(alpha = 0.12f)
    }
    val textColor = if (focused || selected) Ink else Color.White
    Row(
        modifier = modifier
            .layerScale(scale)
            .border(2.dp, if (focused) Color.White else Color.Transparent, CircleShape)
            .padding(3.dp)
            .clip(CircleShape)
            .background(background, CircleShape)
            .then(rememberFocusReturn())
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = if (compact) 14.dp else 20.dp, vertical = if (compact) 7.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (leadingIcon != null) {
            leadingIcon(textColor)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = label,
            color = textColor,
            fontFamily = AppSans,
            fontSize = if (compact) 13.sp else 15.sp,
            fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

/**
 * A row of filter pills. Moving into the row from above or below lands on the [selected] pill;
 * without this the focus goes to whichever pill is nearest to the control it leaves.
 */
@Composable
fun TvFilterPills(
    labels: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val selectedPill = remember { FocusRequester() }
    val hasSelected = selected in labels
    Row(
        modifier = modifier
            .focusProperties {
                onEnter = {
                    val fromOtherRow = requestedFocusDirection == FocusDirection.Up ||
                        requestedFocusDirection == FocusDirection.Down
                    if (fromOtherRow && hasSelected) selectedPill.requestFocus()
                }
            }
            .focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 12.dp),
    ) {
        labels.forEach { label ->
            TvFocusPill(
                label = label,
                selected = label == selected,
                onClick = { onSelect(label) },
                modifier = if (label == selected) Modifier.focusRequester(selectedPill) else Modifier,
                compact = compact,
            )
        }
    }
}

/**
 * Circular remote-control button (Play, Shuffle, Previous, Next, Repeat). Focus shows a white
 * ring with a small gap around the button. [content] is given the colour for its icon.
 */
@Composable
fun TvFocusCircleButton(
    onClick: () -> Unit,
    size: Dp,
    modifier: Modifier = Modifier,
    containerColor: Color = Color.White.copy(alpha = 0.14f),
    focusedContainerColor: Color = Color.White,
    contentColor: Color = Color.White,
    focusedContentColor: Color = Ink,
    ringColor: Color = TvColors.focusRing,
    content: @Composable BoxScope.(tint: Color, focused: Boolean) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val scale = focusScale(focused, 1.08f)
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
            .then(rememberFocusReturn())
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content(if (focused) focusedContentColor else contentColor, focused)
    }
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
    when {
        buffering -> Box(modifier = modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                color = color,
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp),
            )
        }
        TvPerf.reduceMotion || (!playing && TvPerf.lowEnd) -> RestingBars(color, modifier)
        TvPerf.lowEnd -> rememberStepClock()?.let { MovingBars(it, color, modifier) } ?: RestingBars(color, modifier)
        else -> BeatBars(playing, color, modifier)
    }
}

/** Three bars that do not move. */
@Composable
private fun RestingBars(color: Color, modifier: Modifier) {
    Canvas(modifier = modifier) { drawBars(color, 0.45f, 0.85f, 0.6f) }
}

/** Three bars that move evenly, each at its own pace, with the time of [clock]. */
@Composable
private fun MovingBars(clock: LongState, color: Color, modifier: Modifier) {
    Canvas(modifier = modifier.redrawnAlone()) {
        drawBars(color, lerp(0.25f, 0.95f, clock.sway(460)), lerp(0.9f, 0.25f, clock.sway(380)), lerp(0.4f, 1f, clock.sway(520)))
    }
}

/** The bars of the phone app, which follow the beat of the playing track. */
@Composable
private fun BeatBars(playing: Boolean, color: Color, modifier: Modifier) {
    val state = SongPlayer.currentState()
    val songId = state?.songId?.value ?: 0
    val trackId = remember(songId, state?.queue?.value) {
        state?.queue?.value?.firstOrNull { it.id == songId }?.spotifyTrackId.orEmpty()
    }
    BeatReactivePlayingBars(
        songId = songId,
        spotifyTrackId = trackId,
        isPlaying = playing,
        modifier = modifier,
        color = color,
    )
}

/** Draws three bars whose [heights] are parts of the height of the canvas. */
private fun DrawScope.drawBars(color: Color, vararg heights: Float) {
    val barWidth = size.width / 5f
    var left = 0f
    for (height in heights) {
        val barHeight = size.height * height
        drawRoundRect(
            color = color,
            topLeft = Offset(left, size.height - barHeight),
            size = Size(barWidth, barHeight),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
        )
        left += barWidth * 2f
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
            color = Ink,
            fontSize = 10.sp,
            fontWeight = FontWeight.Black,
        )
    }
}

/** Badge for tracks the paired phone can stream to the TV over Wi-Fi; [label] says what it is. */
@Composable
fun TvPhoneStreamBadge(label: String) {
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

/**
 * True while the player waits for the first audio of the requested track (the source is being
 * resolved or its data has not arrived yet). Polled five times a second.
 */
@Composable
fun rememberTvBuffering(): State<Boolean> {
    val state = remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) {
            val preparing = SongPlayer.currentState()?.preparingState?.value == true
            state.value = preparing || SongPlayer.awaitingStart
            visibleDelay(200L)
        }
    }
    return state
}

/**
 * Leads the arrow key towards the end of a line, or with [atEnd] false towards its start, to
 * [target]. The `start` and `end` of the focus properties go by the direction of the window, which
 * is the television's; the pages follow the language of the app.
 */
@Composable
internal fun Modifier.arrowTo(target: FocusRequester, atEnd: Boolean): Modifier {
    val toTheRight = atEnd == (LocalLayoutDirection.current == LayoutDirection.Ltr)
    return focusProperties { if (toTheRight) right = target else left = target }
}
