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

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.navigation.NavController
import com.music.spotui.additions.AdditionRows
import com.music.spotui.additions.additionKey
import com.music.spotui.codes.SpotifyCodeState
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.playlistedit.AddedBy
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistEditLogic
import com.music.spotui.playlistedit.PlaylistVisibility
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.SongOptionsSheet
import com.music.spotui.ui.drive.DriveMenuGlyph
import com.music.spotui.ui.drive.rememberDriveList
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** The songs of a playlist page whose menus are open. */
internal class PlaylistSongMenus {
    var song by mutableStateOf<SongsModel?>(null)

    /** A recommended song is not in the playlist, so its menu offers no removal. */
    var recommended by mutableStateOf<SongsModel?>(null)

    /** A song that Spotify no longer plays, for which the listener looks for another copy. */
    var gone by mutableStateOf<SongsModel?>(null)
}

@Composable
internal fun PlaylistSongMenus(menus: PlaylistSongMenus, id: String, rows: PlaylistRows, navController: NavController) {
    val context = LocalContext.current
    menus.recommended?.let { SongOptionsSheet(song = it, navController = navController, context = context, onDismiss = { menus.recommended = null }) }
    menus.song?.let { song ->
        val role = PlaylistEdit.knownRole(id)
        val mayRemove = song.additionKey in rows.addedKeys ||
            (role?.canEdit == true || role?.canAdd == true) && PlaylistEdit.listedId(song).isNotBlank()
        SongOptionsSheet(
            song = song,
            navController = navController,
            context = context,
            onDismiss = { menus.song = null },
            onRemove = if (mayRemove) {
                { PlaylistEdit.removeRows(context, id, listOf(song), rows.read) }
            } else {
                null
            },
            onFind = if (AdditionRows.isGone(song)) {
                { menus.gone = song }
            } else {
                null
            },
        )
    }
}

/** Which sheets and questions of a playlist page are open. */
internal class PlaylistSheets {
    var options by mutableStateOf(false)
    var people by mutableStateOf(false)
    var deleting by mutableStateOf(false)

    /** The songs offered to the Add to playlist sheet. */
    var adding by mutableStateOf<List<SongsModel>?>(null)
        private set

    /** Whether they are the whole playlist. */
    var addingAll by mutableStateOf(false)
        private set

    fun add(songs: List<SongsModel>, all: Boolean) {
        val ready = songs.filter { it.spotifyTrackId.isNotBlank() }
        if (ready.isEmpty()) return
        addingAll = all
        adding = ready
    }

    fun addingDone() {
        adding = null
    }
}

/** The sheets of a playlist page that are open; [onSort] opens the one for its order and [onAdded] ends Select mode. */
@Composable
internal fun OpenPlaylistSheets(
    sheets: PlaylistSheets,
    playlist: ShownPlaylist,
    rights: PlaylistRights,
    actions: PlaylistActions,
    adders: Map<String, AddedBy>,
    downloaded: Boolean,
    onSort: () -> Unit,
    onAdded: () -> Unit,
) {
    if (sheets.options) {
        PlaylistOptionsSheet(
            cover = playlist.details.coverUri,
            title = playlist.title,
            subtitle = ownerAndKind(playlist, rights),
            options = playlistOptions(sheets, playlist, rights, actions, downloaded, onSort),
            extensionUri = "spotify:playlist:${playlist.id}",
            onDismiss = { sheets.options = false },
        )
    }
    if (sheets.people) {
        val owner = playlist.details.artists
        val picture = ownerImage(playlist.details, rights)
        val people = remember(adders, owner, picture, playlist.trackCount) {
            playlistPeople(adders.values.toList(), owner, picture, playlist.trackCount)
        }
        PlaylistPeopleSheet(
            people = people,
            canInvite = rights.canEdit,
            onInvite = {
                sheets.people = false
                actions.invite()
            },
            onDismiss = { sheets.people = false },
        )
    }
    sheets.adding?.let { chosen ->
        AddToPlaylistSheet(
            songs = chosen,
            fromId = if (sheets.addingAll) null else playlist.id,
            fromRows = playlist.rows.read,
            excludeId = if (sheets.addingAll) playlist.id else null,
            onDismiss = {
                sheets.addingDone()
                onAdded()
            },
        )
    }
    if (sheets.deleting) DeleteQuestion(playlist.title, onDelete = actions::delete, onClose = { sheets.deleting = false })
}

