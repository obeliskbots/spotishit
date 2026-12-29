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

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import com.music.spotui.local.LocalArtworkThumb
import com.music.spotui.local.LocalGroupRow
import com.music.spotui.local.LocalChips
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.local.LocalPermissionCard
import com.music.spotui.local.LocalSongRow
import com.music.spotui.local.playLocalSongs
import com.music.spotui.modes.AppModes
import com.music.spotui.play.TextFit
import com.music.spotui.stream.supportCard
import com.music.spotui.stream.HomeGlow
import com.music.spotui.stream.HomeLayout
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.stream.ThemeStore
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.navigation.localArtistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.GridBackground
import com.music.spotui.ui.theme.ZiroBackground
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.HomeViewModel
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.home.homeCard
import com.music.spotui.ui.window.columnsOnPage
import com.music.spotui.ui.window.insidePage
import com.music.spotui.update.CatalogUnavailable
import com.music.spotui.update.RefreshCatalogOnConnectionChange
import com.music.spotui.update.UpdateNoticeCard
import com.music.spotui.vibes.PageStyles
import com.music.spotui.vibes.Part
import com.music.spotui.vibes.ShortcutStyle
import com.music.spotui.vibes.customizePart
import com.music.spotui.vibes.outline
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

    /**
     * How far the glow is covered by the plain page colour, from 0 to 1. The Wrapped filter
     * covers it, as that page sits on the plain dark background; it is read while drawing.
     */
    var shade by androidx.compose.runtime.mutableFloatStateOf(0f)

    /** The plain page colour that [shade] lays over the glow. */
    var plain: Color = Color.Black
}

/** Records the Home screen's position for [glowSlice]. */
private fun Modifier.glowFrame(frame: HomeGlowFrame): Modifier = this.onGloballyPositioned {
    frame.top = it.positionInRoot().y
    frame.height = it.size.height.toFloat()
}

/**
 * Draws the slice of the Home glow ([stops], laid out over [frame]) that lies behind this element,
 * so a pinned header matches the background exactly at every scroll position without rebuilding
 * the gradient shader on each scroll pixel.
 */
private fun Modifier.glowSlice(stops: Array<Pair<Float, Color>>, frame: HomeGlowFrame): Modifier =
    this.then(GlowSliceElement(stops, frame))

private class GlowSliceElement(
    private val stops: Array<Pair<Float, Color>>,
    private val frame: HomeGlowFrame,
) : ModifierNodeElement<GlowSliceNode>() {
    override fun create(): GlowSliceNode = GlowSliceNode(stops, frame)

    override fun update(node: GlowSliceNode) {
        node.update(stops, frame)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "glowSlice"
    }

    override fun equals(other: Any?): Boolean =
        other is GlowSliceElement && stops === other.stops && frame === other.frame

    override fun hashCode(): Int = stops.hashCode() * 31 + frame.hashCode()
}

private class GlowSliceNode(
    private var stops: Array<Pair<Float, Color>>,
    private var frame: HomeGlowFrame,
) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private var top = 0f
    private var cachedStops: Array<Pair<Float, Color>>? = null
    private var cachedHeight = -1f
    private var cachedBrush: Brush? = null

    fun update(newStops: Array<Pair<Float, Color>>, newFrame: HomeGlowFrame) {
        if (stops !== newStops || frame !== newFrame) {
            stops = newStops
            frame = newFrame
            cachedBrush = null
            invalidateDraw()
        }
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val nextTop = coordinates.positionInRoot().y
        if (nextTop != top) {
            top = nextTop
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val height = if (frame.height > 0f) frame.height else size.height
        val brush = if (cachedBrush != null && cachedStops === stops && cachedHeight == height) {
            cachedBrush!!
        } else {
            Brush.verticalGradient(*stops, startY = 0f, endY = height).also {
                cachedStops = stops
                cachedHeight = height
                cachedBrush = it
            }
        }
        val offset = frame.top - top
        translate(top = offset) {
            drawRect(brush = brush, topLeft = Offset(0f, -offset), size = size)
        }
        val shade = frame.shade
        if (shade > 0f) drawRect(frame.plain.copy(alpha = shade), size = size)
        drawContent()
    }
}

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
    // The same array is returned until the colour or the theme background changes, so the
    // Home feed, which receives it through a static composition local, is not recomposed
    // whenever the Home screen itself recomposes.
    val background = AppBackground
    remember(context) { com.music.spotui.power.PowerMode.mode(context) }
    val powerMode by com.music.spotui.power.PowerMode.state.collectAsState()
    return remember(color, background, powerMode) {
        // "Dark" turns the glow off: the page background runs from the top. Extreme battery mode
        // does the same, so the page stays pure black.
        if (color == HomeGlow.DARK || powerMode == com.music.spotui.power.PowerMode.EXTREME) return@remember arrayOf(0f to background, 1f to background)
        val top = Color(color)
        val middle = if (color == HomeGlow.DEFAULT) Color(0xFF4A1A27)
            else androidx.compose.ui.graphics.lerp(top, background, 0.48f)
        arrayOf(0f to top, 0.16f to middle, 0.38f to background, 1f to background)
    }
}

/**
 * The colour of what stands at the top of a page with the glow of Home. The glow is dark on a light
 * page too, unless it is off or has a light colour of the listener's.
 */
