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

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.R
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.components.horizontalFadingEdges
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.vibes.PageStyles

private val OwnerChipFill = Color(0xFF20262B)

@Composable
internal fun LibraryFilterRow(
    filter: LibraryFilter,
    ownerFilter: PlaylistOwnerFilter,
    showFolderChip: Boolean,
    showLocalChip: Boolean,
    showPodcastChip: Boolean,
    onFilterSelected: (LibraryFilter) -> Unit,
    onOwnerSelected: (PlaylistOwnerFilter) -> Unit,
    onClearFilter: () -> Unit,
    onServers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            // The row fades out at the end where more filters wait, as the Home filter bar does.
            .horizontalFadingEdges(scrollState)
            .horizontalScroll(scrollState)
            .padding(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterClearButton(
            visible = filter != LibraryFilter.ALL,
            label = Lang.t("Clear library filter"),
            buttonSize = 38.dp,
            iconSize = 19.dp,
            onClick = onClearFilter,
        )
        LibraryFilter.entries
            .filter {
                it != LibraryFilter.ALL &&
                    (showLocalChip || it != LibraryFilter.ON_THIS_PHONE) &&
                    (showPodcastChip || it != LibraryFilter.PODCASTS)
            }
            .forEach { entry ->
            LibraryPillChip(
                text = Lang.t(entry.label),
                label = Lang.format("Filter by {}", Lang.t(entry.label)),
                selected = entry == filter,
                onClick = { onFilterSelected(entry) },
            )
            if (entry == LibraryFilter.PLAYLISTS && filter == LibraryFilter.PLAYLISTS) {
                PlaylistOwnerFilter.entries.filter {
                    it != PlaylistOwnerFilter.ALL &&
                        (it != PlaylistOwnerFilter.FOLDERS || showFolderChip || it == ownerFilter)
                }.forEach { owner ->
                    LibraryPillChip(
                        text = Lang.t(owner.label),
                        label = Lang.format("Show playlists {}", Lang.t(owner.label)),
                        selected = owner == ownerFilter,
                        selectedBg = OwnerChipFill,
                        selectedBorder = ZiroRed.copy(alpha = 0.78f),
                        horizontalPadding = 13.dp,
                        onClick = { onOwnerSelected(owner) },
                    )
                }
            }
        }
        if (filter == LibraryFilter.ALL) ServersChip(onClick = onServers)
    }
}

@Composable
internal fun LocalFilterRow(
    activeTab: LocalLibraryTab,
    onSelectTab: (LocalLibraryTab) -> Unit,
    modifier: Modifier = Modifier,
    /** Opens Your servers; null where the row above has a chip for it already. */
    onServers: (() -> Unit)? = null,
) {
    val scrollState = rememberScrollState()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalFadingEdges(scrollState)
            .horizontalScroll(scrollState)
            .padding(horizontal = 16.dp, vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterClearButton(
            visible = activeTab != LocalLibraryTab.ALL,
            label = Lang.t("Clear filters"),
            buttonSize = 46.dp,
            iconSize = 25.dp,
            onClick = { onSelectTab(LocalLibraryTab.ALL) },
        )
        LocalLibraryTab.entries.filter { it != LocalLibraryTab.ALL }.forEach { tab ->
            val selected = tab == activeTab
            val title = Lang.t(tab.label)
            LibraryPillChip(
                text = title,
                label = title,
                selected = selected,
                fixedHeight = LOCAL_CHIP_HEIGHT,
                horizontalPadding = LOCAL_CHIP_PADDING,
                fontSize = LOCAL_CHIP_TEXT,
                onClick = { onSelectTab(if (selected) LocalLibraryTab.ALL else tab) },
            )
        }
        if (onServers != null && activeTab == LocalLibraryTab.ALL) ServersChip(large = true, onClick = onServers)
    }
}

@Composable
private fun FilterClearButton(
    visible: Boolean,
    label: String,
    buttonSize: Dp,
    iconSize: Dp,
    onClick: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.7f),
        exit = fadeOut(tween(120)) + scaleOut(tween(160), targetScale = 0.7f),
    ) {
        AnimatedPressable(onClick = onClick, label = label, shape = CircleShape, modifier = Modifier.size(buttonSize)) {
            Box(
                Modifier.fillMaxSize().themedBackground(ZiroSurfaceRaised.copy(alpha = 0.96f), CircleShape)
                    .border(1.dp, ZiroOutline.copy(alpha = 0.65f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(iconSize), tint = ZiroTextPrimary)
            }
        }
    }
}

@Composable
private fun LibraryPillChip(
    text: String,
    label: String,
    selected: Boolean,
    selectedBg: Color = ZiroRed,
    selectedBorder: Color = Color.White.copy(alpha = 0.16f),
    fixedHeight: Dp? = null,
    horizontalPadding: Dp = 14.dp,
    fontSize: TextUnit = 14.sp,
    onClick: () -> Unit,
) {
    AnimatedPressable(onClick = onClick, label = label, shape = LookUi.round(24f), modifier = Modifier.choice(selected)) {
        LibraryChipFace(
            text = text,
            selected = selected,
            style = PageStyles.current.libraryChips,
            fill = selectedBg,
            edge = selectedBorder,
            height = fixedHeight,
            sidePadding = horizontalPadding,
            fontSize = fontSize,
        )
    }
}

/** The larger chips of the library on this phone. */
private val LOCAL_CHIP_HEIGHT = 46.dp
private val LOCAL_CHIP_PADDING = 19.dp
private val LOCAL_CHIP_TEXT = 16.sp

/** Opens Your servers, the music on the listener's own servers. It is a link, not a filter. */
@Composable
private fun ServersChip(large: Boolean = false, onClick: () -> Unit) {
    AnimatedPressable(
        onClick = onClick,
        label = Lang.t("Open your servers"),
        shape = LookUi.round(24f),
    ) {
        LibraryChipFace(
            Lang.t("Servers"),
            selected = false,
            style = PageStyles.current.libraryChips,
            height = if (large) LOCAL_CHIP_HEIGHT else null,
            sidePadding = if (large) LOCAL_CHIP_PADDING else 14.dp,
            fontSize = if (large) LOCAL_CHIP_TEXT else 14.sp,
        ) { tint ->
            Icon(
                painterResource(R.drawable.ic_server),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(17.dp),
            )
        }
    }
}
