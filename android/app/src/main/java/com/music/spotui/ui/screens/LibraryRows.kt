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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.api.HomeCache
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.vibes.LibraryRows
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.Part
import com.music.spotui.vibes.customizePart

/** One list-style row of the Library, with its artwork, title, and pin indicator. */
@Composable
fun LibraryListRow(
    item: LibraryUiItem,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    editing: Boolean = false,
    /** True for the first entry, whose cover the Customize editor offers for a tap. */
    first: Boolean = false,
) {
    val pinned = isPinnedItem(item)
    val style = PageStyles.current
    val sizes = rowSizes(style.rows)
    AnimatedPressable(
        onClick = onClick,
        onLongClick = onLongClick,
        label = Lang.format("Open {}", item.title),
        shape = LookUi.round(16f),
        enabled = !editing,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .libraryRowCard(style.rows, item)
                .padding(start = sizes.inside, end = if (editing) 48.dp else sizes.inside, top = sizes.above, bottom = sizes.above),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LibraryArtwork(
                item,
                Modifier.size(sizes.art).then(if (first) Modifier.customizePart(Part.LIBRARY_COVERS) else Modifier),
                8.dp,
                glyphSize = sizes.art * 0.43f,
                covers = style.libraryCovers,
            )
            Column(
                Modifier.weight(1f).padding(start = 11.dp, end = 6.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (pinned && !style.details) {
                        PinGlyph(Modifier.size(12.dp), AppPalette)
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(
                        Lang.name(item.title),
                        color = when {
                            pinned && style.rows != LibraryRows.COLOUR -> AppPalette
                            item is LibraryUiItem.Missing -> ZiroTextSecondary
                            else -> ZiroTextPrimary
                        },
                        fontSize = sizes.title,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = sizes.title * 1.25f,
                        maxLines = if (style.rows == LibraryRows.LARGE) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!style.details) return@Column
                Spacer(Modifier.height(if (style.rows == LibraryRows.COMPACT) 0.dp else 2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (pinned) {
                        PinGlyph(Modifier.size(12.dp), AppPalette)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        librarySubtitle(item),
                        // On a coloured card the small text takes the card's own contrast.
                        color = if (style.rows == LibraryRows.COLOUR) ZiroTextPrimary.copy(alpha = 0.72f) else ZiroTextSecondary,
                        fontSize = sizes.details,
                        fontWeight = FontWeight.Medium,
                        lineHeight = sizes.details * 1.25f,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** One grid tile of the library: square artwork above the title and subtitle. */
@Composable
fun LibraryGridCard(
    item: LibraryUiItem,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    editing: Boolean = false,
    /** True for the first entry, whose cover the Customize editor offers for a tap. */
    first: Boolean = false,
) {
    val pinned = isPinnedItem(item)
    AnimatedPressable(
        onClick = onClick,
        onLongClick = onLongClick,
        label = Lang.format("Open {}", item.title),
        shape = RectangleShape,
        enabled = !editing,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            val style = PageStyles.current
            val columns = style.columns
            LibraryArtwork(
                item,
                Modifier.fillMaxWidth().aspectRatio(1f).then(if (first) Modifier.customizePart(Part.LIBRARY_COVERS) else Modifier),
                if (columns >= 4) 6.dp else 8.dp,
                glyphSize = when (columns) { 2 -> 44.dp; 3 -> 30.dp; 4 -> 24.dp; else -> 20.dp },
                covers = style.libraryCovers,
            )
            if (!style.names) return@Column
            Spacer(Modifier.height(if (columns >= 4) 5.dp else 8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (pinned && !style.details) {
                    PinGlyph(Modifier.size(11.dp), AppPalette)
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    Lang.name(item.title),
                    color = when {
                        pinned -> AppPalette
                        item is LibraryUiItem.Missing -> ZiroTextSecondary
                        else -> ZiroTextPrimary
                    },
                    fontSize = when (columns) { 2 -> 15.sp; 3 -> 14.sp; 4 -> 12.sp; else -> 11.sp },
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = when (columns) { 2 -> 19.sp; 3 -> 18.sp; 4 -> 15.sp; else -> 14.sp },
                    maxLines = if (columns >= 4) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (!style.details) return@Column
            Spacer(Modifier.height(if (columns >= 4) 1.dp else 3.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (pinned) {
                    PinGlyph(Modifier.size(if (columns >= 4) 10.dp else 12.dp), AppPalette)
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    librarySubtitle(item),
                    modifier = Modifier.weight(1f),
                    color = ZiroTextSecondary,
                    fontSize = if (columns >= 4) 10.5.sp else 12.sp,
                    lineHeight = if (columns >= 4) 13.sp else 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private fun librarySubtitle(item: LibraryUiItem): String = when (item) {
    is LibraryUiItem.Artist -> Lang.t("Artist")
    is LibraryUiItem.Folder, is LibraryUiItem.Missing -> item.subtitle
    is LibraryUiItem.Entry -> when (item.value.spotifyId) {
        HomeCache.LIKED_SONGS_ID -> Lang.t("Playlist")
        HomeCache.DOWNLOADS_ID -> Lang.t("Available offline")
        HomeCache.CACHED_ID -> Lang.t("Plays offline")
        else -> item.value.subtitle.removePrefix("Pinned • ")
    }
}
