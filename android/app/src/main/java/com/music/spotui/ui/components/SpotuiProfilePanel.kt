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

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.playcount.SpotifyCatchup
import com.music.spotui.stream.Lang
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.tvsync.TvCast
import com.music.spotui.tvsync.TvMode
import com.music.spotui.tvsync.TvSyncStore
import java.util.Locale

/** The colours of the Spotify Catchup card, shared with its page. */
internal val CatchupViolet = Color(0xFF6A4BFF)
internal val CatchupPink = Color(0xFFD63C82)

/**
 * The colours of each sidebar row's cover tile, two stops of a diagonal gradient. Every row has
 * its own, so the list reads at a glance.
 */
private object TileColors {
    val Catchup = listOf(CatchupViolet, CatchupPink)
    val Appearance = listOf(Color(0xFFFF5F8F), Color(0xFFFF9A3D))
    val Tv = listOf(Color(0xFF2F7BFF), Color(0xFF23C8F0))
    val Extensions = listOf(Color(0xFF14B86A), Color(0xFF2BD9B5))
    val History = listOf(Color(0xFFFF8A1F), Color(0xFFFFC93C))
    val DataSaver = listOf(Color(0xFF11B85A), Color(0xFF9BE15D))
    val Offline = listOf(Color(0xFFE98A15), Color(0xFFFFC56B))
    val Settings = listOf(Color(0xFF5E6675), Color(0xFF8E97A8))
    val About = listOf(Color(0xFF7A6CF0), Color(0xFF5AA9FF))
}

private val LiveRed = Color(0xFFFF453A)

/**
 * The profile sidebar in the Settings look: true black and rounded groups with hairlines. Each
 * row leads with a small cover tile in its own colours. It holds the account card, the featured
 * Spotify Catchup card, rows for Appearance, Spotishit TV with its live state and Extensions,
 * Listening history and Data saver (which opens the data sheet), and Settings and About. Its rows
 * are compact (see [SidebarRowSize]) so the whole list fits on one screen; it still scrolls on a
 * short screen or with large text. Spotify accounts are in Settings › Account, and Home and Your
 * Library reload on their own when shown.
 *
 * To keep its memory small the sidebar is composed only while it is open, draws its icons as
 * vector paths instead of bitmaps, loads the account picture at its shown size, and has no
 * per-row layers or running animations (only the TV LIVE dot pulses, and only while casting).
 */
@Composable
fun SpotuiProfileHub(
    account: AccountModel,
    onAccount: () -> Unit,
    onSettings: () -> Unit,
    onAppearance: () -> Unit,
    onTv: () -> Unit,
    onExtensions: () -> Unit,
    onHistory: () -> Unit,
    onAbout: () -> Unit,
    modifier: Modifier = Modifier,
    onCatchup: () -> Unit = {},
) {
    val context = LocalContext.current
    val sources = remember {
        runCatching {
            PluginRoutes.sourceRows(context).take(2).joinToString(" › ") { it.displayName }
        }.getOrDefault("")
    }
    val version = remember {
        runCatching {
            context.assets.open("spotishit-release").bufferedReader().use { it.readLine()?.trim().orEmpty() }
        }.getOrDefault("")
    }

    val paired by TvSyncStore.pairedTvsFlow.collectAsState()
    val castName by TvCast.tvName.collectAsState()
    LaunchedEffect(Unit) { runCatching { TvSyncStore.pairedTvs(context) } }
    val tvStatus = when {
        castName != null -> "On ${TvMode.friendlyName(castName)}"
        paired.isEmpty() -> ""
        paired.size == 1 -> "Ready"
        else -> "${paired.size} ready"
    }

    // With button navigation the list ends above the buttons, as in Settings; with gesture
    // navigation it scrolls under the handle and ends with the navigation-bar inset.
    Box(
        modifier = modifier
            .fillMaxHeight()
            .background(SettingsLook.Background)
            .buttonNavigationPadding(),
    ) {
    androidx.compose.runtime.CompositionLocalProvider(LocalSettingsRowSize provides SidebarRowSize) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(bottom = 12.dp),
    ) {
        Text(
            text = "Spotishit",
            color = SettingsLook.Text,
            fontSize = 27.sp,
            fontWeight = FontWeight.Black,
            modifier = Modifier.padding(start = SettingsLook.Inset + 4.dp, top = 12.dp, bottom = 10.dp),
        )

        SettingsGroup { ProfileRow(account, onAccount) }

        Spacer(Modifier.height(GROUP_GAP))
        CatchupCard(onCatchup)

        Spacer(Modifier.height(GROUP_GAP))
        SettingsGroup {
            PanelRow("Appearance", "palette", TileColors.Appearance, onAppearance)
            TileDivider()
            PanelRow(
                title = "Spotishit TV",
                icon = "tv",
                colors = TileColors.Tv,
                onClick = onTv,
                trailing = {
                    if (castName != null) LivePill()
                    if (tvStatus.isNotEmpty()) {
                        Text(
                            tvStatus,
                            color = SettingsLook.Muted,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 8.dp).weight(1f, fill = false),
                        )
                    }
                    LineIcon("chevron", SettingsLook.Faint, 16.dp, Modifier.padding(start = 4.dp))
                },
            )
            TileDivider()
            val issues by com.music.spotui.extensions.ExtensionIssues.dotIssues.collectAsState()
            if (issues.isEmpty()) {
                PanelRow("Extensions", "extensions", TileColors.Extensions, onExtensions, value = sources)
            } else {
                // Extensions that need the listener: a yellow dot and what to fix, instead of the
                // source order.
                PanelRow(
                    title = "Extensions",
                    icon = "extensions",
                    colors = TileColors.Extensions,
                    onClick = onExtensions,
                    trailing = {
                        AttentionDot(Modifier.padding(end = 8.dp))
                        Text(
                            text = if (issues.size == 1) {
                                issues[0].name + " " + com.music.spotui.stream.Lang.t("needs you")
                            } else {
                                "${issues.size} " + com.music.spotui.stream.Lang.t("need you")
                            },
                            color = AttentionDotColor,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        LineIcon("chevron", SettingsLook.Faint, 16.dp, Modifier.padding(start = 4.dp))
                    },
                )
            }
        }

        Spacer(Modifier.height(GROUP_GAP))
        SettingsGroup {
            PanelRow("Listening history", "history", TileColors.History, onHistory)
            TileDivider()
            DataSaverRow()
        }

        Spacer(Modifier.height(GROUP_GAP))
        SettingsGroup {
            PanelRow("Settings", "gear", TileColors.Settings, onSettings)
            TileDivider()
            PanelRow("About", "about", TileColors.About, onAbout, value = version)
        }
        SettingsFooter("Spotishit · Made by O.B.L.")
    }
    }
    }
}

