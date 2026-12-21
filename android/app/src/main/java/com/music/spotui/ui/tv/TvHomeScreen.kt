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

@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.music.spotui.ui.tv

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.AppTitle
import com.music.spotui.ui.viewmodel.HomeViewModel
import com.music.spotui.ui.viewmodel.LibraryViewModel

/** Title, subtitle and backdrop shown at the top of Home for the focused item. */
@Immutable
internal data class TvHeroState(
    val title: String,
    val subtitle: String,
    val artwork: String,
    val backdropKey: TvBackdropKey?,
    val ownerAvatar: String = "",
    /** A playlist's description, shown under the subtitle; empty when there is none. */
    val description: String = "",
)

@Immutable
private data class TvQuickPick(
    val id: String,
    val title: String,
    val subtitle: String,
    val imageUrl: String,
    val backdropKey: TvBackdropKey?,
    val isLikedSongs: Boolean = false,
    val description: String = "",
    val onOpen: () -> Unit,
)

/** Returns the library entries that are real collections (the pinned shortcuts are drawn separately). */
internal fun List<LibraryEntry>.tvCollections(): List<LibraryEntry> =
    filter { it.spotifyId != Api.LIKED_SONGS_ID && it.spotifyId != Api.DOWNLOADS_ID && it.spotifyId != Api.CACHED_ID }

internal fun LibraryEntry.tvBackdropKey(): TvBackdropKey? = when {
    isPlaylist && spotifyId.isNotBlank() -> TvBackdropKey.Playlist(spotifyId)
    else -> TvBackdropKey.forArtistLine(artists)
}

internal fun HomeItem.tvBackdropKey(): TvBackdropKey? = when (this) {
    is HomeItem.Playlist -> if (id.isNotBlank()) TvBackdropKey.Playlist(id) else null
    is HomeItem.Album -> TvBackdropKey.forArtistLine(artists)
    is HomeItem.Artist -> TvBackdropKey.Artist(id, name)
}

/**
 * TV Home screen.
 *
 * The backdrop shows the header photo of the artist behind the focused item (for a playlist, the
 * artist of its first track) and the hero text names that item. Below the filter chips sit eight
 * quick picks led by Liked Songs, followed by the personalised Home shelves.
 */