@Composable
internal fun colourOnGlow(): Color =
    if (homeAmbienceStops().first().second.luminance() > 0.45f || ZiroTextPrimary.luminance() > 0.45f) ZiroTextPrimary else Color.White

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
    onOpenProfilePanel: (AccountModel) -> Unit = { navController.navigate(Routes.Settings.route) },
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
    LaunchedEffect(Unit) { homeViewModel.refreshIfStale() }
    RefreshCatalogOnConnectionChange(homeViewModel::refresh)
    LaunchedEffect(context) {
        ProfileCache.ensure(context)
        homeViewModel.warmLikedSongs(context)
    }

    // The account handed to the profile panel.
    val openProfilePanel = remember(onOpenProfilePanel) {
        {
            onOpenProfilePanel(
                AccountModel(
                    name = ProfileCache.name ?: "",
                    imageUrl = ProfileCache.imageUrl ?: "",
                ),
            )
        }
    }

    val glowStops = homeAmbienceStops()
    val glowBrush = remember(glowStops) { Brush.verticalGradient(*glowStops) }
    val glowFrame = remember { HomeGlowFrame() }
    glowFrame.plain = AppBackground
    Box(
        modifier = Modifier
            .fillMaxSize()
            .glowFrame(glowFrame)
            .background(glowBrush)
            .drawBehind {
                val shade = glowFrame.shade
                if (shade > 0f) drawRect(glowFrame.plain.copy(alpha = shade))
            },
    ) {
        // Where the Customize editor finds the glow: the top of the page.
        Spacer(Modifier.fillMaxWidth().height(150.dp).customizePart(Part.BACKGROUND))
        val feed = (home as? Response.Success)?.data
        // The feed draws its own pinned header under the status bar; the other
        // states keep the plain status bar inset.
        val feedReady = feed != null && feed.sections.isNotEmpty()
        Box(modifier = if (feedReady) Modifier.fillMaxSize() else Modifier.fillMaxSize().statusBarsPadding()) {
            when {
                // Preferred: the real personalized Spotify home feed.
                feed != null && feed.sections.isNotEmpty() -> {
                    val glow = remember(glowStops, glowFrame) { glowStops to glowFrame }
                    CompositionLocalProvider(LocalHomeGlow provides glow) {
                        HomeFeedContent(navController, feed, openProfilePanel)
                    }
                }

                // Still resolving the real personalized home feed. Show the loader even
                // if the new-releases/artists fallbacks already arrived from cache —
                // otherwise the old "Sum up" layout flashes for a beat before the real
                // Spotify-style feed swaps in.
                home is Response.Loading -> {
                    Loader()
                }

                // Fallback: collect albums and artists only when the main Home feed failed or
                // returned no sections, so successful Home opens never recompose on fallback feeds.
                else -> {
                    HomeFallbackContent(
                        navController = navController,
                        homeViewModel = homeViewModel,
                        onOpenControlPanel = openProfilePanel,
                    )
                }
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.O)
@Composable
private fun HomeFallbackContent(
    navController: NavController,
    homeViewModel: HomeViewModel,
    onOpenControlPanel: () -> Unit,
) {
    LaunchedEffect(homeViewModel) { homeViewModel.ensureFallbackLoaded() }
    val albums by homeViewModel.albums.collectAsState()
    val artists by homeViewModel.artists.collectAsState()
    val albumsList = (albums as? Response.Success)?.data.orEmpty()
    val artistsList = (artists as? Response.Success)?.data.orEmpty()
    if (albumsList.isNotEmpty() || artistsList.isNotEmpty()) {
        SumUpHomeScreen(
            navController = navController,
            albums = albumsList,
            artists = artistsList,
            onOpenControlPanel = onOpenControlPanel,
        )
    } else if (albums is Response.Loading || artists is Response.Loading) {
        Loader()
    } else {
        CatalogUnavailable(Lang.format("Couldn't load {}", Lang.t("Home")), Modifier.fillMaxSize(), homeViewModel::refresh)
    }
}

private fun onHomeItemClick(navController: NavController, item: HomeItem) {
    when (item) {
        is HomeItem.Album -> navController.navigate(albumRoute(item.name, item.artists.ifBlank { item.subtitle }, id = item.id))
        is HomeItem.Artist -> navController.navigate(artistRoute(item.name, item.id))
        // Load the real playlist content by its Spotify id (daily mixes, etc).
        is HomeItem.Playlist ->
            if (item.id.isNotBlank()) navController.navigate(playlistRoute(item.id, item.name))
            else navController.navigate(albumRoute(item.name))
        HomeItem.LikedSongs -> navController.navigate(Routes.Liked.route)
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
    @Suppress("UNCHECKED_CAST")
    val sections = remember(feed.sections) { HomeLayout.sections(feed.sections) }
    val gridSection = remember(sections) { sections.firstOrNull()?.takeIf { it.title.isBlank() } }
    val carousels = remember(sections, gridSection) { if (gridSection != null) sections.drop(1) else sections }

    val listState = rememberLazyListState()
    val greeting = HomeLayout.greeting()
    val hasGreeting = !greeting.isNullOrEmpty()
    // With the greeting on, the avatar sits in the greeting row; it moves into the
    // pinned row once the greeting has scrolled away.
    val greetingGone by remember(listState, hasGreeting) {
        derivedStateOf { hasGreeting && listState.firstVisibleItemIndex > 0 }
    }
    // The pinned row and the status bar area show the glow behind them, so the feed passes
    // underneath without a band or a fade. Only observe scroll offset when no glow is provided.
    val glow = LocalHomeGlow.current
    val headerBackground = if (glow != null) {
        Modifier.glowSlice(glow.first, glow.second)
    } else {
        val scrolled by remember(listState) {
            derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 }
        }
        Modifier.background(if (scrolled) AppBackground else Color.Transparent)
    }

    val context = LocalContext.current
    com.music.spotui.home.HomeModules.init(context)
    val arrangement by com.music.spotui.home.HomeModules.state.collectAsState()
    val pinned = remember(gridSection, arrangement) { gridSection?.let { arrangement.pinned(it.items) }.orEmpty() }
    val suggestions = remember(gridSection, navController) { downloadSuggestions(navController, gridSection) }
    val openEditor = remember(context) { { com.music.spotui.vibes.Customize.open(context, "home-layout") } }

    Box(modifier = Modifier.fillMaxSize().customizePart(Part.LAYOUT)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(headerBackground)
                    .statusBarsPadding(),
            )
            if (arrangement.layout == com.music.spotui.home.HomeModules.Layout.MINIMAL) {
                MinimalHome(
                    navController = navController,
                    greeting = greeting,
                    pinned = pinned,
                    suggestions = suggestions,
                    onOpenControlPanel = onOpenControlPanel,
                    onCustomize = openEditor,
                )
            } else {
                HomeFeedList(
                    navController = navController,
                    listState = listState,
                    greeting = greeting,
                    headerBackground = headerBackground,
                    showHeaderAvatar = !hasGreeting || greetingGone ||
                        arrangement.shown.firstOrNull() != com.music.spotui.home.HomeModules.Module.GREETING,
                    pinned = pinned,
                    carousels = carousels,
                    arrangement = arrangement,
                    suggestions = suggestions,
                    onOpenControlPanel = onOpenControlPanel,
                    onCustomize = openEditor,
                )
            }
        }
    }
    DataSaverPrompt(suggestions)
}