/** The sidebar's compact rows: 48 dp with the cover tile, instead of the 56 dp of Settings. */
private val SidebarRowSize = SettingsRowSize(vertical = 8.dp, minHeight = 44.dp)

/** The space between the sidebar's groups. */
private val GROUP_GAP = 14.dp

/**
 * The account row: the picture, the name (shrunk to fit, never cut off) and the plan. The picture
 * is decoded at its shown size.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ProfileRow(account: AccountModel, onAccount: () -> Unit) {
    val initial = account.name.trim().firstOrNull()?.toString()?.uppercase(Locale.ROOT) ?: "•"
    val name = account.name.ifBlank { "Your account" }
    var nameSize by remember(name) { mutableStateOf(19f) }
    SettingsPressRow(onAccount) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(SettingsLook.Pressed),
        ) {
            if (account.imageUrl.isBlank()) {
                Text(text = initial, color = SettingsLook.Text, fontSize = 22.sp, fontWeight = FontWeight.Black)
            } else {
                GlideImage(
                    requestBuilderTransform = LeanArtwork.transform,
                    model = account.imageUrl,
                    contentDescription = "Account profile picture",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            // The name first shrinks to fit one line; below 15 sp it may wrap. It is never
            // shortened with an ellipsis.
            val wrap = nameSize <= 15f
            Text(
                text = name,
                color = SettingsLook.Text,
                fontSize = nameSize.sp,
                lineHeight = (nameSize * 1.15f).sp,
                fontWeight = FontWeight.Bold,
                softWrap = wrap,
                maxLines = if (wrap) 3 else 1,
                overflow = TextOverflow.Visible,
                onTextLayout = { layout ->
                    if (layout.hasVisualOverflow && nameSize > 12f) nameSize -= 1f
                },
            )
            Text(
                text = account.plan.ifBlank { Lang.t("Manage account") },
                color = SettingsLook.Muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        LineIcon("chevron", SettingsLook.Faint, 16.dp, Modifier.padding(start = 4.dp))
    }
}

/**
 * The Spotify Catchup row, first under the profile. It shows how many plays wait or which one is
 * being sent, with a thin progress line while a play is sent, and opens the Catchup page.
 */
