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

@file:OptIn(ExperimentalGlideComposeApi::class)

package com.music.spotui.ui.components

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min

/**
 * One row of an option sheet. [close] says whether the sheet closes before the action runs; an
 * action that opens another sheet or page closes it. [tint] colours the mark, which is grey
 * otherwise; a row that is not [enabled] is dimmed and takes no taps.
 */
data class MenuOption(
    val icon: ImageVector,
    val label: String,
    val tint: Color? = null,
    val close: Boolean = true,
    val enabled: Boolean = true,
    /** What is chosen now, at the end of the row. */
    val value: String = "",
    val onClick: () -> Unit,
)

/** The shape of the option sheets: 16 dp top corners, as measured on the official app's. */
val MenuSheetShape: Shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)

/** The grabber at the top of the option sheets: a short grey bar 10 dp below the edge and [below] above the content. */
@Composable
fun MenuSheetHandle(below: Dp = 18.dp, color: Color = ZiroTextSecondary.copy(alpha = 0.55f)) {
    Box(
        Modifier
            .padding(top = 10.dp, bottom = below)
            .size(width = 36.dp, height = 4.dp)
            .clip(RoundedCornerShape(50))
            .background(color),
    )
}

// The handle (32 dp), the header (64 dp) and the divider (1 dp) above the rows.
private val SheetChrome = 97.dp

// Where the sheet stops when pulled up: this far below the status bar, as in the official app.
private val ExpandedGap = 36.dp

private val SettleEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/**
 * An option sheet in the layout of the official app's long-press and options menus: the handle,
 * a header with the item's artwork, name and a line under it, a divider, and one row per action.
 *
 * The sheet opens to about three fifths of the window. Pulling the rows or the header up raises
 * it until its top sits just under the status bar (or until every row shows), with the header and
 * divider staying in place while the rows scroll beneath them; pulling down brings it back to its
 * opening height first and then closes it, and a release settles it at the nearer height.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionsMenuSheet(
    onDismiss: () -> Unit,
    header: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    AppModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = ZiroSurface,
        shape = MenuSheetShape,
        dragHandle = { MenuSheetHandle() },
    ) {
        ExpandingMenuBody(header, content)
    }
}

@Composable
private fun ExpandingMenuBody(header: @Composable () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val windowPx = LocalWindowInfo.current.containerSize.height.toFloat()
    val statusPx = WindowInsets.statusBars.getTop(density).toFloat()
    val navPx = WindowInsets.navigationBars.getBottom(density).toFloat()
    val chromePx = with(density) { SheetChrome.toPx() }
    val partialPx = max(windowPx * 0.6f - chromePx - navPx, with(density) { 168.dp.toPx() })
    val fullPx = max(windowPx - statusPx - with(density) { ExpandedGap.toPx() } - chromePx - navPx, partialPx)
    val scroll = rememberScrollState()
    // How far the rows' area has been raised above its opening height, and how tall the rows are.
    var extra by remember { mutableFloatStateOf(0f) }
    var contentPx by remember { mutableIntStateOf(0) }
    val limits by rememberUpdatedState(Triple(partialPx, fullPx, contentPx))

    val connection = remember {
        object : NestedScrollConnection {
            var settling: Job? = null

            /** The most the rows' area can be raised: to the top of the window or to the last row. */
            fun topExtra(): Float {
                val (partial, full, rows) = limits
                return (rows - partial).coerceIn(0f, max(0f, full - partial))
            }

            fun settle(velocity: Float) {
                val top = topExtra()
                val threshold = with(density) { 125.dp.toPx() }
                val target = when {
                    velocity < -threshold -> top
                    velocity > threshold -> 0f
                    extra > top / 2f -> top
                    else -> 0f
                }
                settling?.cancel()
                settling = scope.launch {
                    animate(extra, target, animationSpec = tween(240, easing = SettleEasing)) { value, _ -> extra = value }
                }
            }

            fun between(): Boolean = extra > 0.5f && extra < topExtra() - 0.5f

            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                val dy = available.y
                if (dy >= 0f || source != NestedScrollSource.UserInput) return Offset.Zero
                val room = topExtra() - extra
                if (room <= 0f) return Offset.Zero
                settling?.cancel()
                val grow = min(-dy, room)
                extra += grow
                return Offset(0f, -grow)
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                val dy = available.y
                if (dy <= 0f || source != NestedScrollSource.UserInput || extra <= 0f) return Offset.Zero
                settling?.cancel()
                val shrink = min(dy, extra)
                extra -= shrink
                return Offset(0f, shrink)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!between()) return Velocity.Zero
                settle(available.y)
                return available
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (!between()) return Velocity.Zero
                settle(available.y)
                return available
            }
        }
    }
    val listMax = with(density) { (partialPx + extra.coerceIn(0f, max(0f, fullPx - partialPx))).toDp() }
    // The header takes drags too; it scrolls nothing itself, so a drag on it raises or lowers the
    // sheet through the same connection as a drag on the rows.
    Column(
        Modifier
            .fillMaxWidth()
            .nestedScroll(connection)
            .scrollable(rememberScrollableState { 0f }, Orientation.Vertical),
    ) {
        header()
        HorizontalDivider(color = ZiroSurfaceRaised)
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = listMax)
                .verticalScroll(scroll)
                .onSizeChanged { contentPx = it.height }
                .padding(bottom = 8.dp),
            content = content,
        )
    }
}

/**
 * The header of an option sheet: the item's artwork (48 dp, round for artists), its name and a
 * line under it. [artwork] replaces the picture for items drawn without one, such as Liked Songs;
 * [trailing] is drawn at the end of the header.
 */
@Composable
fun MenuSheetHeader(
    cover: String,
    title: String,
    subtitle: String,
    round: Boolean = false,
    artwork: (@Composable () -> Unit)? = null,
    subtitleModifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // A trailing control brings its own margin: its touch area is larger than its icon.
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = if (trailing == null) 16.dp else 4.dp, bottom = 16.dp),
    ) {
        val shape = if (round) CircleShape else RoundedCornerShape(3.dp)
        Box(Modifier.size(48.dp).clip(shape).background(ZiroSurfaceRaised), contentAlignment = Alignment.Center) {
            when {
                artwork != null -> artwork()
                cover.isNotBlank() -> GlideImage(
                    model = cover,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    requestBuilderTransform = LeanArtwork.transform,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(Lang.name(title), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Text(subtitle, color = ZiroTextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = subtitleModifier)
            }
        }
        if (trailing != null) trailing()
    }
}

/** A row of an option sheet: a 24 dp grey mark and the label, 56 dp tall. */
@Composable
fun MenuOptionRow(
    icon: ImageVector,
    label: String,
    tint: Color? = null,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .then(if (enabled) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp)
            .alpha(if (enabled) 1f else 0.4f),
    ) {
        Icon(icon, contentDescription = null, tint = tint ?: ZiroTextSecondary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (trailing != null) trailing()
    }
}

/** Rows for [options]; a row whose option closes the sheet calls [onDismiss] before its action. */
@Composable
fun MenuOptionRows(options: List<MenuOption>, onDismiss: () -> Unit) {
    options.forEach { option ->
        val value: (@Composable () -> Unit)? = if (option.value.isEmpty()) null else {
            { Text(option.value, color = ZiroTextSecondary, fontSize = 14.sp, maxLines = 1) }
        }
        MenuOptionRow(option.icon, option.label, option.tint, option.enabled, value) {
            if (option.close) onDismiss()
            option.onClick()
        }
    }
}
