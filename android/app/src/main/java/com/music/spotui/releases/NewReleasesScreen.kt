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

@file:OptIn(ExperimentalGlideComposeApi::class)

package com.music.spotui.releases

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.home.drawChevron
import com.music.spotui.home.releaseAge
import com.music.spotui.home.releaseKind
import com.music.spotui.home.releaseWhen
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.choice
import com.music.spotui.ui.components.horizontalFadingEdges
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.columnsOnPage
import com.music.spotui.ui.window.pagePadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Navigation route of the New releases page. */
const val NEW_RELEASES_ROUTE = "new_releases"

/** Which releases the page lists. */
private enum class ReleaseFilter(val label: String) { ALL("All"), ALBUMS("Albums and EPs"), SINGLES("Singles") }

/** How many releases are asked for at a time. */
private const val PAGE = 30

/**
 * New releases: everything new from the artists the listener follows, newest first, from
 * Spotify's What's New feed. The newest release leads the page; the rest are grouped into This
 * week (a grid of covers), This month and Earlier (rows). The list can be narrowed to albums or
 * singles and loads more as it is scrolled. Without a connection the releases Home last received
 * are shown. A bar over the list keeps Back and a bell that turns the new-release notifications
 * ([NewReleases]) on or off; it fills in as the large title scrolls away.
 */