@Composable
private fun CatchupCard(onClick: () -> Unit) {
    val state by SpotifyCatchup.state.collectAsState()
    val running = state.running
    val value = when {
        !state.enabled -> "Off"
        running != null -> "${running.number} of ${running.total}"
        state.pending.isNotEmpty() -> state.pending.size.toString() + " to send"
        else -> ""
    }
    SettingsGroup {
        SettingsPressRow(onClick) {
            CoverTile("spark", TileColors.Catchup)
            // The title is measured at its full width and never shortened; the count on the
            // right takes what is left and is the part that gives way on a narrow screen.
            Text(
                "Spotify Catchup",
                color = SettingsLook.Text,
                fontSize = 16.sp,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(start = 14.dp),
            )
            Text(
                value,
                color = if (state.pending.isNotEmpty() && state.enabled) SettingsLook.Text else SettingsLook.Muted,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = androidx.compose.ui.text.style.TextAlign.End,
                modifier = Modifier.weight(1f).padding(start = 10.dp),
            )
            LineIcon("chevron", SettingsLook.Faint, 16.dp, Modifier.padding(start = 4.dp))
        }
        if (running != null) {
            val fraction = if (running.targetMs > 0) (running.heardMs.toFloat() / running.targetMs).coerceIn(0f, 1f) else 0f
            Box(
                Modifier
                    .padding(start = TILE_TEXT_INSET, end = 16.dp, bottom = 12.dp)
                    .fillMaxWidth()
                    .height(3.dp)
                    .drawBehind {
                        val radius = CornerRadius(size.height / 2f)
                        drawRoundRect(SettingsLook.Line, cornerRadius = radius)
                        drawRoundRect(SettingsLook.Accent, size = size.copy(width = size.width * fraction), cornerRadius = radius)
                    },
            )
        }
    }
}

/** A small "LIVE" label with a pulsing dot, shown while a TV is the playback output. */
@Composable
private fun LivePill() {
    val active = rememberAnimationsActive()
    val pulse = if (active) {
        rememberInfiniteTransition(label = "tv-live").animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
            label = "tv-live-dot",
        )
    } else null
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(start = 8.dp)
            .clip(RoundedCornerShape(50))
            .background(LiveRed)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Box(
            Modifier
                .size(6.dp)
                .graphicsLayer()
                .drawBehind { drawCircle(Color.White.copy(alpha = pulse?.value ?: 1f)) },
        )
        Text(" LIVE", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 0.6.sp)
    }
}

/** Size of a row's cover tile. */
private val TILE = 32.dp

/** Where a row's text starts after its tile; the hairlines between rows start there too. */
private val TILE_TEXT_INSET = 16.dp + TILE + 14.dp

/**
 * A row's cover tile: a rounded square in [colors] with a soft light across its upper half and
 * the row's line icon in white, in the manner of a small album cover.
 */
@Composable
private fun CoverTile(icon: String, colors: List<Color>, modifier: Modifier = Modifier) {
    val fill = remember(colors) { Brush.linearGradient(colors) }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(TILE)
            .clip(RoundedCornerShape(9.dp))
            .background(fill)
            .drawBehind {
                drawRect(
                    Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.22f),
                        0.55f to Color.White.copy(alpha = 0f),
                    ),
                )
            },
    ) {
        LineIcon(icon, Color.White, 19.dp)
    }
}

/** The hairline between two sidebar rows, starting where the text starts. */
@Composable
private fun TileDivider() = SettingsDivider(start = TILE_TEXT_INSET)

/** A sidebar row: its cover tile, the title, and a value or [trailing] content. */
@Composable
private fun PanelRow(
    title: String,
    icon: String,
    colors: List<Color>,
    onClick: () -> Unit,
    value: String = "",
    chevron: Boolean = true,
    trailing: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
) {
    SettingsRow(
        title = title,
        onClick = onClick,
        value = value,
        chevron = chevron,
        leading = {
            CoverTile(icon, colors)
            Spacer(Modifier.width(14.dp))
        },
        trailing = trailing,
    )
}

/**
 * The Data saver row: the current mode on the right, and the data sheet (Online, Data saver,
 * Offline, Start offline) when tapped. Its tile turns amber in Offline mode.
 */
@Composable
private fun DataSaverRow() {
    val context = LocalContext.current
    com.music.spotui.net.DataMode.init(context)
    val mode by com.music.spotui.net.DataMode.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    val offline = mode == com.music.spotui.net.DataMode.OFFLINE
    val value = when (mode) {
        com.music.spotui.net.DataMode.SAVER -> Lang.t("On")
        com.music.spotui.net.DataMode.OFFLINE -> Lang.t("Offline")
        else -> Lang.t("Off")
    }
    SettingsRow(
        title = "Data saver",
        onClick = { open = true },
        value = value,
        leading = {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(TILE)
                    .clip(RoundedCornerShape(9.dp))
                    .background(Brush.linearGradient(if (offline) TileColors.Offline else TileColors.DataSaver))
                    .drawBehind {
                        drawRect(Brush.verticalGradient(0f to Color.White.copy(alpha = 0.22f), 0.55f to Color.White.copy(alpha = 0f)))
                    },
            ) {
                com.music.spotui.net.DataModeGlyph(
                    if (offline) com.music.spotui.net.DataMode.OFFLINE else com.music.spotui.net.DataMode.SAVER,
                    Color.White,
                    19.dp,
                )
            }
            Spacer(Modifier.width(14.dp))
        },
    )
    if (open) com.music.spotui.net.DataModeSheet(emptyList(), onDismiss = { open = false })
}

