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

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.extensions.CatalogStatus
import com.music.spotui.extensions.ExtensionAccount
import com.music.spotui.extensions.ExtensionCharts
import com.music.spotui.extensions.ExtensionFeature
import com.music.spotui.extensions.ExtensionIssues
import com.music.spotui.extensions.ExtensionListing
import com.music.spotui.extensions.ExtensionPhase
import com.music.spotui.extensions.ExtensionStore
import com.music.spotui.extensions.ExtensionTexts
import com.music.spotui.extensions.ExtensionsState
import com.music.spotui.extensions.LosslessPrompt
import com.music.spotui.extensions.LosslessSources
import com.music.spotui.extensions.OrderRecommendations
import com.music.spotui.plugin.host.bundle.LocalNetworkAccess
import com.music.spotui.plugins.SpotishitPlugins
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.horizontalFadingEdges
import com.music.spotui.ui.components.partOfRow
import com.music.spotui.ui.components.switchRow
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.window.acrossPage
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.ui.window.pageSide
import com.music.spotui.update.AppNotice
import com.music.spotui.update.AppNoticeKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The extension store: Discover, Lossless, Search and Installed tabs over the store's own bottom
 * bar (the app's tab bar and mini player are hidden while it is open). The source orders are
 * arranged on the Settings quality pages.
 *
 * [initialTab] opens a tab directly, for example Lossless when the listener chose Lossless
 * quality without a lossless extension.
 */
@Composable
internal fun ExtensionStoreBody(
    store: ExtensionStore,
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenApproval: (String) -> Unit,
    onOpenDangerousMode: (String) -> Unit,
    initialTab: StoreTab = StoreTab.Discover,
) {
    val context = LocalContext.current
    val state by store.state.collectAsState()
    val scope = rememberCoroutineScope()
    var tabName by rememberSaveable { mutableStateOf(initialTab.name) }
    val tab = StoreTab.valueOf(tabName)
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    val dialogs = remember { StoreDialogs() }

    val host = SpotishitPlugins.host

    LaunchedEffect(store) { store.refreshCatalog(force = false) }

    // Whether a lossless source is active is read off the main thread whenever the installed
    // extensions change.
    var losslessActive by remember { mutableStateOf(false) }
    var refreshKey by remember { mutableStateOf(0) }
    LaunchedEffect(state.installed, refreshKey) {
        losslessActive = withContext(Dispatchers.Default) { runCatching { LosslessSources.anyActive() }.getOrDefault(false) }
    }

    val install: (ExtensionListing) -> Unit = { listing ->
        if (listing.hostAccounts.isNotEmpty() && !state.allowHostAccounts) {
            dialogs.hostAccountInstall = listing
        } else {
            scope.launch { installWithOffer(context, store, listing) }
        }
    }
    val update: (ExtensionListing) -> Unit = { listing -> scope.launch { store.update(listing.id) } }
    val open: (ExtensionListing) -> Unit = { listing -> onOpenDetail(listing.id) }

    // The system file picker for "Install from a file". `.sxt` has no MIME type the picker knows,
    // so every file is offered and the choice is checked after it is read.
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { installExtensionFile(context, uri, store) }
    }
    val installFromFile: () -> Unit = {
        runCatching { pickFile.launch(arrayOf("*/*")) }
            .onFailure { AppNotice.error(Lang.t("No file picker available")) }
    }

    BackHandler(enabled = category != null || tab != StoreTab.Discover) {
        if (category != null) category = null else tabName = StoreTab.Discover.name
    }

    // The catalogue is written in English, so only listeners of other languages need it translated.
    val written = remember(state.discover, state.installed) {
        if (ExtensionTexts.target() == "en") emptyList() else storeListings(state)
    }
    val translations = rememberExtensionTranslations(
        remember(written) { listedTexts(written) },
        remember(written) { written.map { it.name } },
    )
    val updates = state.installed.count { it.phase is ExtensionPhase.UpdateAvailable }
    CompositionLocalProvider(LocalExtensionText provides translations::of) {
        Column(Modifier.fillMaxSize().background(StorePalette.Background)) {
            StoreStatusScrim(StorePalette.Background, resetKey = tab to category, modifier = Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = tab to category,
                    transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                    label = "store tab",
                ) { (shown, shownCategory) ->
                    when (shown) {
                        StoreTab.Discover -> if (shownCategory != null) {
                            StoreCategoryPage(
                                key = shownCategory,
                                state = state,
                                onBack = { category = null },
                                onOpen = open,
                                onInstall = install,
                                onUpdate = update,
                            )
                        } else {
                            StoreDiscover(
                                state = state,
                                losslessActive = losslessActive,
                                updates = updates,
                                onBack = onBack,
                                onOpen = open,
                                onInstall = install,
                                onUpdate = update,
                                onCategory = { category = it },
                                onTab = { tabName = it.name },
                                onRetry = { scope.launch { store.refreshCatalog(force = true) } },
                            )
                        }
                        StoreTab.Lossless -> StoreLossless(
                            state = state,
                            losslessActive = losslessActive,
                            onOpen = open,
                            onInstall = install,
                            onUpdate = update,
                            onTurnOn = { listing -> scope.launch { store.setEnabled(listing.id, true) } },
                            onChanged = { refreshKey++ },
                        )
                        StoreTab.Search -> StoreSearch(
                            state = state,
                            onOpen = open,
                            onInstall = install,
                            onUpdate = update,
                        )
                        StoreTab.Installed -> StoreInstalled(
                            store = store,
                            state = state,
                            dialogs = dialogs,
                            onOpenDetail = onOpenDetail,
                            onOpenApproval = onOpenApproval,
                            onOpenDangerousMode = onOpenDangerousMode,
                            onInstallFromFile = installFromFile,
                        )
                    }
                }
            }
            StoreBottomBar(selected = tab, badge = updates > 0) { picked ->
                category = null
                tabName = picked.name
            }
        }
    }

    StoreDialogHost(store = store, state = state, dialogs = dialogs)
}

