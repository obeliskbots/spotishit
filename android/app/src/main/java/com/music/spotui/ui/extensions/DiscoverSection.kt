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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionKind
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionPublisherKind
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/**
 * Store-style Discover area of the Extensions screen:
 * 1. Featured carousel (Official extensions first, then Community)
 * 2. "Top extensions" ranked list
 * 3. "Community" section (hidden when empty)
 *
 * Installed entries stay listed with an Open button, as in an app store.
 */
@Composable
internal fun DiscoverSection(
    listings: List<ExtensionListing>,
    developerMode: Boolean = false,
    onOpen: (ExtensionListing) -> Unit,
    onGet: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
) {
    if (listings.isEmpty()) return
    val visibleListings = listings.filter {
        it.publisherKind != ExtensionPublisherKind.Unverified || developerMode
    }
    if (visibleListings.isEmpty()) return

    val featured = visibleListings.sortedBy {
        when (it.publisherKind) {
            ExtensionPublisherKind.Official -> 0
            ExtensionPublisherKind.Community -> 1
            ExtensionPublisherKind.Unverified -> 2
        }
    }
    val topListings = visibleListings.filter { it.publisherKind == ExtensionPublisherKind.Official }
        .ifEmpty { visibleListings.filter { it.publisherKind != ExtensionPublisherKind.Community } }
    val communityListings = visibleListings.filter { it.publisherKind == ExtensionPublisherKind.Community }

    Column {
        DiscoverFeaturedPager(
            listings = featured,
            developerMode = developerMode,
            onOpen = onOpen,
            onGet = onGet,
            onUpdate = onUpdate,
        )

        if (topListings.isNotEmpty()) {
            Spacer(Modifier.height(28.dp))
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Text(
                    text = Lang.t("Top extensions"),
                    color = ZiroTextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = Lang.t("Sandboxed. One tap to add."),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(start = 16.dp, top = 2.dp, bottom = 6.dp),
            )
            topListings.forEachIndexed { index, listing ->
                DiscoverRankedRow(
                    rank = index + 1,
                    listing = listing,
                    developerMode = developerMode,
                    showDivider = index < topListings.lastIndex,
                    onOpen = { onOpen(listing) },
                    onGet = { onGet(listing) },
                    onUpdate = { onUpdate(listing) },
                )
            }
        }

        if (communityListings.isNotEmpty()) {
            Spacer(Modifier.height(28.dp))
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                Text(
                    text = Lang.t("Community"),
                    color = ZiroTextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = Lang.t("Reviewed by Obelisk Bots"),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(start = 16.dp, top = 2.dp, bottom = 6.dp),
            )
            communityListings.forEachIndexed { index, listing ->
                DiscoverRankedRow(
                    rank = index + 1,
                    listing = listing,
                    developerMode = developerMode,
                    showDivider = index < communityListings.lastIndex,
                    onOpen = { onOpen(listing) },
                    onGet = { onGet(listing) },
                    onUpdate = { onUpdate(listing) },
                )
            }
        }
    }
}

/** Short editorial copy for the featured cards, keyed by catalog id. */
private data class Editorial(val eyebrow: String, val headline: String, val body: String)

private fun editorialFor(listing: ExtensionListing): Editorial {
    val id = listing.id.lowercase()
    return when {
        "monochrome" in id -> Editorial(
            Lang.t("Lossless"),
            Lang.t("Hear every detail"),
            Lang.t("Lossless and hi-res FLAC, with synced lyrics."),
        )
        "youtube" in id -> Editorial(
            Lang.t("Fills the gaps"),
            Lang.t("Play songs from anywhere"),
            Lang.t("When a song isn't available elsewhere, this source plays it."),
        )
        "noteburner" in id -> Editorial(
            Lang.t("Offline"),
            Lang.t("Keep your music offline"),
            Lang.t("Save songs and play them without a connection."),
        )
        else -> Editorial(
            featureEyebrow(listing),
            listing.name,
            listing.tagline,
        )
    }
}

private fun featureEyebrow(listing: ExtensionListing): String = when {
    ExtensionFeature.Play in listing.features -> Lang.t("Playback")
    ExtensionFeature.Download in listing.features -> Lang.t("Downloads")
    ExtensionFeature.Lyrics in listing.features -> Lang.t("Lyrics")
    ExtensionFeature.Look in listing.features -> Lang.t("Look")
    ExtensionFeature.Blocks in listing.features -> Lang.t("Blocks")
    else -> Lang.t("Extension")
}

private fun brandOf(listing: ExtensionListing): Color =
    listing.brandColor?.let { Color(it.toInt()) } ?: AppPalette

