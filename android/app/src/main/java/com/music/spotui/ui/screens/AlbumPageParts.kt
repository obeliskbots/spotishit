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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.entity.AlbumArtist
import com.music.spotui.data.entity.AlbumDetails
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.DateText
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.LeanArtwork
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.pagePadding
import java.time.LocalDate
import java.util.Locale

/*
 * The parts of an album page that a playlist page does not have, laid out after the official
 * app's album page: the artists with their pictures, the kind and date of the release, the
 * library control, and what follows the songs.
 */

/** Size of an artist's picture in the line under the title. */
private val ARTIST_PICTURE = 24.dp

/** How far an artist's picture covers the one before it. */
private val PICTURE_OVERLAP = 8.dp

/** How many pictures the line shows at most; every name is still listed. */
private const val MAX_PICTURES = 4

/**
 * The artists under an album's title: their round pictures, each partly over the one before, then
 * their names. A tap reports the line to [onClick].
 */
@Composable
internal fun AlbumArtistLine(artists: List<AlbumArtist>, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (artists.isEmpty()) return
    val source = remember { MutableInteractionSource() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .semantics { role = Role.Button }
            .clickable(interactionSource = source, indication = null, onClick = onClick),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(-PICTURE_OVERLAP)) {
            artists.take(MAX_PICTURES).forEach { artist ->
                OwnerPicture(artist.image, artist.name, ARTIST_PICTURE)
            }
        }
        Text(
            text = remember(artists) { Lang.name(artists.joinToString(" • ") { it.name }) },
            modifier = Modifier.padding(start = 8.dp),
            color = ZiroTextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The line under the artists: the kind of release and its date, as "EP • Nov 24, 2023". The year
 * is left out for a release of the current year, and the day when only the month is known.
 */
internal fun albumMetaText(
    type: String,
    date: String,
    precision: String,
    locale: Locale = Locale.getDefault(),
    today: LocalDate = LocalDate.now(),
): String {
    val year = AlbumDetails.yearOf(date)
    val day = runCatching { LocalDate.parse(date.trim().take(10)) }.getOrNull()
    val skeleton = when {
        day == null || precision == "year" -> null
        precision == "month" -> "yMMM"
        day.year == today.year -> "MMMd"
        else -> "yMMMd"
    }
    val written = skeleton?.let {
        runCatching { DateText.of(day!!, it, locale) }.getOrNull()
    } ?: year
    return listOf(Lang.t(AlbumDetails.kindLabel(type)), written).filter { it.isNotBlank() }.joinToString(" • ")
}

/** The library control of an album: an outlined plus, or the accent-coloured check once it is saved. */
@Composable
internal fun AlbumSaveControl(saved: Boolean, pending: Boolean, onClick: () -> Unit) {
    val description = Lang.t(if (saved) "Remove from Your Library" else "Add to Your Library")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .graphicsLayer { alpha = if (pending) 0.4f else 1f }
            .semantics {
                contentDescription = description
                role = Role.Button
            }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
    ) {
        if (saved) {
            Icon(painterResource(R.drawable.added), contentDescription = null, tint = AppPalette, modifier = Modifier.size(24.dp))
        } else {
            Icon(PlaylistGlyphs.PlusCircle, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(27.dp))
        }
    }
}

/**
 * What follows an album's songs: their number and length, the release date written out, and the
 * label and copyright lines. Lines the catalog does not state are left out.
 */
@Composable
internal fun AlbumFooter(details: AlbumDetails?, songs: List<SongsModel>) {
    val date = remember(details) { details?.dateText().orEmpty() }
    val length = remember(songs) {
        val count = if (songs.size == 1) Lang.t("1 song") else Lang.format("{} songs", songs.size)
        listOf(count, spotifyDurationText(songs)).filter { it.isNotBlank() }.joinToString(" • ")
    }
    val credits = remember(details) { details?.creditLines().orEmpty() }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp)) {
        if (date.isNotEmpty()) Text(date, color = ZiroTextPrimary, fontSize = 13.sp)
        Text(length, color = ZiroTextPrimary, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
        if (credits.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            credits.forEach { line ->
                Text(line, color = ZiroTextSecondary, fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.padding(bottom = 2.dp))
            }
        }
    }
}

/** Other releases of the album's artist in a row that scrolls sideways, under "More by" and the way to all of them. */
@Composable
internal fun MoreByArtist(artist: String, releases: List<AlbumsModel>, onShowAll: () -> Unit, onOpen: (AlbumsModel) -> Unit) {
    ReleaseRow(
        title = Lang.format("More by {}", artist),
        releases = releases,
        modifier = Modifier.padding(top = 30.dp),
        detail = { release ->
            listOf(AlbumDetails.yearOf(release.time), Lang.t(AlbumDetails.kindLabel(release.type)))
                .filter { it.isNotBlank() }.joinToString(" • ")
        },
        onShowAll = onShowAll,
        onOpen = onOpen,
    )
}

/**
 * Releases in a row that scrolls sideways under [title], each with its cover, its name and the line
 * [detail] gives for it. With [onShowAll] the title has the way to all of them beside it.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun ReleaseRow(
    title: String,
    releases: List<AlbumsModel>,
    modifier: Modifier = Modifier,
    detail: (AlbumsModel) -> String,
    onShowAll: (() -> Unit)? = null,
    onOpen: (AlbumsModel) -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp)) {
            Text(
                title,
                color = ZiroTextPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 12.dp),
            )
            if (onShowAll != null) Text(
                Lang.t("Show all"),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onShowAll)
                    .padding(vertical = 8.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        LazyRow(
            modifier = Modifier.acrossPage(),
            contentPadding = pagePadding(side = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(releases, key = { it.id }) { release ->
                Column(
                    Modifier
                        .width(150.dp)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onOpen(release) },
                ) {
                    GlideImage(
                        model = release.coverUri,
                        contentDescription = null,
                        modifier = Modifier.size(150.dp).clip(LookUi.round(4f)),
                        contentScale = ContentScale.Crop,
                        loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                        failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                        requestBuilderTransform = LeanArtwork.transform,
                    )
                    Text(
                        Lang.name(release.name),
                        color = ZiroTextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        lineHeight = 17.sp,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Text(
                        detail(release),
                        color = ZiroTextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

/** The artists of an album with several of them, each leading to the artist's page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlbumArtistsSheet(artists: List<AlbumArtist>, onDismiss: () -> Unit, onOpen: (AlbumArtist) -> Unit) {
    AppModalBottomSheet(onDismissRequest = onDismiss, containerColor = ZiroSurface) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 10.dp)) {
            artists.forEach { artist ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { onOpen(artist) }.padding(horizontal = 16.dp, vertical = 9.dp),
                ) {
                    OwnerPicture(artist.image, artist.name, 48.dp)
                    Text(
                        Lang.name(artist.name),
                        color = ZiroTextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                    )
                }
            }
        }
    }
}