/** Installs [listing], whose card then shows it, and offers Lossless with it when that choice is waiting. */
internal suspend fun installWithOffer(context: android.content.Context, store: ExtensionStore, listing: ExtensionListing) {
    if (!store.install(listing.id)) return
    if (listing.lossless && LosslessPrompt.pending(context) != null) {
        AppNotice.show(
            Lang.format("{} added", listing.name),
            AppNoticeKind.SUCCESS,
            AppNotice.LONG_MS,
            Lang.t("Use Lossless"),
        ) {
            LosslessPrompt.switchToLossless(context)
            LosslessSetupNotice.afterLosslessOn(context)
        }
    }
}

/** Listings of the store, without duplicates: catalog entries first, then installed-only ones. */
internal fun storeListings(state: ExtensionsState): List<ExtensionListing> {
    val byId = LinkedHashMap<String, ExtensionListing>()
    for (listing in state.discover) byId[listing.id] = listing
    for (listing in state.installed) byId[listing.id] = listing
    return byId.values.toList()
}

/** Extensions for the featured cards: lossless sources not yet installed first, then the rest. */
private fun featured(all: List<ExtensionListing>): List<ExtensionListing> =
    all.filter { it.phase !is ExtensionPhase.Broken }
        .sortedWith(
            compareByDescending<ExtensionListing> { it.lossless && it.phase is ExtensionPhase.NotInstalled }
                .thenByDescending { (it.phase as? ExtensionPhase.NotInstalled)?.available == true }
                .thenByDescending { it.brandColor != null }
                .thenByDescending { it.installs },
        )
        .take(5)

/** A short headline for a featured card. */
private fun headlineOf(listing: ExtensionListing): String = when {
    listing.lossless && ExtensionFeature.Download in listing.features -> Lang.t("Play and save songs in lossless FLAC")
    listing.lossless -> Lang.t("Play songs in lossless FLAC")
    "radio" in listing.id.lowercase() -> Lang.t("Live radio stations to play")
    ExtensionFeature.Lyrics in listing.features && ExtensionFeature.Play !in listing.features -> Lang.t("Synced lyrics for your songs")
    ExtensionFeature.Look in listing.features -> Lang.t("A new look for Spotishit")
    ExtensionFeature.Download in listing.features && ExtensionFeature.Play !in listing.features -> Lang.t("Save songs to listen offline")
    else -> listing.tagline.ifBlank { listing.name }
}

private fun brandOf(listing: ExtensionListing): Color =
    listing.brandColor?.let { Color(it.toInt()) } ?: StorePalette.Accent

// ---------------------------------------------------------------------------------------------
// Discover
// ---------------------------------------------------------------------------------------------

@Composable
private fun StoreDiscover(
    state: ExtensionsState,
    losslessActive: Boolean,
    updates: Int,
    onBack: () -> Unit,
    onOpen: (ExtensionListing) -> Unit,
    onInstall: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
    onCategory: (String) -> Unit,
    onTab: (StoreTab) -> Unit,
    onRetry: () -> Unit,
) {
    val all = remember(state) { storeListings(state) }
    val notInstalled = all.filter { it.phase is ExtensionPhase.NotInstalled }
    val hero = remember(all) { featured(all) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = 24.dp)) {
        item(key = "hero") {
            if (hero.isNotEmpty()) {
                FeaturedHero(hero, updates, onBack, onOpen, onInstall, onUpdate) { onTab(StoreTab.Installed) }
            } else {
                StoreTopBar(Lang.t("Extensions"), onBack = onBack)
            }
        }
        item(key = "chips") {
            val chipList = rememberLazyListState()
            LazyRow(
                state = chipList,
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(top = 16.dp, bottom = 8.dp).horizontalFadingEdges(chipList),
            ) {
                item { StoreChip(Lang.t("Top charts"), StoreGlyph.Chart) { onCategory(CATEGORY_TOP) } }
                item { StoreChip(Lang.t("Lossless"), StoreGlyph.Lossless) { onTab(StoreTab.Lossless) } }
                item { StoreChip(Lang.t("Music sources"), StoreGlyph.Play) { onCategory(CATEGORY_PLAY) } }
                item { StoreChip(Lang.t("Downloads"), StoreGlyph.Download) { onCategory(CATEGORY_DOWNLOAD) } }
                item { StoreChip(Lang.t("Lyrics"), StoreGlyph.Lyrics) { onCategory(CATEGORY_LYRICS) } }
                item { StoreChip(Lang.t("Looks"), StoreGlyph.Look) { onCategory(CATEGORY_LOOK) } }
            }
        }
        if (state.catalogStatus is CatalogStatus.Offline) {
            item(key = "offline") {
                StoreNoticeCard(
                    title = Lang.t("Couldn't load the store"),
                    body = Lang.t("Your extensions still work."),
                    action = Lang.t("Retry"),
                    onAction = onRetry,
                )
            }
        }
        if (!losslessActive) {
            item(key = "lossless_promo") { LosslessPromo { onTab(StoreTab.Lossless) } }
        }
        val suggested = notInstalled.sortedWith(
            compareByDescending<ExtensionListing> { it.lossless }.thenByDescending { it.installs },
        )
        if (suggested.isNotEmpty()) {
            item(key = "suggested_header") {
                StoreSectionHeader(Lang.t("Suggested for you"), modifier = Modifier.padding(top = 14.dp)) { onCategory(CATEGORY_ALL) }
            }
            item(key = "suggested") { TileRow(suggested.take(10), onOpen) }
        }
        val lossless = all.filter { it.lossless }
        if (lossless.isNotEmpty()) {
            item(key = "lossless_header") {
                StoreSectionHeader(
                    Lang.t("Lossless sources"),
                    modifier = Modifier.padding(top = 18.dp),
                ) { onTab(StoreTab.Lossless) }
            }
            items(lossless.take(3), key = { "lossless_" + it.id }) { listing ->
                StoreListRow(listing, { onOpen(listing) }, { onInstall(listing) }, { onUpdate(listing) })
            }
        }
        val top = all.sortedByDescending { it.installs }.take(5)
        if (top.isNotEmpty()) {
            item(key = "top_header") {
                StoreSectionHeader(Lang.t("Top charts"), modifier = Modifier.padding(top = 18.dp)) { onCategory(CATEGORY_TOP) }
            }
            itemsIndexed(top, key = { _, it -> "top_" + it.id }) { index, listing ->
                StoreListRow(listing, { onOpen(listing) }, { onInstall(listing) }, { onUpdate(listing) }, rank = index + 1)
            }
        }
        val fresh = all.filter { !it.updatedAt.isNullOrBlank() }.sortedByDescending { it.updatedAt }
        if (fresh.size >= 2) {
            item(key = "new_header") {
                StoreSectionHeader(Lang.t("New and noteworthy"), modifier = Modifier.padding(top = 18.dp))
            }
            item(key = "new") { TileRow(fresh.take(10), onOpen) }
        }
        val extras = all.filter {
            !it.lossless && (ExtensionFeature.Lyrics in it.features || ExtensionFeature.Look in it.features ||
                ExtensionFeature.Blocks in it.features)
        }
        if (extras.isNotEmpty()) {
            item(key = "extras_header") {
                StoreSectionHeader(Lang.t("Lyrics and looks"), modifier = Modifier.padding(top = 18.dp)) { onCategory(CATEGORY_LYRICS_LOOK) }
            }
            item(key = "extras") { TileRow(extras.take(10), onOpen) }
        }
        item(key = "footer") {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StoreIcon(StoreGlyph.Shield, StorePalette.TextSecondary, size = 18.dp)
                Spacer(Modifier.width(10.dp))
                StoreText(
                    Lang.t("Every extension runs in a sandbox."),
                    12.sp,
                    color = StorePalette.TextSecondary,
                    maxLines = 3,
                    lineHeight = 16.sp,
                )
            }
        }
    }
}