@Composable
fun TvHomeScreen(
    homeViewModel: HomeViewModel,
    libraryViewModel: LibraryViewModel,
    account: AccountModel,
    nowPlayingTitle: String,
    nowPlayingArtist: String,
    nowPlayingCover: String,
    isPlaying: Boolean,
    phoneOnline: Boolean,
    onOpenNowPlaying: () -> Unit,
    onSelectSearch: () -> Unit,
    onSelectLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenLikedSongs: () -> Unit,
    onOpenPlaylist: (id: String, name: String) -> Unit,
    onOpenAlbum: (name: String, artist: String) -> Unit,
    onOpenArtist: (name: String, id: String) -> Unit,
) {
    val context = LocalContext.current
    val homeResponse by homeViewModel.home.collectAsState()
    val libraryResponse by libraryViewModel.entries.collectAsState()
    val followedArtists by libraryViewModel.followedArtists.collectAsState()

    LaunchedEffect(Unit) {
        homeViewModel.refreshIfStale()
        libraryViewModel.refreshIfStale()
        homeViewModel.warmLikedSongs(context)
    }

    var selectedFilter by remember { mutableStateOf("All") }
    val filters = remember { listOf("All", "Music", "Playlists", "Artists") }

    val feed: HomeFeedModel = (homeResponse as? Response.Success)?.data ?: HomeFeedModel()
    val libraryEntries: List<LibraryEntry> = (libraryResponse as? Response.Success)?.data.orEmpty().tvCollections()
    val ownerLine = "Playlist • ${account.name.ifBlank { "Your Library" }}"

    val quickPicks = remember(libraryEntries, feed, ownerLine) {
        val list = mutableListOf<TvQuickPick>()
        list += TvQuickPick(
            id = "liked_songs",
            title = "Liked Songs",
            subtitle = ownerLine,
            imageUrl = "",
            backdropKey = TvBackdropKey.Liked,
            isLikedSongs = true,
            onOpen = onOpenLikedSongs,
        )
        val seen = HashSet<String>()
        for (entry in libraryEntries) {
            if (list.size >= 8) break
            if (!seen.add(entry.spotifyId.ifBlank { entry.name })) continue
            list += TvQuickPick(
                id = "lib:${entry.spotifyId}:${entry.name}",
                title = entry.name,
                subtitle = entry.subtitle.ifBlank { if (entry.isPlaylist) "Playlist" else "Album" },
                imageUrl = entry.coverUri,
                backdropKey = entry.tvBackdropKey(),
                onOpen = {
                    if (entry.isPlaylist) onOpenPlaylist(entry.spotifyId, entry.name)
                    else onOpenAlbum(entry.name, entry.artists)
                },
            )
        }
        for (section in feed.sections) {
            for (item in section.items) {
                if (list.size >= 8) break
                val key = when (item) {
                    is HomeItem.Playlist -> item.id.ifBlank { item.name }
                    is HomeItem.Album -> item.name
                    is HomeItem.Artist -> item.id.ifBlank { item.name }
                }
                if (!seen.add(key)) continue
                list += TvQuickPick(
                    id = "home:$key",
                    title = item.name,
                    subtitle = when (item) {
                        is HomeItem.Playlist -> item.subtitle.ifBlank { "Playlist" }
                        is HomeItem.Album -> item.artists.ifBlank { item.subtitle.ifBlank { "Album" } }
                        is HomeItem.Artist -> "Artist"
                    },
                    imageUrl = item.imageUrl,
                    backdropKey = item.tvBackdropKey(),
                    onOpen = { openHomeItem(item, onOpenPlaylist, onOpenAlbum, onOpenArtist) },
                )
            }
        }
        list
    }

    LaunchedEffect(quickPicks) {
        TvBackdrops.prefetch(context, quickPicks.mapNotNull { it.backdropKey })
    }
    // The first items of the first two shelves are resolved ahead too, so moving down into the
    // shelves changes the backdrop without a lookup.
    LaunchedEffect(feed.sections) {
        val shelfKeys = feed.sections.take(2).flatMap { section -> section.items.take(5).mapNotNull { it.tvBackdropKey() } }
        TvBackdrops.prefetch(context, shelfKeys)
    }

    var hero by remember(account.name) {
        mutableStateOf(
            TvHeroState(
                title = "Liked Songs",
                subtitle = ownerLine,
                artwork = "",
                backdropKey = TvBackdropKey.Liked,
                ownerAvatar = account.imageUrl,
            ),
        )
    }
    val backdrop by rememberTvBackdrop(hero.backdropKey, hero.artwork.ifBlank { nowPlayingCover })
    // Home opens with Liked Songs focused, as large-screen music clients do.
    val firstFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(quickPicks.isNotEmpty()) {
        if (quickPicks.isNotEmpty()) runCatching { firstFocus.requestFocus() }
    }

    val filteredSections = remember(feed, selectedFilter) {
        when (selectedFilter) {
            "Playlists" -> feed.sections.mapNotNull { sec ->
                val items = sec.items.filterIsInstance<HomeItem.Playlist>()
                if (items.isEmpty()) null else sec.copy(items = items)
            }
            "Artists" -> feed.sections.mapNotNull { sec ->
                val items = sec.items.filterIsInstance<HomeItem.Artist>()
                if (items.isEmpty()) null else sec.copy(items = items)
            }
            "Music" -> feed.sections.mapNotNull { sec ->
                val items = sec.items.filter { it is HomeItem.Album || it is HomeItem.Playlist }
                if (items.isEmpty()) null else sec.copy(items = items)
            }
            else -> feed.sections
        }
    }

    // As on large-screen music clients, the hero at the top always names the focused item, and
    // the list below scrolls so the focused shelf sits right under it. The filters and quick
    // picks scroll away with the list.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val showQuickPicks = selectedFilter != "Artists"
    val showFollowed = selectedFilter == "Artists" && followedArtists.isNotEmpty()
    // Index of the first shelf in the list: filters, then quick picks, then followed artists.
    val firstShelfItem = 1 + (if (showQuickPicks) 1 else 0) + (if (showFollowed) 1 else 0)
    // Each focus change asks again, a moment after the focused card's own bring-into-view scroll,
    // so a scroll cut short by moving along a shelf is finished instead of left halfway.
    val scrollJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    fun bringShelfUp(listIndex: Int) {
        scrollJob[0]?.cancel()
        scrollJob[0] = scope.launch {
            if (listState.firstVisibleItemIndex == listIndex && listState.firstVisibleItemScrollOffset == 0) return@launch
            // One eased glide to the shelf when it is on screen; a jump only when it is not.
            val target = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listIndex }
            if (TvPerf.animateFocus && target != null) {
                listState.animateScrollBy(
                    target.offset.toFloat(),
                    androidx.compose.animation.core.tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                )
            } else {
                listState.scrollToItem(listIndex)
            }
        }
    }

    TvBackdropLayer(url = backdrop) {
        Column(modifier = Modifier.fillMaxSize()) {
            TvTopBar(
                activeTab = TvTopTab.HOME,
                nowPlayingTitle = nowPlayingTitle,
                nowPlayingArtist = nowPlayingArtist,
                nowPlayingCover = nowPlayingCover,
                isPlaying = isPlaying,
                account = account,
                phoneOnline = phoneOnline,
                onOpenNowPlaying = onOpenNowPlaying,
                onSelectHome = {},
                onSelectSearch = onSelectSearch,
                onSelectLibrary = onSelectLibrary,
                onOpenSettings = onOpenSettings,
            )

            TvHeroBlock(hero)

            // The list never scrolls on its own to show a focused card: it is scrolled to the focused
            // shelf (bringShelfUp), and only the shelves scroll sideways to their focused card.
            val rowSpec = androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides TvNoVerticalBringIntoView,
            ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 320.dp),
            ) {
                item(key = "tv_filters", contentType = "filters") {
                    Row(
                        modifier = Modifier
                            .onFocusChanged { if (it.hasFocus) bringShelfUp(0) }
                            .padding(horizontal = TvDimens.screenPadding, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        filters.forEach { label ->
                            TvFocusPill(
                                label = label,
                                selected = selectedFilter == label,
                                compact = true,
                                onClick = { selectedFilter = label },
                            )
                        }
                    }
                }

                if (showQuickPicks) {
                    item(key = "tv_quick_picks", contentType = "quick") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { if (it.hasFocus) bringShelfUp(0) }
                                .padding(horizontal = TvDimens.screenPadding)
                                .padding(top = 14.dp, bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            QuickPickRow(quickPicks.take(4), account.imageUrl, firstFocus = firstFocus) { hero = it }
                            if (quickPicks.size > 4) {
                                QuickPickRow(quickPicks.drop(4).take(4), account.imageUrl) { hero = it }
                            }
                        }
                    }
                }

                if (showFollowed) {
                    item(key = "tv_followed_artists", contentType = "shelf") {
                        TvShelf(title = "Your artists", rowBringIntoView = rowSpec) {
                            // One card per key, since lazy lists refuse a repeated key.
                            items(followedArtists.distinctBy { it.id.ifBlank { it.name } }, key = { it.id.ifBlank { it.name } }) { artist ->
                                TvHomeCarouselCard(
                                    title = artist.name,
                                    subtitle = "Artist",
                                    imageUrl = artist.coverUri,
                                    circular = true,
                                    onFocused = {
                                        bringShelfUp(firstShelfItem - 1)
                                        hero = TvHeroState(
                                            title = artist.name,
                                            subtitle = "Artist",
                                            artwork = artist.coverUri,
                                            backdropKey = TvBackdropKey.Artist(artist.id, artist.name),
                                        )
                                    },
                                    onClick = { onOpenArtist(artist.name, artist.id) },
                                )
                            }
                        }
                    }
                }

                // Lazy lists refuse a repeated key. The feed can hold two shelves with the same title
                // and a shelf can list an item twice, so shelves are keyed by position as on the
                // phone, and each shelf shows one card per key.
                itemsIndexed(
                    items = filteredSections,
                    key = { index, sec -> "sec:$index:${sec.title}" },
                    contentType = { _, _ -> "shelf" },
                ) { sectionIndex, section ->
                    TvShelf(title = section.title, rowBringIntoView = rowSpec) {
                        items(
                            items = section.items.distinctBy { "${it.name}:${it.imageUrl}" },
                            key = { item -> "${item.name}:${item.imageUrl}" },
                        ) { item ->
                            TvHomeCarouselCard(
                                title = item.name,
                                subtitle = when (item) {
                                    is HomeItem.Playlist -> item.subtitle.ifBlank { "Playlist" }
                                    is HomeItem.Album -> item.artists.ifBlank { item.subtitle.ifBlank { "Album" } }
                                    is HomeItem.Artist -> "Artist"
                                },
                                imageUrl = item.imageUrl,
                                circular = item is HomeItem.Artist,
                                onFocused = {
                                    bringShelfUp(firstShelfItem + sectionIndex)
                                    hero = item.tvHero()
                                },
                                onClick = { openHomeItem(item, onOpenPlaylist, onOpenAlbum, onOpenArtist) },
                            )
                        }
                    }
                }

                if (homeResponse is Response.Loading && filteredSections.isEmpty()) {
                    item(key = "tv_loading") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = TvColors.accent())
                        }
                    }
                }
            }
            }
        }
    }
}

