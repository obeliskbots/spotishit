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

@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi::class,
)

@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.music.spotui.ui.screens

import com.music.spotui.update.RefreshCatalogOnConnectionChange

import com.music.spotui.ui.navigation.bottomChromeInset
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.R
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.preferences.getLibrarySortOrder
import com.music.spotui.data.preferences.getLibraryCustomOrder
import com.music.spotui.data.preferences.isLibraryGridView
import com.music.spotui.data.preferences.isLibraryPlaylistFilterActive
import com.music.spotui.data.preferences.setLibraryGridView
import com.music.spotui.data.preferences.setLibraryCustomOrder
import com.music.spotui.data.preferences.setLibraryPlaylistFilterActive
import com.music.spotui.data.preferences.setLibrarySortOrder
import com.music.spotui.desk.Desk
import com.music.spotui.dj.DjUi
import com.music.spotui.local.LocalGroupRow
import com.music.spotui.local.LocalGroupRowDivider
import com.music.spotui.local.LocalGroupSectionHeader
import com.music.spotui.local.LocalGroupSheet
import com.music.spotui.local.LocalGroupedCard
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.local.LocalPermissionCard
import com.music.spotui.local.LocalSong
import com.music.spotui.local.LocalSongRow
import com.music.spotui.local.playLocalSongs
import com.music.spotui.modes.AppModes
import com.music.spotui.play.TextFit
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroOutline
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroSurfaceSoft
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.LibraryViewModel
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

private val LibraryCrimson = Color(0xFF20262B)
private val LibraryDeepCrimson = Color(0xFF111618)
private val LibraryListArtworkSize = 56.dp

/**
 * The "Your Library" screen: header, filter chips, sort bar and the saved
 * playlists, albums, artists and shortcuts of the signed-in account.
 *
 * [onOpenProfilePanel] is supplied by the host so the account button can open
 * the shared profile panel; the callback it receives refreshes the library.
 */
