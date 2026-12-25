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

package com.music.spotui.auto

import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.car.app.CarContext
import androidx.car.app.annotations.ExperimentalCarApi
import androidx.car.app.model.Action
import androidx.car.app.model.GridSection
import androidx.car.app.model.ItemList
import androidx.car.app.model.RowSection
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Section
import androidx.car.app.model.SectionedItemTemplate
import androidx.car.app.model.Tab
import androidx.car.app.model.TabContents
import androidx.car.app.model.TabStyle
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import com.music.spotui.R
import com.music.spotui.stream.Lang
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The first car screen: four tabs with Spotishit's icons.
 *
 * - Home: the recently played items, then the shelves of the Home feed, as grids of covers.
 * - Library: Liked Songs and Downloads, then grids of the listener's playlists, artists (round)
 *   and albums.
 * - Podcasts: New episodes, then the followed shows.
 * - Search: the car keyboard or voice; results show what kind each one is.
 *
 * Every tab starts loading when the screen opens, so switching tabs rarely waits. The selected
 * tab is drawn in a tone of the listener's accent where the host allows custom tab colours.
 */
@UnstableApi
class CarHomeScreen(carContext: CarContext, link: CarLink) : CarScreen(carContext, link) {

    private class TabSpec(val id: String, val title: String, @DrawableRes val icon: Int)

    private val tabs = listOf(
        TabSpec(HOME, Lang.t("Home"), R.drawable.car_tab_home),
        TabSpec(LIBRARY, Lang.t("Library"), R.drawable.car_tab_library),
        TabSpec(PODCASTS, Lang.t("Podcasts"), R.drawable.car_tab_podcasts),
        TabSpec(SEARCH, Lang.t("Search"), R.drawable.car_tab_search),
    )

    private var active = HOME
    private val loaded = HashMap<String, List<Section<*>>>()

    private var query = ""
    private var results: List<MediaItem>? = null
    private var searching = false
    private var searchJob: Job? = null

    init {
        load()
    }

    /** Loads every tab; each one shows as soon as its own items arrive. */
    private fun load() {
        load(HOME)
        load(LIBRARY)
        load(PODCASTS)
    }

    private fun load(tab: String) {
        scope.launch {
            loaded[tab] = if (tab == LIBRARY) librarySections() else sections(link.children(if (tab == HOME) CarIds.HOME else CarIds.PODCASTS))
            invalidate()
        }
    }

    /** Whether [tab] holds no more than its shortcuts, as after a load without a connection. */
    private fun cameEmpty(tab: String): Boolean = loaded[tab].let { it != null && it.size <= 1 }

    /** Liked Songs and Downloads, then the playlists, artists and albums. */
    private suspend fun librarySections(): List<Section<*>> {
        val playlists = scope.async { link.children(CarIds.PLAYLISTS) }
        val artists = scope.async { link.children(CarIds.ARTISTS) }
        val albums = scope.async { link.children(CarIds.ALBUMS) }
        val top = link.children(CarIds.LIBRARY)
        val out = ArrayList<Section<*>>()
        val shortcuts = RowSection.Builder()
        top.firstOrNull { it.mediaId == CarIds.LIKED }?.let { shortcuts.addItem(row(it)) }
        shortcuts.addItem(row(folder(CarIds.DOWNLOADS, Lang.t("Downloads"), Lang.t("Songs saved on this phone"), R.drawable.car_tab_downloads)))
        out += shortcuts.build()
        grid("Playlists", CarIds.PLAYLISTS, playlists.await(), round = false)?.let { out += it }
        grid("Artists", CarIds.ARTISTS, artists.await(), round = true)?.let { out += it }
        grid("Albums", CarIds.ALBUMS, albums.await(), round = false)?.let { out += it }
        return out
    }

    /**
     * A grid of [items] under [title], an English text of the language tables. Long lists show
     * their first tiles and a last tile that opens the whole list ([listId]).
     */
    private fun grid(title: String, listId: String, items: List<MediaItem>, round: Boolean): GridSection? {
        if (items.isEmpty()) return null
        val builder = GridSection.Builder()
            .setTitle(Lang.t(title))
            .setItemSize(GridSection.ITEM_SIZE_MEDIUM)
        if (round) builder.setItemImageShape(GridSection.ITEM_IMAGE_SHAPE_CIRCLE)
        if (items.size <= LIBRARY_TILES) {
            items.forEach { builder.addItem(tile(it)) }
        } else {
            items.take(LIBRARY_TILES - 1).forEach { builder.addItem(tile(it)) }
            builder.addItem(tile(folder(listId, Lang.t("See all"), Lang.t("${items.size} ${title.lowercase()}"), R.drawable.car_playlists)))
        }
        return builder.build()
    }