/**
 * The hero text for a Home card. A playlist's subtitle is its description when it reads like one
 * (several words); otherwise it is the owner and joins the type line.
 */
private fun HomeItem.tvHero(): TvHeroState {
    val (subtitle, description) = when (this) {
        is HomeItem.Playlist -> {
            val text = subtitle.trim()
            when {
                text.startsWith("Playlist", ignoreCase = true) -> text to ""
                text.count { it == ' ' } >= 3 -> "Playlist" to text
                else -> ("Playlist" + text.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()) to ""
            }
        }
        is HomeItem.Album -> "Album • ${artists.ifBlank { subtitle }}" to ""
        is HomeItem.Artist -> "Artist" to ""
    }
    return TvHeroState(
        title = name,
        subtitle = subtitle,
        artwork = imageUrl,
        backdropKey = tvBackdropKey(),
        description = description,
    )
}

private fun openHomeItem(
    item: HomeItem,
    onOpenPlaylist: (String, String) -> Unit,
    onOpenAlbum: (String, String) -> Unit,
    onOpenArtist: (String, String) -> Unit,
) {
    when (item) {
        is HomeItem.Playlist -> onOpenPlaylist(item.id, item.name)
        is HomeItem.Album -> onOpenAlbum(item.name, item.artists)
        is HomeItem.Artist -> onOpenArtist(item.name, item.id)
    }
}

