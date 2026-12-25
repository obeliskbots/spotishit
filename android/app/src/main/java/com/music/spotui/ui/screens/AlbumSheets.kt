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

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.drive.DriveMenuGlyph
import com.music.spotui.ui.drive.rememberDriveList
import com.music.spotui.ui.theme.ZiroRed

/** Which sheets of an album page are open. */
internal class AlbumSheets {
    var options by mutableStateOf(false)
    var artists by mutableStateOf(false)

    /** The songs offered to the Add to playlist sheet. */
    var adding by mutableStateOf<List<SongsModel>?>(null)
        private set

    fun add(songs: List<SongsModel>) {
        adding = songs.filter { it.spotifyTrackId.isNotBlank() }
    }

    fun addingDone() {
        adding = null
    }

    /** Opens the page of the album's artist, or the choice between several. */
    fun openArtists(album: ShownAlbum, actions: AlbumActions) {
        if (album.artists.size > 1) artists = true else album.artists.firstOrNull()?.let(actions::openArtist)
    }
}

/** The sheets of an album page that are open; [onSort] opens the one for its order and [onAdded] ends Select mode. */
@Composable
internal fun OpenAlbumSheets(
    sheets: AlbumSheets,
    album: ShownAlbum,
    library: AlbumInLibrary,
    actions: AlbumActions,
    downloaded: Boolean,
    onSort: () -> Unit,
    onAdded: () -> Unit,
) {
    if (sheets.options) {
        PlaylistOptionsSheet(
            cover = album.cover,
            title = album.name,
            subtitle = album.artistLine,
            options = albumOptions(sheets, album, library, actions, downloaded, onSort),
            extensionUri = "spotify:album:${album.id}",
            onDismiss = { sheets.options = false },
            kind = "album",
        )
    }
    if (sheets.artists) {
        AlbumArtistsSheet(album.artists, onDismiss = { sheets.artists = false }) {
            sheets.artists = false
            actions.openArtist(it)
        }
    }
    sheets.adding?.let { chosen ->
        AddToPlaylistSheet(
            songs = chosen,
            fromId = null,
            fromRows = emptyList(),
            onDismiss = {
                sheets.addingDone()
                onAdded()
            },
        )
    }
}

/** The rows of the album's option sheet, in the order of the official app. */
@Composable
private fun albumOptions(
    sheets: AlbumSheets,
    album: ShownAlbum,
    library: AlbumInLibrary,
    actions: AlbumActions,
    downloaded: Boolean,
    onSort: () -> Unit,
): List<PlaylistOption> {
    val songs = album.songs
    val drive = rememberDriveList(songs, album.name)
    return buildList {
        if (album.id.isNotBlank()) add(PlaylistOption(PlaylistGlyphs.Share, Lang.t("Share"), onClick = actions::share))
        add(
            PlaylistOption(
                if (library.saved) PlaylistGlyphs.Library else PlaylistGlyphs.PlusCircle,
                Lang.t(if (library.saved) "Remove from Your Library" else "Add to Your Library"),
                tint = if (library.saved) ZiroRed else null,
                onClick = actions::toggleSaved,
            ),
        )
        add(
            PlaylistOption(
                if (downloaded) MenuGlyphs.Downloaded else PlaylistGlyphs.Download,
                Lang.t(if (downloaded) "Downloaded" else "Download"),
                tint = if (downloaded) ZiroRed else null,
                onClick = actions::download,
            ),
        )
        if (drive != null) add(PlaylistOption(DriveMenuGlyph, Lang.t("Download album"), tint = if (drive.held) ZiroRed else null, onClick = drive.onClick))
        if (songs.isNotEmpty()) {
            add(PlaylistOption(PlaylistGlyphs.AddToList, Lang.t("Add to playlist")) { sheets.add(songs) })
            add(PlaylistOption(PlaylistGlyphs.Queue, Lang.t("Add to queue")) { actions.queueAll(songs) })
        }
        if (album.artists.isNotEmpty()) add(PlaylistOption(MenuGlyphs.Artist, Lang.t("Go to artist")) { sheets.openArtists(album, actions) })
        add(PlaylistOption(PlaylistGlyphs.Sort, Lang.t("Sort"), onClick = onSort))
        if (album.id.isNotBlank()) add(PlaylistOption(MenuGlyphs.Code, Lang.t("Show Spotify Code"), onClick = actions::showCode))
    }
}