@Composable
private fun TileRow(listings: List<ExtensionListing>, onOpen: (ExtensionListing) -> Unit) {
    LazyRow(
        contentPadding = pagePadding(side = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.acrossPage().padding(top = 8.dp),
    ) {
        items(listings, key = { it.id }) { listing -> StoreAppTile(listing, { onOpen(listing) }) }
    }
}

/**
 * The featured card at the top of Discover: a large card in the extension's colour that reaches
 * behind the status bar, with its artwork, a headline and an app row with the action button.
 * Several featured extensions page sideways.
 */
@Composable
private fun FeaturedHero(
    listings: List<ExtensionListing>,
    updates: Int,
    onBack: () -> Unit,
    onOpen: (ExtensionListing) -> Unit,
    onInstall: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
    onUpdates: () -> Unit,
) {
    val pager = rememberPagerState(pageCount = { listings.size })
    Box(Modifier.acrossPage()) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth()) { page ->
            val listing = listings[page]
            val brand = brandOf(listing)
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStart = 30.dp, bottomEnd = 30.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(lerp(brand, Color.Black, 0.25f), lerp(brand, Color.Black, 0.62f), lerp(brand, Color.Black, 0.80f)),
                        ),
                    )
                    .quietClick(role = Role.Button) { onOpen(listing) },
            ) {
                Box(Modifier.fillMaxWidth().height(300.dp)) {
                    FeaturedArtwork(
                        id = listing.id,
                        brand = brand,
                        variant = page % 2,
                        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(top = 48.dp),
                    )
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent, lerp(brand, Color.Black, 0.62f)))),
                    )
                    Row(
                        Modifier.align(Alignment.BottomStart).insidePage().padding(horizontal = 24.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (listing.lossless) {
                            LosslessBadge(onDark = false)
                            Spacer(Modifier.width(8.dp))
                        }
                        StoreText(
                            categoryOf(listing) ?: Lang.t("Extension"),
                            13.sp,
                            color = Color.White.copy(alpha = 0.8f),
                            weight = FontWeight.SemiBold,
                        )
                    }
                }
                StoreText(
                    xt(headlineOf(listing)),
                    30.sp,
                    color = Color.White,
                    weight = FontWeight.Bold,
                    maxLines = 2,
                    lineHeight = 36.sp,
                    modifier = Modifier.insidePage().padding(horizontal = 24.dp),
                )
                Row(
                    Modifier.insidePage().fillMaxWidth().padding(start = 24.dp, end = 20.dp, top = 18.dp, bottom = 22.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ExtensionIcon(
                        id = listing.id,
                        name = listing.name,
                        iconUrl = listing.iconUrl,
                        brandColor = listing.brandColor,
                        size = 56.dp,
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        StoreText(listing.name, 17.sp, color = Color.White, weight = FontWeight.Medium)
                        StoreText(
                            listOfNotNull(listing.publisherName, formatExtensionSize(listing.sizeBytes)).joinToString(" · "),
                            13.sp,
                            color = Color.White.copy(alpha = 0.72f),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        StoreActionButton(listing, { onInstall(listing) }, { onUpdate(listing) }, { onOpen(listing) })
                        StoreText(Lang.t("Sandboxed"), 11.sp, color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
        // Top bar over the card: leave the store on the left, updates on the right.
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIconButton(StoreGlyph.Back, Lang.t("Back"), onBack)
            Spacer(Modifier.weight(1f))
            Box {
                RoundIconButton(StoreGlyph.Bell, Lang.t("Updates"), onUpdates)
                if (updates > 0) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(18.dp)
                            .clip(CircleShape)
                            .background(StorePalette.Accent),
                        contentAlignment = Alignment.Center,
                    ) {
                        StoreText(updates.coerceAtMost(9).toString(), 11.sp, color = Color.Black, weight = FontWeight.Bold)
                    }
                }
            }
        }
        if (listings.size > 1) {
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                repeat(listings.size) { i ->
                    Box(
                        Modifier
                            .size(width = if (i == pager.currentPage) 16.dp else 6.dp, height = 6.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = if (i == pager.currentPage) 0.9f else 0.35f)),
                    )
                }
            }
        }
    }
}

/** A round translucent button with a line icon, for the top bar over the featured card. */
@Composable
private fun RoundIconButton(glyph: StoreGlyph, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.32f))
            .quietClick(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        StoreIcon(glyph, Color.White, size = 22.dp)
    }
}

