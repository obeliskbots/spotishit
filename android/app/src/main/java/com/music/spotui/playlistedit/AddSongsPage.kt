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

package com.music.spotui.playlistedit

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.music.spotui.additions.EngineSearch
import com.music.spotui.additions.PhoneMusic
import com.music.spotui.additions.Replacements
import com.music.spotui.di.SongPlayer
import com.music.spotui.local.LocalPermissionCard
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.CoversWindowsBelow
import com.music.spotui.ui.components.GlassArea
import com.music.spotui.ui.components.glassArea
import com.music.spotui.ui.components.glassBackdrop
import com.music.spotui.ui.components.glassPane
import com.music.spotui.ui.components.glassTint
import com.music.spotui.ui.components.rememberGlassArea
import com.music.spotui.ui.components.rememberGlassBackdrop
import com.music.spotui.ui.create.EdgeToEdgeWindow
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.window.insideWindow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The lists the Add to this playlist page offers while its search field is empty. */
internal enum class AddSource(val label: String) {
    /** Catalog suggestions drawn from the playlist's own songs. */
    SONGS("Songs"),

    /** The lists of the listener's extensions and the music on this phone. */
    EXTENSIONS("Extensions"),

    /** The listener's most recent liked songs. */
    LIKED("From your Liked Songs"),

    /** The account's top songs of the last months. */
    MOST_PLAYED("Most played"),

    /** The songs played most recently on this device. */
    RECENT("Recently played"),
}

/**
 * Full-screen page that adds songs to a playlist, laid out like the official app's: a bar with a
 * back arrow, chips for suggested songs, extensions, liked songs, most played and recently played
 * songs, a list below them where each song plays at a tap and is added with the mark at its end, and a
 * search field, a pane of glass that floats over the end of the list. Typing searches the catalog and replaces the list with the results; the chips then name the engines that can be
 * searched instead ([EngineSearch]). Leaving the page reloads the playlist and reports how many
 * songs were added.
 *
 * "Extensions" opens into one chip for each extension ([SourceChips]). The chosen one shows its own
 * lists and songs ([ExtensionShelf]), and typing then searches it alone.
 *
 * Opened for a song that Spotify no longer plays ([PlaylistEdit.Target.gone]), the page starts
 * with a search for it, and the song that is added takes its place and closes the page.
 */
