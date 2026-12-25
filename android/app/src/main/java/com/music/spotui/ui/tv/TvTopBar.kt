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

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.di.SongPlayer
import com.music.spotui.stream.Lang
import com.music.spotui.ui.theme.AppSans

/** Active top-level tab highlighted in [TvTopBar]. */
enum class TvTopTab {
    HOME,
    SEARCH,
    LIBRARY,
    NONE,
}

/**
 * Top navigation shared by every TV screen.
 *
 * Left: the Now Playing card (or "Playing from" on Now Playing). Centre: Home, Search and Your
 * Library, centred in the space between the card and the profile picture, so a focused tab never
 * overlaps the card. Right: the profile picture, which opens TV settings.
 */
@Composable
fun TvTopBar(
    activeTab: TvTopTab,
    nowPlayingTitle: String,
    nowPlayingArtist: String,
    nowPlayingCover: String,
    isPlaying: Boolean,
    account: AccountModel,
    phoneOnline: Boolean,
    isNowPlayingScreen: Boolean = false,
    playingFrom: String = "",
    onOpenNowPlaying: () -> Unit,
    onSelectHome: () -> Unit,
    onSelectSearch: () -> Unit,
    onSelectLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(TvDimens.topBarHeight)
            .padding(horizontal = TvDimens.screenPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (nowPlayingTitle.isNotBlank()) {
            val source = SongPlayer.currentSource.takeIf { it.isNotBlank() }
            TvNowPlayingMiniCard(
                title = if (isNowPlayingScreen) "Playing from" else nowPlayingTitle,
                subtitle = when {
                    isNowPlayingScreen -> playingFrom.ifBlank { nowPlayingArtist }
                    else -> nowPlayingArtist
                },
                status = if (isNowPlayingScreen) "" else Lang.t("Playing on Spotishit") +
                    (source?.let { " · " + if (it.startsWith("Phone")) Lang.t("via your phone") else it } ?: ""),
                coverUri = nowPlayingCover,
                isPlaying = isPlaying,
                onClick = onOpenNowPlaying,
            )
            Spacer(Modifier.width(16.dp))
        }

        Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvTopNavTab(
                idleIcon = TvGlyphs.HomeOutline,
                activeIcon = TvGlyphs.HomeFilled,
                label = "Home",
                active = activeTab == TvTopTab.HOME,
                onClick = onSelectHome,
            )
            TvTopNavTab(
                idleIcon = TvGlyphs.SearchOutline,
                activeIcon = TvGlyphs.SearchBold,
                label = "Search",
                active = activeTab == TvTopTab.SEARCH,
                onClick = onSelectSearch,
            )
            TvTopNavTab(
                idleIcon = TvGlyphs.LibraryOutline,
                activeIcon = TvGlyphs.LibraryFilled,
                label = "Your Library",
                active = activeTab == TvTopTab.LIBRARY,
                onClick = onSelectLibrary,
            )
        }
        }

        Spacer(Modifier.width(16.dp))
        // A thin red ring marks the profile picture while the paired phone cannot be reached;
        // Settings > Phone Sync shows the details and a retry.
        val paired by com.music.spotui.tvsync.TvSyncStore.pairedPhoneFlow.collectAsState()
        val checked by com.music.spotui.tvsync.TvSyncStore.phoneChecked.collectAsState()
        TvProfileAvatarButton(
            account = account,
            phoneUnreachable = paired != null && checked && !phoneOnline,
            onClick = onOpenSettings,
        )
    }
}

@Composable
private fun TvNowPlayingMiniCard(
    title: String,
    subtitle: String,
    status: String,
    coverUri: String,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The card is tinted with the artwork's colours, like the Now Playing and lyrics screens.
    val tones = rememberArtworkTones(coverUri)
    val ambience = remember(tones) {
        Brush.horizontalGradient(
            listOf(
                androidx.compose.ui.graphics.lerp(tones.vivid, Color.Black, 0.30f),
                androidx.compose.ui.graphics.lerp(tones.muted, Color.Black, 0.30f),
            ),
        )
    }
    TvFocusableSurface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        containerColor = Color.Transparent,
        focusedContainerColor = Color.White,
        unfocusedBorderColor = Color.Transparent,
        focusedBorderColor = Color.Transparent,
        focusedScale = 1.04f,
        modifier = modifier
            .width(240.dp)
            .height(58.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(ambience),
    ) { focused ->
        val primary = if (focused) Color(0xFF0E1114) else Color.White
        val secondary = if (focused) Color(0xFF0E1114).copy(alpha = 0.7f) else Color.White.copy(alpha = 0.72f)
        Row(
            modifier = Modifier.fillMaxHeight().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvImage(
                model = coverUri,
                size = 40.dp,
                shape = RoundedCornerShape(5.dp),
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        title == "Playing from" -> title
                        status.isBlank() -> Lang.name(title)
                        else -> Lang.name("$title · $subtitle")
                    },
                    color = primary,
                    fontFamily = AppSans,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = status.ifBlank { Lang.name(subtitle) },
                    color = if (status.isNotBlank() && !focused) TvColors.accent() else secondary,
                    fontFamily = AppSans,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (status.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                TvAnimatedEqualizer(
                    playing = isPlaying,
                    color = if (focused) Color(0xFF0E1114) else TvColors.accent(),
                    modifier = Modifier.size(width = 18.dp, height = 16.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
        }
    }
}

/**
 * One top navigation tab: an outline icon while idle, the filled icon and bold label while it is
 * the current tab, and a white pill with dark content while focused.
 */
@Composable
private fun TvTopNavTab(
    idleIcon: ImageVector,
    activeIcon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val scale = if (TvPerf.animateFocus) {
        animateFloatAsState(if (focused) 1.06f else 1f, tween(140), label = "tv-tab-scale")
    } else {
        remember(focused) { androidx.compose.runtime.mutableFloatStateOf(if (focused) 1.06f else 1f) }
    }
    val content = when {
        focused -> Color(0xFF0E1114)
        active -> Color.White
        else -> Color.White.copy(alpha = 0.66f)
    }
    Row(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .clip(CircleShape)
            .background(if (focused) Color.White else Color.Transparent, CircleShape)
            .then(rememberFocusReturn())
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (active || focused) activeIcon else idleIcon,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            color = content,
            fontFamily = AppSans,
            fontSize = 15.sp,
            fontWeight = if (active || focused) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun TvProfileAvatarButton(
    account: AccountModel,
    phoneUnreachable: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .border(
                width = when {
                    focused -> 3.dp
                    phoneUnreachable -> 2.dp
                    else -> 0.dp
                },
                color = when {
                    focused -> Color.White
                    phoneUnreachable -> TvColors.phoneOffline
                    else -> Color.Transparent
                },
                shape = CircleShape,
            )
            .semantics { if (phoneUnreachable) contentDescription = "Settings and account. Your phone is not connected." }
            .then(rememberFocusReturn())
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(if (focused) 5.dp else 3.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (account.imageUrl.isNotBlank()) {
            TvImage(
                model = account.imageUrl,
                size = 42.dp,
                shape = CircleShape,
                contentDescription = "Settings and account",
                modifier = Modifier.size(42.dp),
            )
        } else {
            Box(
                modifier = Modifier.size(42.dp).clip(CircleShape).background(TvColors.surfaceRaised()),
                contentAlignment = Alignment.Center,
            ) {
                val initial = account.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "S"
                Text(initial, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