@Composable
private fun DiscoverFeaturedPager(
    listings: List<ExtensionListing>,
    developerMode: Boolean,
    onOpen: (ExtensionListing) -> Unit,
    onGet: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
) {
    val pager = rememberPagerState(pageCount = { listings.size })
    HorizontalPager(
        state = pager,
        contentPadding = PaddingValues(horizontal = 16.dp),
        pageSpacing = 12.dp,
        modifier = Modifier.fillMaxWidth(),
    ) { page ->
        val listing = listings[page]
        FeaturedCard(
            listing = listing,
            developerMode = developerMode,
            onOpen = { onOpen(listing) },
            onGet = { onGet(listing) },
            onUpdate = { onUpdate(listing) },
        )
    }
    if (listings.size > 1) {
        Row(
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        ) {
            repeat(listings.size) { i ->
                val selected = pager.currentPage == i
                val width by animateDpAsState(if (selected) 18.dp else 6.dp, label = "discoverDot")
                val color by animateColorAsState(
                    if (selected) ZiroTextPrimary else ZiroOutline,
                    label = "discoverDotColor",
                )
                Box(
                    Modifier
                        .padding(horizontal = 3.dp)
                        .height(6.dp)
                        .width(width)
                        .clip(CircleShape)
                        .background(color),
                )
            }
        }
    }
}

/** Large editorial card: brand-colour artwork, headline, publisher badge, and app bar with Get. */
@Composable
private fun FeaturedCard(
    listing: ExtensionListing,
    developerMode: Boolean,
    onOpen: () -> Unit,
    onGet: () -> Unit,
    onUpdate: () -> Unit,
) {
    val brand = brandOf(listing)
    val editorial = editorialFor(listing)
    val shape = LookUi.round(24f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(390.dp)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        lerp(brand, Color.White, 0.12f),
                        brand,
                        lerp(brand, Color.Black, 0.55f),
                    ),
                    start = Offset(0f, 0f),
                    end = Offset(900f, 1300f),
                ),
            )
            .quietClick(onClick = onOpen),
    ) {
        // Illustration for the extension, between the headline and the app bar.
        FeaturedArtwork(
            id = listing.id,
            brand = brand,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 76.dp)
                .fillMaxWidth()
                .height(178.dp),
        )
        Column(modifier = Modifier.fillMaxSize().padding(20.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = editorial.eyebrow.uppercase(),
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                    modifier = Modifier.weight(1f),
                )
                PublisherBadge(
                    publisherName = listing.publisherName,
                    publisherKind = listing.publisherKind,
                    developerMode = developerMode,
                    onArtwork = true,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = editorial.headline,
                color = Color.White,
                fontSize = 28.sp,
                lineHeight = 32.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 280.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = editorial.body,
                color = Color.White.copy(alpha = 0.86f),
                fontSize = 14.sp,
                lineHeight = 19.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 280.dp),
            )
            Spacer(Modifier.weight(1f))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(LookUi.round(16f))
                    .background(Color.Black.copy(alpha = 0.24f))
                    .padding(10.dp),
            ) {
                ExtensionIcon(
                    id = listing.id,
                    name = listing.name,
                    iconUrl = listing.iconUrl,
                    brandColor = listing.brandColor,
                    size = 46.dp,
                    cornerRadius = 12f,
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = listing.name,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = listing.tagline,
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(10.dp))
                GetButton(
                    listing = listing,
                    onGet = onGet,
                    onOpen = onOpen,
                    onUpdate = onUpdate,
                    onArtwork = true,
                )
            }
        }
    }
}

/** Ranked list row: number, squircle icon, name, publisher badge, tagline, details and Get. */
@Composable
private fun DiscoverRankedRow(
    rank: Int,
    listing: ExtensionListing,
    developerMode: Boolean,
    showDivider: Boolean,
    onOpen: () -> Unit,
    onGet: () -> Unit,
    onUpdate: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().quietClick(onClick = onOpen)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            ExtensionIcon(
                id = listing.id,
                name = listing.name,
                iconUrl = listing.iconUrl,
                brandColor = listing.brandColor,
                size = 62.dp,
                cornerRadius = 15f,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = rank.toString(),
                color = ZiroTextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = listing.name,
                    color = ZiroTextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                PublisherBadge(
                    publisherName = listing.publisherName,
                    publisherKind = listing.publisherKind,
                    developerMode = developerMode,
                    modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
                )
                Text(
                    text = listing.tagline,
                    color = ZiroTextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = rowMeta(listing)
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        color = ZiroTextSecondary.copy(alpha = 0.75f),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            GetButton(listing = listing, onGet = onGet, onOpen = onOpen, onUpdate = onUpdate)
        }
        if (showDivider) {
            // Inset like a store list: the line starts under the text, not the icon.
            Box(
                Modifier
                    .padding(start = 16.dp + 62.dp + 12.dp + 22.dp, end = 16.dp)
                    .fillMaxWidth()
                    .height(0.5.dp)
                    .background(ZiroOutline),
            )
        }
    }
}

