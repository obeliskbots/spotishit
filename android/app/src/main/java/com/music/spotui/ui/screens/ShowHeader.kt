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

package com.music.spotui.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.di.SongPlayer
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.SettingsHome
import com.music.spotui.ui.components.ArtworkSkeleton
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.components.artworkSkeleton
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.components.horizontalFadingEdges
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.update.AppNotice
import java.util.Locale

/** The controls over the show page: back, and the podcast settings. */
@Composable
internal fun ShowTopRow(onBack: () -> Unit) {
    Row(
        Modifier
            .acrossPage()
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 6.dp, end = 6.dp, top = 4.dp),
    ) {
        Box(
            Modifier
                .size(46.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = Lang.t("Back")) { onBack() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = Lang.t("Back"), tint = Color.White)
        }
        Spacer(Modifier.weight(1f))
        // Podcast settings (speed, headset buttons, episode order, ads and sponsor segments) open
        // from the show page, where they apply, instead of from Settings > Playback.
        Box(
            Modifier
                .size(46.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = Lang.t("Podcast settings")) {
                    if (!SettingsHome.openPodcastSettings()) {
                        AppNotice.error(Lang.t("Couldn't open podcast settings"))
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Settings, contentDescription = Lang.t("Podcast settings"), tint = Color.White)
        }
    }
}

/** The cover of a podcast, its name and who publishes it, its rating and topics. [name] stands in for a show not read yet. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun ShowTitle(show: ShowInfo?, name: String, cover: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        GlideImage(
            model = cover,
            contentScale = ContentScale.Crop,
            requestBuilderTransform = remember(cover) { LeanArtwork.forPage(cover) },
            failure = placeholder(ArtworkSkeleton.failed),
            loading = placeholder(artworkSkeleton()),
            modifier = Modifier
                .size(196.dp)
                .shadow(24.dp, RoundedCornerShape(10.dp))
                .clip(LookUi.round(10f)),
            contentDescription = null,
        )
    }
    Spacer(Modifier.height(20.dp))
    Text(
        text = Lang.name(show?.name ?: name),
        color = ZiroTextPrimary,
        fontSize = 26.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Black,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
    show?.publisher?.takeIf { it.isNotBlank() }?.let {
        Spacer(Modifier.height(4.dp))
        Text(it, color = ZiroTextSecondary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
    val tags = buildList {
        show?.rating?.let { add("★ " + String.format(Locale.US, "%.1f", it)) }
        addAll(show?.topics.orEmpty().take(3))
    }
    if (tags.isNotEmpty()) {
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            tags.forEach { TagChip(it) }
        }
    }
}

/** The play button of a show, which continues the episode in progress. [playing] says that one of its episodes plays. */
@Composable
internal fun ShowPlayButton(playing: State<Boolean>, onPlay: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(ZiroRed)
                .clickable(role = Role.Button, onClickLabel = Lang.t("Play")) {
                    if (playing.value) SongPlayer.togglePlayback() else onPlay()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(if (playing.value) R.drawable.ic_playing else R.drawable.play_svgrepo_com),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

/** The description of a podcast, three lines of it until it is tapped. */
@Composable
internal fun AboutPodcast(about: String, open: MutableState<Boolean>) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .clickable(role = Role.Button) { open.value = !open.value }
            .padding(14.dp)
            .animateContentSize(),
    ) {
        Text(Lang.t("About the podcast"), color = ZiroTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(
            about,
            color = ZiroTextSecondary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            maxLines = if (open.value) Int.MAX_VALUE else 3,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            if (open.value) Lang.t("Show less") else Lang.t("Show more"),
            color = ZiroTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** The line over the episodes, which counts the new ones, and what the list shows of them. */
@Composable
internal fun EpisodesHead(newCount: Int, order: EpisodeOrder) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(Lang.t("All episodes"), color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        if (newCount > 0) {
            Spacer(Modifier.width(10.dp))
            NewBadge(if (newCount == 1) Lang.t("1 new") else Lang.format("{} new", newCount))
        }
    }
    Spacer(Modifier.height(10.dp))
    val filterScroll = rememberScrollState()
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.horizontalFadingEdges(filterScroll).horizontalScroll(filterScroll),
    ) {
        FilterChip(Lang.t("All"), order.filter == EpisodeFilter.ALL) { order.filter = EpisodeFilter.ALL }
        FilterChip(Lang.t("Unplayed"), order.filter == EpisodeFilter.UNPLAYED) { order.filter = EpisodeFilter.UNPLAYED }
        FilterChip(Lang.t("In progress"), order.filter == EpisodeFilter.STARTED) { order.filter = EpisodeFilter.STARTED }
        Box(Modifier.width(1.dp).height(22.dp).background(Color.White.copy(alpha = 0.18f)))
        // A sort switch, remembered for every show.
        FilterChip(Lang.t("Unplayed first"), order.unplayedFirst) {
            order.switchUnplayedFirst()
        }
    }
}

@Composable
internal fun FollowButton(following: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .heightIn(min = 34.dp)
            .clip(RoundedCornerShape(50))
            .border(1.dp, if (following) ZiroTextPrimary else ZiroTextSecondary, RoundedCornerShape(50))
            .clickable(enabled = enabled, role = Role.Button) { onClick() }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (following) Lang.t("Following") else Lang.t("Follow"),
            color = ZiroTextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun TagChip(label: String) {
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.1f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (label.startsWith("★ ")) {
            Icon(Icons.Default.Star, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(3.dp))
            Text(label.removePrefix("★ "), color = ZiroTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        } else {
            Text(label, color = ZiroTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/** A small red label for episodes released since the last visit. */
@Composable
internal fun NewBadge(label: String) {
    Text(
        label,
        color = Color.White,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(ZiroRed)
            .padding(horizontal = 7.dp, vertical = 1.dp),
    )
}

@Composable
internal fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) Color.Black else ZiroTextPrimary,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.1f))
            .choice(selected)
            .clickable(role = Role.Button) { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}