/** The rows of the playlist's option sheet, in the order of the official app. */
@Composable
private fun playlistOptions(
    sheets: PlaylistSheets,
    playlist: ShownPlaylist,
    rights: PlaylistRights,
    actions: PlaylistActions,
    downloaded: Boolean,
    onSort: () -> Unit,
): List<PlaylistOption> {
    val songs = playlist.songs
    val inLibrary = PlaylistEdit.inLibrary(playlist.id)
    val drive = rememberDriveList(songs, playlist.title, playlist.storedCover, KeptDownloads.PLAYLIST, playlist.id, playlist.rows.everyRow)
    return buildList {
        add(PlaylistOption(PlaylistGlyphs.Share, Lang.t("Share"), onClick = actions::share))
        add(
            PlaylistOption(
                if (downloaded) MenuGlyphs.Downloaded else PlaylistGlyphs.Download,
                Lang.t(if (downloaded) "Downloaded" else "Download"),
                tint = if (downloaded) ZiroRed else null,
                onClick = actions::download,
            ),
        )
        if (drive != null) add(PlaylistOption(DriveMenuGlyph, Lang.t("Download playlist"), tint = if (drive.held) ZiroRed else null, onClick = drive.onClick))
        if ((rights.canAdd || rights.keepsHere) && !playlist.weekly) add(PlaylistOption(PlaylistGlyphs.PlusCircle, Lang.t("Add to this playlist"), onClick = actions::add))
        if (rights.canEdit && !playlist.weekly) {
            if (songs.isNotEmpty()) add(PlaylistOption(PlaylistGlyphs.Lines, Lang.t("Edit playlist"), onClick = actions::reorder))
            add(PlaylistOption(PlaylistGlyphs.Pencil, Lang.t("Name & details"), onClick = actions::editDetails))
            add(PlaylistOption(PlaylistGlyphs.CoverArt, Lang.t("Create cover art"), onClick = actions::editCover))
            add(PlaylistOption(PlaylistGlyphs.Trash, Lang.t("Delete playlist")) { sheets.deleting = true })
        } else if (inLibrary != null && rights.role != null) {
            add(
                PlaylistOption(
                    if (inLibrary) PlaylistGlyphs.Library else PlaylistGlyphs.PlusCircle,
                    Lang.t(if (inLibrary) "Remove from Your Library" else "Add to Your Library"),
                    tint = if (inLibrary) ZiroRed else null,
                ) { actions.setInLibrary(!inLibrary) },
            )
        }
        if (songs.isNotEmpty()) {
            add(PlaylistOption(PlaylistGlyphs.AddToList, Lang.t("Add to other playlist")) { sheets.add(songs, all = true) })
            add(PlaylistOption(PlaylistGlyphs.Queue, Lang.t("Add to queue")) { actions.queueAll(songs) })
        }
        if (rights.canEdit && !playlist.weekly) {
            add(PlaylistOption(PlaylistGlyphs.PersonPlus, Lang.t("Invite collaborators"), onClick = actions::invite))
        }
        if (inLibrary == true || rights.canEdit) {
            add(PlaylistOption(MenuGlyphs.Folder, Lang.t("Move to folder")) { FolderFlow.movePlaylist(playlist.id, playlist.title) })
        }
        if (PlaylistEditLogic.offersVisibilityChange(rights.role, rights.visibility)) {
            val makePublic = rights.visibility == PlaylistVisibility.PRIVATE
            add(
                PlaylistOption(
                    if (makePublic) PlaylistGlyphs.Globe else MenuGlyphs.Lock,
                    Lang.t(if (makePublic) "Make public" else "Make private"),
                ) { actions.setPublic(makePublic) },
            )
        }
        add(PlaylistOption(PlaylistGlyphs.Sort, Lang.t("Sort"), onClick = onSort))
        add(PlaylistOption(MenuGlyphs.Code, Lang.t("Show Spotify Code")) {
            SpotifyCodeState.show("spotify:playlist:${playlist.id}", playlist.title, playlist.details.artists, playlist.storedCover)
        })
    }
}

/** Whose playlist it is and who sees it, under the name in the option sheet. */
private fun ownerAndKind(playlist: ShownPlaylist, rights: PlaylistRights): String = buildString {
    val owner = playlist.details.artists
    if (owner.isNotBlank()) append(Lang.format("by {}", owner))
    val kind = when {
        playlist.details.collaborative -> Lang.t("Collaborative playlist")
        rights.visibility == PlaylistVisibility.PRIVATE -> Lang.t("Private playlist")
        rights.visibility == PlaylistVisibility.PUBLIC -> Lang.t("Public playlist")
        else -> ""
    }
    if (kind.isNotBlank()) {
        if (isNotEmpty()) append(" • ")
        append(kind)
    }
}

@Composable
private fun DeleteQuestion(title: String, onDelete: () -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = ZiroSurfaceRaised,
        title = {
            Text(
                Lang.format("Delete {}?", title),
                color = ZiroTextPrimary,
                fontWeight = FontWeight.Bold,
            )
        },
        text = { Text(Lang.t("The playlist is removed from your account."), color = ZiroTextSecondary) },
        confirmButton = {
            TextButton(onClick = {
                onClose()
                onDelete()
            }) { Text(Lang.t("Delete"), color = ZiroRed, fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onClose) {
                Text(Lang.t("Cancel"), color = ZiroTextPrimary)
            }
        },
    )
}