private fun rowMeta(listing: ExtensionListing): String {
    val parts = mutableListOf<String>()
    if (ExtensionFeature.Play in listing.features) parts += Lang.t("Plays music")
    if (ExtensionFeature.Download in listing.features) parts += Lang.t("Downloads")
    if (ExtensionFeature.Lyrics in listing.features) parts += Lang.t("Lyrics")
    if (ExtensionFeature.Look in listing.features) parts += Lang.t("Look")
    if (ExtensionFeature.Blocks in listing.features) parts += Lang.t("Blocks")
    formatExtensionSize(listing.sizeBytes)?.let { parts += it }
    return parts.joinToString(" · ")
}

/**
 * Store-style action: GET, a progress ring while installing, OPEN once installed,
 * UPDATE when a newer version exists, SOON for entries without a download yet.
 * [onArtwork] switches to a light pill for use on a featured card.
 */
@Composable
internal fun GetButton(
    listing: ExtensionListing,
    onGet: () -> Unit,
    onOpen: () -> Unit,
    onUpdate: () -> Unit,
    onArtwork: Boolean = false,
) {
    when (val phase = listing.phase) {
        is ExtensionPhase.Installing -> ProgressRing(phase.progress, onArtwork)
        is ExtensionPhase.Updating -> ProgressRing(phase.progress, onArtwork)
        is ExtensionPhase.NotInstalled ->
            if (phase.available) {
                StorePill(Lang.t("Get"), onGet, onArtwork, enabled = true)
            } else {
                StorePill(Lang.t("Soon"), {}, onArtwork, enabled = false)
            }
        is ExtensionPhase.UpdateAvailable -> StorePill(Lang.t("Update"), onUpdate, onArtwork, enabled = true)
        else -> StorePill(Lang.t("Open"), onOpen, onArtwork, enabled = true)
    }
}

@Composable
private fun StorePill(text: String, onClick: () -> Unit, onArtwork: Boolean, enabled: Boolean) {
    val container = when {
        onArtwork -> Color.White.copy(alpha = if (enabled) 0.92f else 0.35f)
        else -> AppPalette.copy(alpha = if (enabled) 0.16f else 0.08f)
    }
    val content = when {
        onArtwork -> if (enabled) Color.Black else Color.White
        else -> if (enabled) AppPalette else ZiroTextSecondary
    }
    ExtensionPill(
        text = text.uppercase(),
        onClick = onClick,
        enabled = enabled,
        containerColor = container,
        contentColor = content,
        fontSize = 14,
        modifier = Modifier.widthIn(min = 76.dp),
    )
}

@Composable
private fun ProgressRing(progress: Float?, onArtwork: Boolean) {
    val track = if (onArtwork) Color.White.copy(alpha = 0.3f) else ZiroOutline
    val fill = if (onArtwork) Color.White else AppPalette
    val label = progress?.let { "${(it * 100).toInt()}%" } ?: Lang.t("Installing")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(width = 76.dp, height = 36.dp)
            .semantics { contentDescription = label },
    ) {
        Canvas(modifier = Modifier.size(30.dp)) {
            val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
            drawArc(track, 0f, 360f, false, style = stroke)
            val sweep = (progress ?: 0.25f).coerceIn(0.02f, 1f) * 360f
            drawArc(fill, -90f, sweep, false, style = stroke)
        }
        Box(Modifier.size(9.dp).clip(LookUi.round(2f)).background(fill))
    }
}

/**
 * Lets a child of a padded list span the full screen width, so the featured carousel
 * runs edge to edge while the rest of the page keeps its side padding.
 */
internal fun Modifier.fullBleed(sidePadding: androidx.compose.ui.unit.Dp): Modifier =
    this.layout { measurable, constraints ->
        val extra = (sidePadding * 2).roundToPx()
        val placeable = measurable.measure(
            constraints.copy(
                minWidth = constraints.maxWidth + extra,
                maxWidth = constraints.maxWidth + extra,
            ),
        )
        layout(constraints.maxWidth, placeable.height) {
            placeable.place(-extra / 2, 0)
        }
    }

/** Catalog entries shown in Discover: sandboxed ones, installed or not, catalog order. */
internal fun discoverListings(discover: List<ExtensionListing>, installed: List<ExtensionListing>): List<ExtensionListing> {
    val seen = LinkedHashMap<String, ExtensionListing>()
    discover.forEach { seen[it.id] = it }
    installed.filter { it.kind == ExtensionKind.Sandboxed && it.id !in seen }.forEach { seen[it.id] = it }
    return seen.values.toList()
}
