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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.music.spotui.local.LocalAlbum
import com.music.spotui.local.LocalArtist
import com.music.spotui.local.LocalFolder
import com.music.spotui.local.LocalGroupRow
import com.music.spotui.local.LocalGroupRowDivider
import com.music.spotui.local.LocalGroupSectionHeader
import com.music.spotui.local.LocalGroupedCard
import com.music.spotui.local.LocalGroupedCardPart
import com.music.spotui.local.LocalLibrarySnapshot
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.local.LocalPermissionCard
import com.music.spotui.local.LocalSong
import com.music.spotui.local.LocalSongRow
import com.music.spotui.local.playLocalSongs
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.navigation.bottomChromeInset
import com.music.spotui.ui.navigation.localAlbumRoute
import com.music.spotui.ui.navigation.localArtistRoute
import com.music.spotui.ui.navigation.localFolderRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.PlayerViewModel
import com.music.spotui.ui.window.insidePage
import com.music.spotui.ui.window.pagePadding
import com.music.spotui.vibes.rememberStageFling
import java.util.Locale

/**
 * The music on this phone in cards: an overview, or what [tab] names. [onSelectTab] is given where
 * the page above holds the chosen tab; otherwise this section keeps it, and [showSubChips] shows
 * the tabs as its first row.
 */
@Composable
internal fun LocalLibrarySection(
    navController: NavController,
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

    if (!snapshot.hasPermission) {
        LocalPermissionCard()
        return
    }

    val found = remember(snapshot, query) { LocalMatches(snapshot, query) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = pagePadding(top = 4.dp, bottom = bottomChromeInset()),
        flingBehavior = rememberStageFling(),
    ) {
        if (showSubChips && !found.searching) {
            item(key = "local-sub-chips") {
                Box(Modifier.padding(bottom = CARD_GAP)) { LocalFilterRow(activeTab = activeTab, onSelectTab = selectTab) }
            }
        }
        item(key = "local-section-header") {
            LocalSummaryRow(activeTab, found) { playLocalSongs(it, 0, playerViewModel, context) }
        }
        if (found.nothing) {
            if (!snapshot.loading) item(key = "local-empty") { NoLocalMusic(found.searching) }
            return@LazyColumn
        }
        LocalCards(this, found, activeTab, selectTab).run {
            songs { songs, i, song ->
                LocalSongRow(song, navController, playerViewModel) { playLocalSongs(songs, i, playerViewModel, context) }
            }
            albums { navController.navigate(localAlbumRoute(it.id, it.name)) }
            artists { navController.navigate(localArtistRoute(it.name)) }
            folders { navController.navigate(localFolderRoute(it)) }
            allSongs()
        }
    }
}

/** The space above each card. The rows of a card touch each other, so the list itself adds none. */
private val CARD_GAP = 12.dp

/** The rows of a card in the overview. */
private const val PREVIEW_ROWS = 4

/** What of the phone's music in [snapshot] fits the text of a search; all of it without one. */
private class LocalMatches(snapshot: LocalLibrarySnapshot, query: String) {
    private val text = query.trim().lowercase(Locale.ROOT)
    val searching = text.isNotEmpty()
    val songs = snapshot.songs.matching { it.title fits text || it.artist fits text || it.album fits text }
    val recentSongs = snapshot.recentlyAdded.matching { it.title fits text || it.artist fits text || it.album fits text }
    val albums = snapshot.albums.matching { it.name fits text || it.artist fits text }
    val artists = snapshot.artists.matching { it.name fits text }
    val folders = snapshot.folders.matching { it.name fits text }
    val nothing get() = songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && folders.isEmpty()

    private inline fun <T> List<T>.matching(fits: (T) -> Boolean): List<T> = if (searching) filter(fits) else this

    private infix fun String.fits(text: String) = lowercase(Locale.ROOT).contains(text)
}