/** The pinned playlists offered for download in the data sheet and the mobile data suggestion. */
private fun downloadSuggestions(navController: NavController, grid: HomeSection?): List<com.music.spotui.net.DownloadSuggestion> =
    grid?.items.orEmpty()
        .filterIsInstance<HomeItem.Playlist>()
        .filter { it.id.isNotBlank() }
        .take(4)
        .map { item -> com.music.spotui.net.DownloadSuggestion(item.name) { navController.navigate(playlistRoute(item.id, item.name)) } }

/**
 * Shows the Data saver suggestion once Home has been open for a few seconds on a metered
 * connection, at most twice and never within three weeks of the last answer (DataMode rules).
 */
@Composable
private fun DataSaverPrompt(suggestions: List<com.music.spotui.net.DownloadSuggestion>) {
    val context = LocalContext.current
    var show by remember { androidx.compose.runtime.mutableStateOf(false) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(4_000L)
        show = com.music.spotui.net.DataMode.shouldSuggest(context)
    }
    if (show) {
        com.music.spotui.net.DataSaverSuggestion(suggestions) { useSaver ->
            show = false
            com.music.spotui.net.DataMode.suggestionAnswered(context)
            if (useSaver) com.music.spotui.net.DataMode.set(context, com.music.spotui.net.DataMode.SAVER)
        }
    }
}

/**
 * The Minimal Home: the greeting row with the profile and data buttons, the pinned playlists as
 * pills, and the player filling the rest of the screen. Nothing scrolls and nothing else is shown.
 */
@Composable
private fun MinimalHome(
    navController: NavController,
    greeting: String?,
    pinned: List<HomeItem>,
    suggestions: List<com.music.spotui.net.DownloadSuggestion>,
    onOpenControlPanel: () -> Unit,
    onCustomize: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 6.dp),
        ) {
            HomeProfileButton(onOpenControlPanel = onOpenControlPanel)
            com.music.spotui.net.DataModeTag(suggestions, Modifier.padding(start = 10.dp))
            Text(
                text = greeting ?: com.music.spotui.stream.Lang.t("Home"),
                color = ZiroTextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
                    .combinedClickable(onClick = {}, onLongClick = onCustomize),
            )
            HomeEditButton(onCustomize, Modifier.padding(start = 6.dp))
        }
        if (pinned.isNotEmpty()) HomeShortcutGrid(navController, pinned)
        com.music.spotui.home.MinimalPlayer(
            navController = navController,
            modifier = Modifier.weight(1f).padding(bottom = bottomChromeInset(0.dp)),
        )
    }
}