/** How many extensions are installed, the line under the title of the Installed page. */
internal fun installedCount(count: Int): String =
    if (count == 1) Lang.t("1 extension on this phone") else Lang.format("{} extensions on this phone", count)

/** The plain top bar of the store's other pages: an optional back arrow and a large title. */
@Composable
internal fun StoreTopBar(title: String, subtitle: String? = null, onBack: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 6.dp)) {
        if (onBack != null) {
            Row(
                Modifier
                    .padding(horizontal = 12.dp)
                    .heightIn(min = 44.dp)
                    .quietClick(role = Role.Button, onClick = onBack),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StoreIcon(StoreGlyph.Back, StorePalette.Accent, size = 22.dp)
                StoreText(Lang.t("Back"), 16.sp, color = StorePalette.Accent)
            }
        } else {
            Spacer(Modifier.height(14.dp))
        }
        StoreText(title, 32.sp, weight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp))
        if (subtitle != null) {
            StoreText(
                subtitle,
                14.sp,
                color = StorePalette.TextSecondary,
                maxLines = 4,
                lineHeight = 19.sp,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
    }
}

/** A rounded card with a title, a line of text and a button, used for notices and offers. */
@Composable
internal fun StoreNoticeCard(
    title: String,
    body: String,
    action: String? = null,
    onAction: () -> Unit = {},
    eyebrow: String? = null,
    accent: Boolean = false,
    secondary: String? = null,
    onSecondary: () -> Unit = {},
) {
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(StorePalette.Surface)
            .let { if (accent) it.border(1.dp, StorePalette.Accent.copy(alpha = 0.45f), RoundedCornerShape(18.dp)) else it }
            .padding(18.dp),
    ) {
        if (eyebrow != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StoreIcon(StoreGlyph.Spark, StorePalette.Accent, size = 14.dp, filled = true)
                Spacer(Modifier.width(6.dp))
                StoreText(eyebrow, 12.sp, color = StorePalette.Accent, weight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(6.dp))
        }
        StoreText(title, 17.sp, weight = FontWeight.SemiBold, maxLines = 2, lineHeight = 22.sp)
        if (body.isNotBlank()) {
            StoreText(body, 14.sp, color = StorePalette.TextSecondary, maxLines = 3, lineHeight = 19.sp, modifier = Modifier.padding(top = 4.dp))
        }
        if (action != null || secondary != null) {
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (action != null) StorePill(action, primary = true, onClick = onAction)
                if (secondary != null) StorePill(secondary, primary = false, onClick = onSecondary)
            }
        }
    }
}

