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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.music.spotui.additions.AdditionRows
import com.music.spotui.additions.rememberAdditions
import com.music.spotui.additions.rememberPlaylistRows
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackTransitionGuard
import com.music.spotui.playlistedit.AddedBy
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistEditLogic
import com.music.spotui.playlistedit.PlaylistRole
import com.music.spotui.playlistedit.PlaylistVisibility
import com.music.spotui.ui.components.MosaicArtwork
import com.music.spotui.ui.viewmodel.PlaylistViewModel
import com.music.spotui.update.RefreshCatalogOnConnectionChange

/** The songs of a playlist as its page lists them. */
internal class PlaylistRows(
    /** The songs as the playlist holds them. */
    val read: List<SongsModel>,
    /** The rows of the page in their order. The queue and playback use the same list, so what is on screen is what plays. */
    val songs: List<SongsModel>,
    /** The keys of the songs that only this phone adds. */
    val addedKeys: Set<String>,
    /** Whether the listener added songs on this phone. */
    val hasAdditions: Boolean,
    /** Every song of the playlist is there. */
    val whole: Boolean,
    /** What is said about the playlist as a whole can be read from its rows. */
    val everyRow: Boolean,
)

/** One playlist as its page shows it, with what was changed in the app and on this phone. */
internal class ShownPlaylist(
    val id: String,
    val details: AlbumsModel,
    nameFromLink: String,
    /**
     * The songs can be there before the playlist has said whose it is and which picture it has:
     * until then both stay open instead of being guessed.
     */
    val ownerKnown: Boolean,
    val rows: PlaylistRows,
) {
    val songs: List<SongsModel> get() = rows.songs
    val title: String = details.name.ifBlank { nameFromLink }
    val weekly: Boolean = title.contains("discover weekly", ignoreCase = true)

    /**
     * Where the address is stored or handed on (downloads, the Library, Spotify Codes), a cover the
     * app draws is given as the plain address of the same pictures.
     */
    val storedCover: String = PlaylistEditLogic.serviceCover(details.coverUri)

    /** The playlist's track count less the blank rows that the list drops. */
    val trackCount: Int = maxOf(details.trackCount - (rows.read.size - rows.songs.size), rows.songs.size)
}

/** Loads the playlist [id] and reads it again when the connection or the playlist itself changed. */
@Composable
internal fun KeepPlaylistRead(model: PlaylistViewModel, id: String) {
    LaunchedEffect(id) {
        model.loadPlaylist(id)
    }
    RefreshCatalogOnConnectionChange { model.loadPlaylist(id) }
    // Songs added or details changed from the playlist editing pages reload the playlist.
    val editRevision = PlaylistEdit.revision(id)
    LaunchedEffect(id, editRevision) {
        if (editRevision > 0) model.loadPlaylist(id)
    }
    // Songs moved, removed or added on the editing pages show at once, before the playlist
    // service confirms the change.
    LaunchedEffect(id) {
        PlaylistEdit.songsChanges.collect { change ->
            if (change.playlistId == id) model.applyLocalEdit(id, change.reset, change.edit)
        }
    }
}

/** The rows of the playlist [id] from the songs [read] of it, in the order [sort]. [trackCount] is what the playlist says of its length. */
@Composable
internal fun rememberRowsOf(model: PlaylistViewModel, id: String, read: List<SongsModel>, trackCount: Int?, sort: PlaylistSort): PlaylistRows {
    // Songs the listener added on this phone are listed with those of the playlist. The ones at the
    // end wait until every song of the playlist is there.
    val readingSongs by model.readingSongs.collectAsState()
    val whole = !readingSongs || read.size >= (trackCount ?: Int.MAX_VALUE)
    val rowsArriving by model.rowsArriving.collectAsState()
    val everyRow = whole || !rowsArriving
    val additions = rememberAdditions(id)
    val addedKeys = remember(read, additions) { AdditionRows.keysOutside(read, additions) }
    val joined = rememberPlaylistRows(read, additions, whole)
    // Rows with no metadata (no title, singer or artwork) are dropped before sorting, so the list,
    // the header count and the queue built from it all use the same rows.
    val songs = remember(joined, sort) {
        sortPlaylistSongs(PlaybackTransitionGuard.withoutBlankRows(joined), sort)
    }
    return remember(read, songs, addedKeys, additions, whole, everyRow) {
        PlaylistRows(read, songs, addedKeys, additions.isNotEmpty(), whole, everyRow)
    }
}

