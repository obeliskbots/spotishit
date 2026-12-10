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
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.desk.Desk
import com.music.spotui.stream.HomeGlow
import com.music.spotui.stream.PluginRoutes
import com.music.spotui.stream.SettingsHome
import com.music.spotui.tvsync.TvCast
import com.music.spotui.tvsync.TvMode
import com.music.spotui.tvsync.TvSyncStore
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import java.util.Locale

/** Badge colours shared with the Settings home tiles. */
private val Violet = Color(0xFF7C5CFF)
private val Green = Color(0xFF22A861)
private val Amber = Color(0xFFE0A100)
private val Blue = Color(0xFF3D8BFF)
private val Teal = Color(0xFF139E8F)
private val Red = Color(0xFFE5484D)
private val Gray = Color(0xFF6B7280)
private val Pink = Color(0xFFE2457A)

/**
 * Slide-out profile drawer with the shipped signature, kept so the reflection-based desk host
 * keeps resolving this entry point. Appearance, Spotishit TV, Extensions and About open Settings there; the
 * library shortcuts it was given are no longer shown.
 */
@Composable
fun SpotuiProfilePanel(
    account: AccountModel,
    onSettings: () -> Unit,
    onHistory: () -> Unit,
    onRefresh: () -> Unit,
    onAccount: () -> Unit,
    onLikedSongs: () -> Unit,
    onDownloads: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SpotuiProfileHub(
        account = account,
        onAccount = onAccount,
        onSettings = onSettings,
        onAppearance = onSettings,
        onTv = onSettings,
        onExtensions = onSettings,
        onHistory = onHistory,
        onRefresh = onRefresh,
        onAbout = onSettings,
        modifier = modifier,
    )
}

/**
 * Overload used by the Compose shell, which also has a close action for the surrounding overlay.
 * It delegates to the shipped panel signature so the desk host keeps resolving that entry point.
 */
@Composable
fun SpotuiProfilePanel(
    account: AccountModel,
    onSettings: () -> Unit,
    onHistory: () -> Unit,
    onRefresh: () -> Unit,
    onAccount: () -> Unit,
    onLikedSongs: () -> Unit,
    onDownloads: () -> Unit,
    onSearch: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SpotuiProfilePanel(
        account = account,
        onSettings = onSettings,
        onHistory = onHistory,
        onRefresh = onRefresh,
        onAccount = onAccount,
        onLikedSongs = onLikedSongs,
        onDownloads = onDownloads,
        onSearch = onSearch,
        modifier = modifier,
    )
}


/**
 * The profile sidebar: the account header (opens the account page), rows for Appearance,
 * Spotishit TV with its live state, Extensions, Listening history and Settings, and at the bottom
 * a slim library sync line and a one-line About entry. Rows slide in one after another.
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
    onRefresh: () -> Unit,
    onAbout: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }

    val glow = remember {
        runCatching { HomeGlow.color(context) }.getOrDefault(HomeGlow.DARK)
            .let { if (it == HomeGlow.DARK) ZiroRed else Color(it) }
    }
    val sources = remember {
        runCatching {
            PluginRoutes.sourceRows(context).take(2).joinToString(" › ") { it.displayName }
        }.getOrDefault("").ifBlank { "Sources and play order" }
    }
    val version = remember {
        runCatching {
            context.assets.open("spotishit-release").bufferedReader().use { it.readLine()?.trim().orEmpty() }
        }.getOrDefault("")
    }

    val paired by TvSyncStore.pairedTvsFlow.collectAsState()
    val castName by TvCast.activeName.collectAsState()
    LaunchedEffect(Unit) { runCatching { TvSyncStore.pairedTvs(context) } }
    val tvStatus = when {
        castName != null -> "Playing on ${TvMode.friendlyName(castName)}"
        paired.isEmpty() -> "Play on your TV"
        paired.size == 1 -> "${TvMode.friendlyName(paired.first().tvName)} is ready"
        else -> "${paired.size} TVs ready"
    }

    Surface(
        modifier = modifier.fillMaxHeight(),
        color = ZiroBackground,
        contentColor = ZiroTextPrimary,
    ) {
        Column(modifier = Desk.noNavigationBarsPadding(Modifier.fillMaxSize()) as Modifier) {
            ProfileHeader(account = account, glow = glow, onAccount = onAccount)
            Entrance(shown, 0) {
                HubRow("Appearance", "Style, colours, seek bar and app icon", "palette", Pink, onAppearance)
            }
            Entrance(shown, 0) {
                HubRow("Spotishit TV", tvStatus, "tv", Red, onTv, live = castName != null)
            }
            Entrance(shown, 1) {
                HubRow("Extensions", sources, "grid", Blue, onExtensions)
            }
            Entrance(shown, 1) {
                val pool by com.music.spotui.accounts.SpotifyAccountPool.state.collectAsState()
                LaunchedEffect(Unit) { com.music.spotui.accounts.SpotifyAccountPool.install(context) }
                val extra = pool.accounts.size
                HubRow(
                    "Spotify accounts",
                    when (extra) {
                        0 -> "Let extensions take turns"
                        1 -> "Main account + 1 more"
                        else -> "Main account + $extra more"
                    },
                    "account",
                    Green,
                    { com.music.spotui.accounts.SpotifyAccountsActivity.open(context) },
                )
            }
            Entrance(shown, 2) {
                HubRow("Listening history", "Everything you played lately", "history", Amber, onHistory)
            }
            Entrance(shown, 3) {
                HubRow("Settings", "Appearance, sound, playback and more", "gear", Gray, onSettings)
            }
            Spacer(Modifier.weight(1f))
            Entrance(shown, 4) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClick = onRefresh)
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                ) {
                    Image(
                        painter = glyph("cloud", 16),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        alpha = 0.6f,
                    )
                    Text(
                        "Sync your library",
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
            Entrance(shown, 4) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClick = onAbout)
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                ) {
                    Image(
                        painter = glyph("info", 16),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        alpha = 0.6f,
                    )
                    Text(
                        text = buildString {
                            append("Spotishit")
                            if (version.isNotBlank()) append(" ").append(version)
                            append("  ·  Made by O.B.L.")
                        },
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = 10.dp),
                    )
                    Text("About ›", color = ZiroTextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** Fades and slides a block of the sidebar in, [index] steps after the sidebar opened. */
