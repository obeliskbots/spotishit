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
package com.music.spotui.ui.extensions

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.alongText
import com.music.spotui.ui.components.shrinkingFrom
import com.music.spotui.ui.navigation.asPageBar
import com.music.spotui.ui.theme.AppSans

/*
 * Building blocks of the extension store: the bottom bar, line icons, the Install button, badges,
 * chips, section headers, the large app tiles and the ranked rows. The arrangement follows the
 * familiar layout of Android app stores; the colours are the fixed true-black Settings palette
 * (StorePalette, after BitChord).
 */

/** The store's bottom tabs. */
internal enum class StoreTab(val label: String, val glyph: StoreGlyph) {
    Discover("Discover", StoreGlyph.Discover),
    Lossless("Lossless", StoreGlyph.Lossless),
    Search("Search", StoreGlyph.Search),
    Installed("Installed", StoreGlyph.Installed),
}

/** Line icons drawn by [StoreIcon]. */
internal enum class StoreGlyph {
    Discover, Lossless, Search, Order, Installed, Bell, Back, Close, Check, Chart, Download, Lyrics,
    Look, Radio, Spark, Clock, Arrow, Shield, Play,
}

/** Text in the app font, one line by default, ending in an ellipsis when it does not fit. */
@Composable
internal fun StoreText(
    text: String,
    size: TextUnit,
    modifier: Modifier = Modifier,
    color: Color = StorePalette.TextPrimary,
    weight: FontWeight = FontWeight.Normal,
    maxLines: Int = 1,
    lineHeight: TextUnit = TextUnit.Unspecified,
) {
    Text(
        text = text,
        color = color,
        fontSize = size,
        fontWeight = weight,
        fontFamily = AppSans,
        maxLines = maxLines,
        lineHeight = lineHeight,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** Draws [glyph] as a line icon in [color]. [filled] fills the shapes that have an inside. */
@Composable
internal fun StoreIcon(
    glyph: StoreGlyph,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 24.dp,
    filled: Boolean = false,
) {
    Canvas(modifier.size(size)) { drawStoreGlyph(glyph, color, filled) }
}

private fun DrawScope.drawStoreGlyph(glyph: StoreGlyph, color: Color, filled: Boolean) {
    val s = size.minDimension
    val w = s * 0.085f
    val line = Stroke(width = w, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val style = if (filled) Fill else line
    fun p(x: Float, y: Float) = Offset(x * s, y * s)
    when (glyph) {
        StoreGlyph.Discover -> {
            val c = CornerRadius(s * 0.07f)
            for ((x, y) in listOf(0.14f to 0.14f, 0.56f to 0.14f, 0.14f to 0.56f, 0.56f to 0.56f)) {
                drawRoundRect(color, p(x, y), Size(s * 0.30f, s * 0.30f), c, style = style)
            }
        }
        StoreGlyph.Lossless -> {
            val heights = listOf(0.30f, 0.62f, 0.86f, 0.50f, 0.70f, 0.36f)
            heights.forEachIndexed { i, h ->
                val x = 0.16f + i * 0.136f
                drawLine(color, p(x, 0.5f - h / 2f), p(x, 0.5f + h / 2f), strokeWidth = w * 1.15f, cap = StrokeCap.Round)
            }
        }
        StoreGlyph.Search -> {
            drawCircle(color, radius = s * 0.27f, center = p(0.43f, 0.43f), style = line)
            drawLine(color, p(0.63f, 0.63f), p(0.86f, 0.86f), strokeWidth = w * 1.2f, cap = StrokeCap.Round)
        }
        StoreGlyph.Order -> {
            for ((i, y) in listOf(0.24f, 0.5f, 0.76f).withIndex()) {
                drawCircle(color, radius = s * 0.055f, center = p(0.17f, y))
                drawLine(color, p(0.34f, y), p(0.86f - i * 0.12f, y), strokeWidth = w, cap = StrokeCap.Round)
            }
        }
        StoreGlyph.Installed -> {
            val tray = Path().apply {
                moveTo(0.14f * s, 0.56f * s); lineTo(0.14f * s, 0.84f * s); lineTo(0.86f * s, 0.84f * s); lineTo(0.86f * s, 0.56f * s)
            }
            drawPath(tray, color, style = line)
            drawLine(color, p(0.5f, 0.14f), p(0.5f, 0.62f), strokeWidth = w, cap = StrokeCap.Round)
            val head = Path().apply { moveTo(0.32f * s, 0.45f * s); lineTo(0.5f * s, 0.63f * s); lineTo(0.68f * s, 0.45f * s) }
            drawPath(head, color, style = line)
        }
        StoreGlyph.Bell -> {
            val bell = Path().apply {
                moveTo(0.22f * s, 0.70f * s)
                lineTo(0.28f * s, 0.62f * s)
                lineTo(0.28f * s, 0.44f * s)
                cubicTo(0.28f * s, 0.27f * s, 0.38f * s, 0.18f * s, 0.5f * s, 0.18f * s)
                cubicTo(0.62f * s, 0.18f * s, 0.72f * s, 0.27f * s, 0.72f * s, 0.44f * s)
                lineTo(0.72f * s, 0.62f * s)
                lineTo(0.78f * s, 0.70f * s)
                close()
            }
            drawPath(bell, color, style = style)
            drawLine(color, p(0.42f, 0.82f), p(0.58f, 0.82f), strokeWidth = w, cap = StrokeCap.Round)
        }
        StoreGlyph.Back -> {
            val chevron = Path().apply { moveTo(0.60f * s, 0.20f * s); lineTo(0.30f * s, 0.5f * s); lineTo(0.60f * s, 0.80f * s) }
            alongText { drawPath(chevron, color, style = line) }
        }
        StoreGlyph.Close -> {
            drawLine(color, p(0.24f, 0.24f), p(0.76f, 0.76f), strokeWidth = w, cap = StrokeCap.Round)
            drawLine(color, p(0.76f, 0.24f), p(0.24f, 0.76f), strokeWidth = w, cap = StrokeCap.Round)
        }
        StoreGlyph.Check -> {
            val tick = Path().apply { moveTo(0.20f * s, 0.52f * s); lineTo(0.42f * s, 0.74f * s); lineTo(0.82f * s, 0.30f * s) }
            drawPath(tick, color, style = line)
        }
        StoreGlyph.Chart -> {
            drawLine(color, p(0.14f, 0.86f), p(0.86f, 0.86f), strokeWidth = w, cap = StrokeCap.Round)
            val c = CornerRadius(s * 0.04f)
            drawRoundRect(color, p(0.20f, 0.50f), Size(s * 0.14f, s * 0.28f), c, style = line)
            drawRoundRect(color, p(0.43f, 0.18f), Size(s * 0.14f, s * 0.60f), c, style = line)
            drawRoundRect(color, p(0.66f, 0.36f), Size(s * 0.14f, s * 0.42f), c, style = line)
        }
        StoreGlyph.Download -> {
            drawLine(color, p(0.5f, 0.14f), p(0.5f, 0.66f), strokeWidth = w, cap = StrokeCap.Round)
            val head = Path().apply { moveTo(0.28f * s, 0.46f * s); lineTo(0.5f * s, 0.68f * s); lineTo(0.72f * s, 0.46f * s) }
            drawPath(head, color, style = line)
            drawLine(color, p(0.18f, 0.86f), p(0.82f, 0.86f), strokeWidth = w, cap = StrokeCap.Round)
        }
        StoreGlyph.Lyrics -> {
            drawRoundRect(color, p(0.14f, 0.18f), Size(s * 0.72f, s * 0.56f), CornerRadius(s * 0.12f), style = line)
            drawLine(color, p(0.30f, 0.38f), p(0.70f, 0.38f), strokeWidth = w, cap = StrokeCap.Round)
            drawLine(color, p(0.30f, 0.54f), p(0.56f, 0.54f), strokeWidth = w, cap = StrokeCap.Round)
            val tail = Path().apply { moveTo(0.32f * s, 0.74f * s); lineTo(0.26f * s, 0.88f * s); lineTo(0.46f * s, 0.74f * s) }
            drawPath(tail, color, style = line)
        }
        StoreGlyph.Look -> {
            drawCircle(color, radius = s * 0.34f, center = p(0.5f, 0.5f), style = line)
            drawCircle(color, radius = s * 0.055f, center = p(0.36f, 0.40f))
            drawCircle(color, radius = s * 0.055f, center = p(0.56f, 0.32f))
            drawCircle(color, radius = s * 0.055f, center = p(0.66f, 0.52f))
        }
        StoreGlyph.Radio -> {
            drawCircle(color, radius = s * 0.07f, center = p(0.5f, 0.56f))
            drawArc(color, 200f, 140f, false, p(0.30f, 0.36f), Size(s * 0.40f, s * 0.40f), style = line)
            drawArc(color, 200f, 140f, false, p(0.14f, 0.20f), Size(s * 0.72f, s * 0.72f), style = line)
            drawLine(color, p(0.5f, 0.62f), p(0.5f, 0.88f), strokeWidth = w, cap = StrokeCap.Round)
        }
        StoreGlyph.Spark -> {
            val star = Path().apply {
                moveTo(0.5f * s, 0.10f * s)
                quadraticTo(0.56f * s, 0.44f * s, 0.90f * s, 0.5f * s)
                quadraticTo(0.56f * s, 0.56f * s, 0.5f * s, 0.90f * s)
                quadraticTo(0.44f * s, 0.56f * s, 0.10f * s, 0.5f * s)
                quadraticTo(0.44f * s, 0.44f * s, 0.5f * s, 0.10f * s)
                close()
            }
            drawPath(star, color, style = if (filled) Fill else line)
        }
        StoreGlyph.Clock -> {
            drawCircle(color, radius = s * 0.36f, center = p(0.5f, 0.5f), style = line)
            drawLine(color, p(0.5f, 0.5f), p(0.5f, 0.28f), strokeWidth = w, cap = StrokeCap.Round)
            drawLine(color, p(0.5f, 0.5f), p(0.66f, 0.58f), strokeWidth = w, cap = StrokeCap.Round)
        }
        StoreGlyph.Arrow -> {
            drawLine(color, p(0.18f, 0.5f), p(0.80f, 0.5f), strokeWidth = w, cap = StrokeCap.Round)
            val head = Path().apply { moveTo(0.56f * s, 0.26f * s); lineTo(0.82f * s, 0.5f * s); lineTo(0.56f * s, 0.74f * s) }
            drawPath(head, color, style = line)
        }
        StoreGlyph.Shield -> {
            val shield = Path().apply {
                moveTo(0.5f * s, 0.12f * s)
                lineTo(0.82f * s, 0.24f * s)
                lineTo(0.82f * s, 0.48f * s)
                cubicTo(0.82f * s, 0.68f * s, 0.68f * s, 0.82f * s, 0.5f * s, 0.90f * s)
                cubicTo(0.32f * s, 0.82f * s, 0.18f * s, 0.68f * s, 0.18f * s, 0.48f * s)
                lineTo(0.18f * s, 0.24f * s)
                close()
            }
            drawPath(shield, color, style = line)
            val tick = Path().apply { moveTo(0.36f * s, 0.50f * s); lineTo(0.47f * s, 0.61f * s); lineTo(0.66f * s, 0.40f * s) }
            drawPath(tick, color, style = line)
        }
        StoreGlyph.Play -> {
            val tri = Path().apply { moveTo(0.32f * s, 0.20f * s); lineTo(0.80f * s, 0.5f * s); lineTo(0.32f * s, 0.80f * s); close() }
            drawPath(tri, color, style = if (filled) Fill else line)
        }
    }
}

/**
 * The store's bottom bar: one icon and label per [StoreTab], with a rounded marker behind the
 * selected icon. [badge] puts a dot on the Installed tab, for example when updates are ready.
 */
@Composable
internal fun StoreBottomBar(
    selected: StoreTab,
    badge: Boolean,
    onSelect: (StoreTab) -> Unit,
) {
    Column(Modifier.fillMaxWidth().asPageBar().background(StorePalette.Background)) {
        Spacer(Modifier.fillMaxWidth().height(0.5.dp).background(StorePalette.Outline))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(top = 8.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            StoreTab.entries.forEach { tab ->
                val active = tab == selected
                val marker by animateDpAsState(if (active) 60.dp else 28.dp, spring(dampingRatio = 0.7f, stiffness = 500f), label = "tab marker")
                val fill by animateColorAsState(
                    if (active) StorePalette.Accent.copy(alpha = 0.18f) else Color.Transparent,
                    tween(180),
                    label = "tab fill",
                )
                val tabView = androidx.compose.ui.platform.LocalView.current
                val ink by animateColorAsState(
                    if (active) StorePalette.Accent else StorePalette.TextSecondary,
                    tween(180),
                    label = "tab ink",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            role = Role.Tab,
                        ) {
                            storeTick(tabView)
                            onSelect(tab)
                        }
                        .semantics { contentDescription = Lang.t(tab.label) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Box(
                            Modifier
                                .width(marker)
                                .height(32.dp)
                                .clip(CircleShape)
                                .background(fill),
                        )
                        StoreIcon(tab.glyph, ink, size = 22.dp, filled = active && tab == StoreTab.Discover)
                        if (badge && tab == StoreTab.Installed) {
                            Box(
                                Modifier
                                    .offset(x = 12.dp, y = (-9).dp)
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(StorePalette.Accent),
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    // A long word at a large text size gets a little smaller and keeps its end.
                    BasicText(
                        Lang.t(tab.label),
                        style = LocalTextStyle.current.merge(
                            color = if (active) StorePalette.TextPrimary else StorePalette.TextSecondary,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            fontFamily = AppSans,
                        ),
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                        autoSize = shrinkingFrom(12.sp, 8.sp),
                    )
                }
            }
        }
    }
}

/** What the store's action button does for one listing. */
internal enum class StoreAction { Install, Update, Open, Soon, Working }

/** The action a listing offers in the store. */
internal fun storeActionOf(listing: ExtensionListing): StoreAction = when (val phase = listing.phase) {
    is ExtensionPhase.NotInstalled -> if (phase.available) StoreAction.Install else StoreAction.Soon
    is ExtensionPhase.Installing, is ExtensionPhase.Updating -> StoreAction.Working
    is ExtensionPhase.UpdateAvailable -> StoreAction.Update
    else -> StoreAction.Open
}

/** Install progress of a listing that is installing or updating, or null when unknown. */
internal fun storeProgressOf(listing: ExtensionListing): Float? = when (val phase = listing.phase) {
    is ExtensionPhase.Installing -> phase.progress
    is ExtensionPhase.Updating -> phase.progress
    else -> null
}

/**
 * The pill-shaped action button of a listing: a green "Install" or "Update", a grey "Open", a
 * greyed "Soon" for catalog entries this build cannot install, or a progress ring while it works.
 * [large] draws the full-width button of the detail page.
 */
@Composable
internal fun StoreActionButton(
    listing: ExtensionListing,
    onInstall: () -> Unit,
    onUpdate: () -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    large: Boolean = false,
) {
    val action = storeActionOf(listing)
    if (action == StoreAction.Working) {
        val progress = storeProgressOf(listing)
        Box(modifier.heightIn(min = if (large) 48.dp else 36.dp), contentAlignment = Alignment.Center) {
            if (progress != null) {
                CircularProgressIndicator(
                    progress = { progress.coerceIn(0f, 1f) },
                    modifier = Modifier.size(30.dp),
                    color = StorePalette.Accent,
                    trackColor = StorePalette.Raised,
                    strokeWidth = 3.dp,
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(30.dp),
                    color = StorePalette.Accent,
                    trackColor = StorePalette.Raised,
                    strokeWidth = 3.dp,
                )
            }
        }
        return
    }
    val (label, primary) = when (action) {
        StoreAction.Install -> "Install" to true
        StoreAction.Update -> "Update" to true
        StoreAction.Open -> "Open" to false
        else -> "Soon" to false
    }
    StorePill(
        text = Lang.t(label),
        primary = primary,
        enabled = action != StoreAction.Soon,
        large = large,
        modifier = modifier,
        onClick = when (action) {
            StoreAction.Install -> onInstall
            StoreAction.Update -> onUpdate
            else -> onOpen
        },
    )
}

/** A pill button: green with black text when [primary], grey otherwise. It shrinks slightly while pressed. */
@Composable
internal fun StorePill(
    text: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    large: Boolean = false,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    // A springy press: the pill sinks quickly and settles back with a slight bounce.
    val scale by animateFloatAsState(
        if (pressed && enabled) 0.94f else 1f,
        androidx.compose.animation.core.spring(dampingRatio = 0.55f, stiffness = 1100f),
        label = "pill press",
    )
    val view = androidx.compose.ui.platform.LocalView.current
    val fill = if (primary) StorePalette.Accent else StorePalette.Raised
    val ink = when {
        primary -> Color.Black
        danger -> StorePalette.Red
        else -> StorePalette.TextPrimary
    }
    Box(
        modifier
            .scale(scale)
            .heightIn(min = if (large) 48.dp else 34.dp)
            .clip(if (large) RoundedCornerShape(14.dp) else CircleShape)
            .background(fill.copy(alpha = if (!enabled) 0.45f else if (pressed) 0.82f else 1f))
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button) {
                if (primary) storeConfirm(view) else storeTick(view)
                onClick()
            }
            .padding(horizontal = if (large) 20.dp else 18.dp, vertical = if (large) 12.dp else 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        StoreText(
            text,
            if (large) 16.sp else 14.sp,
            color = ink.copy(alpha = if (enabled) 1f else 0.6f),
            weight = FontWeight.SemiBold,
        )
    }
}

/** A small green "Lossless" badge with a waveform, for extensions that return lossless audio. */
@Composable
internal fun LosslessBadge(modifier: Modifier = Modifier, onDark: Boolean = true) {
    Row(
        modifier
            .clip(CircleShape)
            .background(if (onDark) StorePalette.Accent.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.35f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StoreIcon(StoreGlyph.Lossless, StorePalette.Accent, size = 12.dp)
        Spacer(Modifier.width(4.dp))
        StoreText(Lang.t("Lossless"), 11.sp, color = StorePalette.Accent, weight = FontWeight.SemiBold)
    }
}

/** A small grey tag with an icon, for example "Installed" with a check. */
@Composable
internal fun StoreTag(text: String, glyph: StoreGlyph?, modifier: Modifier = Modifier, ink: Color = StorePalette.TextSecondary) {
    Row(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(StorePalette.Surface)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (glyph != null) {
            StoreIcon(glyph, ink, size = 12.dp)
            Spacer(Modifier.width(4.dp))
        }
        StoreText(text, 12.sp, color = ink, weight = FontWeight.Medium)
    }
}

/** A chip of the chip row under the featured card: an icon and a label on a dark rounded field. */
@Composable
internal fun StoreChip(
    text: String,
    glyph: StoreGlyph,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val fill = if (selected) StorePalette.Accent.copy(alpha = 0.18f) else StorePalette.Surface
    val ink = if (selected) StorePalette.Accent else StorePalette.TextPrimary
    Row(
        Modifier
            .height(44.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(fill)
            .quietClick(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StoreIcon(glyph, ink, size = 18.dp)
        Spacer(Modifier.width(8.dp))
        StoreText(text, 15.sp, color = ink, weight = FontWeight.Medium)
    }
}

/** A section title with an optional small lead-in and an arrow that opens the full list. */
@Composable
internal fun StoreSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    eyebrow: String? = null,
    onMore: (() -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .let { if (onMore != null) it.quietClick(role = Role.Button, onClick = onMore) else it }
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (eyebrow != null) {
                StoreText(eyebrow, 13.sp, color = StorePalette.TextSecondary, weight = FontWeight.SemiBold)
                StoreText(" · ", 13.sp, color = StorePalette.TextSecondary)
            }
            StoreText(title, 21.sp, weight = FontWeight.SemiBold)
        }
        if (onMore != null) StoreIcon(StoreGlyph.Arrow, StorePalette.TextPrimary, size = 22.dp)
    }
}

/** The large tile of a horizontal row: a big icon, the name and one tag under it. */
@Composable
internal fun StoreAppTile(
    listing: ExtensionListing,
    onOpen: () -> Unit,
    width: Dp = 112.dp,
) {
    Column(
        Modifier
            .width(width)
            .quietClick(role = Role.Button, onClick = onOpen),
    ) {
        ExtensionIcon(
            id = listing.id,
            name = listing.name,
            iconUrl = listing.iconUrl,
            brandColor = listing.brandColor,
            size = width,
        )
        Spacer(Modifier.height(8.dp))
        StoreText(listing.name, 14.sp, maxLines = 2, lineHeight = 18.sp)
        Spacer(Modifier.height(4.dp))
        StoreListingTag(listing)
    }
}

/** The one tag shown under a listing: Installed, Update, Lossless or its size. */
@Composable
internal fun StoreListingTag(listing: ExtensionListing) {
    when {
        listing.phase is ExtensionPhase.UpdateAvailable -> StoreTag(Lang.t("Update ready"), StoreGlyph.Download, ink = StorePalette.Accent)
        listing.phase !is ExtensionPhase.NotInstalled && listing.phase !is ExtensionPhase.Installing && listing.phase !is ExtensionPhase.Updating ->
            StoreTag(Lang.t("Installed"), StoreGlyph.Check)
        listing.lossless -> LosslessBadge()
        else -> formatExtensionSize(listing.sizeBytes)?.let { StoreTag(it, null) }
    }
}

/**
 * A row of a list: an optional rank, the icon, the name with its publisher and tags, and the
 * action button on the right.
 */
@Composable
internal fun StoreListRow(
    listing: ExtensionListing,
    onOpen: () -> Unit,
    onInstall: () -> Unit,
    onUpdate: () -> Unit,
    rank: Int? = null,
    detail: String? = null,
    onTurnOn: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .quietClick(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (rank != null) {
            StoreText(rank.toString(), 16.sp, color = StorePalette.TextSecondary, modifier = Modifier.width(26.dp))
        }
        ExtensionIcon(
            id = listing.id,
            name = listing.name,
            iconUrl = listing.iconUrl,
            brandColor = listing.brandColor,
            size = 60.dp,
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            StoreText(listing.name, 16.sp, weight = FontWeight.Medium)
            StoreText(
                detail ?: listOfNotNull(listing.publisherName, categoryOf(listing)).joinToString(" · "),
                13.sp,
                color = StorePalette.TextSecondary,
                modifier = Modifier.padding(top = 2.dp),
            )
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (listing.lossless) {
                    LosslessBadge()
                    Spacer(Modifier.width(6.dp))
                }
                formatExtensionSize(listing.sizeBytes)?.let {
                    StoreText(it, 12.sp, color = StorePalette.TextSecondary)
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        // An installed extension that is switched off offers Turn on where the row would offer
        // Open, when the screen supplies [onTurnOn].
        val off = !listing.enabled &&
            listing.phase !is ExtensionPhase.NotInstalled &&
            listing.phase !is ExtensionPhase.Broken
        if (onTurnOn != null && off) {
            StorePill(text = Lang.t("Turn on"), primary = true, onClick = onTurnOn)
        } else {
            StoreActionButton(listing, onInstall = onInstall, onUpdate = onUpdate, onOpen = onOpen)
        }
    }
}

/** A short category name for [listing], from the catalog or from what it adds. */
internal fun categoryOf(listing: ExtensionListing): String? {
    listing.category?.takeIf { it.isNotBlank() }?.let { return Lang.t(it.replaceFirstChar { c -> c.uppercase() }) }
    return when {
        listing.lossless -> Lang.t("Lossless audio")
        ExtensionFeature.Play in listing.features && ExtensionFeature.Download in listing.features -> Lang.t("Music source")
        ExtensionFeature.Play in listing.features -> Lang.t("Music source")
        ExtensionFeature.Download in listing.features -> Lang.t("Downloads")
        ExtensionFeature.Lyrics in listing.features -> Lang.t("Lyrics")
        ExtensionFeature.Look in listing.features -> Lang.t("Look")
        ExtensionFeature.Blocks in listing.features -> Lang.t("Blocks")
        else -> null
    }
}

/**
 * A frosted glass card for notices such as extensions that need the listener: a faint wash of
 * [tint] over the dark surface, a glow from the top corner, a soft highlight along the top edge
 * and a rim that is brightest at the top, like light caught in the edge of a pane of glass.
 */
@Composable
internal fun StoreGlassCard(
    tint: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(tint.copy(alpha = 0.15f), tint.copy(alpha = 0.06f), Color.White.copy(alpha = 0.035f)),
                ),
            )
            .drawWithCache {
                val stroke = 1.dp.toPx()
                val radius = CornerRadius(22.dp.toPx() - stroke / 2f)
                val glow = Brush.radialGradient(
                    listOf(tint.copy(alpha = 0.20f), Color.Transparent),
                    center = Offset(size.width * 0.12f, 0f),
                    radius = size.width * 0.75f,
                )
                val shine = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.09f), Color.Transparent),
                    endY = minOf(size.height, 64.dp.toPx()),
                )
                val rim = Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.34f), tint.copy(alpha = 0.24f), Color.White.copy(alpha = 0.05f)),
                )
                onDrawWithContent {
                    drawRect(glow)
                    drawRect(shine)
                    drawContent()
                    drawRoundRect(
                        rim,
                        topLeft = Offset(stroke / 2f, stroke / 2f),
                        size = Size(size.width - stroke, size.height - stroke),
                        cornerRadius = radius,
                        style = Stroke(stroke),
                    )
                }
            }
            .padding(18.dp),
        content = content,
    )
}

/** A small see-through pill with a light rim, for the quieter actions on a [StoreGlassCard]. */
@Composable
internal fun StoreGlassPill(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val view = androidx.compose.ui.platform.LocalView.current
    Box(
        modifier
            .heightIn(min = 34.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.07f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape)
            .clickable(role = Role.Button) {
                storeTick(view)
                onClick()
            }
            .padding(horizontal = 14.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        StoreText(text, 13.5.sp, color = StorePalette.TextPrimary.copy(alpha = 0.86f), weight = FontWeight.Medium)
    }
}

/** A grouped card of the Settings style: rounded corners on the dark group colour. */
@Composable
internal fun StoreGroup(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(StorePalette.Surface),
    ) { content() }
}

/** A hairline between rows of a [StoreGroup], inset from the left. */
@Composable
internal fun StoreGroupLine(inset: Dp = 16.dp) {
    Spacer(
        Modifier
            .padding(start = inset)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(StorePalette.Outline),
    )
}