/** The heading "Local" with the size of what [tab] shows, and the button that plays its songs. */
@Composable
private fun LocalSummaryRow(tab: LocalLibraryTab, found: LocalMatches, onPlay: (List<LocalSong>) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(Lang.t("Local"), color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                localSummary(tab, found.songs.size, found.albums.size, found.artists.size, found.folders.size),
                color = ZiroTextSecondary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
            )
        }
        if (found.songs.isNotEmpty()) {
            val songs = if (tab == LocalLibraryTab.RECENTLY_ADDED) found.recentSongs else found.songs
            Button(
                onClick = { onPlay(songs) },
                shape = LookUi.round(20f),
                colors = ButtonDefaults.buttonColors(containerColor = AppPalette, contentColor = AppBackground),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 36.dp),
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text(Lang.t("Play"), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun NoLocalMusic(searching: Boolean) {
    LocalGroupedCard(Modifier.padding(top = CARD_GAP)) {
        Text(
            text = if (searching) Lang.t("No matching local tracks.") else Lang.t("No music files found on this phone."),
            color = ZiroTextSecondary,
            fontSize = 15.sp,
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 22.dp),
        )
    }
}

/**
 * The cards below the heading. The overview, which is every kind of music without a search, shows
 * the first rows of each card and a link to the rest; otherwise the cards that [tab] names are whole.
 */
private class LocalCards(
    private val list: LazyListScope,
    private val found: LocalMatches,
    private val tab: LocalLibraryTab,
    private val selectTab: (LocalLibraryTab) -> Unit,
) {
    private val all = tab == LocalLibraryTab.ALL
    private val overview = all && !found.searching

    fun songs(row: @Composable (songs: List<LocalSong>, index: Int, song: LocalSong) -> Unit) {
        val recent = overview || tab == LocalLibraryTab.RECENTLY_ADDED
        if (!all && !recent && tab != LocalLibraryTab.SONGS) return
        val songs = if (recent) found.recentSongs else found.songs
        card(
            name = if (overview) "recent" else "songs",
            title = if (recent) Lang.t("Recently added") else Lang.t("Songs"),
            rows = songs,
            countText = if (overview) null else songs.size.toString(),
            whole = LocalLibraryTab.RECENTLY_ADDED,
        ) { i, song -> row(songs, i, song) }
    }

    fun albums(onOpen: (LocalAlbum) -> Unit) {
        if (!all && tab != LocalLibraryTab.ALBUMS) return
        card("albums", Lang.t("Albums"), found.albums, whole = LocalLibraryTab.ALBUMS) { _, album ->
            LocalGroupRow(
                title = album.name,
                subtitle = Lang.name(Lang.format("{} · {}", album.artist, localCountLabel("{} songs", album.songs.size))),
                artUri = album.artUri,
                onClick = { onOpen(album) },
            )
        }
    }

    fun artists(onOpen: (LocalArtist) -> Unit) {
        if (!all && tab != LocalLibraryTab.ARTISTS) return
        card("artists", Lang.t("Artists"), found.artists, whole = LocalLibraryTab.ARTISTS) { _, artist ->
            LocalGroupRow(
                title = artist.name,
                subtitle = localCountLabel("{} songs", artist.songs.size),
                artUri = artist.artUri,
                circleArt = true,
                onClick = { onOpen(artist) },
            )
        }
    }

    fun folders(onOpen: (LocalFolder) -> Unit) {
        if (!all && tab != LocalLibraryTab.FOLDERS) return
        card("folders", Lang.t("Folders"), found.folders, whole = LocalLibraryTab.FOLDERS) { _, folder ->
            LocalGroupRow(
                title = folder.name,
                subtitle = localCountLabel("{} songs", folder.songs.size),
                artUri = folder.songs.firstNotNullOfOrNull { it.albumArtUri },
                onClick = { onOpen(folder) },
            )
        }
    }

    /** The link to the list of all songs at the end of the overview. */
    fun allSongs() {
        if (!overview || found.songs.isEmpty()) return
        list.item(key = "local-group-all-songs") {
            LocalGroupedCard(Modifier.padding(top = CARD_GAP)) {
                LocalGroupSectionHeader(
                    title = Lang.t("All songs"),
                    countText = localCountLabel("{} songs", found.songs.size),
                    actionLabel = Lang.t("Show all"),
                    onActionClick = { selectTab(LocalLibraryTab.SONGS) },
                    modifier = Modifier.clickable { selectTab(LocalLibraryTab.SONGS) },
                )
            }
        }
    }

    /** One card of [rows], when there are any; "Show all" in the overview opens the tab [whole]. */
    private fun <T> card(
        name: String,
        title: String,
        rows: List<T>,
        whole: LocalLibraryTab,
        countText: String? = rows.size.toString(),
        row: @Composable (Int, T) -> Unit,
    ) {
        if (rows.isEmpty()) return
        list.localSectionCard(
            key = if (overview) "local-group-$name" else "local-filtered-$name",
            title = title,
            items = rows,
            top = CARD_GAP,
            countText = countText,
            previewLimit = if (overview) PREVIEW_ROWS else null,
            onShowAll = { selectTab(whole) },
            row = row,
        )
    }
}

/** The line under the heading "Local": how much of what [tab] shows is on the phone. */
internal fun localSummary(tab: LocalLibraryTab, songs: Int, albums: Int, artists: Int, folders: Int): String = when (tab) {
    LocalLibraryTab.ALL -> "${localCountLabel("{} songs", songs)} · ${localCountLabel("{} albums", albums)}"
    LocalLibraryTab.RECENTLY_ADDED, LocalLibraryTab.SONGS -> localCountLabel("{} songs", songs)
    LocalLibraryTab.ALBUMS -> localCountLabel("{} albums", albums)
    LocalLibraryTab.ARTISTS -> localCountLabel("{} artists", artists)
    LocalLibraryTab.FOLDERS -> localCountLabel("{} folders", folders)
}

/** "{} songs", "{} albums", "{} artists" or "{} folders" for [count] of them. */
internal fun localCountLabel(template: String, count: Int): String =
    if (count == 1) Lang.t(template.replace("{}", "1").removeSuffix("s")) else Lang.format(template, count)

/**
 * Adds a card with a heading and a row for each of [items], [top] below what comes before it. The
 * heading and every row are items of the list, so a phone with thousands of songs builds only the
 * rows on screen.
 */
internal fun <T> LazyListScope.localSectionCard(
    key: String,
    title: String,
    items: List<T>,
    top: Dp,
    countText: String? = null,
    previewLimit: Int? = null,
    onShowAll: (() -> Unit)? = null,
    /** Keeps the card in the middle of a wide page; not needed in a list with `pagePadding`. */
    centred: Boolean = false,
    row: @Composable (Int, T) -> Unit,
) {
    val count = if (previewLimit != null) minOf(items.size, previewLimit) else items.size
    item(key = key, contentType = "local-heading") {
        LocalGroupedCardPart(first = true, last = count == 0, modifier = (if (centred) Modifier.insidePage() else Modifier).padding(top = top)) {
            LocalGroupSectionHeader(
                title = title,
                countText = countText,
                actionLabel = if (items.size > count) Lang.t("Show all") else null,
                onActionClick = onShowAll,
            )
        }
    }
    items(count, contentType = { "local-row" }) { i ->
        LocalGroupedCardPart(first = false, last = i == count - 1, modifier = if (centred) Modifier.insidePage() else Modifier) {
            if (i > 0) LocalGroupRowDivider()
            row(i, items[i])
        }
    }
}
