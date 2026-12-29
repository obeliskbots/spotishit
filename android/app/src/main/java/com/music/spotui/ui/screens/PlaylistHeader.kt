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

import android.text.style.URLSpan
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.HtmlCompat
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.di.CoverPaletteColors
import com.music.spotui.di.SpotifyShuffleMode
import com.music.spotui.di.SpotifyWebPlayer
import com.music.spotui.playlistedit.PlaylistVisibility
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.PlaybackPlaylistUi
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pictureAcross

/** Draws the playlist tint and fades every layer into the same background as its rows. */
internal fun Modifier.playlistAmbience(palette: CoverPaletteColors): Modifier = drawWithCache {
    val layers = AmbienceLayers(palette, size, pageBackground())
    onDrawBehind { layers.draw(this) }
}

@Composable
internal fun BoxScope.PlaylistAmbience(palette: CoverPaletteColors, alpha: Float = 1f) {
    Box(Modifier.matchParentSize().graphicsLayer(alpha = alpha, clip = true).playlistAmbience(palette))
}

/**
 * Playlist header for both Discover Weekly (full-bleed picture with the title over it) and other
 * playlists, laid out after the official app's own-playlist page: the cover 23 dp under the status
 * bar, the title, the owner line right under it, the visibility and length line, the control row
 * and the tool chips. The cover's colours run down behind everything above the chips. [others] counts
 * the people beside the owner who added songs, and [ordered] says that the list has the playlist's own order.
 */
@Composable
internal fun PlaylistHeroHeader(
    playlist: ShownPlaylist,
    rights: PlaylistRights,
    actions: PlaylistActions,
    palette: CoverPaletteColors,
    others: Int,
    downloaded: Boolean,
    playing: State<Boolean>,
    shuffleMode: MutableState<SpotifyShuffleMode>,
    ordered: Boolean,
    tools: List<PlaylistTool>,
    toolScroll: ScrollState,
    collapse: PlaylistCollapse,
    onPeople: () -> Unit,
) {
    val preview = rememberPreviewLook(playlist.songs, palette.primary)
    val controls: @Composable () -> Unit = {
        PlaylistControlRow(
            songs = playlist.songs,
            downloaded = downloaded,
            playing = playing.value,
            shuffleMode = shuffleMode.value,
            onShuffleModeChange = {
                SpotifyWebPlayer.setSpotifyShuffleMode(it)
                shuffleMode.value = it
            },
            onDownload = actions::download,
            onShare = actions::share,
            onPlay = actions::play,
            collapse = collapse,
            preview = preview,
            onPreview = { actions.preview(ordered) },
        )
    }

    Column(
        modifier = PlaybackPlaylistUi.hero(Modifier.acrossPage().fillMaxWidth().themedBackground(AppBackground), palette)
            .collapseHeader(collapse),
    ) {
        if (playlist.weekly) {
            WeeklyHead(playlist, palette, collapse, onPeople, controls)
        } else {
            PlaylistHead(playlist, rights, actions, palette, others, collapse, onPeople, controls)
        }
        PlaylistToolChips(
            tools,
            Modifier.insidePage().padding(top = 14.dp, bottom = 10.dp).collapseTools(collapse),
            scroll = toolScroll,
        )
    }
}