/** A small round button with sliders that opens the Home layout editor. */
@Composable
private fun HomeEditButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(GridBackground)
            .semantics { contentDescription = com.music.spotui.stream.Lang.t("Customize Home") }
            .clickable(onClick = onClick),
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(16.dp)) {
            val w = size.width
            listOf(0.25f to 0.68f, 0.5f to 0.3f, 0.75f to 0.6f).forEach { (y, knob) ->
                drawLine(ZiroTextPrimary, androidx.compose.ui.geometry.Offset(0f, w * y), androidx.compose.ui.geometry.Offset(w, w * y), strokeWidth = w * 0.09f)
                drawCircle(ZiroTextPrimary, w * 0.13f, androidx.compose.ui.geometry.Offset(w * knob, w * y))
            }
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
    pinned: List<HomeItem>,
    carousels: List<HomeSection>,
    arrangement: com.music.spotui.home.HomeModules.Arrangement,
    suggestions: List<com.music.spotui.net.DownloadSuggestion>,
    onOpenControlPanel: () -> Unit,
    onCustomize: () -> Unit,
) {
    val context = LocalContext.current
    // The chosen filter chip. Music falls back to the regular feed when the account has no
    // Music chip of its own, since that feed holds only music rows.
    var facet by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(HomeFacet.ALL) }
    var musicFallback by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    // The Wrapped chip shows in the year-end weeks, or while the account's feed has one.
    val wrappedShown = remember { com.music.spotui.wrapped.WrappedSeason.inSeason(java.time.LocalDate.now()) } ||
        HomeFacets.hasChip(HomeFacet.WRAPPED)
    if (facet == HomeFacet.WRAPPED && !wrappedShown) facet = HomeFacet.ALL
    // The Wrapped page sits on the plain dark background: the Home glow fades out behind it and
    // back in on another filter. The first value is set before the first frame is drawn, so Home
    // reopened on Wrapped does not flash the glow, and changes are immediate while the phone saves
    // battery. The glow is restored when the feed leaves the screen.
    val glowFrame = LocalHomeGlow.current?.second
    val glowCovered = facet == HomeFacet.WRAPPED
    val glowStill = remember(context) { com.music.spotui.power.PowerMode.heatFloor(context) != com.music.spotui.cache.ThermalGuard.NONE }
    val glowFirst = remember { booleanArrayOf(true) }
    androidx.compose.runtime.SideEffect {
        if (glowFirst[0] && glowFrame != null) {
            glowFirst[0] = false
            glowFrame.shade = if (glowCovered) 1f else 0f
        }
    }
    androidx.compose.runtime.DisposableEffect(glowFrame) {
        onDispose { glowFrame?.shade = 0f }
    }
    LaunchedEffect(glowFrame, glowCovered) {
        val frame = glowFrame ?: return@LaunchedEffect
        val target = if (glowCovered) 1f else 0f
        if (glowStill || frame.shade == target) {
            frame.shade = target
            return@LaunchedEffect
        }
        androidx.compose.animation.core.animate(frame.shade, target, animationSpec = tween(300)) { value, _ -> frame.shade = value }
    }
    val showFeed = facet == HomeFacet.ALL ||
        (facet == HomeFacet.MUSIC && (musicFallback || !HomeFacets.hasChip(HomeFacet.MUSIC)))
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = bottomChromeInset()),
        flingBehavior = com.music.spotui.vibes.rememberStageFling(),
    ) {
        val shown = arrangement.shown
        val greetingFirst = shown.firstOrNull() == com.music.spotui.home.HomeModules.Module.GREETING
        if (!greeting.isNullOrEmpty() && greetingFirst) {
            item(key = "home-greeting") {
                GreetingSection(onOpenControlPanel = onOpenControlPanel, greeting = greeting, suggestions = suggestions)
            }
        } else {
            // Space above the filter row before the feed scrolls; it scrolls away
            // so the pinned row sits directly under the status bar.
            item(key = "home-top-gap") { Spacer(modifier = Modifier.height(18.dp)) }
        }
        stickyHeader(key = "home-filters") {
            HomeHeaderRow(
                selected = facet,
                wrappedShown = wrappedShown,
                onSelect = { chosen ->
                    if (chosen != facet) {
                        facet = chosen
                        if (chosen == HomeFacet.MUSIC) musicFallback = false
                    }
                },
                onOpenControlPanel = onOpenControlPanel,
                showAvatar = showHeaderAvatar,
                suggestions = suggestions,
                modifier = headerBackground,
            )
        }
        item(key = "home-update-notice", contentType = "update") {
            UpdateNoticeCard()
        }
        if (showFeed) {
            supportCard()
            // The blocks in the listener's order (Customize Home); hidden blocks are left out.
            shown.forEachIndexed { position, module ->
                when (module) {
                    com.music.spotui.home.HomeModules.Module.GREETING -> if (position > 0 && !greeting.isNullOrEmpty()) {
                        item(key = "home-greeting-inline", contentType = "greeting") {
                            Text(
                                text = greeting,
                                color = ZiroTextPrimary,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(16.dp, 14.dp, 16.dp, 4.dp),
                            )
                        }
                    }
                    com.music.spotui.home.HomeModules.Module.SHORTCUTS -> if (pinned.isNotEmpty()) {
                        item(key = "home-shortcuts", contentType = "shortcuts") {
                            HomeShortcutGrid(navController, pinned)
                        }
                    }
                    com.music.spotui.home.HomeModules.Module.NOW_PLAYING ->
                        item(key = "home-now-playing", contentType = "now-playing") {
                            com.music.spotui.home.NowPlayingCard(navController)
                        }
                    com.music.spotui.home.HomeModules.Module.NEW_RELEASES ->
                        item(key = "home-new-releases", contentType = "new-releases") {
                            HomeNewReleasesBlock(navController)
                        }
                    // Spotify's first row and the rest are separate blocks, so other blocks such
                    // as New releases can sit between them.
                    com.music.spotui.home.HomeModules.Module.SPOTIFY_TOP -> carousels.firstOrNull()?.let { section ->
                        item(key = "home-carousel-0-${section.title}", contentType = "carousel") {
                            HomeFeedSection(navController, section)
                        }
                    }
                    com.music.spotui.home.HomeModules.Module.SPOTIFY -> itemsIndexed(
                        items = if (carousels.size > 1) carousels.subList(1, carousels.size) else emptyList(),
                        key = { i, section -> "home-carousel-${i + 1}-${section.title}" },
                        contentType = { _, _ -> "carousel" },
                    ) { _, section ->
                        HomeFeedSection(navController, section)
                    }
                    com.music.spotui.home.HomeModules.Module.EXTENSIONS ->
                        item(key = "home-extension-blocks", contentType = "extensions") {
                            ExtensionHomeBlocksSection(navController)
                        }
                    com.music.spotui.home.HomeModules.Module.ORPHEON ->
                        item(key = "home-orpheon-sections", contentType = "orpheon") {
                            com.music.spotui.ui.extensions.OrpheonHomeSections(navController)
                        }
                }
            }
            item(key = "home-customize", contentType = "customize") {
                com.music.spotui.home.CustomizeHomeLink(onCustomize)
            }
        } else if (facet == HomeFacet.WRAPPED) {
            item(key = "home-wrapped", contentType = "wrapped") {
                com.music.spotui.wrapped.WrappedFeed(navController)
            }
        } else {
            item(key = "home-facet-${facet.name}", contentType = "facet") {
                HomeFacetFeed(navController, facet, onUnavailable = { musicFallback = true })
            }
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
    val glowStops = homeAmbienceStops()
    val glowBrush = remember(glowStops) { Brush.verticalGradient(*glowStops) }
    val glowFrame = remember { HomeGlowFrame() }
    val headerBackground = Modifier.glowSlice(glowStops, glowFrame)

    val filters = remember { listOf("All", "Songs", "Albums", "Artists") }
    var selectedFilter by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf("All") }

    Box(modifier = Modifier.fillMaxSize().glowFrame(glowFrame).background(glowBrush)) {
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
                flingBehavior = com.music.spotui.vibes.rememberStageFling(),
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
                        LocalChips(filters, selectedFilter, Modifier.weight(1f)) { selectedFilter = it }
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
                    if (snapshot.nothingFound) item {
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
                            LocalHomeCarousel(Lang.t("Recently added"), recent) { i, song ->
                                LocalHomeCard(song.title, Lang.name(song.artist), song.albumArtUri, false) {
                                    playLocalSongs(recent, i, playerViewModel, context)
                                }
                            }
                        }
                    }
                    if (selectedFilter == "Songs" && snapshot.songs.isNotEmpty()) {
                        localSectionCard("local-home-songs", Lang.t("All songs"), snapshot.songs, top = 14.dp, centred = true, countText = snapshot.songs.size.toString()) { i, song ->
                            LocalSongRow(song, navController, playerViewModel) { playLocalSongs(snapshot.songs, i, playerViewModel, context) }
                        }
                    }
                    if ((selectedFilter == "All" || selectedFilter == "Albums") && snapshot.albums.isNotEmpty()) {
                        if (selectedFilter == "Albums") {
                            localSectionCard("local-home-albums", Lang.t("Albums"), snapshot.albums, top = 8.dp, centred = true, countText = snapshot.albums.size.toString()) { _, album ->
                                LocalGroupRow(
                                    title = album.name,
                                    subtitle = Lang.name(Lang.format("{} · {}", album.artist, localCountLabel("{} songs", album.songs.size))),
                                    artUri = album.artUri,
                                    onClick = { navController.navigate(localAlbumRoute(album.id, album.name)) },
                                )
                            }
                        } else {
                            item {
                                LocalHomeCarousel(Lang.t("Albums"), snapshot.albums) { _, album ->
                                    LocalHomeCard(album.name, Lang.name(album.artist), album.artUri, false) {
                                        navController.navigate(localAlbumRoute(album.id, album.name))
                                    }
                                }
                            }
                        }
                    }
                    if ((selectedFilter == "All" || selectedFilter == "Artists") && snapshot.artists.isNotEmpty()) {
                        if (selectedFilter == "Artists") {
                            localSectionCard("local-home-artists", Lang.t("Artists"), snapshot.artists, top = 8.dp, centred = true, countText = snapshot.artists.size.toString()) { _, artist ->
                                val count = localCountLabel("{} songs", artist.songs.size)
                                LocalGroupRow(
                                    title = artist.name,
                                    subtitle = count,
                                    artUri = artist.artUri,
                                    circleArt = true,
                                    onClick = { navController.navigate(localArtistRoute(artist.name)) },
                                )
                            }
                        } else {
                            item {
                                LocalHomeCarousel(Lang.t("Artists"), snapshot.artists) { _, artist ->
                                    LocalHomeCard(artist.name, Lang.t("Artist"), artist.artUri, true) {
                                        navController.navigate(localArtistRoute(artist.name))
                                    }
                                }
                            }
                        }
                    }
                    item(key = "local-home-extension-blocks") {
                        ExtensionHomeBlocksSection(navController)
                    }
                    item(key = "local-home-orpheon-sections") {
                        com.music.spotui.ui.extensions.OrpheonHomeSections(navController)
                    }
                }
            }
        }
    }
}