/** The card that offers lossless extensions while none is installed. */
@Composable
private fun LosslessPromo(onOpen: () -> Unit) {
    Box(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF0E3B22), Color(0xFF07170E))))
            .quietClick(role = Role.Button, onClick = onOpen),
    ) {
        FeaturedArtwork(
            id = "lossless",
            brand = StorePalette.Accent,
            variant = 1,
            modifier = Modifier.matchParentSize().padding(start = if (pageSide() > 0.dp) 340.dp else 120.dp),
        )
        Column(Modifier.padding(20.dp)) {
            LosslessBadge(onDark = false)
            Spacer(Modifier.height(10.dp))
            StoreText(Lang.t("Hear songs in lossless FLAC"), 20.sp, color = Color.White, weight = FontWeight.Bold, maxLines = 2)
            Spacer(Modifier.height(14.dp))
            StorePill(Lang.t("See lossless extensions"), primary = true, onClick = onOpen)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Category pages
// ---------------------------------------------------------------------------------------------

internal const val CATEGORY_ALL = "all"
internal const val CATEGORY_TOP = "top"
internal const val CATEGORY_PLAY = "play"
internal const val CATEGORY_DOWNLOAD = "download"
internal const val CATEGORY_LYRICS = "lyrics"
internal const val CATEGORY_LOOK = "look"
internal const val CATEGORY_LYRICS_LOOK = "lyrics_look"

@Composable
private fun StoreCategoryPage(
    key: String,
    state: ExtensionsState,
    onBack: () -> Unit,
    onOpen: (ExtensionListing) -> Unit,
    onInstall: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
) {
    val all = remember(state) { storeListings(state) }
    val (title, list) = when (key) {
        CATEGORY_TOP -> Lang.t("Top charts") to all.sortedByDescending { it.installs }
        CATEGORY_PLAY -> Lang.t("Music sources") to all.filter { ExtensionFeature.Play in it.features }
        CATEGORY_DOWNLOAD -> Lang.t("Downloads") to all.filter { ExtensionFeature.Download in it.features }
        CATEGORY_LYRICS -> Lang.t("Lyrics") to all.filter { ExtensionFeature.Lyrics in it.features }
        CATEGORY_LOOK -> Lang.t("Looks") to all.filter { ExtensionFeature.Look in it.features || ExtensionFeature.Blocks in it.features }
        CATEGORY_LYRICS_LOOK -> Lang.t("Lyrics and looks") to all.filter {
            ExtensionFeature.Lyrics in it.features || ExtensionFeature.Look in it.features || ExtensionFeature.Blocks in it.features
        }
        else -> Lang.t("All extensions") to all.sortedBy { it.name.lowercase() }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = 24.dp)) {
        item(key = "top") { StoreTopBar(title, onBack = onBack) }
        if (list.isEmpty()) {
            item(key = "empty") {
                StoreText(
                    Lang.t("Nothing here yet."),
                    15.sp,
                    color = StorePalette.TextSecondary,
                    modifier = Modifier.padding(20.dp),
                )
            }
        }
        // Listing keys carry a prefix so an extension id can never equal one of the fixed row
        // keys above ("top", "empty"); a repeated key stops the list.
        itemsIndexed(list, key = { _, it -> "x_" + it.id }) { index, listing ->
            StoreListRow(
                listing,
                { onOpen(listing) },
                { onInstall(listing) },
                { onUpdate(listing) },
                rank = if (key == CATEGORY_TOP) index + 1 else null,
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Lossless
// ---------------------------------------------------------------------------------------------

@Composable
private fun StoreLossless(
    state: ExtensionsState,
    losslessActive: Boolean,
    onOpen: (ExtensionListing) -> Unit,
    onInstall: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
    onTurnOn: (ExtensionListing) -> Unit,
    onChanged: () -> Unit,
) {
    val context = LocalContext.current
    val all = remember(state) { storeListings(state).filter { it.lossless } }
    val installed = all.filter { it.phase !is ExtensionPhase.NotInstalled }
    val available = all.filter { it.phase is ExtensionPhase.NotInstalled }
    var losslessOn by remember {
        mutableStateOf(
            LosslessPrompt.losslessChosen(context) ||
                context.getSharedPreferences("settings_prefs", android.content.Context.MODE_PRIVATE)
                    .getString("stream_quality_cellular", "HIGH") == "LOSSLESS",
        )
    }
    var pendingKey by remember { mutableStateOf(LosslessPrompt.pending(context)) }
    val pending = pendingKey != null
    val installedButOff = installed.isNotEmpty() && installed.none { it.enabled }
    val host = SpotishitPlugins.host
    val switchLossless: () -> Unit = {
        LosslessPrompt.switchToLossless(context)
        pendingKey = null
        losslessOn = LosslessPrompt.losslessChosen(context) ||
            context.getSharedPreferences("settings_prefs", android.content.Context.MODE_PRIVATE)
                .getString("stream_quality_cellular", "HIGH") == "LOSSLESS"
        onChanged()
        LosslessSetupNotice.afterLosslessOn(context)
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = 24.dp)) {
        item(key = "top") {
            StoreTopBar(Lang.t("Lossless"))
        }
        when {
            !losslessActive && installedButOff -> item(key = "prompt") {
                StoreNoticeCard(
                    eyebrow = if (pending) Lang.t("You chose Lossless") else null,
                    title = Lang.t("Your lossless sources are off"),
                    body = Lang.t("Turn one on below."),
                    accent = true,
                )
            }
            !losslessActive -> item(key = "prompt") {
                StoreNoticeCard(
                    eyebrow = if (pending) Lang.t("You chose Lossless") else null,
                    title = Lang.t("No lossless source installed yet"),
                    body = Lang.t("Install one below."),
                    accent = true,
                )
            }
            // Offer to switch back to Lossless once a source is ready.
            pending -> item(key = "pending") {
                StoreNoticeCard(
                    eyebrow = Lang.t("You chose Lossless"),
                    title = Lang.t("A lossless source is ready"),
                    body = Lang.t(
                        if (pendingKey == "cell_quality") "Switch mobile data quality to Lossless now?"
                        else "Switch Wi-Fi quality to Lossless now?",
                    ),
                    action = Lang.t("Use Lossless"),
                    onAction = switchLossless,
                    accent = true,
                )
            }
            !losslessOn -> item(key = "switch") {
                StoreNoticeCard(
                    eyebrow = Lang.t("Ready"),
                    title = Lang.t("Lossless quality is off"),
                    body = "",
                    action = Lang.t("Use Lossless"),
                    onAction = switchLossless,
                    accent = true,
                )
            }
        }
        if (installed.isNotEmpty()) {
            item(key = "installed_header") { StoreSectionHeader(Lang.t("Installed"), modifier = Modifier.padding(top = 10.dp)) }
            items(installed, key = { "i_" + it.id }) { listing ->
                val summary = host?.dispatcher?.sourceTimings?.summary(listing.id, true)
                val measured = summary?.let { com.music.spotui.plugin.host.dispatch.OrderAdvice.measureOf(it) }
                StoreListRow(
                    listing,
                    { onOpen(listing) },
                    { onInstall(listing) },
                    { onUpdate(listing) },
                    // Measured times describe a working source; one that is off or waiting for its
                    // sign-in shows that state instead.
                    detail = measured?.takeIf { listing.enabled && listing.account !is ExtensionAccount.SignedOut }
                        ?.let { measureText(it.servedMs, it.servedRate, it.samples, withSamples = false) }
                        ?: xt(extensionStatusPhrase(listing)),
                    onTurnOn = { onTurnOn(listing) },
                )
            }
        }
        if (available.isNotEmpty()) {
            item(key = "available_header") {
                StoreSectionHeader(Lang.t("Get a lossless source"), modifier = Modifier.padding(top = 14.dp))
            }
            items(available, key = { "a_" + it.id }) { listing ->
                StoreListRow(listing, { onOpen(listing) }, { onInstall(listing) }, { onUpdate(listing) }, detail = xt(listing.tagline))
            }
        }
        if (all.isEmpty()) {
            item(key = "none") {
                StoreText(
                    Lang.t("None right now."),
                    15.sp,
                    color = StorePalette.TextSecondary,
                    maxLines = 3,
                    modifier = Modifier.padding(20.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Search
// ---------------------------------------------------------------------------------------------

private enum class SearchFilter(val label: String) { All("All"), Lossless("Lossless"), Play("Plays music"), Download("Downloads"), Lyrics("Lyrics"), Look("Looks") }

@Composable
private fun StoreSearch(
    state: ExtensionsState,
    onOpen: (ExtensionListing) -> Unit,
    onInstall: (ExtensionListing) -> Unit,
    onUpdate: (ExtensionListing) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filterName by rememberSaveable { mutableStateOf(SearchFilter.All.name) }
    val filter = SearchFilter.valueOf(filterName)
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val all = remember(state) { storeListings(state) }
    val words = query.trim().lowercase().split(' ').filter { it.isNotBlank() }
    val results = all.filter { listing ->
        val text = (listing.name + " " + listing.tagline + " " + listing.description + " " + listing.publisherName).lowercase()
        words.all { it in text } && when (filter) {
            SearchFilter.All -> true
            SearchFilter.Lossless -> listing.lossless
            SearchFilter.Play -> ExtensionFeature.Play in listing.features
            SearchFilter.Download -> ExtensionFeature.Download in listing.features
            SearchFilter.Lyrics -> ExtensionFeature.Lyrics in listing.features
            SearchFilter.Look -> ExtensionFeature.Look in listing.features || ExtensionFeature.Blocks in listing.features
        }
    }.sortedWith(compareByDescending<ExtensionListing> { it.name.lowercase().startsWith(words.firstOrNull() ?: "") }.thenBy { it.name.lowercase() })
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = 24.dp)) {
        item(key = "field") {
            Column(Modifier.statusBarsPadding().padding(top = 12.dp)) {
                Row(
                    Modifier
                        .padding(horizontal = 16.dp)
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(26.dp))
                        .background(StorePalette.Surface)
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StoreIcon(StoreGlyph.Search, StorePalette.TextSecondary, size = 20.dp)
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) StoreText(Lang.t("Search extensions"), 17.sp, color = StorePalette.TextSecondary)
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = StorePalette.TextPrimary, fontSize = 17.sp, fontFamily = AppSans),
                            cursorBrush = SolidColor(StorePalette.Accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                    }
                    if (query.isNotEmpty()) {
                        Box(Modifier.size(32.dp).quietClick(role = Role.Button) { query = "" }, contentAlignment = Alignment.Center) {
                            StoreIcon(StoreGlyph.Close, StorePalette.TextSecondary, size = 18.dp)
                        }
                    }
                }
                val filterList = rememberLazyListState()
                LazyRow(
                    state = filterList,
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 12.dp, bottom = 6.dp).horizontalFadingEdges(filterList),
                ) {
                    items(SearchFilter.entries) { f ->
                        val on = f == filter
                        Box(
                            Modifier
                                .heightIn(min = 34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (on) StorePalette.Accent else StorePalette.Surface)
                                .quietClick(role = Role.Button) { filterName = f.name }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            StoreText(
                                Lang.t(f.label),
                                14.sp,
                                color = if (on) Color.Black else StorePalette.TextPrimary,
                                weight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }
        if (results.isEmpty()) {
            item(key = "empty") {
                StoreText(
                    if (query.isBlank()) Lang.t("No extensions in this group yet.") else Lang.format("Nothing matches \"{}\".", query.trim()),
                    15.sp,
                    color = StorePalette.TextSecondary,
                    maxLines = 3,
                    modifier = Modifier.padding(20.dp),
                )
            }
        } else if (query.isBlank()) {
            item(key = "browse") { StoreSectionHeader(Lang.t("Browse all"), modifier = Modifier.padding(top = 8.dp)) }
        }
        // Prefixed for the same reason as the category list: "field", "empty" and "browse" are
        // fixed keys in this list.
        items(results, key = { "x_" + it.id }) { listing ->
            StoreListRow(listing, { onOpen(listing) }, { onInstall(listing) }, { onUpdate(listing) }, detail = xt(listing.tagline))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Installed
// ---------------------------------------------------------------------------------------------

@Composable
private fun StoreInstalled(
    store: ExtensionStore,
    state: ExtensionsState,
    dialogs: StoreDialogs,
    onOpenDetail: (String) -> Unit,
    onOpenApproval: (String) -> Unit,
    onOpenDangerousMode: (String) -> Unit,
    onInstallFromFile: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val host = SpotishitPlugins.host
    val updates = state.installed.filter { it.phase is ExtensionPhase.UpdateAvailable }
    // Extensions that cannot work until the listener does something come first, each with the
    // button that resolves it; the rest follow in the usual list.
    val quietChecks by ExtensionIssues.quietChecks.collectAsState()
    val issues = state.installed.mapNotNull { listing -> ExtensionIssues.shown(listing, quietChecks)?.let { listing to it } }
    val issueIds = issues.map { it.first.id }.toSet()
    val others = state.installed.filter { it.id !in issueIds }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = pagePadding(bottom = 24.dp)) {
        item(key = "top") {
            StoreTopBar(Lang.t("Installed"), subtitle = installedCount(state.installed.size))
        }
        if (updates.isNotEmpty()) {
            item(key = "updates") {
                StoreNoticeCard(
                    title = if (updates.size == 1) Lang.t("1 update ready") else Lang.format("{} updates ready", updates.size),
                    body = updates.joinToString(", ") { it.name },
                    action = Lang.t("Update all"),
                    onAction = { scope.launch { updates.forEach { store.update(it.id) } } },
                    accent = true,
                )
            }
        }
        if (issues.isNotEmpty()) {
            item(key = "attention") {
                AttentionCard(
                    issues = issues,
                    onOpen = { onOpenDetail(it.id) },
                    onFix = { listing, issue ->
                        when (issue.fix) {
                            ExtensionIssues.Fix.SIGN_IN, ExtensionIssues.Fix.RUN_CHECK ->
                                if (!store.startSignIn(listing.id)) onOpenDetail(listing.id)
                            else -> onOpenDetail(listing.id)
                        }
                    },
                    onToggle = { listing -> scope.launch { store.setEnabled(listing.id, !listing.enabled) } },
                )
            }
        }
        item(key = "list") {
            if (issues.isNotEmpty() && others.isNotEmpty()) {
                StoreSectionHeader(Lang.t("Working"), modifier = Modifier.padding(top = 22.dp, bottom = 6.dp))
            } else {
                Spacer(Modifier.height(8.dp))
            }
            if (others.isNotEmpty() || state.installed.isEmpty()) StoreGroup {
                if (state.installed.isEmpty()) {
                    StoreText(
                        Lang.t("No extensions yet. Find some in Discover."),
                        15.sp,
                        color = StorePalette.TextSecondary,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                others.forEachIndexed { index, listing ->
                    if (index > 0) StoreGroupLine(inset = 76.dp)
                    InstalledRow(
                        listing = listing,
                        onOpen = { onOpenDetail(listing.id) },
                        onToggle = { on -> scope.launch { store.setEnabled(listing.id, on) } },
                        onRemove = { dialogs.removeTarget = listing },
                    )
                }
            }
        }
        item(key = "settings") {
            StoreSectionHeader(Lang.t("Settings"), modifier = Modifier.padding(top = 22.dp, bottom = 6.dp))
            StoreGroup {
                SwitchRow(Lang.t("Automatic updates"), null, state.autoUpdate) { scope.launch { store.setAutoUpdate(it) } }
                StoreGroupLine()
                ChartsSharingRow()
                StoreGroupLine()
                TranslateExtensionsRow()
                StoreGroupLine()
                LocalNetworkRow()
                StoreGroupLine()
                SwitchRow(
                    Lang.t("Allow extensions account credentials"),
                    Lang.t("Share your active Spotify session (read-only) with extensions that declare host account access."),
                    state.allowHostAccounts,
                ) { scope.launch { store.setAllowHostAccounts(it) } }
                StoreGroupLine()
                SwitchRow(
                    Lang.t("Developer mode"),
                    Lang.t("Allow installing extensions from unknown sources."),
                    state.developerMode,
                ) { on -> if (on) dialogs.confirmDeveloperMode = true else scope.launch { store.setDeveloperMode(false) } }
                StoreGroupLine()
                StoreLinkRow(
                    title = Lang.t("Install from a file"),
                    subtitle = Lang.t("A .sxt extension or an Orpheon .zip saved on this phone."),
                    onClick = onInstallFromFile,
                )
                StoreGroupLine()
                StoreLinkRow(
                    title = Lang.t("Install Orpheon extension"),
                    subtitle = Lang.t("Install from a GitHub, GitLab, Codeberg or .zip address."),
                    onClick = { dialogs.orpheonAddress = true },
                )
            }
        }
        if (state.advanced.isNotEmpty() || state.developerMode) {
            item(key = "developer") {
                StoreSectionHeader(Lang.t("Developer extensions"), modifier = Modifier.padding(top = 22.dp, bottom = 6.dp))
                StoreGroup {
                    if (state.advanced.isEmpty()) {
                        StoreText(
                            Lang.t("No developer APK extensions installed."),
                            15.sp,
                            color = StorePalette.TextSecondary,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    state.advanced.forEachIndexed { index, listing ->
                        if (index > 0) StoreGroupLine(inset = 76.dp)
                        StoreExtensionRowFrame(
                            listing = listing,
                            onOpen = { onOpenDetail(listing.id) },
                            endPadding = 12.dp,
                            body = {
                                StoreText(listing.name, 16.sp)
                                StoreText(xt(extensionStatusPhrase(listing)), 13.sp, color = extensionStatusColor(listing))
                                val dangerous = listing.kind == com.music.spotui.extensions.ExtensionKind.Dangerous ||
                                    host?.catalog?.findById(listing.id)?.dangerousModeRequested == true
                                if (dangerous) {
                                    StoreText(
                                        Lang.t("Dangerous Mode"),
                                        13.sp,
                                        color = StorePalette.Warning,
                                        weight = FontWeight.SemiBold,
                                        modifier = Modifier.quietClick { onOpenDangerousMode(listing.id) }.padding(top = 4.dp),
                                    )
                                }
                            },
                            trailing = {
                                if (listing.statusText == "Needs approval") {
                                    StorePill(Lang.t("Approve"), primary = true) { onOpenApproval(listing.id) }
                                } else {
                                    ExtensionSwitch(
                                        checked = listing.enabled,
                                        onCheckedChange = { on -> scope.launch { store.setEnabled(listing.id, on) } },
                                        modifier = Modifier.semantics { contentDescription = Lang.name(listing.name) },
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StoreExtensionRowFrame(
    listing: ExtensionListing,
    onOpen: () -> Unit,
    endPadding: androidx.compose.ui.unit.Dp = 0.dp,
    body: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
    trailing: @Composable () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .quietClick(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ExtensionIcon(listing.name, listing.iconUrl, listing.brandColor, size = 44.dp, id = listing.id)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).padding(end = endPadding), content = body)
        trailing()
    }
}

/** A settings row with a title, a short explanation and a chevron, which runs [onClick]. */
@Composable
private fun StoreLinkRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .quietClick(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            StoreText(title, 16.sp)
            StoreText(subtitle, 13.sp, color = StorePalette.TextSecondary, maxLines = 2)
        }
        Chevron(ChevronDirection.Right, StorePalette.TextSecondary, size = 14.dp)
    }
}

/**
 * The extensions that need the listener, on one glass card at the top of the Installed tab. Each
 * entry names the extension and its problem in full, with the button that resolves it
 * ([ExtensionIssues.actionLabel]) and a quieter Turn off pill on a row of their own, so long
 * problems and labels are never squeezed. The card ends with the switch for the yellow
 * warning dots of every extension ([ExtensionIssues.setDotsEnabled]).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AttentionCard(
    issues: List<Pair<ExtensionListing, ExtensionIssues.Issue>>,
    onOpen: (ExtensionListing) -> Unit,
    onFix: (ExtensionListing, ExtensionIssues.Issue) -> Unit,
    onToggle: (ExtensionListing) -> Unit,
) {
    val context = LocalContext.current
    val dotsOn by ExtensionIssues.dotsEnabled.collectAsState()
    StoreGlassCard(StorePalette.Warning, Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            com.music.spotui.ui.components.AttentionDot(size = 9.dp)
            Spacer(Modifier.width(9.dp))
            StoreText(Lang.t("Needs your attention"), 14.sp, color = StorePalette.Warning, weight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (issues.size > 1) {
                StoreText(issues.size.toString(), 13.sp, color = StorePalette.Warning, weight = FontWeight.Bold)
            }
        }
        issues.forEachIndexed { index, (listing, issue) ->
            if (index > 0) {
                Spacer(Modifier.padding(top = 14.dp).fillMaxWidth().height(0.5.dp).background(Color.White.copy(alpha = 0.10f)))
            }
            Row(
                Modifier
                    .padding(top = 14.dp)
                    .fillMaxWidth()
                    .quietClick(role = Role.Button) { onOpen(listing) },
                verticalAlignment = Alignment.Top,
            ) {
                ExtensionIcon(listing.name, listing.iconUrl, listing.brandColor, size = 44.dp, id = listing.id)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    StoreText(listing.name, 16.sp, weight = FontWeight.SemiBold)
                    StoreText(
                        xt(Lang.t(issue.problem)),
                        13.5.sp,
                        color = StorePalette.TextPrimary.copy(alpha = 0.72f),
                        maxLines = 4,
                        lineHeight = 18.sp,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(top = 10.dp),
                    ) {
                        StorePill(Lang.t(ExtensionIssues.actionLabel(issue.fix)), primary = true) { onFix(listing, issue) }
                        StoreGlassPill(Lang.t(if (listing.enabled) "Turn off" else "Turn on")) { onToggle(listing) }
                    }
                }
            }
        }
        Spacer(Modifier.padding(top = 16.dp).fillMaxWidth().height(0.5.dp).background(Color.White.copy(alpha = 0.10f)))
        Row(
            Modifier
                .padding(top = 12.dp)
                .fillMaxWidth()
                .switchRow(dotsOn)
                .quietClick(role = Role.Switch) { ExtensionIssues.setDotsEnabled(context, !dotsOn) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StoreText(Lang.t("Warning dots"), 15.sp, weight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            ExtensionSwitch(checked = dotsOn, onCheckedChange = { ExtensionIssues.setDotsEnabled(context, it) }, modifier = Modifier.partOfRow())
        }
    }
}

@Composable
private fun InstalledRow(
    listing: ExtensionListing,
    onOpen: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    StoreExtensionRowFrame(
        listing = listing,
        onOpen = onOpen,
        endPadding = 12.dp,
        body = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StoreText(listing.name, 16.sp, modifier = Modifier.weight(1f, fill = false))
                if (listing.lossless) {
                    Spacer(Modifier.width(6.dp))
                    LosslessBadge()
                }
            }
            StoreText(xt(extensionStatusPhrase(listing)), 13.sp, color = extensionStatusColor(listing), modifier = Modifier.padding(top = 2.dp))
            StoreText(
                Lang.t("Remove"),
                13.sp,
                color = StorePalette.TextSecondary,
                weight = FontWeight.Medium,
                modifier = Modifier.padding(top = 4.dp).quietClick(role = Role.Button, onClick = onRemove),
            )
        },
        trailing = {
            val phase = listing.phase
            if (phase is ExtensionPhase.Installing || phase is ExtensionPhase.Updating) {
                StoreActionButton(listing, {}, {}, onOpen)
            } else {
                ExtensionSwitch(
                    checked = listing.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.semantics { contentDescription = Lang.name(listing.name) },
                    enabled = phase !is ExtensionPhase.Broken,
                )
            }
        },
    )
}

/**
 * Lets the listener choose whether this phone's installed extension ids are counted in Top charts.
 * The choice is stored by [ExtensionCharts] and read again when the row is shown.
 */
@Composable
private fun ChartsSharingRow() {
    val context = LocalContext.current
    var sharing by remember { mutableStateOf(ExtensionCharts.sharing(context)) }
    SwitchRow(
        Lang.t("Count my extensions in Top charts"),
        Lang.t("Sends the ids of your installed extensions with a random id, so Top charts show what people use."),
        sharing,
    ) { on ->
        sharing = on
        ExtensionCharts.setSharing(context, on)
    }
}

/** Turns the translation of extension-written text ([ExtensionTexts]) on or off. */
@Composable
private fun TranslateExtensionsRow() {
    val context = LocalContext.current
    val on by ExtensionTexts.on.collectAsState()
    SwitchRow(
        Lang.t("Translate extensions"),
        Lang.format(
            "Shows text written by extensions in your app language, translated by {}.",
            ExtensionTexts.SERVICE,
        ),
        on,
    ) {
        ExtensionTexts.setEnabled(context, it)
    }
}

/** Lets the listener choose when extensions may reach devices on the local network ([LocalNetworkAccess]). */
@Composable
private fun LocalNetworkRow() {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(LocalNetworkAccess.mode(context)) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val names = mapOf(
        LocalNetworkAccess.Mode.OFF to Lang.t("Off"),
        LocalNetworkAccess.Mode.VPN to Lang.t("Only over VPN"),
        LocalNetworkAccess.Mode.ON to Lang.t("On"),
    )
    StoreLinkRow(Lang.t("Local network"), names.getValue(mode)) { choosing = true }
    if (choosing) {
        ChoiceBottomSheet(
            title = Lang.t("Local network"),
            choices = names.map { (value, label) -> value.name to label },
            chosen = mode.name,
            onSelect = { picked ->
                choosing = false
                mode = LocalNetworkAccess.Mode.valueOf(picked)
                LocalNetworkAccess.setMode(context, mode)
            },
            onDismiss = { choosing = false },
        )
    }
}

@Composable
private fun SwitchRow(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .switchRow(checked)
            .quietClick(role = Role.Switch) { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            StoreText(title, 16.sp, maxLines = 2)
            if (detail != null) {
                StoreText(detail, 13.sp, color = StorePalette.TextSecondary, maxLines = 4, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        ExtensionSwitch(checked = checked, onCheckedChange = onChange, modifier = Modifier.partOfRow())
    }
}

/**
 * One line about a measured source: how long it takes to start and how many songs it has, or, for
 * a source that returned no audio in any measured lookup, how long it took to give up.
 */
private fun measureText(servedMs: Long, servedRate: Double, samples: Int, withSamples: Boolean): String {
    val instant = servedMs < OrderRecommendations.INSTANT_MS
    if (servedRate <= 0.0) {
        return when {
            !withSamples -> Lang.format("No audio in {} tries", samples)
            instant -> Lang.format("No audio in {} tries · answers at once", samples)
            else -> Lang.format("No audio in {} tries · gives up after {}", samples, OrderRecommendations.seconds(servedMs))
        }
    }
    val songs = (servedRate * 10).toInt().coerceIn(0, 10)
    val start = if (instant) Lang.t("Starts at once") else Lang.format("Starts in {}", OrderRecommendations.seconds(servedMs))
    return if (withSamples) {
        Lang.format("{} · has {} of 10 songs · {} plays measured", start, songs, samples)
    } else {
        Lang.format("{} · has {} of 10 songs", start, songs)
    }
}