@Composable
internal fun AddSongsPage(target: PlaylistEdit.Target, engines: EngineSearch = remember { EngineSearch(target.gone) }) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    var query by remember { mutableStateOf(target.gone?.let(Replacements::searchText).orEmpty()) }
    val searching = query.isNotBlank()
    var source by remember { mutableStateOf(AddSource.SONGS) }
    val phoneReadable = rememberPhoneReadable()
    // The song that the note about songs outside Spotify is shown for.
    var noted by remember { mutableStateOf<AddCandidate?>(null) }
    val lists = remember(target) { AddLists(context, target) }
    val added = rememberAddedSongs(target)
    val search = remember(target) { AddSearch(scope, engines, lists) }
    val browsers = remember { HashMap<String, ExtensionBrowser>() }
    val browser = engines.extension?.let { engine -> browsers.getOrPut(engine.id) { ExtensionBrowser(engine) } }
    val appear = remember { Animatable(0f) }
    LaunchedEffect(Unit) { appear.animateTo(1f, tween(100, easing = LinearEasing)) }
    // The search field takes focus and the keyboard opens as the page appears, unless the page
    // opens with the songs found for a removed one.
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (target.gone != null) return@LaunchedEffect
        delay(120)
        runCatching { searchFocus.requestFocus() }
        keyboard?.show()
    }
    ReadAddLists(lists, source, searching, added)
    SearchWhileTyping(search, engines, query, phoneReadable)

    var leaving by remember { mutableStateOf(false) }
    fun finish() {
        if (leaving) return
        leaving = true
        keyboard?.hide()
        // Songs whose request is still under way count as added: their rows already show.
        if (added.any) PlaylistEdit.addsDone(context, target)
        // Leaving cuts straight back to the playlist, as in the official app.
        PlaylistEdit.closeAdd()
    }

    fun choose(entry: AddSource) {
        source = entry
        engines.extensionsOpen = entry == AddSource.EXTENSIONS
    }

    fun toggle(song: AddCandidate) {
        when (added.stateOf(song)) {
            // The row says "In this playlist" under its title.
            AddState.IN_PLAYLIST -> Unit
            // A second tap takes the song back out, as in the official app.
            AddState.ADDED -> added.remove(song)
            AddState.NEW -> {
                added.add(song)
                when {
                    OutsideSongNote.due(context, song) -> {
                        OutsideSongNote.setShown(context)
                        keyboard?.hide()
                        noted = song
                    }
                    target.gone != null -> finish()
                    !searching && source == AddSource.SONGS && !PlaylistEdit.isLiked(target) -> scope.launch { lists.suggestAround(song, added) }
                }
            }
        }
    }

    Dialog(
        onDismissRequest = { finish() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = true)
        CoversWindowsBelow()
        QuietDialogWindow()
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val backdrop = rememberGlassBackdrop()
        BackHandler(enabled = source == AddSource.EXTENSIONS) {
            if (browser != null && browser.inList && !searching) browser.back() else choose(AddSource.SONGS)
        }
        // The page background appears at once and its content fades in over it.
        Box(
            Modifier
                .fillMaxSize()
                .background(AppBackground)
                .graphicsLayer { alpha = appear.value },
        ) {
            Column(Modifier.fillMaxSize().insideWindow()) {
                EditPageTopBar(title = Lang.t(if (PlaylistEdit.isLiked(target)) "Add to Liked Songs" else "Add to this playlist"), onBack = { finish() })
                SearchProgressLine(running = searching && search.isBusy(query))
                Box(Modifier.weight(1f).fillMaxWidth().imePadding()) {
                    val engineChips = searching && !engines.extensionsOpen
                    val chips = !engineChips || engines.chips.isNotEmpty()
                    val top = animateDpAsState(if (chips) chipsHeight() else 0.dp, tween(CHIPS_MS), label = "chips height")
                    val padding = remember(navBottom) { PaddingValues(bottom = navBottom + 72.dp) }
                    val shown = (browser?.engine?.id ?: if (searching) engines.chosen else source.name) + if (searching) ":search" else ""
                    // Each list keeps its own scroll position object, so switching starts at the top.
                    Box(Modifier.fillMaxSize().glassBackdrop(backdrop).startsAt(top)) {
                        key(shown) {
                            when {
                                browser?.engine?.id == PhoneMusic.ID && !phoneReadable -> LocalPermissionCard(Modifier.padding(padding))
                                searching -> FoundSongs(search, query, padding, browser, marked = engineChips && engines.chosen == EngineSearch.ALL, added, ::toggle)
                                browser != null -> ExtensionShelf(browser, padding, added::stateOf, ::toggle)
                                else -> OfferedSongs(lists, source, padding, added, ::toggle)
                            }
                        }
                    }
                    // The chips stand above the list and are read out before it.
                    val first = Modifier.semantics {
                        isTraversalGroup = true
                        traversalIndex = -1f
                    }
                    androidx.compose.animation.AnimatedVisibility(chips, first, enter = fadeIn(tween(160)), exit = fadeOut(tween(90))) {
                        if (engineChips && engines.chips.isNotEmpty()) {
                            EngineChips(engines)
                        } else {
                            // Liked Songs offers no list of its own songs to add to itself.
                            val sources = if (PlaylistEdit.isLiked(target)) AddSource.entries - AddSource.LIKED else AddSource.entries
                            SourceChips(sources, source, ::choose, engines)
                        }
                    }
                }
            }
            // The field floats over the list as a pane of glass, with no strip behind it.
            AddSearchField(
                focusRequester = searchFocus,
                query = query,
                onChange = { query = it },
                onSearch = { keyboard?.hide() },
                glass = rememberGlassArea(backdrop),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
            )
        }
        noted?.let { song ->
            OutsideSongSheet(song) {
                noted = null
                if (target.gone != null) finish()
            }
        }
    }
}

/** What the [search] finds for [query]; [marked] rows show which engine each song is from. */
@Composable
private fun FoundSongs(search: AddSearch, query: String, padding: PaddingValues, browser: ExtensionBrowser?, marked: Boolean, added: AddedSongs, onAdd: (AddCandidate) -> Unit) = SongListing(
    listing = search.listing(query),
    padding = padding,
    empty = Lang.format("No songs found for “{}”", query.trim()),
    failed = Lang.t("Couldn't search. Check your connection and try again."),
    onRetry = { search.retry(query) },
    stateOf = added::stateOf,
    onAdd = onAdd,
    scroll = browser?.found ?: rememberLazyListState(),
    placeholders = true,
    animated = false,
    marked = marked,
)

/** The songs of the list that [source] names. */
@Composable
private fun OfferedSongs(lists: AddLists, source: AddSource, padding: PaddingValues, added: AddedSongs, onAdd: (AddCandidate) -> Unit) {
    val list = when (source) {
        AddSource.LIKED -> lists.liked
        AddSource.MOST_PLAYED -> lists.mostPlayed
        AddSource.RECENT -> lists.recent
        // The extensions have a shelf of their own, once they are known.
        AddSource.EXTENSIONS -> return
        AddSource.SONGS -> lists.suggestions
    }
    SongListing(
        listing = list.shown,
        padding = padding,
        empty = Lang.t(
            when (source) {
                AddSource.LIKED -> "Songs you like appear here."
                AddSource.MOST_PLAYED, AddSource.RECENT -> "Songs you play appear here."
                else -> if (added.inPlaylist.isEmpty() && added.confirmed.isEmpty()) {
                    "Search for songs to start this playlist."
                } else {
                    "No suggestions right now. Search for songs to add."
                }
            },
        ),
        failed = Lang.t(
            when (source) {
                AddSource.LIKED -> "Couldn't load your Liked Songs. Check your connection and try again."
                AddSource.MOST_PLAYED -> "Check your connection and try again."
                AddSource.RECENT -> "Couldn't load recently played songs. Check your connection and try again."
                else -> "Couldn't load suggestions. Check your connection and try again."
            },
        ),
        onRetry = { list.attempt++ },
        stateOf = added::stateOf,
        onAdd = onAdd,
        footer = if (source == AddSource.SONGS) Lang.t("Refresh") to { list.attempt++ } else null,
    )
}