@Composable
fun LibraryScreen(
    navController: NavController,
    onOpenProfilePanel: (AccountModel, () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val modes by AppModes.state.collectAsState()
    LaunchedEffect(context) { AppModes.ensure(context) }

    if (!modes.spotify) {
        LocalLibraryScreen(navController = navController)
        return
    }

    val viewModel: LibraryViewModel = hiltViewModel()
    val entriesResponse by viewModel.entries.collectAsState()
    val accountResponse by viewModel.account.collectAsState()
    val artists by viewModel.followedArtists.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) { viewModel.refreshIfStale() }
    RefreshCatalogOnConnectionChange(viewModel::refresh)

    var sortSheetOpen by rememberSaveable { mutableStateOf(false) }
    var customOrder by remember { mutableStateOf(getLibraryCustomOrder(context)) }
    var initialOrder by remember { mutableStateOf<List<String>>(emptyList()) }
    var draftOrder by remember { mutableStateOf<List<String>?>(null) }
    val editing = draftOrder != null
    BackHandler(enabled = editing) { draftOrder = null }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var filterName by rememberSaveable {
        mutableStateOf(if (isLibraryPlaylistFilterActive(context)) "PLAYLISTS" else "ALL")
    }
    var ownerName by rememberSaveable { mutableStateOf("ALL") }
    var sortName by rememberSaveable { mutableStateOf(getLibrarySortOrder(context)) }
    var grid by rememberSaveable { mutableStateOf(isLibraryGridView(context)) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val filter = LibraryFilter.valueOf(filterName)
    val owner = PlaylistOwnerFilter.valueOf(ownerName)
    val sortOrder = LibrarySortOrder.entries.firstOrNull { it.name == sortName } ?: LibrarySortOrder.RECENTS
    val entries = (entriesResponse as? Response.Success<List<LibraryEntry>>)?.data.orEmpty()
    val account = (accountResponse as? Response.Success<AccountModel>)?.data ?: AccountModel()
    LibraryPins.ensure(context)
    val unpinnedKey = LibraryPins.unpinned
    val pinnedKey = LibraryPins.pinned
    val defaultItems = remember(entries, artists, filter, query, sortOrder, owner, account.name, unpinnedKey, pinnedKey) {
        buildLibraryUiItems(entries, artists, filter, query, sortOrder, owner, account.name)
    }
    val order = draftOrder ?: if (sortOrder == LibrarySortOrder.CUSTOM) customOrder else emptyList()
    val items = remember(defaultItems, order) { orderLibraryItems(defaultItems, order) }
    val pinnedCount = items.count { isPinnedItem(it) }
    val visibleItems = if (LibraryPins.folded) items.filterNot(::isPinnedItem) else items
    val pinnedHeader: (@Composable () -> Unit)? = if (pinnedCount > 0) {
        {
            PinnedGroupHeader(
                count = pinnedCount,
                folded = LibraryPins.folded,
                onToggle = { LibraryPins.toggleFolded(context) },
            )
        }
    } else {
        null
    }
    // Long-press menu of a row: share, edit, pin, delete or remove.
    var menuItem by remember { mutableStateOf<LibraryUiItem?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val actionScope = androidx.compose.runtime.rememberCoroutineScope()
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val openMenu: (LibraryUiItem) -> Unit = {
        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        menuItem = it
    }
    menuItem?.let { item ->
        LibraryItemSheet(
            item = item,
            accountName = account.name,
            viewModel = viewModel,
            navController = navController,
            scope = actionScope,
            onMessage = { feedback = it },
            onReorder = {
                menuItem = null
                keyboard?.hide()
                val allItems = if (filter == LibraryFilter.ALL && query.isBlank()) {
                    defaultItems
                } else {
                    buildLibraryUiItems(entries, artists, LibraryFilter.ALL, "", sortOrder)
                }
                initialOrder = (order + allItems.map { it.stableKey }).distinct()
                draftOrder = initialOrder
            },
            onDismiss = { menuItem = null },
        )
    }

    LaunchedEffect(feedback) {
        feedback?.let {
            snackbarHostState.showSnackbar(it)
            feedback = null
        }
    }

    // Reload the list after the create flow adds a playlist.
    val createRevision = com.music.spotui.ui.create.CreateFlow.revision
    LaunchedEffect(createRevision) {
        if (createRevision > 0) viewModel.refresh()
    }

    if (sortSheetOpen) {
        LibrarySortSheet(
            sortOrder = sortOrder,
            hasCustomOrder = customOrder.isNotEmpty(),
            grid = grid,
            onSortSelected = {
                sortName = it.name
                setLibrarySortOrder(context, it.name)
                sortSheetOpen = false
            },
            onGridChange = {
                grid = it
                setLibraryGridView(context, it)
            },
            onDismiss = { sortSheetOpen = false },
        )
    }

    Box(
        LookUi.bgd(
            Modifier.fillMaxSize(),
            Color(AppBackground.toArgb()).value.toLong(),
            null,
            2,
            null,
        ),
    ) {
        LibraryAmbientBackdrop()
        Column(Desk.noStatusBarsPadding(Modifier.fillMaxSize()) as Modifier) {
            LibraryHeader(
                account = account,
                searchActive = searchActive,
                query = query,
                onQueryChange = { query = it },
                onOpenSearch = { searchActive = true },
                onCloseSearch = {
                    searchActive = false
                    query = ""
                },
                onOpenAccount = {
                    onOpenProfilePanel(account) {
                        viewModel.refresh()
                        feedback = "Refreshing your library"
                    }
                },
                onCreatePlaylist = {
                    com.music.spotui.ui.create.CreateFlow.openMenu(
                        entries.filter { it.isPlaylist }.map { it.name },
                    )
                },
            )
            AnimatedVisibility(
                visible = !searchActive,
                enter = fadeIn(tween(220)) + expandVertically(tween(300)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(220)),
            ) {
                LibraryFilterRow(
                    filter = filter,
                    ownerFilter = owner,
                    showLocalChip = modes.local,
                    onFilterSelected = {
                        filterName = if (it == filter) "ALL" else it.name
                        setLibraryPlaylistFilterActive(context, filterName == "PLAYLISTS")
                        ownerName = "ALL"
                    },
                    onOwnerSelected = {
                        ownerName = if (it == owner) "ALL" else it.name
                    },
                    onClearFilter = {
                        filterName = "ALL"
                        setLibraryPlaylistFilterActive(context, false)
                        ownerName = "ALL"
                    },
                )
            }
            if (editing) {
                LibraryOrderBar(
                    onRestoreDefault = {
                        customOrder = emptyList()
                        sortName = LibrarySortOrder.RECENTS.name
                        setLibraryCustomOrder(context, emptyList())
                        draftOrder = null
                    },
                    onDone = {
                        val edited = draftOrder
                        if (edited != null && edited != initialOrder) {
                            customOrder = edited
                            sortName = LibrarySortOrder.CUSTOM.name
                            setLibraryCustomOrder(context, edited)
                        }
                        draftOrder = null
                    },
                )
            } else if (filter != LibraryFilter.ON_THIS_PHONE) {
                LibrarySortBar(
                    sortOrder = sortOrder,
                    count = items.size,
                    searching = searchActive,
                    grid = grid,
                    onClick = { sortSheetOpen = true },
                    onToggleGrid = {
                        grid = !grid
                        setLibraryGridView(context, grid)
                    },
                )
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.TopStart) {
                if (filter == LibraryFilter.ON_THIS_PHONE && modes.local) {
                    LocalLibrarySection(query = query, showSubChips = true)
                } else when (entriesResponse) {
                    is Response.Loading<*> -> LibrarySkeleton(grid)
                    is Response.Success<*> -> when {
                        items.isEmpty() -> LibraryEmptyState(
                            filtered = filter != LibraryFilter.ALL || query.isNotBlank(),
                            query = query,
                            onClearFilters = {
                                query = ""
                                filterName = "ALL"
                                setLibraryPlaylistFilterActive(context, false)
                                ownerName = "ALL"
                                searchActive = false
                            },
                            onRefresh = { viewModel.refresh() },
                        )

                        else -> key(grid) {
                            LibraryCollection(
                                items = visibleItems,
                                grid = grid,
                                pinnedHeader = pinnedHeader,
                                onOpen = { openLibraryItem(it, navController) },
                                onLongPress = openMenu,
                                onMove = if (editing) ({ from, to ->
                                    draftOrder?.let { draft ->
                                        val keys = visibleItems.map { it.stableKey }
                                        draftOrder = moveLibraryItem(draft, keys, from, to)
                                    }
                                }) else null,
                            )
                        }
                    }

                    else -> LibraryErrorState { viewModel.refresh() }
                }
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 18.dp, vertical = 136.dp),
        ) { data ->
            Surface(
                shape = LookUi.round(16f),
                color = ZiroSurfaceSoft,
            ) {
                Text(
                    data.visuals.message,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 15.dp),
                    color = ZiroTextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * Background of Your Library: the same glow as Home, in the color chosen in Settings >
 * Appearance > Home glow ("Dark" leaves the plain page background).
 */
@Composable
private fun LibraryAmbientBackdrop() {
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(*homeAmbienceStops())))
}

@Composable
private fun LibraryHeader(
    account: AccountModel,
    searchActive: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onOpenAccount: () -> Unit,
    onCreatePlaylist: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(searchActive) {
        if (searchActive) {
            kotlinx.coroutines.delay(130)
            focusRequester.requestFocus()
            keyboard?.show()
        } else {
            keyboard?.hide()
        }
    }
    AnimatedContent(
        targetState = searchActive,
        modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 12.dp),
        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(130)) },
        label = "library-search-header",
    ) { expanded ->
        if (expanded) {
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LibraryIconButton(
                    label = "Close library search",
                    onClick = onCloseSearch,
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        modifier = Modifier.size(23.dp),
                        tint = ZiroTextPrimary,
                    )
                }
                TextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.weight(1f).height(54.dp).focusRequester(focusRequester),
                    placeholder = { Text("Search your library", color = ZiroTextSecondary, fontSize = 15.sp) },
                    leadingIcon = {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(21.dp),
                            tint = ZiroTextPrimary,
                        )
                    },
                    trailingIcon = {
                        AnimatedVisibility(visible = !query.isBlank()) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Clear search",
                                modifier = Modifier
                                    .size(22.dp)
                                    .clickable(role = Role.Button) { onQueryChange("") },
                                tint = ZiroTextSecondary,
                            )
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                    shape = LookUi.round(16f),
                    colors = TextFieldDefaults.colors(
                        focusedTextColor = ZiroTextPrimary,
                        unfocusedTextColor = ZiroTextPrimary,
                        focusedContainerColor = ZiroSurfaceSoft.copy(alpha = 0.94f),
                        unfocusedContainerColor = ZiroSurfaceSoft.copy(alpha = 0.94f),
                        cursorColor = ZiroRed,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
            }
        } else {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                AnimatedPressable(
                    onClick = onOpenAccount,
                    label = "Open account menu",
                    shape = CircleShape,
                    modifier = Desk.hideModifier(Modifier.size(48.dp)) as Modifier,
                ) {
                    Box(
                        LookUi.bgd(
                            Modifier
                                .fillMaxSize()
                                .padding(5.dp)
                                .border(1.dp, ZiroOutline.copy(alpha = 0.56f), CircleShape)
                                .padding(2.dp)
                                .clip(CircleShape),
                            ZiroSurfaceRaised.value.toLong(),
                            null,
                            2,
                            null,
                        ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (account.imageUrl.isNotBlank()) {
                            AccountAvatar(account.imageUrl, 34.dp)
                        } else {
                            Icon(
                                Icons.Default.Person,
                                contentDescription = null,
                                modifier = Modifier.size(21.dp),
                                tint = ZiroTextPrimary,
                            )
                        }
                    }
                }
                TextFit.library(
                    "Your Library",
                    Modifier.weight(1f).padding(start = 8.dp, end = 6.dp),
                    ZiroTextPrimary.value.toLong(),
                    Desk.libraryTitle(25.sp.packedValue),
                    null,
                    FontWeight.Black,
                    null,
                    0L,
                    null,
                    null,
                    30.sp.packedValue,
                    TextOverflow.Ellipsis.value,
                    false,
                    1,
                    0,
                    null,
                    null,
                    currentComposer,
                    200070,
                    3126,
                    119760,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    LibraryIconButton(
                        label = "Search your library",
                        onClick = onOpenSearch,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_search_big),
                            contentDescription = null,
                            modifier = Modifier.size(23.dp),
                            tint = ZiroTextPrimary,
                        )
                    }
                    LibraryIconButton(
                        label = "Create a playlist",
                        onClick = onCreatePlaylist,
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(26.dp),
                            tint = ZiroTextPrimary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryIconButton(
    label: String,
    onClick: () -> Unit,
    accent: Boolean = false,
    icon: @Composable () -> Unit,
) {
    AnimatedPressable(
        onClick = onClick,
        label = label,
        shape = CircleShape,
        modifier = Modifier.size(Desk.compact(48f).dp),
    ) {
        Box(
            LookUi.bg(
                Modifier.fillMaxSize(),
                (if (accent) ZiroRed.copy(alpha = 0.16f) else Color.Transparent).value.toLong(),
                CircleShape,
            )
                .border(
                    if (accent) 1.dp else 0.dp,
                    if (accent) ZiroRed.copy(alpha = 0.34f) else Color.Transparent,
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            icon()
        }
    }
}

@Composable
private fun LibraryFilterRow(
    filter: LibraryFilter,
    ownerFilter: PlaylistOwnerFilter,
    showLocalChip: Boolean,
    onFilterSelected: (LibraryFilter) -> Unit,
    onOwnerSelected: (PlaylistOwnerFilter) -> Unit,
    onClearFilter: () -> Unit,
) {
    val scrollState = rememberScrollState()
    Row(
        modifier = Desk.filterRowModifier(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState)
                .padding(horizontal = 14.dp, vertical = 4.dp),
            scrollState,
        ) as Modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visible = filter != LibraryFilter.ALL,
            enter = fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.7f),
            exit = fadeOut(tween(120)) + scaleOut(tween(160), targetScale = 0.7f),
        ) {
            AnimatedPressable(
                onClick = onClearFilter,
                label = "Clear library filter",
                shape = CircleShape,
                modifier = Modifier.size(38.dp),
            ) {
                Box(
                    LookUi.bg(
                        Modifier.fillMaxSize(),
                        ZiroSurfaceRaised.copy(alpha = 0.96f).value.toLong(),
                        CircleShape,
                    )
                        .border(1.dp, ZiroOutline.copy(alpha = 0.65f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = null,
                        modifier = Modifier.size(19.dp),
                        tint = ZiroTextPrimary,
                    )
                }
            }
        }
        LibraryFilter.entries
            .filter { it != LibraryFilter.ALL && (showLocalChip || it != LibraryFilter.ON_THIS_PHONE) }
            .forEach { entry ->
            LibraryFilterChip(
                filter = entry,
                selected = entry == filter,
                onClick = { onFilterSelected(entry) },
            )
            if (entry == LibraryFilter.PLAYLISTS && filter == LibraryFilter.PLAYLISTS) {
                PlaylistOwnerFilter.entries.filter { it != PlaylistOwnerFilter.ALL }.forEach { owner ->
                    PlaylistOwnerChip(
                        owner = owner,
                        selected = owner == ownerFilter,
                        onClick = { onOwnerSelected(owner) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistOwnerChip(
    owner: PlaylistOwnerFilter,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val background by androidx.compose.animation.animateColorAsState(
        targetValue = if (selected) LibraryCrimson else ZiroSurfaceRaised.copy(alpha = 0.94f),
        animationSpec = tween(240),
        label = "${owner.name}-background",
    )
    AnimatedPressable(
        onClick = onClick,
        label = "Show playlists ${owner.label.lowercase(Locale.ROOT)}",
        shape = LookUi.round(24f),
    ) {
        Box(
            Modifier
                .heightIn(min = 38.dp)
                .let { LookUi.bg(it, background.value.toLong(), LookUi.round(24f)) }
                .border(
                    1.dp,
                    if (selected) ZiroRed.copy(alpha = 0.78f) else ZiroOutline.copy(alpha = 0.62f),
                    LookUi.round(24f),
                )
                .padding(horizontal = 13.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                owner.label,
                color = if (selected) Color.White else ZiroTextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun LibraryFilterChip(
    filter: LibraryFilter,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val background by androidx.compose.animation.animateColorAsState(
        targetValue = if (selected) ZiroRed else ZiroSurfaceRaised.copy(alpha = 0.94f),
        animationSpec = tween(260),
        label = "${filter.name}-background",
    )
    val foreground by androidx.compose.animation.animateColorAsState(
        targetValue = if (selected) Color.White else ZiroTextPrimary,
        animationSpec = tween(220),
        label = "${filter.name}-foreground",
    )
    AnimatedPressable(
        onClick = onClick,
        label = "Filter by ${filter.label}",
        shape = LookUi.round(24f),
    ) {
        Box(
            Modifier
                .heightIn(min = 38.dp)
                .let { LookUi.bg(it, background.value.toLong(), LookUi.round(24f)) }
                .border(
                    1.dp,
                    if (selected) Color.White.copy(alpha = 0.16f) else ZiroOutline.copy(alpha = 0.62f),
                    LookUi.round(24f),
                )
                .padding(horizontal = 14.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                Lang.t(filter.label),
                color = foreground,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun LibrarySortBar(
    sortOrder: LibrarySortOrder,
    count: Int,
    searching: Boolean,
    grid: Boolean,
    onClick: () -> Unit,
    onToggleGrid: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 15.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedPressable(
            onClick = onClick,
            label = "Change library sort order",
            shape = LookUi.round(14f),
            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
        ) {
            Row(
                modifier = Modifier.heightIn(min = 48.dp).padding(horizontal = 3.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LibrarySortGlyph(Modifier.size(21.dp))
                Spacer(Modifier.width(7.dp))
                Column {
                    Text(
                        text = if (!searching) {
                            sortOrder.label
                        } else if (count == 1) {
                            "1 result"
                        } else {
                            "$count results"
                        },
                        color = ZiroTextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (searching) {
                        Text(
                            "Sorted by ${sortOrder.label.lowercase(Locale.ROOT)}",
                            color = ZiroTextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
        AnimatedPressable(
            onClick = onToggleGrid,
            label = if (grid) "Show library as a list" else "Show library as a grid",
            shape = CircleShape,
            modifier = Modifier.size(48.dp),
        ) {
            Box(
                LookUi.bg(
                    Modifier.fillMaxSize().padding(5.dp),
                    ZiroSurfaceRaised.copy(alpha = 0.62f).value.toLong(),
                    CircleShape,
                ),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(
                    targetState = grid,
                    transitionSpec = {
                        (fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.55f)) togetherWith
                            (fadeOut(tween(120)) + scaleOut(tween(150), targetScale = 1.25f))
                    },
                    label = "layout-icon",
                ) { isGrid ->
                    Icon(
                        painterResource(if (isGrid) R.drawable.ic_view_list else R.drawable.ic_view_grid),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = ZiroTextPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun LibrarySortGlyph(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val color = ZiroTextPrimary
        val stroke = 2.1.dp.toPx()
        val mid = size.height * 0.34f
        val mid2 = size.height * 0.68f
        drawLine(color, Offset(size.width * 0.18f, mid), Offset(size.width * 0.82f, mid), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.18f, mid), Offset(size.width * 0.34f, mid - size.height * 0.14f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.18f, mid), Offset(size.width * 0.34f, mid + size.height * 0.14f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.18f, mid2), Offset(size.width * 0.82f, mid2), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.82f, mid2), Offset(size.width * 0.66f, mid2 - size.height * 0.14f), stroke, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.82f, mid2), Offset(size.width * 0.66f, mid2 + size.height * 0.14f), stroke, StrokeCap.Round)
    }
}

@Composable
private fun PinnedGroupHeader(count: Int, folded: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Pinned", color = AppPalette, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(6.dp))
        Text("$count", color = ZiroTextSecondary, fontSize = 12.sp)
        Spacer(Modifier.weight(1f))
        TextButton(
            onClick = onToggle,
            modifier = Modifier.semantics { contentDescription = if (folded) "Show pinned items" else "Hide pinned items" },
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            Text(
                if (folded) "Show" else "Hide",
                color = ZiroTextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun LibraryOrderBar(onRestoreDefault: () -> Unit, onDone: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Drag to reorder", Modifier.weight(1f), color = ZiroTextPrimary, fontSize = 13.sp)
        TextButton(onClick = onRestoreDefault, contentPadding = PaddingValues(horizontal = 6.dp)) {
            Text("Restore default", color = ZiroTextSecondary, fontSize = 12.sp)
        }
        TextButton(onClick = onDone, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text("Done", color = AppPalette, fontWeight = FontWeight.Bold)
        }
    }
}

/** One list-style row of the Library, with its artwork, title, and pin indicator. */
@Composable
fun LibraryListRow(
    item: LibraryUiItem,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    editing: Boolean = false,
) {
    val pinned = isPinnedItem(item)
    AnimatedPressable(
        onClick = onClick,
        onLongClick = onLongClick,
        label = "Open ${item.title}",
        shape = LookUi.round(16f),
        enabled = !editing,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = if (editing) 48.dp else 4.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LibraryArtwork(item, Modifier.size(LibraryListArtworkSize), 8.dp, glyphSize = 24.dp)
            Column(
                Modifier.weight(1f).padding(start = 11.dp, end = 6.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    item.title,
                    color = if (pinned) AppPalette else ZiroTextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 20.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (pinned) {
                        PinGlyph(Modifier.size(12.dp), AppPalette)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        librarySubtitle(item),
                        color = ZiroTextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 16.sp,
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
) {
    val pinned = isPinnedItem(item)
    AnimatedPressable(
        onClick = onClick,
        onLongClick = onLongClick,
        label = "Open ${item.title}",
        shape = RectangleShape,
        enabled = !editing,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            LibraryArtwork(item, Modifier.fillMaxWidth().aspectRatio(1f), 8.dp, glyphSize = 30.dp)
            Spacer(Modifier.height(8.dp))
            Text(
                item.title,
                color = if (pinned) AppPalette else ZiroTextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 18.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (pinned) {
                    PinGlyph(Modifier.size(12.dp), AppPalette)
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    librarySubtitle(item),
                    modifier = Modifier.weight(1f),
                    color = ZiroTextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun LibraryArtwork(
    item: LibraryUiItem,
    modifier: Modifier,
    radius: Dp,
    glyphSize: Dp = 34.dp,
) {
    if (item is LibraryUiItem.Entry && item.value.spotifyId == Api.HomeCache.DOWNLOADS_ID) {
        DownloadCollectionArtwork(modifier, radius, glyphSize)
        return
    }
    val artist = item is LibraryUiItem.Artist
    val shape: Shape = if (artist) CircleShape else LookUi.round(radius.value)
    val coverUri = when (item) {
        is LibraryUiItem.Entry -> item.value.coverUri
        is LibraryUiItem.Artist -> item.value.coverUri
    }
    Box(
        LookUi.bgd(modifier.clip(shape), ZiroSurfaceRaised.value.toLong(), null, 2, null)
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape),
        contentAlignment = Alignment.Center,
    ) {
        when {
            item is LibraryUiItem.Entry && item.value.spotifyId == Api.HomeCache.LIKED_SONGS_ID -> {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.linearGradient(
                            listOf(Color(0xFF7447F5), Color(0xFF9D79E8), AppPalette.copy(alpha = 0.88f)),
                        ),
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Favorite,
                        contentDescription = null,
                        modifier = Modifier.size(glyphSize),
                        tint = Color.White,
                    )
                }
            }

            coverUri.isNotBlank() -> {
                GlideImage(
                    model = coverUri,
                    contentDescription = "${item.title} artwork",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    loading = placeholder(R.drawable.placeholder),
                    failure = placeholder(R.drawable.placeholder),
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
                            listOf(ZiroSurfaceSoft, ZiroSurface, LibraryDeepCrimson.copy(alpha = 0.72f)),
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

/** The shared cover for the Downloads Library shortcut and playlist header. */
@Composable
internal fun DownloadCollectionArtwork(modifier: Modifier, radius: Dp, glyphSize: Dp) {
    val shape = LookUi.round(radius.value)
    Box(
        modifier
            .clip(shape)
            .background(Brush.linearGradient(listOf(ZiroSurfaceSoft, ZiroSurface, ZiroSurfaceRaised)))
            .border(1.dp, ZiroOutline.copy(alpha = 0.55f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_download),
            contentDescription = null,
            modifier = Modifier.size(glyphSize),
            tint = AppPalette,
        )
    }
}

private fun librarySubtitle(item: LibraryUiItem): String = when (item) {
    is LibraryUiItem.Artist -> "Artist"
    is LibraryUiItem.Entry -> when (item.value.spotifyId) {
        Api.HomeCache.LIKED_SONGS_ID -> "Playlist"
        Api.HomeCache.DOWNLOADS_ID -> "Available offline"
        else -> item.value.subtitle.removePrefix("Pinned • ")
    }
}

private fun openLibraryItem(item: LibraryUiItem, navController: NavController) {
    when (item) {
        is LibraryUiItem.Artist -> navController.navigate(artistRoute(item.value.name, item.value.id))
        is LibraryUiItem.Entry -> openLibraryEntry(item.value, navController)
    }
}

private fun openLibraryEntry(entry: LibraryEntry, navController: NavController) {
    if (DjUi.libraryOpen(entry, navController)) return
    when {
        entry.spotifyId == Api.HomeCache.LIKED_SONGS_ID -> navController.navigate(Routes.Liked.route)
        entry.spotifyId == Api.HomeCache.DOWNLOADS_ID -> navController.navigate(Routes.Downloads.route)
        entry.isPlaylist -> navController.navigate(playlistRoute(entry.spotifyId, entry.name))
        else -> navController.navigate(albumRoute(entry.name, entry.artists))
    }
}

@Composable
private fun AnimatedPressable(
    onClick: () -> Unit,
    label: String,
    shape: Shape,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.955f else 1f,
        animationSpec = tween(if (pressed) 90 else 220, easing = FastOutSlowInEasing),
        label = "press-scale",
    )
    Box(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .semantics { contentDescription = label }
            .clip(shape)
            .combinedClickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                onClickLabel = label,
                role = Role.Button,
                onLongClickLabel = label,
                onLongClick = onLongClick,
                onClick = onClick,
            ),
        contentAlignment = Alignment.TopStart,
    ) {
        content()
    }
}

@Composable
private fun LibraryEmptyState(
    filtered: Boolean,
    query: String,
    onClearFilters: () -> Unit,
    onRefresh: () -> Unit,
) {
    val transition = rememberInfiniteTransition(label = "empty-pulse")
    val scaleState = Desk.ambientFloat(
        transition,
        0.94f,
        1.06f,
        infiniteRepeatable(tween<Float>(1500, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        "empty-scale",
        currentComposer,
        0,
        0,
    ) as State<Float>
    Column(
        Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(108.dp)
                .graphicsLayer {
                    scaleX = scaleState.value
                    scaleY = scaleState.value
                }
                .background(
                    Brush.radialGradient(
                        listOf(
                            ZiroRed.copy(alpha = 0.34f),
                            LibraryCrimson.copy(alpha = 0.1f),
                            Color.Transparent,
                        ),
                    ),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (filtered) Icons.Default.Search else Icons.Default.Favorite,
                contentDescription = null,
                modifier = Modifier.size(42.dp),
                tint = ZiroTextPrimary,
            )
        }
        Spacer(Modifier.height(18.dp))
        Text(
            text = if (filtered) "Nothing matches yet" else "Your library is ready for music",
            color = ZiroTextPrimary,
            fontSize = 23.sp,
            fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center,
            lineHeight = 28.sp,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            text = when {
                query.isNotBlank() -> "Try another search or clear the active filter."
                filtered -> "There aren't any saved items in this category."
                else -> "Refresh to sync your saved music from Spotify."
            },
            color = ZiroTextSecondary,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            lineHeight = 21.sp,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = if (filtered) onClearFilters else onRefresh,
            shape = LookUi.round(24f),
            colors = ButtonDefaults.buttonColors(containerColor = ZiroRed, contentColor = Color.White),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 13.dp),
        ) {
            Text(
                text = if (filtered) "Clear filters" else "Refresh library",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun LibraryErrorState(onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            "Couldn't load your library",
            color = ZiroTextPrimary,
            fontSize = 23.sp,
            fontWeight = FontWeight.Black,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Your saved cache is safe. Check your connection and try the sync again.",
            color = ZiroTextSecondary,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            lineHeight = 21.sp,
        )
        Spacer(Modifier.height(20.dp))
        Button(
            onClick = onRetry,
            shape = LookUi.round(18f),
            colors = ButtonDefaults.buttonColors(containerColor = ZiroRed),
        ) {
            Text("Try again", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun LibrarySkeleton(grid: Boolean) {
    val transition = rememberInfiniteTransition(label = "library-shimmer")
    val shimmerState = Desk.ambientFloat(
        transition,
        0.28f,
        0.72f,
        infiniteRepeatable(tween<Float>(920, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        "shimmer-alpha",
        currentComposer,
        0,
        0,
    ) as State<Float>
    val shimmer = shimmerState.value
    val bar = ZiroSurfaceRaised.copy(alpha = shimmer)

    if (grid) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 15.dp, top = 4.dp, end = 15.dp, bottom = bottomChromeInset()),
            verticalArrangement = Arrangement.spacedBy(15.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(12) {
                val faint = bar.copy(alpha = shimmer * 0.78f)
                Column {
                    Box(
                        LookUi.bgd(
                            Modifier.fillMaxWidth().aspectRatio(1f).clip(LookUi.round(13f)),
                            bar.value.toLong(),
                            null,
                            2,
                            null,
                        ),
                    )
                    Spacer(Modifier.height(9.dp))
                    Box(
                        LookUi.bgd(
                            Modifier.fillMaxWidth(0.86f).height(16.dp).clip(LookUi.round(5f)),
                            bar.value.toLong(),
                            null,
                            2,
                            null,
                        ),
                    )
                    Spacer(Modifier.height(6.dp))
                    Box(
                        LookUi.bgd(
                            Modifier.fillMaxWidth(0.62f).height(12.dp).clip(LookUi.round(4f)),
                            faint.value.toLong(),
                            null,
                            2,
                            null,
                        ),
                    )
                }
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, top = 3.dp, end = 20.dp, bottom = bottomChromeInset()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(8) {
                val faint = bar.copy(alpha = shimmer * 0.78f)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        LookUi.bgd(
                            Modifier.size(LibraryListArtworkSize).clip(LookUi.round(8f)),
                            bar.value.toLong(),
                            null,
                            2,
                            null,
                        ),
                    )
                    Column(Modifier.padding(start = 14.dp)) {
                        Box(
                            LookUi.bgd(
                                Modifier.width(176.dp).height(18.dp).clip(LookUi.round(5f)),
                                bar.value.toLong(),
                                null,
                                2,
                                null,
                            ),
                        )
                        Spacer(Modifier.height(9.dp))
                        Box(
                            LookUi.bgd(
                                Modifier.width(112.dp).height(13.dp).clip(LookUi.round(4f)),
                                faint.value.toLong(),
                                null,
                                2,
                                null,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountAvatar(url: String, size: Dp) {
    GlideImage(
        model = url,
        contentDescription = "Account profile picture",
        modifier = Modifier.size(size).clip(CircleShape),
        contentScale = ContentScale.Crop,
        loading = placeholder(R.drawable.placeholder),
        failure = placeholder(R.drawable.placeholder),
    )
}

@Composable
internal fun LibrarySheetHandle() {
    Box(
        Modifier
            .padding(top = 10.dp, bottom = 8.dp)
            .width(42.dp)
            .height(5.dp)
            .background(ZiroTextSecondary.copy(alpha = 0.52f), CircleShape),
    )
}

@Composable
private fun LibrarySortSheet(
    sortOrder: LibrarySortOrder,
    hasCustomOrder: Boolean,
    grid: Boolean,
    onSortSelected: (LibrarySortOrder) -> Unit,
    onGridChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = ZiroSurface,
        dragHandle = { LibrarySheetHandle() },
    ) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp),
        ) {
            Text(
                "Sort your library",
                Modifier.padding(horizontal = 22.dp, vertical = 10.dp),
                color = ZiroTextPrimary,
                fontSize = 25.sp,
                fontWeight = FontWeight.Black,
            )
            LibrarySortOrder.entries.filter { hasCustomOrder || it != LibrarySortOrder.CUSTOM }.forEach { order ->
                SortOptionRow(order, order == sortOrder) { onSortSelected(order) }
            }
            HorizontalDivider(
                Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                color = ZiroOutline.copy(alpha = 0.58f),
            )
            Text(
                "View",
                Modifier.padding(horizontal = 22.dp, vertical = 7.dp),
                color = ZiroTextSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                LayoutChoice(
                    label = "List",
                    iconRes = R.drawable.ic_view_list,
                    selected = !grid,
                    onClick = { onGridChange(false) },
                    modifier = Modifier.weight(1f),
                )
                LayoutChoice(
                    label = "Grid",
                    iconRes = R.drawable.ic_view_grid,
                    selected = grid,
                    onClick = { onGridChange(true) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun SortOptionRow(
    order: LibrarySortOrder,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val description = when (order) {
        LibrarySortOrder.RECENTS -> "Spotify's current library order"
        LibrarySortOrder.ALPHABETICAL -> "Titles from A to Z"
        LibrarySortOrder.CREATOR -> "Group by artist or playlist owner"
        LibrarySortOrder.CUSTOM -> "Your saved arrangement"
    }
    AnimatedPressable(
        onClick = onClick,
        label = "Sort by ${order.label}",
        shape = LookUi.round(14f),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
    ) {
        Row(
            LookUi.bg(
                Modifier.fillMaxWidth(),
                (if (selected) ZiroRed.copy(alpha = 0.11f) else Color.Transparent).value.toLong(),
                LookUi.round(14f),
            )
                .padding(horizontal = 10.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    order.label,
                    color = if (selected) AppPalette else ZiroTextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    description,
                    Modifier.padding(top = 2.dp),
                    color = ZiroTextSecondary,
                    fontSize = 13.5.sp,
                )
            }
            AnimatedVisibility(
                visible = selected,
                enter = fadeIn() + scaleIn(initialScale = 0.5f),
                exit = fadeOut() + scaleOut(targetScale = 0.5f),
            ) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = ZiroRed,
                )
            }
        }
    }
}

@Composable
private fun LayoutChoice(
    label: String,
    iconRes: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val background by androidx.compose.animation.animateColorAsState(
        targetValue = if (selected) ZiroRed.copy(alpha = 0.2f) else ZiroSurfaceRaised,
        animationSpec = tween(220),
        label = "layout-choice",
    )
    AnimatedPressable(
        onClick = onClick,
        label = "Use $label view",
        shape = LookUi.round(16f),
        modifier = modifier,
    ) {
        Row(
            LookUi.bg(
                Modifier.height(58.dp).fillMaxWidth(),
                background.value.toLong(),
                LookUi.round(16f),
            )
                .border(
                    1.dp,
                    if (selected) ZiroRed.copy(alpha = 0.72f) else ZiroOutline,
                    LookUi.round(16f),
                ),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(27.dp),
                tint = if (selected) AppPalette else ZiroTextSecondary,
            )
            Spacer(Modifier.width(9.dp))
            Text(
                label,
                color = if (selected) ZiroTextPrimary else ZiroTextSecondary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

private enum class LocalLibraryTab(val label: String) {
    ALL("All"),
    RECENTLY_ADDED("Recently added"),
    SONGS("Songs"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    FOLDERS("Folders"),
}

@Composable
private fun LocalFilterRow(
    activeTab: LocalLibraryTab,
    onSelectTab: (LocalLibraryTab) -> Unit,
) {
    val scrollState = rememberScrollState()
    Row(
        modifier = Desk.filterRowModifier(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 7.dp),
            scrollState,
        ) as Modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visible = activeTab != LocalLibraryTab.ALL,
            enter = fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.7f),
            exit = fadeOut(tween(120)) + scaleOut(tween(160), targetScale = 0.7f),
        ) {
            AnimatedPressable(
                onClick = { onSelectTab(LocalLibraryTab.ALL) },
                label = Lang.t("Clear filters"),
                shape = CircleShape,
                modifier = Modifier.size(46.dp),
            ) {
                Box(
                    LookUi.bg(
                        Modifier.fillMaxSize(),
                        ZiroSurfaceRaised.copy(alpha = 0.96f).value.toLong(),
                        CircleShape,
                    )
                        .border(1.dp, ZiroOutline.copy(alpha = 0.65f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = null,
                        modifier = Modifier.size(25.dp),
                        tint = ZiroTextPrimary,
                    )
                }
            }
        }
        LocalLibraryTab.entries
            .filter { it != LocalLibraryTab.ALL }
            .forEach { tab ->
                val selected = tab == activeTab
                val background by androidx.compose.animation.animateColorAsState(
                    targetValue = if (selected) ZiroRed else ZiroSurfaceRaised.copy(alpha = 0.94f),
                    animationSpec = tween(260),
                    label = "${tab.name}-background",
                )
                val foreground by androidx.compose.animation.animateColorAsState(
                    targetValue = if (selected) Color.White else ZiroTextPrimary,
                    animationSpec = tween(220),
                    label = "${tab.name}-foreground",
                )
                AnimatedPressable(
                    onClick = { onSelectTab(if (selected) LocalLibraryTab.ALL else tab) },
                    label = Lang.t(tab.label),
                    shape = LookUi.round(24f),
                ) {
                    Box(
                        Modifier
                            .height(46.dp)
                            .let { LookUi.bg(it, background.value.toLong(), LookUi.round(24f)) }
                            .border(
                                1.dp,
                                if (selected) Color.White.copy(alpha = 0.16f) else ZiroOutline.copy(alpha = 0.62f),
                                LookUi.round(24f),
                            )
                            .padding(horizontal = 19.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = Lang.t(tab.label),
                            color = foreground,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
    }
}

@Composable
private fun LocalLibraryScreen(navController: NavController) {
    var searchActive by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var tabName by rememberSaveable { mutableStateOf(LocalLibraryTab.ALL.name) }
    val activeTab = LocalLibraryTab.entries.firstOrNull { it.name == tabName } ?: LocalLibraryTab.ALL
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(searchActive) {
        if (searchActive) {
            kotlinx.coroutines.delay(130)
            focusRequester.requestFocus()
            keyboard?.show()
        } else {
            keyboard?.hide()
        }
    }

    Box(
        LookUi.bgd(
            Modifier.fillMaxSize(),
            Color(AppBackground.toArgb()).value.toLong(),
            null,
            2,
            null,
        ),
    ) {
        LibraryAmbientBackdrop()
        Column(Desk.noStatusBarsPadding(Modifier.fillMaxSize()) as Modifier) {
            AnimatedContent(
                targetState = searchActive,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(82.dp)
                    .padding(horizontal = 16.dp),
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(130)) },
                label = "local-library-header",
            ) { expanded ->
                if (expanded) {
                    Row(
                        Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LibraryIconButton(
                            label = Lang.t("Close library search"),
                            onClick = {
                                searchActive = false
                                query = ""
                            },
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = null,
                                modifier = Modifier.size(30.dp),
                                tint = ZiroTextPrimary,
                            )
                        }
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            modifier = Modifier
                                .weight(1f)
                                .height(58.dp)
                                .focusRequester(focusRequester),
                            placeholder = {
                                Text(
                                    Lang.t("Search your library"),
                                    color = ZiroTextSecondary,
                                    fontSize = 17.sp,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(26.dp),
                                    tint = ZiroTextPrimary,
                                )
                            },
                            trailingIcon = {
                                AnimatedVisibility(visible = query.isNotBlank()) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Clear search",
                                        modifier = Modifier
                                            .size(27.dp)
                                            .clickable(role = Role.Button) { query = "" },
                                        tint = ZiroTextSecondary,
                                    )
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                            shape = LookUi.round(16f),
                            colors = TextFieldDefaults.colors(
                                focusedTextColor = ZiroTextPrimary,
                                unfocusedTextColor = ZiroTextPrimary,
                                focusedContainerColor = ZiroSurfaceSoft.copy(alpha = 0.94f),
                                unfocusedContainerColor = ZiroSurfaceSoft.copy(alpha = 0.94f),
                                cursorColor = ZiroRed,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                        )
                    }
                } else {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                        TextFit.library(
                            Lang.t("Your Library"),
                            Modifier.weight(1f).padding(end = 8.dp),
                            ZiroTextPrimary.value.toLong(),
                            Desk.libraryTitle(30.sp.packedValue),
                            null,
                            FontWeight.Black,
                            null,
                            0L,
                            null,
                            null,
                            34.sp.packedValue,
                            TextOverflow.Ellipsis.value,
                            false,
                            1,
                            0,
                            null,
                            null,
                            currentComposer,
                            200070,
                            3126,
                            119760,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            LibraryIconButton(
                                label = Lang.t("Search"),
                                onClick = { searchActive = true },
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_search_big),
                                    contentDescription = null,
                                    modifier = Modifier.size(29.dp),
                                    tint = ZiroTextPrimary,
                                )
                            }
                            LibraryIconButton(
                                label = Lang.t("Settings"),
                                onClick = { navController.navigate(Routes.Settings.route) },
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_settings),
                                    contentDescription = null,
                                    modifier = Modifier.size(26.dp),
                                    tint = ZiroTextPrimary,
                                )
                            }
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = !searchActive,
                enter = fadeIn(tween(220)) + expandVertically(tween(300)),
                exit = fadeOut(tween(120)) + shrinkVertically(tween(220)),
            ) {
                LocalFilterRow(
                    activeTab = activeTab,
                    onSelectTab = { tabName = it.name },
                )
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.TopStart) {
                LocalLibrarySection(
                    query = query,
                    tab = activeTab,
                    onSelectTab = { tabName = it.name },
                )
            }
        }
    }
}

@Composable
private fun LocalLibrarySection(
    query: String,
    tab: LocalLibraryTab = LocalLibraryTab.ALL,
    showSubChips: Boolean = false,
    onSelectTab: ((LocalLibraryTab) -> Unit)? = null,
) {
    val context = LocalContext.current
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val snapshot by LocalLibraryStore.snapshot.collectAsState()
    LaunchedEffect(context) { LocalLibraryStore.ensureStarted(context) }

    var internalTab by rememberSaveable { mutableStateOf(tab.name) }
    val activeTab = if (onSelectTab != null) {
        tab
    } else {
        LocalLibraryTab.entries.firstOrNull { it.name == internalTab } ?: LocalLibraryTab.ALL
    }
    val selectTab: (LocalLibraryTab) -> Unit = { next ->
        if (onSelectTab != null) onSelectTab(next) else internalTab = next.name
    }

    var sheetState by remember { mutableStateOf<Triple<String, String, List<LocalSong>>?>(null) }
    sheetState?.let { (title, subtitle, songs) ->
        LocalGroupSheet(
            title = title,
            subtitle = subtitle,
            songs = songs,
            onDismiss = { sheetState = null },
            onPlaySong = { index -> playLocalSongs(songs, index, playerViewModel, context) },
        )
    }

    if (!snapshot.hasPermission) {
        LocalPermissionCard()
        return
    }

    val q = query.trim().lowercase(Locale.ROOT)
    val songs = if (q.isEmpty()) snapshot.songs else snapshot.songs.filter {
        it.title.lowercase(Locale.ROOT).contains(q) ||
            it.artist.lowercase(Locale.ROOT).contains(q) ||
            it.album.lowercase(Locale.ROOT).contains(q)
    }
    val recentSongs = if (q.isEmpty()) snapshot.recentlyAdded else snapshot.recentlyAdded.filter {
        it.title.lowercase(Locale.ROOT).contains(q) ||
            it.artist.lowercase(Locale.ROOT).contains(q) ||
            it.album.lowercase(Locale.ROOT).contains(q)
    }
    val albums = if (q.isEmpty()) snapshot.albums else snapshot.albums.filter {
        it.name.lowercase(Locale.ROOT).contains(q) || it.artist.lowercase(Locale.ROOT).contains(q)
    }
    val artists = if (q.isEmpty()) snapshot.artists else snapshot.artists.filter {
        it.name.lowercase(Locale.ROOT).contains(q)
    }
    val folders = if (q.isEmpty()) snapshot.folders else snapshot.folders.filter {
        it.name.lowercase(Locale.ROOT).contains(q)
    }

    val summaryText = when (activeTab) {
        LocalLibraryTab.ALL -> listOf(
            Lang.t("{} songs").replace("{}", songs.size.toString()),
            Lang.t("{} albums").replace("{}", albums.size.toString()),
        ).joinToString(" · ")
        LocalLibraryTab.RECENTLY_ADDED, LocalLibraryTab.SONGS ->
            Lang.t("{} songs").replace("{}", songs.size.toString())
        LocalLibraryTab.ALBUMS -> Lang.t("{} albums").replace("{}", albums.size.toString())
        LocalLibraryTab.ARTISTS -> "${artists.size} ${Lang.t("Artists").lowercase(Locale.ROOT)}"
        LocalLibraryTab.FOLDERS -> Lang.t("{} folders").replace("{}", folders.size.toString())
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = bottomChromeInset()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (showSubChips && q.isEmpty()) {
            item(key = "local-sub-chips") {
                LocalFilterRow(
                    activeTab = activeTab,
                    onSelectTab = selectTab,
                )
            }
        }

        item(key = "local-section-header") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = Lang.t("Local"),
                        color = ZiroTextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = summaryText,
                        color = ZiroTextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (songs.isNotEmpty()) {
                    val playList = if (activeTab == LocalLibraryTab.RECENTLY_ADDED) recentSongs else songs
                    Button(
                        onClick = { playLocalSongs(playList, 0, playerViewModel, context) },
                        shape = LookUi.round(20f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AppPalette,
                            contentColor = Color.Black,
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(36.dp),
                    ) {
                        Icon(
                            Icons.Default.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = Lang.t("Play"),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        if (songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && folders.isEmpty()) {
            item(key = "local-empty") {
                LocalGroupedCard {
                    Text(
                        text = if (q.isEmpty()) Lang.t("No music files found on this phone.") else Lang.t("No matching local tracks."),
                        color = ZiroTextSecondary,
                        fontSize = 15.sp,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 22.dp),
                    )
                }
            }
            return@LazyColumn
        }

        if (activeTab == LocalLibraryTab.ALL && q.isEmpty()) {
            if (recentSongs.isNotEmpty()) {
                val previewRecent = recentSongs.take(4)
                item(key = "local-group-recent") {
                    LocalGroupedCard {
                        LocalGroupSectionHeader(
                            title = Lang.t("Recently added"),
                            actionLabel = if (recentSongs.size > previewRecent.size) Lang.t("Show all") else null,
                            onActionClick = { selectTab(LocalLibraryTab.RECENTLY_ADDED) },
                        )
                        previewRecent.forEachIndexed { i, song ->
                            if (i > 0) LocalGroupRowDivider()
                            LocalSongRow(
                                song = song,
                                onClick = { playLocalSongs(recentSongs, i, playerViewModel, context) },
                            )
                        }
                    }
                }
            }
            if (albums.isNotEmpty()) {
                val previewAlbums = albums.take(4)
                item(key = "local-group-albums") {
                    LocalGroupedCard {
                        LocalGroupSectionHeader(
                            title = Lang.t("Albums"),
                            countText = albums.size.toString(),
                            actionLabel = if (albums.size > previewAlbums.size) Lang.t("Show all") else null,
                            onActionClick = { selectTab(LocalLibraryTab.ALBUMS) },
                        )
                        previewAlbums.forEachIndexed { i, album ->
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
            }
            if (artists.isNotEmpty()) {
                val previewArtists = artists.take(4)
                item(key = "local-group-artists") {
                    LocalGroupedCard {
                        LocalGroupSectionHeader(
                            title = Lang.t("Artists"),
                            countText = artists.size.toString(),
                            actionLabel = if (artists.size > previewArtists.size) Lang.t("Show all") else null,
                            onActionClick = { selectTab(LocalLibraryTab.ARTISTS) },
                        )
                        previewArtists.forEachIndexed { i, artist ->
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
            }
            if (folders.isNotEmpty()) {
                val previewFolders = folders.take(4)
                item(key = "local-group-folders") {
                    LocalGroupedCard {
                        LocalGroupSectionHeader(
                            title = Lang.t("Folders"),
                            countText = folders.size.toString(),
                            actionLabel = if (folders.size > previewFolders.size) Lang.t("Show all") else null,
                            onActionClick = { selectTab(LocalLibraryTab.FOLDERS) },
                        )
                        previewFolders.forEachIndexed { i, folder ->
                            if (i > 0) LocalGroupRowDivider()
                            LocalGroupRow(
                                title = folder.name,
                                subtitle = Lang.t("{} songs").replace("{}", folder.songs.size.toString()),
                                artUri = folder.songs.firstNotNullOfOrNull { it.albumArtUri },
                                onClick = { sheetState = Triple(folder.name, folder.path, folder.songs) },
                            )
                        }
                    }
                }
            }
            if (songs.isNotEmpty()) {
                item(key = "local-group-all-songs") {
                    LocalGroupedCard {
                        LocalGroupSectionHeader(
                            title = Lang.t("All songs"),
                            countText = Lang.t("{} songs").replace("{}", songs.size.toString()),
                            actionLabel = Lang.t("Show all"),
                            onActionClick = { selectTab(LocalLibraryTab.SONGS) },
                            modifier = Modifier.clickable { selectTab(LocalLibraryTab.SONGS) },
                        )
                    }
                }
            }
            return@LazyColumn
        }

        val showSongsList = activeTab == LocalLibraryTab.SONGS ||
            activeTab == LocalLibraryTab.RECENTLY_ADDED ||
            (activeTab == LocalLibraryTab.ALL && q.isNotEmpty())
        val displayedSongs = if (activeTab == LocalLibraryTab.RECENTLY_ADDED) recentSongs else songs
        if (showSongsList && displayedSongs.isNotEmpty()) {
            item(key = "local-filtered-songs") {
                LocalGroupedCard {
                    LocalGroupSectionHeader(
                        title = if (activeTab == LocalLibraryTab.RECENTLY_ADDED) Lang.t("Recently added") else Lang.t("Songs"),
                        countText = displayedSongs.size.toString(),
                    )
                    displayedSongs.forEachIndexed { i, song ->
                        if (i > 0) LocalGroupRowDivider()
                        LocalSongRow(
                            song = song,
                            onClick = { playLocalSongs(displayedSongs, i, playerViewModel, context) },
                        )
                    }
                }
            }
        }

        if ((activeTab == LocalLibraryTab.ALBUMS || (activeTab == LocalLibraryTab.ALL && q.isNotEmpty())) && albums.isNotEmpty()) {
            item(key = "local-filtered-albums") {
                LocalGroupedCard {
                    LocalGroupSectionHeader(
                        title = Lang.t("Albums"),
                        countText = albums.size.toString(),
                    )
                    albums.forEachIndexed { i, album ->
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
        }

        if ((activeTab == LocalLibraryTab.ARTISTS || (activeTab == LocalLibraryTab.ALL && q.isNotEmpty())) && artists.isNotEmpty()) {
            item(key = "local-filtered-artists") {
                LocalGroupedCard {
                    LocalGroupSectionHeader(
                        title = Lang.t("Artists"),
                        countText = artists.size.toString(),
                    )
                    artists.forEachIndexed { i, artist ->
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
        }

        if ((activeTab == LocalLibraryTab.FOLDERS || (activeTab == LocalLibraryTab.ALL && q.isNotEmpty())) && folders.isNotEmpty()) {
            item(key = "local-filtered-folders") {
                LocalGroupedCard {
                    LocalGroupSectionHeader(
                        title = Lang.t("Folders"),
                        countText = folders.size.toString(),
                    )
                    folders.forEachIndexed { i, folder ->
                        if (i > 0) LocalGroupRowDivider()
                        LocalGroupRow(
                            title = folder.name,
                            subtitle = Lang.t("{} songs").replace("{}", folder.songs.size.toString()),
                            artUri = folder.songs.firstNotNullOfOrNull { it.albumArtUri },
                            onClick = { sheetState = Triple(folder.name, folder.path, folder.songs) },
                        )
                    }
                }
            }
        }
    }
}

