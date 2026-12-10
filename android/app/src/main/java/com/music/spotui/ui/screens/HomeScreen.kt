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

import com.music.spotui.update.CatalogUnavailable
import com.music.spotui.update.RefreshCatalogOnConnectionChange

import com.music.spotui.ui.navigation.bottomChromeInset
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.composed
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.desk.Desk
import com.music.spotui.desk.DeskHover
import com.music.spotui.local.LocalGroupRow
import com.music.spotui.local.LocalGroupRowDivider
import com.music.spotui.local.LocalGroupSectionHeader
import com.music.spotui.local.LocalGroupSheet
import com.music.spotui.local.LocalGroupedCard
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.local.LocalPermissionCard
import com.music.spotui.local.LocalSong
import com.music.spotui.local.LocalSongRow
import com.music.spotui.local.LocalArtworkThumb
import com.music.spotui.local.playLocalSongs
import com.music.spotui.modes.AppModes
import com.music.spotui.play.TextFit
import com.music.spotui.stream.GithubNudge
import com.music.spotui.stream.HomeGlow
import com.music.spotui.stream.HomeLayout
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.HomeViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.update.UpdateNoticeCard
import java.time.LocalTime


/** The Home glow stops and frame, provided to the feed so its pinned row can draw the glow. */
private val LocalHomeGlow = androidx.compose.runtime.staticCompositionLocalOf<Pair<Array<Pair<Float, Color>>, HomeGlowFrame>?> { null }

/** Local-time greeting used when the caller does not supply one. */
private fun greetingForHour(hour: Int): String = when {
    hour < 12 -> "Good Morning"
    hour < 17 -> "Good Afternoon"
    else -> "Good Evening"
}

/**
 * Where the Home screen sits in the window. The pinned filter row draws the part of the Home glow
 * that lies behind it, so it hides the feed scrolling underneath without a visible band.
 */
private class HomeGlowFrame {
    var top by androidx.compose.runtime.mutableFloatStateOf(0f)
    var height by androidx.compose.runtime.mutableFloatStateOf(0f)
}

/** Records the Home screen's position for [glowSlice]. */
private fun Modifier.glowFrame(frame: HomeGlowFrame): Modifier = this.onGloballyPositioned {
    frame.top = it.positionInRoot().y
    frame.height = it.size.height.toFloat()
}

/**
 * Draws the slice of the Home glow ([stops], laid out over [frame]) that lies behind this element,
 * so a pinned header matches the background exactly at every scroll position.
 */
private fun Modifier.glowSlice(stops: Array<Pair<Float, Color>>, frame: HomeGlowFrame): Modifier = composed {
    var top by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    this
        .onGloballyPositioned { top = it.positionInRoot().y }
        .drawBehind {
            val height = if (frame.height > 0f) frame.height else size.height
            val start = frame.top - top
            drawRect(Brush.verticalGradient(*stops, startY = start, endY = start + height))
        }
}

/** Vertical tint behind the feed: warm at the top, fading into the page background. */
@Composable
private fun homeAmbience(): Brush = Brush.verticalGradient(*homeAmbienceStops())

/**
 * Color stops of the Home glow from the top of the screen down. Your Library draws the same glow,
 * so the color chosen in Settings > Appearance > Home glow applies to both pages.
 */