/** Lays the content out from [top] to the end of its room and draws nothing above. A change of [top] composes nothing again. */
private fun Modifier.startsAt(top: State<Dp>): Modifier = this
    .layout { content, room ->
        val above = top.value.roundToPx()
        val placed = content.measure(room.offset(vertical = -above))
        layout(placed.width, placed.height + above) { placed.place(0, above) }
    }
    .clipToBounds()

/**
 * The search field floating at the bottom of the Add to this playlist page: a pill of [glass]
 * with a magnifier, the hint "What would you like to add?" and a clear control
 * while text is entered.
 */
@Composable
private fun AddSearchField(
    focusRequester: FocusRequester,
    query: String,
    onChange: (String) -> Unit,
    onSearch: () -> Unit,
    glass: GlassArea,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .height(50.dp)
            .glassArea(glass)
            .glassPane(glass, RoundedCornerShape(50), elevation = 18.dp) { glassTint() }
            .padding(start = 16.dp, end = 4.dp),
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(20.dp))
        BasicTextField(
            value = query,
            onValueChange = { if (it.length <= maxOf(120, query.length)) onChange(it) },
            singleLine = true,
            cursorBrush = SolidColor(ZiroTextPrimary),
            textStyle = TextStyle(color = ZiroTextPrimary, fontFamily = AppSans, fontSize = 16.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch() }),
            modifier = Modifier.weight(1f).padding(start = 10.dp, end = 6.dp).focusRequester(focusRequester),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(
                            Lang.t("What would you like to add?"),
                            color = ZiroTextPrimary.copy(alpha = 0.78f),
                            fontSize = 16.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            },
        )
        if (query.isNotEmpty()) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).clickable { onChange("") },
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Close, contentDescription = Lang.t("Clear"), tint = ZiroTextSecondary, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** The songs of a [listing]; [marked] rows show which engine each song is from. */
@Composable
private fun SongListing(
    listing: Listing,
    padding: PaddingValues,
    empty: String,
    failed: String,
    onRetry: () -> Unit,
    stateOf: (AddCandidate) -> AddState,
    onAdd: (AddCandidate) -> Unit,
    scroll: LazyListState = rememberLazyListState(),
    footer: Pair<String, () -> Unit>? = null,
    placeholders: Boolean = false,
    animated: Boolean = true,
    marked: Boolean = false,
) {
    val context = LocalContext.current
    val player = remember { SongPlayer.currentState() }
    LazyColumn(Modifier.fillMaxSize(), scroll, padding) {
        when (listing) {
            Listing.Loading -> if (placeholders) {
                // Grey rows in the shape of song rows, as the Search page shows while it reads.
                items(6, key = { "placeholder$it" }) { PlaceholderRow() }
            } else {
                item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                    }
                }
            }
            Listing.Failed -> item(key = "failed") { Message(failed, Lang.t("Try again"), onRetry) }
            is Listing.Ready -> if (listing.songs.isEmpty()) {
                item(key = "empty") { Message(empty, null, null) }
            } else {
                items(listing.songs, key = { it.id }) { song ->
                    // Songs added under a song slide in rather than appear at once; search
                    // results change with each key and are shown without movement.
                    Box(if (animated) Modifier.animateItem(fadeInSpec = tween(180), fadeOutSpec = null) else Modifier) {
                        CandidateRow(
                            song = song,
                            state = stateOf(song),
                            marked = marked,
                            player = player,
                            onPlay = { playCandidate(context, song, listing.songs) },
                            onAdd = { onAdd(song) },
                        )
                    }
                }
                if (footer != null) {
                    item(key = "footer") {
                        Box(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                            OutlinePill(footer.first, footer.second)
                        }
                    }
                }
            }
        }
    }
}

/**
 * A 2 dp line under the page's bar while a search is read: a segment a third of the width sweeps
 * across in 1.1 s, in the highlight colour, as on the Search page. The space stays when idle, so
 * the list does not move when the line starts or stops.
 */
@Composable
private fun SearchProgressLine(running: Boolean) {
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        if (!running) return@Box
        val sweep by rememberInfiniteTransition(label = "searchLine").animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
            label = "searchLineSweep",
        )
        val color = ZiroRed
        Canvas(Modifier.fillMaxSize()) {
            val span = size.width * 0.32f
            val x = -span + (size.width + span) * sweep
            val left = x.coerceAtLeast(0f)
            val right = (x + span).coerceAtMost(size.width)
            if (right > left) {
                drawRoundRect(
                    color,
                    topLeft = Offset(left, 0f),
                    size = Size(right - left, size.height),
                    cornerRadius = CornerRadius(size.height / 2f),
                )
            }
        }
    }
}
