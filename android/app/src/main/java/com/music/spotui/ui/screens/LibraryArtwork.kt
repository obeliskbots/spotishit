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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.api.HomeCache
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.FolderMarkColor
import com.music.spotui.ui.components.LikedSongsCover
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.drive.DriveCollectionArtwork
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.vibes.CoverShape
import com.music.spotui.vibes.outline

internal val LibraryListArtworkSize = 56.dp

private val MissingCoverEdge = Color(0xFF111618)

/**
 * Address of the cover image that [LibraryArtwork] shows for this item, or null when it draws a
 * built-in picture instead (the shortcuts, such as Liked Songs) or the item has no cover.
 */
internal fun LibraryUiItem.libraryCover(): String? {
    if (canTogglePin(this)) return null
    val cover = when (this) {
        is LibraryUiItem.Entry -> value.coverUri
        is LibraryUiItem.Artist -> value.coverUri
        is LibraryUiItem.Folder, is LibraryUiItem.Missing -> ""
    }
    return cover.takeIf { it.isNotBlank() }
}

@Composable
internal fun LibraryArtwork(
    item: LibraryUiItem,
    modifier: Modifier,
    radius: Dp,
    glyphSize: Dp = 34.dp,
    /** The shape covers are cut to. Artists stay round in every shape. */
    covers: CoverShape = CoverShape.SOFT,
) {
    when ((item as? LibraryUiItem.Entry)?.value?.spotifyId) {
        HomeCache.DOWNLOADS_ID -> return DownloadCollectionArtwork(modifier, radius, glyphSize, covers)
        HomeCache.CACHED_ID -> return CachedCollectionArtwork(modifier, radius, glyphSize, covers)
        HomeCache.DRIVE_ID -> return DriveCollectionArtwork(modifier, radius, glyphSize, covers)
    }
    if (item is LibraryUiItem.Folder || item is LibraryUiItem.Missing) {
        Box(
            modifier.clip(covers.outline(radius.value)).background(ZiroSurfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            if (item is LibraryUiItem.Folder) {
                Icon(
                    MenuGlyphs.Folder,
                    contentDescription = null,
                    modifier = Modifier.size(glyphSize),
                    tint = FolderMarkColor,
                )
            } else {
                Icon(
                    painterResource(R.drawable.ic_library_big),
                    contentDescription = null,
                    modifier = Modifier.size(glyphSize),
                    tint = FolderMarkColor.copy(alpha = 0.5f),
                )
            }
        }
        return
    }
    val artist = item is LibraryUiItem.Artist
    val shape: Shape = if (artist) CircleShape else covers.outline(radius.value)
    val coverUri = when (item) {
        is LibraryUiItem.Entry -> item.value.coverUri
        is LibraryUiItem.Artist -> item.value.coverUri
        is LibraryUiItem.Folder, is LibraryUiItem.Missing -> ""
    }
    Box(
        modifier.clip(shape).themedBackground(ZiroSurfaceRaised, shape)
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            item is LibraryUiItem.Entry && item.value.spotifyId == HomeCache.LIKED_SONGS_ID ->
                LikedSongsCover(Modifier.fillMaxSize(), glyphSize)

            coverUri.isNotBlank() -> {
                // The shared cover image draws no loading picture for a cover shown before, so
                // covers read back from disk while the list scrolls do not flash a placeholder.
                ResilientArtworkImage(
                    url = coverUri,
                    modifier = Modifier.fillMaxSize(),
                    compact = true,
                    contentDescription = Lang.format("{} artwork", item.title),
                )
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.055f),
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.1f),
                            ),
                        ),
                    ),
                )
            }

            else -> {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.linearGradient(
                            listOf(ZiroSurfaceSoft, ZiroSurface, MissingCoverEdge.copy(alpha = 0.72f)),
                        ),
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (artist) {
                        Icon(
                            Icons.Default.Person,
                            contentDescription = null,
                            modifier = Modifier.size(glyphSize),
                            tint = ZiroTextSecondary,
                        )
                    } else {
                        Icon(
                            painterResource(R.drawable.ic_library_big),
                            contentDescription = null,
                            modifier = Modifier.size(glyphSize),
                            tint = ZiroTextSecondary,
                        )
                    }
                }
            }
        }
    }
}

/** The square behind the drawn picture of a Library shortcut. */
@Composable
internal fun CollectionArtwork(modifier: Modifier, radius: Dp, covers: CoverShape, picture: @Composable () -> Unit) {
    val shape = covers.outline(radius.value)
    Box(
        modifier
            .clip(shape)
            .background(Brush.linearGradient(listOf(ZiroSurfaceSoft, ZiroSurface, ZiroSurfaceRaised)))
            .border(1.dp, ZiroOutline.copy(alpha = 0.55f), shape),
        contentAlignment = Alignment.Center,
    ) { picture() }
}

/** The shared cover for the Downloads Library shortcut and playlist header. */
@Composable
internal fun DownloadCollectionArtwork(modifier: Modifier, radius: Dp, glyphSize: Dp, covers: CoverShape = CoverShape.SOFT) {
    CollectionArtwork(modifier, radius, covers) {
        Icon(
            painterResource(R.drawable.ic_download),
            contentDescription = null,
            modifier = Modifier.size(glyphSize),
            tint = AppPalette,
        )
    }
}

/** The Cached shortcut's picture: a lightning bolt, since cached songs start at once. */
@Composable
internal fun CachedCollectionArtwork(modifier: Modifier, radius: Dp, glyphSize: Dp, covers: CoverShape = CoverShape.SOFT) {
    CollectionArtwork(modifier, radius, covers) {
        Canvas(Modifier.size(glyphSize)) {
            val s = size.minDimension / 24f
            val bolt = Path().apply {
                moveTo(13.5f * s, 2f * s)
                lineTo(4.5f * s, 13.5f * s)
                lineTo(11f * s, 13.5f * s)
                lineTo(10f * s, 22f * s)
                lineTo(19.5f * s, 10f * s)
                lineTo(13f * s, 10f * s)
                close()
            }
            drawPath(
                bolt, AppPalette,
                style = Stroke(
                    width = 1.9f * s,
                    join = StrokeJoin.Round,
                    cap = StrokeCap.Round,
                ),
            )
        }
    }
}