/** The head of Discover Weekly: its picture across the page with the title over it. */
@Composable
private fun WeeklyHead(
    playlist: ShownPlaylist,
    palette: CoverPaletteColors,
    collapse: PlaylistCollapse,
    onPeople: () -> Unit,
    controls: @Composable () -> Unit,
) {
    Box(
        // The picture is the header's first element: it fades out as a whole, title included.
        modifier = Modifier.pictureAcross(1.22f).collapsingCover(collapse)
            .themedBackground(Color(0xFF171717)).clipToBounds(),
        contentAlignment = Alignment.TopStart,
    ) {
        // The picture moves up more slowly than the page, so it seems to lie behind it.
        PlaylistHeroCover(
            playlist.details.coverUri,
            Modifier.fillMaxSize().graphicsLayer {
                val top = collapse.headerTop()
                translationY = if (top < 0f && top.isFinite()) -top * 0.4f else 0f
            },
        )
        PlaylistAmbience(palette = palette, alpha = 0.22f)
        Box(
            modifier = Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    colors = listOf(Color.Black.copy(alpha = 0.05f), Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                    startY = 0f,
                ),
            ),
        )
        Text(
            text = Lang.name(playlist.title),
            modifier = Modifier.align(Alignment.BottomStart).insidePage().padding(horizontal = 16.dp, vertical = 20.dp)
                .collapseAnchor(collapse) { titleCenter = it.center.y },
            color = Color.White,
            fontSize = 40.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-0.9).sp,
            lineHeight = 42.sp,
        )
    }
    Column(Modifier.insidePage()) {
        Text(
            text = discoverWeeklyCopy(playlist.details.artists),
            modifier = Modifier.padding(start = 16.dp, top = 14.dp, end = 16.dp),
            color = ZiroTextSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        PlaylistOwnerLine(
            ownerName = playlist.details.artists,
            ownerImage = "",
            madeForYou = true,
            canInvite = false,
            others = 0,
            modifier = Modifier.padding(start = 16.dp, top = 10.dp, end = 16.dp),
            onClick = onPeople,
        )
        val facts = listOfNotNull(playlist.length(), if (playlist.trackCount > 0) songCount(playlist.trackCount) else "", Lang.t("Updated Monday"))
            .filter { it.isNotBlank() }
            .joinToString(" • ")
        PlaylistMetaLine(PlaylistReach.NONE, facts, Modifier.padding(start = 16.dp, top = 9.dp, end = 16.dp))
        Spacer(Modifier.height(12.dp))
        controls()
    }
}

/** The head of every other playlist: the cover, the title, the description and whose it is. */
@Composable
private fun PlaylistHead(
    playlist: ShownPlaylist,
    rights: PlaylistRights,
    actions: PlaylistActions,
    palette: CoverPaletteColors,
    others: Int,
    collapse: PlaylistCollapse,
    onPeople: () -> Unit,
    controls: @Composable () -> Unit,
) {
    val details = playlist.details
    val byService = isServicePlaylist(details.artists)
    var descriptionExpanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth()) {
        PlaylistAmbience(palette = palette)
        Column(modifier = Modifier.fillMaxWidth().insidePage().statusBarsPadding()) {
            Spacer(Modifier.height(23.dp))
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                PlaylistHeroCover(
                    details.coverUri,
                    Modifier.size(PLAYLIST_COVER).collapsingCover(collapse).clip(LookUi.round(4f)),
                )
            }
            Text(
                text = Lang.name(playlist.title),
                modifier = Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp)
                    .collapsingTitle(collapse),
                color = ZiroTextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                lineHeight = 28.sp,
            )
            if (details.time.isNotBlank()) {
                LinkedPlaylistDescription(
                    description = details.descriptionHtml,
                    fallback = details.time,
                    expanded = descriptionExpanded,
                    onExpandedChange = { descriptionExpanded = it },
                    onLink = actions::openLink,
                    modifier = Modifier.padding(start = 16.dp, top = 6.dp, end = 16.dp),
                )
            }
            PlaylistOwnerLine(
                ownerName = if (playlist.ownerKnown) details.artists else null,
                ownerImage = ownerImage(details, rights),
                madeForYou = byService && isPersonalPlaylist(playlist.id),
                canInvite = rights.canEdit,
                others = others,
                modifier = Modifier.padding(start = 16.dp, top = 9.dp, end = 16.dp),
                onClick = onPeople,
            )
            PlaylistMetaLine(reachOf(details, rights, byService), playlist.length(), Modifier.padding(start = 16.dp, top = 9.dp, end = 16.dp))
            Spacer(Modifier.height(12.dp))
            controls()
        }
    }
}