@Composable
internal fun homeAmbienceStops(): Array<Pair<Float, Color>> {
    val context = LocalContext.current
    val prefs = remember(context) { HomeGlow.prefs(context) }
    var color by remember(prefs) { mutableIntStateOf(HomeGlow.color(context)) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == HomeGlow.KEY) color = HomeGlow.color(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    // "Dark" turns the glow off: the page background runs from the top.
    if (color == HomeGlow.DARK) return arrayOf(0f to AppBackground, 1f to AppBackground)
    val top = Color(color)
    val middle = if (color == HomeGlow.DEFAULT) Color(0xFF4A1A27)
        else androidx.compose.ui.graphics.lerp(top, AppBackground, 0.48f)
    return arrayOf(0f to top, 0.16f to middle, 0.38f to AppBackground, 1f to AppBackground)
}

/**
 * Home: the personalized feed, its fallbacks and the section loader.
 *
 * [onOpenProfilePanel] is supplied by the host so the profile button can open the
 * shared account panel; the callback it receives refreshes the feed.
 */
@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun HomeScreen(
    navController: NavController,
    onOpenProfilePanel: (AccountModel, () -> Unit) -> Unit = { _, _ -> navController.navigate(Routes.Settings.route) },
){

    val context = LocalContext.current
    val modes by AppModes.state.collectAsState()
    LaunchedEffect(context) { AppModes.ensure(context) }

    if (!modes.spotify) {
        LocalHomeScreen(navController = navController)
        return
    }

    val homeViewModel : HomeViewModel = hiltViewModel()
    val home by homeViewModel.home.collectAsState()
    val albums by homeViewModel.albums.collectAsState()
    val artists by homeViewModel.artists.collectAsState()
    LaunchedEffect(Unit) { homeViewModel.refreshIfStale() }
    RefreshCatalogOnConnectionChange(homeViewModel::refresh)
    LaunchedEffect(context) {
        ProfileCache.ensure(context)
        homeViewModel.warmLikedSongs(context)
    }

    // The account handed to the profile panel, and the refresh it asks for on close.
    val openProfilePanel = remember(onOpenProfilePanel, homeViewModel) {
        {
            onOpenProfilePanel(
                AccountModel(
                    name = ProfileCache.name ?: "",
                    imageUrl = ProfileCache.imageUrl ?: "",
                ),
            ) { homeViewModel.refresh() }
        }
    }

    val glowStops = homeAmbienceStops()
    val glowFrame = remember { HomeGlowFrame() }
    Box(modifier = Modifier.fillMaxSize().glowFrame(glowFrame).background(Brush.verticalGradient(*glowStops))) {
        val feed = (home as? Response.Success)?.data
        // The feed draws its own pinned header under the status bar; the other
        // states keep the plain status bar inset.
        val feedReady = feed != null && feed.sections.isNotEmpty()
        Box(modifier = if (feedReady) Modifier.fillMaxSize() else Modifier.fillMaxSize().statusBarsPadding()) {
            // Each feed resolves independently — albums (new releases) often succeeds
            // while artists (personalized) gets rate-limited. Render whatever arrived
            // instead of casting blindly (which crashed when one feed was an Error).
            val albumsList = (albums as? Response.Success)?.data.orEmpty()
            val artistsList = (artists as? Response.Success)?.data.orEmpty()

            when {
                // Preferred: the real personalized Spotify home feed.
                feedReady -> {
                    CompositionLocalProvider(LocalHomeGlow provides (glowStops to glowFrame)) {
                        HomeFeedContent(navController, feed!!, openProfilePanel)
                    }
                }

                // Still resolving the real personalized home feed. Show the loader even
                // if the new-releases/artists fallbacks already arrived from cache —
                // otherwise the old "Sum up" layout flashes for a beat before the real
                // Spotify-style feed swaps in.
                home is Response.Loading -> {
                    Loader()
                }

                // Fallback: home feed errored but new-releases / artists came through.
                albumsList.isNotEmpty() || artistsList.isNotEmpty() -> {
                    SumUpHomeScreen(
                        navController = navController,
                        albums = albumsList,
                        artists = artistsList,
                        onOpenControlPanel = openProfilePanel,
                    )
                }

                else -> {
                    CatalogUnavailable("Couldn't load Home", Modifier.fillMaxSize(), homeViewModel::refresh)
                }
            }
        }
    }
}

private fun onHomeItemClick(navController: NavController, item: HomeItem) {
    when (item) {
        is HomeItem.Album -> navController.navigate(albumRoute(item.name, item.artists.ifBlank { item.subtitle }))
        is HomeItem.Artist -> navController.navigate(artistRoute(item.name, item.id))
        // Load the real playlist content by its Spotify id (daily mixes, etc).
        is HomeItem.Playlist ->
            if (item.id.isNotBlank()) navController.navigate(playlistRoute(item.id, item.name))
            else navController.navigate(albumRoute(item.name))
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun HomeFeedContent(
    navController: NavController,
    feed: HomeFeedModel,
    onOpenControlPanel: () -> Unit,
) {
    // Mirror open.spotify.com exactly: sections render in the order the feed
    // returns them. The 2-column "shortcuts" grid is only used for the UNTITLED
    // section the web home starts with — if the feed leads with a titled section
    // ("Jump back in", "Made For …"), it renders as a titled carousel first,
    // not force-squeezed into the grid.
    val sections = HomeLayout.sections(feed.sections) as List<HomeSection>
    val gridSection = sections.firstOrNull()?.takeIf { it.title.isBlank() }
    val carousels = if (gridSection != null) sections.drop(1) else sections

    val listState = rememberLazyListState()
    val greeting = HomeLayout.greeting()
    val hasGreeting = !greeting.isNullOrEmpty()
    // The filter row pins to the top like the official client. Once the feed has
    // scrolled, the row and the status bar area take a solid page background so
    // content passes underneath instead of showing through the ambience tint.
    val scrolled by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    // With the greeting on, the avatar sits in the greeting row; it moves into the
    // pinned row once the greeting has scrolled away.
    val greetingGone by remember(listState, hasGreeting) {
        derivedStateOf { hasGreeting && listState.firstVisibleItemIndex > 0 }
    }
    // The pinned row and the status bar area show the glow behind them, so the feed passes
    // underneath without a band or a fade.
    val glow = LocalHomeGlow.current
    val headerBackground = if (glow != null) Modifier.glowSlice(glow.first, glow.second)
        else Modifier.background(if (scrolled) AppBackground else Color.Transparent)

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(headerBackground)
                    .statusBarsPadding(),
            )
            HomeFeedList(
                navController = navController,
                listState = listState,
                greeting = greeting,
                headerBackground = headerBackground,
                showHeaderAvatar = !hasGreeting || greetingGone,
                gridSection = gridSection,
                carousels = carousels,
                onOpenControlPanel = onOpenControlPanel,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@RequiresApi(Build.VERSION_CODES.O)
@Composable
private fun HomeFeedList(
    navController: NavController,
    listState: androidx.compose.foundation.lazy.LazyListState,
    greeting: String?,
    headerBackground: Modifier,
    showHeaderAvatar: Boolean,
    gridSection: HomeSection?,
    carousels: List<HomeSection>,
    onOpenControlPanel: () -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = bottomChromeInset()),
    ) {
        if (!greeting.isNullOrEmpty()) {
            item(key = "home-greeting") {
                GreetingSection(onOpenControlPanel = onOpenControlPanel, greeting = greeting)
            }
        } else {
            // Space above the filter row before the feed scrolls; it scrolls away
            // so the pinned row sits directly under the status bar.
            item(key = "home-top-gap") { Spacer(modifier = Modifier.height(18.dp)) }
        }
        stickyHeader(key = "home-filters") {
            HomeHeaderRow(
                navController = navController,
                onOpenControlPanel = onOpenControlPanel,
                showAvatar = showHeaderAvatar,
                modifier = headerBackground,
            )
        }
        item {
            UpdateNoticeCard()
        }
        GithubNudge.item(this)
        gridSection?.let { section ->
            item {
                HomeShortcutGrid(navController, section.items.take(8))
            }
        }
        items(carousels.size) { i ->
            HomeFeedSection(navController, carousels[i])
        }
        item(key = "home-extension-blocks") {
            ExtensionHomeBlocksSection(navController)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalGlideComposeApi::class)
@RequiresApi(Build.VERSION_CODES.O)
@Composable
private fun LocalHomeScreen(navController: NavController) {
    val context = LocalContext.current
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val snapshot by LocalLibraryStore.snapshot.collectAsState()
    LaunchedEffect(context) { LocalLibraryStore.ensureStarted(context) }

    val listState = rememberLazyListState()
    val greeting = HomeLayout.greeting()
    val hasGreeting = !greeting.isNullOrEmpty()
    val scrolled by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
    }
    val glowStops = homeAmbienceStops()
    val glowFrame = remember { HomeGlowFrame() }
    val headerBackground = Modifier.glowSlice(glowStops, glowFrame)

    val filters = listOf("All", "Songs", "Albums", "Artists")
    var selectedFilter by remember { androidx.compose.runtime.mutableStateOf("All") }
    var sheetState by remember { androidx.compose.runtime.mutableStateOf<Triple<String, String, List<LocalSong>>?>(null) }

    sheetState?.let { (title, subtitle, songs) ->
        LocalGroupSheet(
            title = title,
            subtitle = subtitle,
            songs = songs,
            onDismiss = { sheetState = null },
            onPlaySong = { index -> playLocalSongs(songs, index, playerViewModel, context) },
        )
    }

    Box(modifier = Modifier.fillMaxSize().glowFrame(glowFrame).background(Brush.verticalGradient(*glowStops))) {
        Column(modifier = Modifier.fillMaxSize()) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(headerBackground)
                    .statusBarsPadding(),
            )
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = bottomChromeInset()),
            ) {
                if (!greeting.isNullOrEmpty()) {
                    item(key = "local-home-greeting") {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                        ) {
                            Text(
                                text = greeting,
                                style = MaterialTheme.typography.headlineSmall,
                                color = ZiroTextPrimary,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f),
                            )
                            LocalSettingsPillButton { navController.navigate(Routes.Settings.route) }
                        }
                    }
                } else {
                    item(key = "local-home-top-gap") { Spacer(modifier = Modifier.height(18.dp)) }
                }
                stickyHeader(key = "local-home-filters") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(headerBackground)
                            .padding(top = 8.dp, bottom = 8.dp),
                    ) {
                        LazyRow(
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            items(filters.size) { i ->
                                val label = filters[i]
                                val isSel = label == selectedFilter
                                Box(
                                    modifier = LookUi.bgd(
                                        Modifier.clip(RoundedCornerShape(50)),
                                        if (isSel) AppPalette.value.toLong() else GridBackground.value.toLong(),
                                        null,
                                        2,
                                        null,
                                    )
                                        .clickable { selectedFilter = label }
                                        .padding(horizontal = 14.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = Lang.t(label),
                                        color = if (isSel) ZiroBackground else ZiroTextPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                            }
                        }
                        if (!hasGreeting || listState.firstVisibleItemIndex > 0) {
                            LocalSettingsPillButton(
                                modifier = Modifier.padding(end = 16.dp),
                            ) { navController.navigate(Routes.Settings.route) }
                        }
                    }
                }
                item { UpdateNoticeCard() }
                if (!snapshot.hasPermission) {
                    item { LocalPermissionCard() }
                } else if (snapshot.songs.isEmpty()) {
                    item {
                        Text(
                            text = Lang.t("No music files found on this phone."),
                            color = ZiroTextSecondary,
                            fontSize = 15.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                        )
                    }
                } else {
                    if (selectedFilter == "All" || selectedFilter == "Songs") {
                        val recent = snapshot.recentlyAdded.take(20)
                        item {
                            Text(
                                text = Lang.t("Recently added"),
                                color = ZiroTextPrimary,
                                fontSize = 21.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp),
                            )
                            LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp, 0.dp)) {
                                items(recent.size) { i ->
                                    val song = recent[i]
                                    LocalHomeCard(
                                        title = song.title,
                                        subtitle = song.artist,
                                        artUri = song.albumArtUri,
                                        circle = false,
                                        onClick = { playLocalSongs(recent, i, playerViewModel, context) },
                                    )
                                }
                            }
                        }
                    }
                    if (selectedFilter == "Songs" && snapshot.songs.isNotEmpty()) {
                        item {
                            Spacer(Modifier.height(14.dp))
                            LocalGroupedCard {
                                LocalGroupSectionHeader(
                                    title = Lang.t("All songs"),
                                    countText = snapshot.songs.size.toString(),
                                )
                                snapshot.songs.forEachIndexed { i, song ->
                                    if (i > 0) LocalGroupRowDivider()
                                    LocalSongRow(
                                        song = song,
                                        onClick = { playLocalSongs(snapshot.songs, i, playerViewModel, context) },
                                    )
                                }
                            }
                        }
                    }
                    if ((selectedFilter == "All" || selectedFilter == "Albums") && snapshot.albums.isNotEmpty()) {
                        if (selectedFilter == "Albums") {
                            item {
                                Spacer(Modifier.height(8.dp))
                                LocalGroupedCard {
                                    LocalGroupSectionHeader(
                                        title = Lang.t("Albums"),
                                        countText = snapshot.albums.size.toString(),
                                    )
                                    snapshot.albums.forEachIndexed { i, album ->
                                        if (i > 0) LocalGroupRowDivider()
                                        LocalGroupRow(
                                            title = album.name,
                                            subtitle = "${album.artist} · ${Lang.t("{} songs").replace("{}", album.songs.size.toString())}",
                                            artUri = album.artUri,
                                            onClick = { sheetState = Triple(album.name, album.artist, album.songs) },
                                        )
                                    }
                                }
                            }
                        } else {
                            item {
                                Text(
                                    text = Lang.t("Albums"),
                                    color = ZiroTextPrimary,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp),
                                )
                                LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp, 0.dp)) {
                                    items(snapshot.albums.size) { i ->
                                        val album = snapshot.albums[i]
                                        LocalHomeCard(
                                            title = album.name,
                                            subtitle = album.artist,
                                            artUri = album.artUri,
                                            circle = false,
                                            onClick = { sheetState = Triple(album.name, album.artist, album.songs) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if ((selectedFilter == "All" || selectedFilter == "Artists") && snapshot.artists.isNotEmpty()) {
                        if (selectedFilter == "Artists") {
                            item {
                                Spacer(Modifier.height(8.dp))
                                LocalGroupedCard {
                                    LocalGroupSectionHeader(
                                        title = Lang.t("Artists"),
                                        countText = snapshot.artists.size.toString(),
                                    )
                                    snapshot.artists.forEachIndexed { i, artist ->
                                        if (i > 0) LocalGroupRowDivider()
                                        LocalGroupRow(
                                            title = artist.name,
                                            subtitle = Lang.t("{} songs").replace("{}", artist.songs.size.toString()),
                                            artUri = artist.artUri,
                                            circleArt = true,
                                            onClick = { sheetState = Triple(artist.name, Lang.t("{} songs").replace("{}", artist.songs.size.toString()), artist.songs) },
                                        )
                                    }
                                }
                            }
                        } else {
                            item {
                                Text(
                                    text = Lang.t("Artists"),
                                    color = ZiroTextPrimary,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp),
                                )
                                LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp, 0.dp)) {
                                    items(snapshot.artists.size) { i ->
                                        val artist = snapshot.artists[i]
                                        LocalHomeCard(
                                            title = artist.name,
                                            subtitle = Lang.t("Artist"),
                                            artUri = artist.artUri,
                                            circle = true,
                                            onClick = { sheetState = Triple(artist.name, Lang.t("{} songs").replace("{}", artist.songs.size.toString()), artist.songs) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    item(key = "local-home-extension-blocks") {
                        ExtensionHomeBlocksSection(navController)
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtensionHomeBlocksSection(navController: NavController) {
    val overlay by com.music.spotui.extensions.ExtensionOverlays.state.collectAsState()
    if (overlay.homeCards.isEmpty() && !overlay.blocksEnabled) return

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        overlay.homeCards.forEach { entry ->
            val card = entry.card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(LookUi.round(16f))
                    .let { LookUi.bgd(it, com.music.spotui.ui.theme.ZiroSurfaceRaised.value.toLong(), LookUi.round(16f), 0, null) }
                    .clickable(enabled = !card.openUri.isNullOrBlank()) {
                        val open = card.openUri ?: return@clickable
                        val parts = open.split(':')
                        if (parts.size == 3 && parts[0] == "spotify") {
                            when (parts[1]) {
                                "playlist" -> navController.navigate(playlistRoute(parts[2], card.title))
                                "album" -> navController.navigate(albumRoute(card.title, card.subtitle))
                                "artist" -> navController.navigate(artistRoute(card.title, parts[2]))
                            }
                        }
                    }
                    .padding(16.dp),
            ) {
                Text(
                    text = entry.extensionName,
                    color = AppPalette,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = card.title,
                    color = ZiroTextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
                if (card.subtitle.isNotBlank()) {
                    Text(
                        text = card.subtitle,
                        color = ZiroTextSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }

        if (overlay.blocksEnabled) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(LookUi.round(16f))
                    .let { LookUi.bgd(it, com.music.spotui.ui.theme.ZiroSurfaceRaised.value.toLong(), LookUi.round(16f), 0, null) }
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = Lang.t("Counted here"),
                        color = ZiroTextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (overlay.countedTracks.isNotEmpty()) {
                        Text(
                            text = Lang.t("Reset"),
                            color = AppPalette,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable {
                                com.music.spotui.extensions.ExtensionOverlays.resetCounts()
                            },
                        )
                    }
                }
                if (overlay.countedTracks.isEmpty()) {
                    Text(
                        text = Lang.t("Tap \"Count a play\" in a song menu."),
                        color = ZiroTextSecondary,
                        fontSize = 13.sp,
                    )
                } else {
                    overlay.countedTracks.forEach { counted ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = counted.title,
                                color = ZiroTextPrimary,
                                fontSize = 14.sp,
                                modifier = Modifier.weight(1f).padding(end = 8.dp),
                            )
                            Text(
                                text = "${counted.count}x",
                                color = AppPalette,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalSettingsPillButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = LookUi.bgd(
            modifier.size(34.dp).clip(CircleShape),
            GridBackground.value.toLong(),
            null,
            2,
            null,
        )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        androidx.compose.material3.Icon(
            painter = painterResource(R.drawable.ic_settings),
            contentDescription = Lang.t("Settings"),
            tint = ZiroTextPrimary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun LocalHomeCard(
    title: String,
    subtitle: String,
    artUri: android.net.Uri?,
    circle: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = if (circle) Alignment.CenterHorizontally else Alignment.Start,
        modifier = DeskHover.modifier(
            Modifier
                .width(150.dp)
                .padding(6.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onClick() },
        ) as Modifier,
    ) {
        // Files without embedded artwork show a themed tile with a library/artist icon; the
        // artwork, when present, is drawn over it.
        LocalArtworkThumb(
            artUri = artUri,
            size = 150.dp,
            circleArt = circle,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = title,
            color = Color(ThemeStore.cardText(Color.White.value.toLong()).toULong()),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            textAlign = if (circle) TextAlign.Center else TextAlign.Start,
        )
        Text(
            text = subtitle,
            color = Color(ThemeStore.cardText(Color(0xFFB3B3B3).value.toLong()).toULong()),
            fontSize = 11.sp,
            maxLines = 2,
            textAlign = if (circle) TextAlign.Center else TextAlign.Start,
        )
    }
}

/** Spotify-style top row: profile avatar on the left (opens Settings, like the
 *  official app's profile drawer), then the filter pills — one single row. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HomeHeaderRow(
    navController: NavController,
    onOpenControlPanel: () -> Unit,
    showAvatar: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 8.dp),
    ) {
        if (showAvatar) {
            HomeProfileButton(
                onOpenControlPanel = onOpenControlPanel,
                modifier = Modifier.padding(start = 16.dp),
            )
        }
        // Filter pills — Podcasts/Audiobooks jump to Search (where they're indexed).
        val filters = listOf("All", "Music", "Podcasts", "Audiobooks")
        var selected by remember { androidx.compose.runtime.mutableStateOf("All") }
        LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            items(filters.size) { i ->
                val label = filters[i]
                val isSel = label == selected
                Box(
                    modifier = LookUi.bgd(
                        Modifier
                            .clip(RoundedCornerShape(50)),
                        if (isSel) AppPalette.value.toLong() else GridBackground.value.toLong(),
                        null,
                        2,
                        null,
                    )
                        .clickable {
                            selected = label
                            if (label == "Podcasts" || label == "Audiobooks") {
                                navController.navigate(Routes.Search.route)
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = label,
                        color = if (isSel) ZiroBackground else ZiroTextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HomeProfileButton(onOpenControlPanel: () -> Unit, modifier: Modifier = Modifier) {
    val avatarUrl = ProfileCache.imageUrl
    val initial = ProfileCache.name
        ?.trim()?.firstOrNull()?.uppercase() ?: "•"
    Box(
        contentAlignment = Alignment.Center,
        modifier = LookUi.bgd(
            (Desk.hideModifier(modifier) as Modifier)
                .size(34.dp)
                .clip(CircleShape),
            Color(0xFFE8622C).value.toLong(),
            null,
            2,
            null,
        )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onOpenControlPanel() },
    ) {
        if (avatarUrl != null) {
            GlideImage(
                model = avatarUrl,
                contentScale = ContentScale.Crop,
                contentDescription = "Profile and controls",
                modifier = Modifier.size(34.dp),
            )
        } else {
            Text(
                text = initial,
                color = Color.Black,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HomeShortcutGrid(navController: NavController, items: List<HomeItem>) {
    Column(modifier = Modifier.padding(8.dp, 4.dp)) {
        items.chunked(2).forEach { rowItems ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp, 4.dp),
            ) {
                rowItems.forEach { item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = LookUi.bgd(
                            Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(LookUi.round(4f)),
                            Color(GridBackground.toArgb()).value.toLong(),
                            null,
                            2,
                            null,
                        )
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onHomeItemClick(navController, item) },
                    ) {
                        if (item.imageUrl.isNotBlank()) {
                            com.music.spotui.ui.components.ResilientArtworkImage(
                                url = item.imageUrl,
                                modifier = Modifier.size(48.dp),
                                highRes = false,
                                compact = true,
                                contentDescription = "",
                            )
                        } else {
                            androidx.compose.foundation.Image(
                                painter = painterResource(R.drawable.widget_placeholder),
                                contentDescription = "",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(48.dp),
                            )
                        }
                        TextFit.tile(
                            item.name,
                            Modifier.padding(8.dp, 4.dp),
                            ZiroTextPrimary.value.toLong(),
                            TextFit.homeTile(),
                            null,
                            FontWeight.Bold,
                            null,
                            0L,
                            null,
                            null,
                            0L,
                            0,
                            true,
                            2,
                            0,
                            null,
                            null,
                            currentComposer,
                            0,
                            0,
                            0,
                        )
                    }
                }
                if (rowItems.size == 1) Spacer(modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun HomeFeedSection(navController: NavController, section: HomeSection) {
    Text(
        text = section.title,
        color = ZiroTextPrimary,
        fontSize = 21.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp),
    )
    LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp, 0.dp)) {
        items(section.items.size) { i ->
            HomeFeedCard(section.items[i]) { onHomeItemClick(navController, section.items[i]) }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HomeFeedCard(item: HomeItem, onClick: () -> Unit) {
    val isArtist = item is HomeItem.Artist
    val subtitle = when (item) {
        is HomeItem.Album -> item.subtitle
        is HomeItem.Playlist -> item.subtitle
        is HomeItem.Artist -> "Artist"
    }
    Column(
        horizontalAlignment = if (isArtist) Alignment.CenterHorizontally else Alignment.Start,
        modifier = DeskHover.modifier(
            Modifier
                .width(150.dp)
                .padding(6.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onClick() }
        ) as Modifier,
    ) {
        if (item.imageUrl.isNotBlank()) {
            com.music.spotui.ui.components.ResilientArtworkImage(
                url = item.imageUrl,
                modifier = Modifier
                    .size(150.dp)
                    .clip(if (isArtist) CircleShape else LookUi.round(8f)),
                highRes = false,
                compact = true,
                contentDescription = "",
            )
        } else {
            androidx.compose.foundation.Image(
                painter = painterResource(R.drawable.widget_placeholder),
                contentDescription = "",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(150.dp)
                    .clip(if (isArtist) CircleShape else LookUi.round(8f)),
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = item.name,
            // The theme helper returns a packed colour, so it enters Color through
            // the ULong constructor rather than the ARGB Long overload.
            color = Color(ThemeStore.cardText(Color.White.value.toLong()).toULong()),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
        )
        Text(
            text = subtitle,
            color = Color(ThemeStore.cardText(Color(0xFFB3B3B3).value.toLong()).toULong()),
            fontSize = 11.sp,
            maxLines = 2,
            textAlign = if (isArtist) TextAlign.Center else TextAlign.Start,
        )
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun SumUpHomeScreen(
    navController : NavController,
    albums: List<AlbumsModel>,
    artists: List<ArtistsModel>,
    onOpenControlPanel: () -> Unit = {},
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = bottomChromeInset())
    ){

        GreetingSection(onOpenControlPanel = onOpenControlPanel)
        //ChipSection(chip = listOf(" All ", "Music", "Podcasts"))

        if (albums.isNotEmpty()) {
            HomePlaylistGrid(navController, albums)
            HomeAlbums(album = albums, navController)
        }
        if (artists.isNotEmpty()) {
            HomeArtists(artists = artists, navController)
        }
        if (albums.isNotEmpty()) {
            ImageCard(navController, albums)
        }
    }
}



@RequiresApi(Build.VERSION_CODES.O)
@Composable
fun GreetingSection(
    onOpenControlPanel: () -> Unit = {},
    greeting: String = greetingForHour(LocalTime.now().hour),
) {
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.weight(1f, fill = true),
        ) {
            Text(
                text = greeting,
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
            // The fallback screen passes an empty greeting; the real feed has its
            // own time-of-day greeting and shows no subtitle.
            if (greeting.isEmpty()) {
                Text(
                    text = "Have a Nice Day",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    fontSize = 13.sp
                )
            }
        }
        HomeProfileButton(onOpenControlPanel = onOpenControlPanel)
    }
}

//@Composable
//fun ChipSection(
//    chip : List<String>
//) {
//    var selectedChip by remember {
//        mutableStateOf(0)
//    }
//    LazyRow{
//        items(chip.size){
//            Box(contentAlignment = Alignment.Center,
//                modifier = Modifier
//                    .padding(15.dp, 0.dp, 0.dp, 0.dp)
//                    .clickable {
//                        selectedChip = it
//                    }
//                    .clip(RoundedCornerShape(50.dp))
//                    .background(
//                        if (selectedChip == it) Color.Green
//                        else Color.Gray
//                    )
//                    .padding(10.dp, 5.dp)
//
//            ){
//                Text(text = chip[it], color = Color.White)
//            }
//        }
//    }
//}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun HomePlaylistGrid(navController: NavController, albums: List<AlbumsModel>) {
    // Use up to 8 albums, but don't assume there are at least 8 (rate-limited /
    // small feeds can return fewer) — that previously caused IndexOutOfBounds.
    val gridAlbums = albums.take(8)

    val chunkedAlbums = gridAlbums.chunked(2)
    Log.d("giveme", chunkedAlbums.toString())
    Column(
        modifier = Modifier
            .padding(0.dp, 10.dp)
    ){
        repeat(chunkedAlbums.size){
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .padding(15.dp, 5.dp, 7.dp, 0.dp)
                    .fillMaxWidth()
            )
            {
                repeat(chunkedAlbums[it].size){ album ->
                    Row(
                        horizontalArrangement = Arrangement.Start,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = LookUi.bgd(
                            Modifier
                                .padding(2.dp)
                                .clip(LookUi.round(5f)),
                            Color(GridBackground.toArgb()).value.toLong(),
                            null,
                            2,
                            null,
                        )
                            .width(180.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                val albumModel = chunkedAlbums[it][album]
                                Log.d("check", albumModel.name)
                                navController.navigate(albumRoute(albumModel.name, albumModel.artists))
                            }
                    ) {
                        GlideImage(modifier = Modifier
                            .size(55.dp),
                            contentScale = ContentScale.Crop,
                            model = chunkedAlbums[it][album].coverUri,
                            loading = placeholder(R.drawable.placeholder),
                            failure = placeholder(R.drawable.placeholder),
                            contentDescription = "Profile")
                        Text(modifier = Modifier.padding(5.dp),
                            text = chunkedAlbums[it][album].name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )

                    }
                }

            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun HomeAlbums(
    album : List<AlbumsModel>,
    navController: NavController
) {
    val reversedAlbum = album.reversed().dropLast(1)
    Text(modifier = Modifier
        .padding(20.dp, 10.dp, 0.dp, 0.dp),
        text = "Albums",
        color = Color.White,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold)
        LazyRow(modifier = Modifier.padding(6.dp)){
            items(reversedAlbum.size){ album ->
                Box(modifier = Modifier
                    .padding(10.dp)
                    .width(150.dp)
                    .height(195.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        navController.navigate(albumRoute(reversedAlbum[album].name, reversedAlbum[album].artists))
                    }
            ){
                Column(
                    horizontalAlignment = Alignment.Start,
                    ) {

                    GlideImage(modifier = Modifier
                        .size(150.dp),
                        contentScale = ContentScale.Crop,
                        model = reversedAlbum[album].coverUri,
                        loading = placeholder(R.drawable.placeholder),
                        failure = placeholder(R.drawable.placeholder),
                        contentDescription = "Albums")
                    Text(
                        fontSize = 13.sp,
                        text = reversedAlbum[album].name,
                        textAlign = TextAlign.Center,
                        color = Color.White,
                        fontWeight = FontWeight.Bold)
                    Text(
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        text = reversedAlbum[album].artists,
                        color = Color.LightGray)
                }

            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun HomeArtists(
    artists : List<ArtistsModel>,
    navController: NavController
) {
    Text(modifier = Modifier
        .padding(20.dp, 10.dp, 0.dp, 0.dp),
        text = "Best of Artists",
        color = Color.White,
        fontSize = 23.sp,
        fontWeight = FontWeight.Bold)
    LazyRow(modifier = Modifier.padding(6.dp)){
        items(artists.size){artist ->
            Box(modifier = Modifier
                .padding(10.dp)
                .width(150.dp)
                .height(200.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    Log.d("check", artists[artist].name)
                    navController.navigate(artistRoute(artists[artist].name, artists[artist].id))
                }
            ){
                Column(horizontalAlignment = Alignment.Start) {
                    GlideImage(modifier = Modifier
                        .size(150.dp),
                        contentScale = ContentScale.Crop,
                        model = artists[artist].coverUri,
                        loading = placeholder(R.drawable.placeholder),
                        failure = placeholder(R.drawable.placeholder),
                        contentDescription = "Albums")
                    Text(modifier = Modifier.padding(2.dp),
                        text = "This is ${artists[artist].name}",
                        color = Color.LightGray,
                        fontSize = 11.sp)
                }

            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun ImageCard(
    navController: NavController,
    allAlbums: List<AlbumsModel>,
    modifier: Modifier = Modifier
) {
    val albums = allAlbums.takeLast(3)
    Text(modifier = Modifier
        .padding(20.dp, 10.dp, 0.dp, 0.dp),
        text = "Discover",
        color = Color.White,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold)
    Column(
        modifier = Modifier.padding(0.dp, 10.dp, 0.dp, 50.dp)
    ) {
        repeat(albums.size) { album ->
            Card(
                shape = LookUi.round(15f),
                elevation = CardDefaults.cardElevation(
                    defaultElevation = 5.dp
                ),
                modifier = Modifier
                    .padding(15.dp)
                    .fillMaxWidth()
                    .height(380.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                       navController.navigate(albumRoute(albums[album].name, albums[album].artists))
                    }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                ) {
                    GlideImage(
                        modifier = Modifier.fillMaxSize(),
                        model = albums[album].coverUri,
                        contentDescription = "artists",
                        loading = placeholder(R.drawable.placeholder),
                        failure = placeholder(R.drawable.placeholder),
                        contentScale = ContentScale.Crop
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color(AppBackground.toArgb())
                                    ),
                                    startY = 150f
                                )
                            )
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(0.dp, 0.dp, 0.dp, 30.dp),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        Text(
                            text = "Album : ${albums[album].name}",
                            style = TextStyle(color = Color.White, fontSize = 20.sp),
                            textAlign = TextAlign.Center
                        )

                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(100.dp))
    }
}