/** The playlist [id] with its [rows] and what the playlist service says of it; [nameFromLink] stands in for a name not read yet. */
@Composable
internal fun rememberShownPlaylist(id: String, nameFromLink: String, header: Response<AlbumsModel>, rows: PlaylistRows): ShownPlaylist {
    val ownerKnown = header !is Response.Loading
    // Fallback card while the playlist response is missing. The shipped build labels it
    // as a playlist and reports the tracks it already has.
    val fallbackCover = HomeCache.playlistCover(id).ifBlank {
        if (ownerKnown) remember(rows.read) { rows.read.firstOrNull { it.coverUri.isNotBlank() }?.coverUri.orEmpty() } else ""
    }
    val read = (header as? Response.Success)?.data?.let {
        it.copy(coverUri = it.coverUri.ifBlank { fallbackCover })
    } ?: AlbumsModel(
        id = id.hashCode() and 0x7fffffff,
        artists = "",
        coverUri = fallbackCover,
        name = nameFromLink,
        time = "",
        type = "playlist",
        trackCount = rows.songs.size,
    )
    // A name, description or picture saved on the Name & details sheet shows at once, before the
    // playlist service reports it.
    val edited = PlaylistEdit.withHeaderEdits(id, read)
    val following = followingCover(id, edited.coverUri, rows.read, ownerKnown)
    val details = if (following != null) edited.copy(coverUri = following) else edited
    return remember(id, details, nameFromLink, ownerKnown, rows) { ShownPlaylist(id, details, nameFromLink, ownerKnown, rows) }
}

/**
 * The picture made from the songs [read] of the playlist [id], or null while it keeps [cover]. Such a picture follows
 * the songs, as in the official app: after songs are moved, removed or added, the first four different album pictures
 * (in playlist order) make it. The app draws such a cover itself (MosaicArtwork), since the image service orders the
 * pictures differently.
 */
@Composable
private fun followingCover(id: String, cover: String, read: List<SongsModel>, ownerKnown: Boolean): String? {
    val context = LocalContext.current
    //noinspection RememberReturnType
    remember { MosaicArtwork.install(context) }
    // While the songs are read again (after an edit) the last drawn cover stays, so the picture
    // does not change back and forth.
    val lastCover = remember(id) { arrayOfNulls<String>(1) }
    val computed = remember(cover, read) { PlaylistEditLogic.followingCover(cover, read.map { it.coverUri }) }
    val following = when {
        !ownerKnown && cover.isBlank() -> null
        read.isNotEmpty() -> computed.also { lastCover[0] = it }
        PlaylistEditLogic.isAutomaticCover(cover) -> lastCover[0]
        else -> null
    }
    LaunchedEffect(id, following) {
        if (following != null) PlaylistEdit.coverShown(context, id, following)
    }
    return following
}

/** What the listener may do with a playlist, and who else sees it. */
internal data class PlaylistRights(
    /** Null until it was read. */
    val role: PlaylistRole?,
    /** Songs added to the playlist of somebody else stay on this phone. */
    val keepsHere: Boolean,
    val visibility: PlaylistVisibility?,
    private val readVisibility: MutableState<PlaylistVisibility?>,
) {
    val canAdd: Boolean get() = role?.canAdd == true
    val canEdit: Boolean get() = role?.canEdit == true

    /** Takes over a [visibility] that the playlist service accepted. */
    fun changed(visibility: PlaylistVisibility) {
        readVisibility.value = visibility
    }
}

@Composable
internal fun rememberPlaylistRights(playlist: ShownPlaylist): PlaylistRights {
    val context = LocalContext.current
    val id = playlist.id
    val details = playlist.details
    // The role belongs to the account it was read for: after an account change it is read again
    // for the next account (M44).
    val account = HomeCache.generation()
    var role by remember(id, account, details.role) { mutableStateOf(PlaylistEdit.knownRole(id)) }
    LaunchedEffect(id, account, details.role) {
        if (role == null) role = PlaylistEdit.role(context, id)
    }
    // A role that could not be read counts as no rights but is not remembered, so an own playlist
    // opened without a connection is not taken for one of somebody else.
    val keepsHere = role != null && role?.canAdd != true && (PlaylistEdit.knownRole(id) != null || playlist.rows.hasAdditions)

    // The owner's own playlists say whether they are public or private. The permission
    // service answers only for the owner, so other playlists show no mark.
    val read = remember(id) { mutableStateOf(PlaylistEdit.knownVisibility(id)) }
    val canEdit = role?.canEdit == true
    LaunchedEffect(id, canEdit, details.collaborative, PlaylistEdit.revision(id)) {
        if (canEdit && !details.collaborative) {
            PlaylistEdit.visibility(context, id)?.let { read.value = it }
        }
    }
    // A visibility just chosen shows at once, while the change is sent.
    return PlaylistRights(role, keepsHere, PlaylistEdit.shownVisibility(id) ?: read.value, read)
}

/** Who added each song. The lookup runs only for playlists with more than one member. */
@Composable
internal fun rememberAdders(playlist: ShownPlaylist): Map<String, AddedBy> {
    val context = LocalContext.current
    val shared = playlist.details.collaborative
    val adders by produceState(emptyMap<String, AddedBy>(), playlist.id, shared, PlaylistEdit.revision(playlist.id)) {
        if (shared) value = PlaylistEdit.adders(context, playlist.id)
    }
    return adders
}

/**
 * The owner's picture comes with the playlist; for the listener's own playlists the
 * signed-in profile picture stands in while the playlist does not carry one.
 */
internal fun ownerImage(details: AlbumsModel, rights: PlaylistRights): String {
    val ownsByName = details.artists.isNotBlank() && details.artists.equals(ProfileCache.name.orEmpty(), ignoreCase = true)
    return details.ownerImageUri.ifBlank { if (rights.canEdit || ownsByName) ProfileCache.imageUrl.orEmpty() else "" }
}