@Composable
private fun <T> LocalHomeCarousel(title: String, items: List<T>, card: @Composable (Int, T) -> Unit) {
    Text(
        text = title,
        color = ZiroTextPrimary,
        fontSize = 21.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp),
    )
    LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp, 0.dp), flingBehavior = com.music.spotui.vibes.rememberStageFling()) {
        items(items.size) { i -> card(i, items[i]) }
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
                    .themedBackground(com.music.spotui.ui.theme.ZiroSurfaceRaised, LookUi.round(16f))
                    .clickable(enabled = !card.openUri.isNullOrBlank()) {
                        val open = card.openUri ?: return@clickable
                        val parts = open.split(':')
                        if (parts.size == 3 && parts[0] == "spotify") {
                            when (parts[1]) {
                                "playlist" -> navController.navigate(playlistRoute(parts[2], card.title))
                                "album" -> navController.navigate(albumRoute(card.title, card.subtitle, id = parts[2]))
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
                    .themedBackground(com.music.spotui.ui.theme.ZiroSurfaceRaised, LookUi.round(16f))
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
                                text = Lang.name(counted.title),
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
        modifier = modifier.size(34.dp).clip(CircleShape).themedBackground(GridBackground, CircleShape)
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

@Composable
private fun HomeSquareCard(
    title: String,
    subtitle: String,
    circle: Boolean,
    onClick: () -> Unit,
    artwork: @Composable () -> Unit,
) {
    Column(
        horizontalAlignment = if (circle) Alignment.CenterHorizontally else Alignment.Start,
        modifier = Modifier
            .width(homeCard().width)
            .padding(6.dp)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
    ) {
        artwork()
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = Lang.name(title),
            color = Color(ThemeStore.cardText(Color.White.value.toLong()).toULong()),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (circle) TextAlign.Center else TextAlign.Start,
        )
        Text(
            text = subtitle,
            color = Color(ThemeStore.cardText(Color(0xFFB3B3B3).value.toLong()).toULong()),
            fontSize = 11.sp,
            // The page's own 24 sp would set the two lines of a long subtitle far apart.
            lineHeight = 16.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = if (circle) TextAlign.Center else TextAlign.Start,
        )
    }
}

@Composable
private fun LocalHomeCard(
    title: String,
    subtitle: String,
    artUri: android.net.Uri?,
    circle: Boolean,
    onClick: () -> Unit,
) {
    HomeSquareCard(title, subtitle, circle, onClick) {
        LocalArtworkThumb(artUri = artUri, size = homeCard().cover, circleArt = circle)
    }
}

/** Spotify-style top row: profile avatar on the left (opens Settings, like the
 *  official app's profile drawer), then the filter pills — one single row. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HomeHeaderRow(
    selected: HomeFacet,
    wrappedShown: Boolean,
    onSelect: (HomeFacet) -> Unit,
    onOpenControlPanel: () -> Unit,
    showAvatar: Boolean,
    suggestions: List<com.music.spotui.net.DownloadSuggestion>,
    modifier: Modifier = Modifier,
) {
    // The chip bar keeps 8 dp above and below its chips, inside the area where its glows may
    // spill, so the row itself has no vertical padding.
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth(),
    ) {
        if (showAvatar) {
            HomeProfileButton(
                onOpenControlPanel = onOpenControlPanel,
                modifier = Modifier.padding(start = 16.dp),
            )
            // Data saver or Offline, beside the profile picture; nothing while online.
            com.music.spotui.net.DataModeTag(suggestions, Modifier.padding(start = 8.dp))
        }
        // Filter chips in the style chosen in Customize > Filter chips. Each one switches the feed
        // below to that kind of content (HomeFacets); a second tap on the chosen filter returns to
        // the whole feed. The bar is a plain scrolling Row, which avoids a nested SubcomposeLayout
        // inside the sticky header, and it fades out at the ends where more chips wait.
        val facets = remember(wrappedShown) { HomeFacet.entries.filter { it != HomeFacet.WRAPPED || wrappedShown } }
        val items = remember(facets) { com.music.spotui.home.filterChipItems(facets) }
        com.music.spotui.home.FilterChipBar(
            items = items,
            selected = facets.indexOf(selected),
            onSelect = { index ->
                val chip = facets[index]
                onSelect(if (chip == selected && chip != HomeFacet.ALL) HomeFacet.ALL else chip)
            },
            style = com.music.spotui.vibes.Vibes.current.chips,
            colors = com.music.spotui.home.ChipColors.theme(),
            modifier = Modifier.weight(1f).customizePart(Part.CHIPS),
        )
    }
}

/** The New releases block: the newest releases from followed artists, loaded once per Home load. */
@Composable
private fun HomeNewReleasesBlock(navController: NavController) {
    val homeViewModel: HomeViewModel = hiltViewModel()
    LaunchedEffect(homeViewModel) { homeViewModel.ensureNewReleases() }
    val albums by homeViewModel.albums.collectAsState()
    val list = (albums as? Response.Success)?.data.orEmpty()
    com.music.spotui.home.NewReleasesRow(navController, list)
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HomeProfileButton(onOpenControlPanel: () -> Unit, modifier: Modifier = Modifier) {
    // An account without a picture has an empty address, not a missing one; it shows the initial.
    val avatarUrl = ProfileCache.imageUrl?.takeIf { it.isNotBlank() }
    val initial = ProfileCache.name
        ?.trim()?.firstOrNull()?.uppercase() ?: "•"
    val issues by com.music.spotui.extensions.ExtensionIssues.dotIssues.collectAsState()
    // The yellow dot sits outside the clipped circle, at its upper right, while an extension needs
    // the listener; the profile panel's Extensions entry leads to it.
    Box(modifier) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .themedBackground(Color(0xFFE8622C))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onOpenControlPanel() },
    ) {
        // The initial is drawn under the picture, so it shows while the picture loads and when it
        // fails. The line box is trimmed to the font size, which puts the capital's middle at the
        // circle's middle instead of leaving room for descenders below it.
        Text(
            text = initial,
            color = Color.Black,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            style = androidx.compose.ui.text.TextStyle(
                lineHeight = 15.sp,
                platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
                lineHeightStyle = androidx.compose.ui.text.style.LineHeightStyle(
                    alignment = androidx.compose.ui.text.style.LineHeightStyle.Alignment.Center,
                    trim = androidx.compose.ui.text.style.LineHeightStyle.Trim.Both,
                ),
            ),
        )
        if (avatarUrl != null) {
            GlideImage(
                requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                model = avatarUrl,
                contentScale = ContentScale.Crop,
                contentDescription = Lang.t("Profile and controls"),
                modifier = Modifier.size(34.dp),
            )
        }
    }
    if (issues.isNotEmpty()) {
        com.music.spotui.ui.components.AttentionDot(
            modifier = Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-2).dp),
            size = 12.dp,
            ring = ZiroBackground,
        )
    }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
internal fun HomeShortcutGrid(navController: NavController, items: List<HomeItem>) {
    val style = PageStyles.current.shortcuts
    val shape = when (style) {
        ShortcutStyle.TILES -> LookUi.round(4f)
        ShortcutStyle.PILLS -> CircleShape
        ShortcutStyle.OUTLINE -> LookUi.round(9f)
        ShortcutStyle.PLAIN -> androidx.compose.ui.graphics.RectangleShape
    }
    // Pills and outlined tiles hold their cover a little away from the edge.
    val inset = if (style == ShortcutStyle.PILLS || style == ShortcutStyle.OUTLINE) 5.dp else 0.dp
    val cover = Modifier.padding(inset).size(48.dp - inset * 2).clip(
        when (style) {
            ShortcutStyle.TILES -> androidx.compose.ui.graphics.RectangleShape
            ShortcutStyle.PILLS -> CircleShape
            ShortcutStyle.OUTLINE, ShortcutStyle.PLAIN -> LookUi.round(6f)
        },
    )
    val columns = columnsOnPage(2, atMost = 4)
    Column(modifier = Modifier.padding(8.dp, 4.dp)) {
        items.chunked(columns).forEach { rowItems ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp, 4.dp),
            ) {
                rowItems.forEach { item ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(shape)
                            .let {
                                when (style) {
                                    // Glass and outlined tiles draw their edge along this shape.
                                    ShortcutStyle.TILES, ShortcutStyle.PILLS -> it.themedBackground(GridBackground, shape)
                                    ShortcutStyle.OUTLINE -> it.border(1.dp, ZiroTextSecondary.copy(alpha = 0.45f), shape)
                                    ShortcutStyle.PLAIN -> it
                                }
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { onHomeItemClick(navController, item) },
                    ) {
                        if (item == HomeItem.LikedSongs) {
                            com.music.spotui.ui.components.LikedSongsCover(cover, heart = 20.dp)
                        } else if (item.imageUrl.isNotBlank()) {
                            com.music.spotui.ui.components.ResilientArtworkImage(
                                url = item.imageUrl,
                                modifier = cover,
                                highRes = false,
                                compact = true,
                                contentDescription = "",
                            )
                        } else {
                            androidx.compose.foundation.Image(
                                painter = painterResource(R.drawable.widget_placeholder),
                                contentDescription = "",
                                contentScale = ContentScale.Crop,
                                modifier = cover,
                            )
                        }
                        val titleSize = TextFit.homeTile()
                        Text(
                            text = Lang.name(item.name),
                            color = ZiroTextPrimary,
                            fontSize = titleSize.sp,
                            lineHeight = (titleSize * 1.18f).sp,
                            fontWeight = FontWeight.Bold,
                            overflow = TextOverflow.Ellipsis,
                            maxLines = 2,
                            modifier = Modifier.padding(8.dp, 4.dp),
                        )
                    }
                }
                repeat(columns - rowItems.size) { Spacer(modifier = Modifier.weight(1f)) }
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
    LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp, 0.dp), flingBehavior = com.music.spotui.vibes.rememberStageFling()) {
        itemsIndexed(
            items = section.items,
            key = { i, item ->
                val itemId = when (item) {
                    is HomeItem.Artist -> item.id
                    is HomeItem.Playlist -> item.id
                    is HomeItem.Album, HomeItem.LikedSongs -> item.name
                }
                "${i}_${itemId.ifBlank { item.name }}"
            },
            contentType = { _, item -> if (item is HomeItem.Artist) "artist" else "card" },
        ) { _, item ->
            HomeFeedCard(item) { onHomeItemClick(navController, item) }
        }
    }
}