@Composable
private fun Entrance(shown: Boolean, index: Int, content: @Composable () -> Unit) {
    val progress by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = tween(durationMillis = 320, delayMillis = 60 + index * 45),
        label = "profile-hub-entrance",
    )
    Box(
        Modifier.graphicsLayer {
            alpha = progress
            translationX = (1f - progress) * -28.dp.toPx()
        },
    ) {
        content()
    }
}

/** A Settings icon drawn in white at [sizeDp], for the coloured badges. */
@Composable
private fun glyph(name: String, sizeDp: Int = 20): Painter {
    val px = with(LocalDensity.current) { sizeDp.dp.roundToPx() }
    return remember(name, px) {
        BitmapPainter(SettingsHome.glyph(name, 0xFFFFFFFF.toInt(), px).toBitmap(px, px).asImageBitmap())
    }
}

/** An icon on a rounded tile with a diagonal gradient of [color]. */
@Composable
private fun Badge(name: String, color: Color, size: Int = 38, iconSize: Int = 21) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size.dp)
            .clip(RoundedCornerShape((size * 0.3f).dp))
            .background(Brush.linearGradient(listOf(lerp(color, Color.White, 0.18f), color))),
    ) {
        Image(painter = glyph(name, iconSize), contentDescription = null, modifier = Modifier.size(iconSize.dp))
    }
}

private fun lerp(from: Color, to: Color, amount: Float): Color = Color(
    red = from.red + (to.red - from.red) * amount,
    green = from.green + (to.green - from.green) * amount,
    blue = from.blue + (to.blue - from.blue) * amount,
    alpha = 1f,
)

/**
 * The account header on the Home glow: the picture, the name (shrunk and wrapped to fit, never
 * cut off), the plan and a white Manage account button. The whole header opens the account page.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ProfileHeader(account: AccountModel, glow: Color, onAccount: () -> Unit) {
    val initial = account.name.trim().firstOrNull()?.toString()?.uppercase(Locale.ROOT) ?: "•"
    val name = account.name.ifBlank { "Your account" }
    var nameSize by remember(name) { mutableStateOf(24f) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(glow.copy(alpha = 0.6f), glow.copy(alpha = 0.2f), ZiroBackground))),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .clickable(role = Role.Button, onClick = onAccount)
                .padding(horizontal = 18.dp, vertical = 24.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(Brush.linearGradient(listOf(Color.White, glow)))
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(ZiroSurfaceRaised),
            ) {
                if (account.imageUrl.isBlank()) {
                    Text(text = initial, color = ZiroTextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Black)
                } else {
                    GlideImage(
                        model = account.imageUrl,
                        contentDescription = "Account profile picture",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                // The name first shrinks to fit one line; below 16 sp it may wrap. It is never
                // shortened with an ellipsis.
                val wrap = nameSize <= 16f
                Text(
                    text = name,
                    color = Color.White,
                    fontSize = nameSize.sp,
                    lineHeight = (nameSize * 1.15f).sp,
                    fontWeight = FontWeight.Black,
                    softWrap = wrap,
                    maxLines = if (wrap) 3 else 1,
                    overflow = TextOverflow.Visible,
                    onTextLayout = { layout ->
                        if (layout.hasVisualOverflow && nameSize > 12f) nameSize -= 1f
                    },
                )
                if (account.plan.isNotBlank()) {
                    Text(
                        text = account.plan,
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 13.sp,
                    )
                }
                Text(
                    text = "Manage account  ›",
                    color = Color(0xFF121212),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.White)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/** A small "LIVE" label with a pulsing dot, shown while a TV is the playback output. */
@Composable
private fun LivePill() {
    val pulse by rememberInfiniteTransition(label = "tv-live").animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(800), RepeatMode.Reverse),
        label = "tv-live-dot",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(start = 8.dp)
            .clip(RoundedCornerShape(50))
            .background(Red)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        Box(
            Modifier
                .size(6.dp)
                .graphicsLayer { alpha = pulse }
                .clip(CircleShape)
                .background(Color.White),
        )
        Text(" LIVE", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 0.6.sp)
    }
}

@Composable
private fun HubRow(
    title: String,
    subtitle: String,
    icon: String,
    color: Color,
    onClick: () -> Unit,
    live: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 68.dp)
            .padding(horizontal = 18.dp, vertical = 10.dp),
    ) {
        Badge(icon, color)
        Column(modifier = Modifier.weight(1f).padding(start = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                if (live) LivePill()
            }
            Text(
                subtitle,
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Text("›", color = ZiroTextSecondary, fontSize = 20.sp, modifier = Modifier.padding(start = 8.dp))
    }
}