@Composable
fun NewReleasesScreen(navController: NavController) {
    val context = LocalContext.current
    val releases = remember { mutableStateListOf<AlbumsModel>().apply { addAll(HomeCache.albums.orEmpty()) } }
    var total by remember { mutableIntStateOf(-1) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }
    var filter by remember { mutableStateOf(ReleaseFilter.ALL) }
    var notify by remember { mutableStateOf(NewReleases.enabled(context)) }
    var fetched by remember { mutableIntStateOf(0) }
    var request by remember { mutableIntStateOf(0) }

    // Loads the next page each time [request] grows. The first answer replaces the cached list.
    LaunchedEffect(request) {
        if (loading || (total >= 0 && fetched >= total)) return@LaunchedEffect
        loading = true
        failed = null
        val result = withContext(Dispatchers.IO) {
            if (!SpotifyTokenProvider.ensureToken(context)) Result.failure(IllegalStateException("Sign in to Spotify to see new releases"))
            else Spotify.newReleases(limit = PAGE, offset = fetched)
        }
        result.onSuccess { response ->
            val page = response.albums?.items.orEmpty().map { album ->
                AlbumsModel(
                    id = ("album:" + album.id).hashCode(),
                    artists = album.artists.joinToString(", ") { it.name },
                    coverUri = album.images.firstOrNull()?.url.orEmpty(),
                    name = album.name,
                    time = album.releaseDate.orEmpty(),
                    type = album.albumType.orEmpty(),
                    spotifyId = album.id,
                )
            }
            if (fetched == 0) releases.clear()
            val seen = releases.map { it.id }.toHashSet()
            releases.addAll(page.filter { seen.add(it.id) })
            fetched += page.size
            total = if (page.isEmpty()) fetched else maxOf(response.albums?.total ?: 0, fetched)
        }.onFailure { error ->
            failed = if (error is IllegalStateException) error.message else Lang.t("Couldn't load new releases")
        }
        loading = false
    }

    val shown = remember(filter, releases.size, releases.lastOrNull()) {
        releases.filter {
            when (filter) {
                ReleaseFilter.ALL -> true
                ReleaseFilter.SINGLES -> it.type.equals("single", ignoreCase = true)
                ReleaseFilter.ALBUMS -> !it.type.equals("single", ignoreCase = true)
            }
        }
    }
    // The newest release leads the page; the rest are grouped by age. This week is a grid of
    // covers, older groups are rows.
    val latest = shown.firstOrNull()
    val groups = remember(shown) {
        shown.drop(1).groupBy { album ->
            val age = releaseAge(album.time)
            when {
                age == null -> "Earlier"
                age < 7 -> "This week"
                age < 31 -> "This month"
                else -> "Earlier"
            }
        }
    }
    val list = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= list.layoutInfo.totalItemsCount - 6
        }
    }
    LaunchedEffect(nearEnd, fetched) {
        if (nearEnd && fetched > 0 && !loading && failed == null && (total < 0 || fetched < total)) request++
    }
    val density = LocalDensity.current
    // How far the large title has scrolled under the bar: 0 at the top, 1 once it is gone. The
    // bar's fill and its small title follow it, so covers and text never run under the status bar
    // without a backing.
    val collapse by remember {
        derivedStateOf {
            if (list.firstVisibleItemIndex > 0) 1f
            else (list.firstVisibleItemScrollOffset / with(density) { TITLE_TRAVEL.toPx() }).coerceIn(0f, 1f)
        }
    }

    val columns = columnsOnPage(2, atMost = 3)
    Box(Modifier.fillMaxSize().background(ZiroBackground)) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            contentPadding = pagePadding(bottom = bottomChromeInset()),
        ) {
            item(key = "title") {
                Column(Modifier.statusBarsPadding().padding(top = BAR_HEIGHT)) {
                    Text(
                        Lang.t("New releases"),
                        color = ZiroTextPrimary,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp).graphicsLayer { alpha = 1f - collapse },
                    )
                    Text(
                        Lang.t("From artists you follow"),
                        color = ZiroTextSecondary,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(start = 16.dp, top = 2.dp),
                    )
                    val filterScroll = rememberScrollState()
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .horizontalFadingEdges(filterScroll)
                            .horizontalScroll(filterScroll)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        ReleaseFilter.entries.forEach { option ->
                            FilterPill(Lang.t(option.label), option == filter) { filter = option }
                        }
                    }
                }
            }
            latest?.let { album ->
                item(key = "latest:" + album.id) {
                    LatestRelease(album) { navController.navigate(albumRoute(album.name, album.artists, album.time, album.spotifyId)) }
                }
            }
            groups.forEach { (title, albums) ->
                item(key = "group:$title") { GroupTitle(Lang.t(title), albums.size) }
                if (title == "This week") {
                    items(albums.chunked(columns), key = { pair -> "w:" + pair.first().id }) { pair ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        ) {
                            pair.forEach { album ->
                                Box(Modifier.weight(1f)) {
                                    com.music.spotui.home.ReleaseTile(album, width = androidx.compose.ui.unit.Dp.Unspecified) {
                                        navController.navigate(albumRoute(album.name, album.artists, album.time, album.spotifyId))
                                    }
                                }
                            }
                            repeat(columns - pair.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                } else {
                    items(albums, key = { "r:" + it.id }) { album ->
                        ReleaseRow(album) { navController.navigate(albumRoute(album.name, album.artists, album.time, album.spotifyId)) }
                    }
                }
            }
            item(key = "end") {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator(color = ZiroTextSecondary, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                        failed != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(failed.orEmpty(), color = ZiroTextSecondary, fontSize = 13.sp)
                            FilterPill(Lang.t("Try again"), false, Modifier.padding(top = 10.dp)) { request++ }
                        }
                        shown.isEmpty() && total >= 0 -> Text(Lang.t("Nothing new yet"), color = ZiroTextSecondary, fontSize = 13.sp)
                    }
                }
            }
        }

        // The bar over the list: Back and the notification bell stay; the fill, the small title and
        // the hairline appear as the large title leaves.
        Column(Modifier.fillMaxWidth().background(ZiroBackground.copy(alpha = collapse))) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.statusBarsPadding().height(BAR_HEIGHT).fillMaxWidth().padding(horizontal = 4.dp),
            ) {
                BarButton(Lang.t("Back"), onClick = { navController.popBackStack() }) {
                    Canvas(Modifier.size(16.dp)) { drawChevron(ZiroTextPrimary, right = false) }
                }
                Text(
                    Lang.t("New releases"),
                    color = ZiroTextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f).padding(start = 4.dp).graphicsLayer { alpha = collapse },
                )
                BarButton(
                    Lang.t(if (notify) "Notifications for new releases are on" else "Notifications for new releases are off"),
                    onClick = {
                        notify = !notify
                        NewReleases.setEnabled(context, notify)
                    },
                    fill = if (notify) AppPalette.copy(alpha = 0.18f) else Color.Transparent,
                ) {
                    com.music.spotui.ui.components.LineIcon("bell", if (notify) AppPalette else ZiroTextSecondary, 20.dp)
                    if (!notify) {
                        Canvas(Modifier.size(20.dp)) {
                            drawLine(ZiroTextSecondary, androidx.compose.ui.geometry.Offset(size.width * 0.15f, size.height * 0.15f),
                                androidx.compose.ui.geometry.Offset(size.width * 0.85f, size.height * 0.85f), strokeWidth = size.width * 0.08f)
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(0.6.dp).background(Color.White.copy(alpha = 0.08f * collapse)))
        }
    }
}