    /** A folder item that opens [id] in a list screen. */
    private fun folder(id: String, title: String, subtitle: String, @DrawableRes icon: Int): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setArtworkUri(android.net.Uri.parse("android.resource://${carContext.packageName}/drawable/${carContext.resources.getResourceEntryName(icon)}"))
                    .build(),
            )
            .build()

    @OptIn(markerClass = [ExperimentalCarApi::class])
    override fun onGetTemplate(): Template {
        // The tabs appear once Home has loaded; until then the car shows its loading screen.
        if (loaded[HOME] == null) {
            return TabTemplate.Builder(callback).setHeaderAction(Action.APP_ICON).setLoading(true).build()
        }
        val template = TabTemplate.Builder(callback).setHeaderAction(Action.APP_ICON)
        tabs.forEach { spec ->
            template.addTab(
                Tab.Builder()
                    .setTitle(spec.title)
                    .setIcon(CarStyle.icon(carContext, spec.icon))
                    .setContentId(spec.id)
                    .build(),
            )
        }
        if (api(9)) {
            template.setStyle(TabStyle.Builder().setSelectedBackgroundColor(CarStyle.tabTone(carContext)).build())
        }
        template.setTabContents(TabContents.Builder(contentOf(active)).build())
        template.setActiveTabContentId(active)
        return template.build()
    }

    private fun contentOf(id: String): Template {
        if (id == SEARCH) return searchTemplate()
        val sections = loaded[id] ?: return SectionedItemTemplate.Builder().setLoading(true).build()
        val template = SectionedItemTemplate.Builder()
        if (sections.isEmpty()) {
            template.addSection(RowSection.Builder().setNoItemsMessage(emptyMessage(id)).build())
        } else {
            sections.forEach { template.addSection(it) }
        }
        return template.build()
    }

    private fun emptyMessage(id: String): String = when (id) {
        PODCASTS -> Lang.t("Follow shows in Spotishit and they appear here")
        LIBRARY -> Lang.t("Your library is empty")
        else -> Lang.t("Nothing to show yet. Check the phone's connection.")
    }

    private fun searchTemplate(): Template {
        val template = SearchTemplate.Builder(searchCallback)
            .setSearchHint(Lang.t("Songs, artists, albums, podcasts"))
            .setShowKeyboardByDefault(false)
        if (query.isNotEmpty()) template.setInitialSearchText(query)
        val found = results
        when {
            searching -> template.setLoading(true)
            found != null -> {
                val list = ItemList.Builder().setNoItemsMessage(Lang.format("No results for \"{}\"", query))
                found.take(listLimit().coerceAtLeast(SEARCH_ROWS)).forEach { item -> list.addItem(searchRow(item)) }
                template.setItemList(list.build())
            }
            else -> template.setItemList(ItemList.Builder().setNoItemsMessage(Lang.t("Search Spotishit")).build())
        }
        return template.build()
    }

    /** A search result row: its subtitle follows what kind of result it is. */
    private fun searchRow(item: MediaItem) = row(item).let { base ->
        val kind = when (groupOf(item)) {
            Lang.t("Songs") -> Lang.t("Song")
            Lang.t("Artists") -> Lang.t("Artist")
            Lang.t("Albums") -> Lang.t("Album")
            Lang.t("Podcasts") -> Lang.t("Podcast")
            Lang.t("In your library") -> Lang.t("Your library")
            else -> null
        }
        if (kind == null) {
            base
        } else {
            val subtitle = subtitle(item)
            androidx.car.app.model.Row.Builder()
                .setTitle(title(item))
                .addText(if (subtitle.isBlank()) kind else "$kind · $subtitle")
                .setImage(base.image ?: CarStyle.icon(carContext, R.drawable.car_play), androidx.car.app.model.Row.IMAGE_TYPE_LARGE)
                .setOnClickListener { tap(item) }
                .apply { if (item.mediaMetadata.isBrowsable == true) setBrowsable(true) }
                .build()
        }
    }

    private fun runSearch(text: String, waitMs: Long) {
        val trimmed = text.trim()
        query = trimmed
        searchJob?.cancel()
        if (trimmed.length < 2) {
            searching = false
            results = null
            invalidate()
            return
        }
        searchJob = scope.launch {
            if (waitMs > 0) delay(waitMs)
            searching = true
            invalidate()
            val found = link.search(trimmed)
            if (query != trimmed) return@launch
            results = found
            searching = false
            invalidate()
        }
    }

    private val callback = object : TabTemplate.TabCallback {
        override fun onTabSelected(tabContentId: String) {
            active = tabContentId
            invalidate()
            if (cameEmpty(tabContentId)) load(tabContentId)
        }
    }

    private val searchCallback = object : SearchTemplate.SearchCallback {
        override fun onSearchTextChanged(searchText: String) = runSearch(searchText, TYPING_WAIT_MS)
        override fun onSearchSubmitted(searchText: String) = runSearch(searchText, 0L)
    }

    private companion object {
        const val HOME = "home"
        const val LIBRARY = "library"
        const val PODCASTS = "podcasts"
        const val SEARCH = "search"
        /** Tiles in each Library grid before a "See all" tile. */
        const val LIBRARY_TILES = 12
        const val SEARCH_ROWS = 30
        const val TYPING_WAIT_MS = 600L
    }
}