/**
 * The pinned hero: the focused item's title, its type line and, for playlists, the description.
 * The block has a fixed height so the list below never jumps; long titles use a smaller size and
 * at most two lines, so they never run into the line below.
 */
@Composable
private fun TvHeroBlock(hero: TvHeroState) {
    val titleSize = tvHeroTitleSize(hero.title)
    Column(
        modifier = Modifier
            .fillMaxWidth(0.58f)
            .height(TvDimens.heroHeight)
            .padding(start = TvDimens.screenPadding, top = 6.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.Bottom,
    ) {
        Text(
            text = hero.title,
            fontFamily = AppTitle,
            color = Color.White,
            fontSize = titleSize,
            fontWeight = FontWeight.Black,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            lineHeight = titleSize * 1.06f,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (hero.ownerAvatar.isNotBlank()) {
                TvImage(
                    model = hero.ownerAvatar,
                    size = 20.dp,
                    shape = CircleShape,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = hero.subtitle,
                color = Color.White.copy(alpha = 0.88f),
                fontFamily = AppSans,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (hero.description.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = hero.description,
                color = Color.White.copy(alpha = 0.72f),
                fontFamily = AppSans,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Title size for a hero or page header: long names get a smaller size instead of overflowing. */
internal fun tvHeroTitleSize(title: String): androidx.compose.ui.unit.TextUnit {
    val length = title.length
    return when {
        length <= 16 -> 42.sp
        length <= 26 -> 36.sp
        length <= 40 -> 30.sp
        else -> 26.sp
    }
}

@Composable
private fun QuickPickRow(
    items: List<TvQuickPick>,
    accountAvatar: String,
    firstFocus: androidx.compose.ui.focus.FocusRequester? = null,
    onFocusHero: (TvHeroState) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        for (i in 0 until 4) {
            val pick = items.getOrNull(i)
            if (pick == null) {
                Spacer(Modifier.weight(1f))
                continue
            }
            TvFocusableSurface(
                onClick = pick.onOpen,
                shape = RoundedCornerShape(6.dp),
                // Nearly opaque, so the title stays readable over any backdrop.
                containerColor = TvColors.tileFill(),
                focusedContainerColor = TvColors.tileFillFocused(),
                focusedScale = 1.04f,
                onFocused = {
                    onFocusHero(
                        TvHeroState(
                            title = pick.title,
                            subtitle = pick.subtitle,
                            artwork = pick.imageUrl,
                            backdropKey = pick.backdropKey,
                            ownerAvatar = if (pick.isLikedSongs) accountAvatar else "",
                            description = pick.description,
                        ),
                    )
                },
                modifier = Modifier
                    .weight(1f)
                    .height(60.dp)
                    .then(if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier),
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (pick.isLikedSongs) {
                        TvLikedTile(modifier = Modifier.size(60.dp), iconSize = 24.dp, shape = RoundedCornerShape(0.dp))
                    } else {
                        TvImage(model = pick.imageUrl, size = 60.dp, modifier = Modifier.size(60.dp))
                    }
                    Text(
                        text = pick.title,
                        color = Color.White,
                        fontFamily = AppSans,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 17.sp,
                        modifier = Modifier.weight(1f).padding(horizontal = 14.dp),
                    )
                }
            }
        }
    }
}

/** One horizontally scrolling Home shelf with its title. */
@Composable
internal fun TvShelf(
    title: String,
    rowBringIntoView: androidx.compose.foundation.gestures.BringIntoViewSpec? = null,
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    Column(modifier = Modifier.padding(top = 22.dp)) {
        Text(
            text = title,
            color = Color.White,
            fontFamily = AppTitle,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = TvDimens.screenPadding, end = TvDimens.screenPadding, bottom = 12.dp),
        )
        val row: @Composable () -> Unit = {
            LazyRow(
                contentPadding = PaddingValues(horizontal = TvDimens.screenPadding),
                horizontalArrangement = Arrangement.spacedBy(TvDimens.rowSpacing),
                content = content,
            )
        }
        // Inside a list that does not scroll by itself, the shelf restores the usual behaviour, so
        // it still scrolls sideways to the focused card.
        if (rowBringIntoView != null) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides rowBringIntoView,
                content = row,
            )
        } else {
            row()
        }
    }
}

/** A bring-into-view rule that never scrolls; the Home list is scrolled by focus handling instead. */
private val TvNoVerticalBringIntoView = object : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
}

/** Square (or round, for artists) card with a title and subtitle under the artwork. */
@Composable
fun TvHomeCarouselCard(
    title: String,
    subtitle: String,
    imageUrl: String,
    circular: Boolean,
    onFocused: () -> Unit,
    onClick: () -> Unit,
) {
    val cardSize = 150.dp
    Column(
        modifier = Modifier.width(cardSize),
        horizontalAlignment = if (circular) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        val artShape = if (circular) CircleShape else RoundedCornerShape(8.dp)
        TvFocusableSurface(
            onClick = onClick,
            shape = artShape,
            containerColor = TvColors.surfaceRaised(),
            focusedContainerColor = TvColors.surfaceRaised(),
            focusedScale = 1.06f,
            onFocused = onFocused,
            modifier = Modifier.size(cardSize),
        ) {
            TvImage(model = imageUrl, size = cardSize, shape = artShape, contentDescription = title, modifier = Modifier.fillMaxSize())
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = title,
            color = Color.White,
            fontFamily = AppSans,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = subtitle,
            color = Color.White.copy(alpha = 0.62f),
            fontFamily = AppSans,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