/** Height of the bar over the list. */
private val BAR_HEIGHT = 52.dp

/** Scroll distance over which the bar fills in. */
private val TITLE_TRAVEL = 44.dp

/** A round button of the bar. */
@Composable
private fun BarButton(label: String, onClick: () -> Unit, fill: Color = Color.Transparent, content: @Composable () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(44.dp)
            .graphicsLayer { val k = if (pressed) 0.9f else 1f; scaleX = k; scaleY = k }
            .clip(CircleShape)
            .background(fill)
            .semantics { contentDescription = label }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick),
    ) { content() }
}

/** A group heading with how many releases it holds. */
@Composable
private fun GroupTitle(title: String, count: Int) {
    Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 22.dp, bottom = 6.dp)) {
        Text(title, color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(count.toString(), color = ZiroTextSecondary, fontSize = 14.sp, modifier = Modifier.padding(start = 8.dp, bottom = 2.dp))
    }
}

/** The newest release, larger: its cover beside the name, the artists and when it came out. */
@Composable
private fun LatestRelease(album: AlbumsModel, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .graphicsLayer { val k = if (pressed) 0.98f else 1f; scaleX = k; scaleY = k }
            .clip(RoundedCornerShape(16.dp))
            .background(GridBackground)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(12.dp),
    ) {
        GlideImage(
            model = album.coverUri,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
            modifier = Modifier.size(120.dp).clip(RoundedCornerShape(10.dp)).background(ZiroBackground),
        )
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(Lang.t("Latest"), color = AppPalette, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(
                Lang.name(album.name),
                color = ZiroTextPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 23.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
            Text(Lang.name(album.artists), color = ZiroTextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(releaseKind(album.type), releaseWhen(album.time)).joinToString(" · "),
                color = ZiroTextSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}

@Composable
private fun FilterPill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Text(
        label,
        color = if (selected) ZiroBackground else ZiroTextPrimary,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        modifier = modifier
            .graphicsLayer { val k = if (pressed) 0.94f else 1f; scaleX = k; scaleY = k }
            .clip(RoundedCornerShape(50))
            .background(if (selected) AppPalette else GridBackground)
            .choice(selected)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

@Composable
private fun ReleaseRow(album: AlbumsModel, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 7.dp),
    ) {
        GlideImage(
            model = album.coverUri,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
            modifier = Modifier.size(60.dp).clip(RoundedCornerShape(8.dp)).background(GridBackground),
        )
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(Lang.name(album.name), color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Lang.name(album.artists), color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(releaseKind(album.type), releaseWhen(album.time)).joinToString(" · "),
                color = if ((releaseAge(album.time) ?: 99) <= 2) Color(0xFF1ED760) else ZiroTextSecondary,
                fontSize = 12.sp,
            )
        }
    }
}