@Composable
private fun HomeFeedCard(item: HomeItem, onClick: () -> Unit) {
    val isArtist = item is HomeItem.Artist
    val subtitle = when (item) {
        is HomeItem.Album -> item.subtitle
        is HomeItem.Playlist -> item.subtitle
        is HomeItem.Artist -> "Artist"
        HomeItem.LikedSongs -> "Playlist"
    }
    val card = homeCard()
    val artMod = Modifier.size(card.cover).clip(if (isArtist) CircleShape else PageStyles.current.homeCovers.outline(8f))
    HomeSquareCard(item.name, subtitle, isArtist, onClick) {
        if (item == HomeItem.LikedSongs) {
            com.music.spotui.ui.components.LikedSongsCover(artMod, heart = card.cover * 0.4f)
        } else if (item.imageUrl.isNotBlank()) {
            com.music.spotui.ui.components.ResilientArtworkImage(
                url = item.imageUrl,
                modifier = artMod,
                highRes = false,
                compact = !card.large,
                contentDescription = "",
            )
        } else {
            Image(
                painter = painterResource(R.drawable.widget_placeholder),
                contentDescription = "",
                contentScale = ContentScale.Crop,
                modifier = artMod,
            )
        }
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
    suggestions: List<com.music.spotui.net.DownloadSuggestion> = emptyList(),
) {
    val greetingColour = colourOnGlow()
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
                color = greetingColour,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            )
            // The fallback screen passes an empty greeting; the real feed has its
            // own time-of-day greeting and shows no subtitle.
            if (greeting.isEmpty()) {
                Text(
                    text = "Have a Nice Day",
                    style = MaterialTheme.typography.bodyMedium,
                    color = greetingColour,
                    fontSize = 13.sp
                )
            }
        }
        // Data saver or Offline, beside the profile picture; nothing while online.
        com.music.spotui.net.DataModeTag(suggestions, Modifier.padding(end = 10.dp))
        HomeProfileButton(onOpenControlPanel = onOpenControlPanel)
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun HomePlaylistGrid(navController: NavController, albums: List<AlbumsModel>) {
    // Use up to 8 albums, but don't assume there are at least 8 (rate-limited /
    // small feeds can return fewer) — that previously caused IndexOutOfBounds.
    val gridAlbums = albums.take(8)

    val chunkedAlbums = gridAlbums.chunked(columnsOnPage(2, atMost = 4))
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
                        modifier = Modifier
                            .padding(2.dp)
                            .clip(LookUi.round(5f))
                            .themedBackground(GridBackground, LookUi.round(5f))
                            .width(180.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                val albumModel = chunkedAlbums[it][album]
                                navController.navigate(albumRoute(albumModel.name, albumModel.artists, id = albumModel.spotifyId))
                            }
                    ) {
                        GlideImage(modifier = Modifier
                            .size(55.dp),
                            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                            contentScale = ContentScale.Crop,
                            model = chunkedAlbums[it][album].coverUri,
                            loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                            failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                            contentDescription = Lang.t("Profile"))
                        Text(modifier = Modifier.padding(5.dp),
                            text = Lang.name(chunkedAlbums[it][album].name),
                            style = MaterialTheme.typography.bodyMedium,
                            color = ZiroTextPrimary,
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
private fun <T> HomeFallbackRow(
    heading: String,
    headingSize: androidx.compose.ui.unit.TextUnit,
    cardHeight: androidx.compose.ui.unit.Dp,
    items: List<T>,
    coverOf: (T) -> String,
    onClick: (T) -> Unit,
    caption: @Composable (T) -> Unit,
) {
    Text(heading, color = ZiroTextPrimary, fontSize = headingSize, fontWeight = FontWeight.Bold, modifier = Modifier.padding(20.dp, 10.dp, 0.dp, 0.dp))
    LazyRow(modifier = Modifier.padding(6.dp), flingBehavior = com.music.spotui.vibes.rememberStageFling()) {
        items(items.size) { i ->
            val entry = items[i]
            Box(
                modifier = Modifier
                    .padding(10.dp)
                    .width(150.dp)
                    .height(cardHeight)
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick(entry) },
            ) {
                Column(horizontalAlignment = Alignment.Start) {
                    GlideImage(
                        modifier = Modifier.size(150.dp),
                        requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                        contentScale = ContentScale.Crop,
                        model = coverOf(entry),
                        loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                        failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
                        contentDescription = Lang.t("Albums"),
                    )
                    caption(entry)
                }
            }
        }
    }
}

@Composable
fun HomeAlbums(album: List<AlbumsModel>, navController: NavController) {
    HomeFallbackRow(
        heading = Lang.t("Albums"),
        headingSize = 22.sp,
        cardHeight = 195.dp,
        items = album.reversed().dropLast(1),
        coverOf = { it.coverUri },
        onClick = { navController.navigate(albumRoute(it.name, it.artists, id = it.spotifyId)) },
    ) { item ->
        Text(Lang.name(item.name), fontSize = 13.sp, textAlign = TextAlign.Center, color = ZiroTextPrimary, fontWeight = FontWeight.Bold)
        Text(Lang.name(item.artists), fontSize = 12.sp, textAlign = TextAlign.Center, color = Color.LightGray)
    }
}

@Composable
fun HomeArtists(artists: List<ArtistsModel>, navController: NavController) {
    HomeFallbackRow(
        heading = Lang.t("Best of Artists"),
        headingSize = 23.sp,
        cardHeight = 200.dp,
        items = artists,
        coverOf = { it.coverUri },
        onClick = { navController.navigate(artistRoute(it.name, it.id)) },
    ) { artist ->
        Text(Lang.format("This is {}", artist.name), modifier = Modifier.padding(2.dp), color = Color.LightGray, fontSize = 11.sp)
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
        text = Lang.t("Discover"),
        color = ZiroTextPrimary,
        fontSize = 22.sp,
        fontWeight = FontWeight.Bold)
    Column(
        modifier = Modifier.insidePage().padding(0.dp, 10.dp, 0.dp, 50.dp)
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
                       navController.navigate(albumRoute(albums[album].name, albums[album].artists, id = albums[album].spotifyId))
                    }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                ) {
                    GlideImage(
                        modifier = Modifier.fillMaxSize(),
                        requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                        model = albums[album].coverUri,
                        contentDescription = Lang.t("artists"),
                        loading = placeholder(com.music.spotui.ui.components.artworkSkeleton()),
                        failure = placeholder(com.music.spotui.ui.components.ArtworkSkeleton.failed),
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
                            text = Lang.format("Album : {}", albums[album].name),
                            style = TextStyle(color = ZiroTextPrimary, fontSize = 20.sp),
                            textAlign = TextAlign.Center
                        )

                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(100.dp))
    }
}