/** The length of the playlist, once every song of it is there. */
private fun ShownPlaylist.length(): String? = if (rows.everyRow) spotifyDurationText(songs) else null

/** Who sees the playlist, as the line under its owner says it. */
private fun reachOf(details: AlbumsModel, rights: PlaylistRights, byService: Boolean): PlaylistReach = when {
    byService -> PlaylistReach.NONE
    details.collaborative -> PlaylistReach.SHARED
    rights.visibility == PlaylistVisibility.PRIVATE -> PlaylistReach.PRIVATE
    rights.visibility == PlaylistVisibility.PUBLIC -> PlaylistReach.PUBLIC
    else -> PlaylistReach.NONE
}

/** Size of a playlist's cover in its header, as in the official app. */
internal val PLAYLIST_COVER = 256.dp

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun PlaylistHeroCover(coverUri: String, modifier: Modifier) {
    GlideImage(
        model = coverUri,
        contentDescription = null,
        modifier = modifier,
        contentScale = ContentScale.Crop,
        loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
        failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
        requestBuilderTransform = remember(coverUri) { com.music.spotui.ui.components.LeanArtwork.forPage(coverUri) },
    )
}

/**
 * Playlist description as clickable text. Links inside the provider HTML become red,
 * underlined spans; tapping one opens the playlist it points at, or the link itself.
 * The text is limited to three lines until it is expanded.
 */
@Composable
private fun LinkedPlaylistDescription(
    description: String,
    fallback: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onLink: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val annotated = remember(description, fallback) {
        annotatedPlaylistDescription(description, fallback)
    }
    ClickableText(
        text = annotated,
        modifier = modifier,
        style = TextStyle(
            color = ZiroTextSecondary,
            fontFamily = AppSans,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        ),
        overflow = TextOverflow.Ellipsis,
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        onClick = { offset ->
            val range = annotated.getStringAnnotations(PLAYLIST_LINK_TAG, offset, offset)
                .firstOrNull()
            if (range == null) {
                onExpandedChange(!expanded)
            } else {
                onLink(range.item, annotated.text.substring(range.start, range.end))
            }
        },
    )
}

/**
 * Builds the description text. Blank HTML falls back to the playlist time line. URL
 * spans from the HTML are kept as tagged annotations so [LinkedPlaylistDescription] can
 * open them.
 */
private fun annotatedPlaylistDescription(description: String, fallback: String): AnnotatedString {
    if (description.isBlank()) {
        return AnnotatedString(Lang.t(fallback))
    }
    val html = HtmlCompat.fromHtml(description, HtmlCompat.FROM_HTML_MODE_COMPACT)
    val builder = AnnotatedString.Builder(html.toString())
    for (span in html.getSpans(0, html.length, URLSpan::class.java)) {
        val start = html.getSpanStart(span).coerceIn(0, builder.length)
        val end = html.getSpanEnd(span).coerceIn(start, builder.length)
        if (start < end && span.url.isNotBlank()) {
            builder.addStyle(
                SpanStyle(
                    color = ZiroRed,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = TextDecoration.Underline,
                ),
                start,
                end,
            )
            builder.addStringAnnotation(PLAYLIST_LINK_TAG, span.url, start, end)
        }
    }
    return builder.toAnnotatedString()
}

/** Picks one of four weekly descriptions from the playlist name. */
private fun discoverWeeklyCopy(name: String): String = Lang.t(listOf(
    "Your weekly mix of fresh finds, deep cuts, and future favorites. Updated every Monday.",
    "A new set of songs picked around what you love, ready for a fresh week of listening.",
    "Hidden gems and familiar sounds chosen for you, refreshed with a new mix every Monday.",
    "Your personal shortcut to new artists, unexpected favorites, and songs worth replaying.",
)[Math.floorMod(name.hashCode(), 4)])

/** Tag used for the playlist description's link annotations. */
private const val PLAYLIST_LINK_TAG = "playlist-description-link"
