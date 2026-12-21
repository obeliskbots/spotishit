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

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.downloads.KeptDownloads
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistEditLogic
import com.music.spotui.playlistedit.PlaylistVisibility
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.components.MenuOption
import com.music.spotui.ui.components.MenuOptionRows
import com.music.spotui.ui.components.MenuSheetHeader
import com.music.spotui.ui.components.OptionsMenuSheet
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.LibraryViewModel
import com.music.spotui.update.showPlaylistDeletedNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a Library row is, for choosing the actions its menu offers. */
private enum class RowKind { SHORTCUT, PLAYLIST, ALBUM, ARTIST }

private fun kindOf(item: LibraryUiItem): RowKind = when (item) {
    is LibraryUiItem.Artist -> RowKind.ARTIST
    is LibraryUiItem.Entry -> when {
        canTogglePin(item) || item.value.spotifyId == DJ_ENTRY_ID -> RowKind.SHORTCUT
        item.value.isPlaylist -> RowKind.PLAYLIST
        else -> RowKind.ALBUM
    }
}

/** Id of the DJ row that the DJ adds to the Library. */
private const val DJ_ENTRY_ID = "spotishit-dj"

/** The owner name in a playlist subtitle such as "Playlist • Name". */
private fun ownerOf(item: LibraryUiItem.Entry): String =
    item.value.subtitle.substringAfter('•', "").trim()

/** Which page of the playlist editor a Library action opens. */
private enum class EditPage { ADD, REORDER, DETAILS, COVER }

/**
 * Long-press menu of a Library row, in the layout of the official app's: the row's artwork, name
 * and owner, then the actions that apply to it, in the sheet that rises when pulled
 * ([OptionsMenuSheet]). A playlist offers what its own options menu offers (share, download, add
 * songs, edit, name and details, cover art, delete or remove, pin, add to another playlist,
 * invite collaborators, make public or private, and a Spotify Code for a public playlist), in the
 * official app's order, with the Library's own Reorder after Pin; albums and artists offer what
 * applies to them.
 *
 * Changes are sent to the account through [scope], which outlives the sheet, and shown in the list
 * at once through [viewModel]. [onMessage] receives a short confirmation for the notice pill.
 * [onAddToPlaylist] opens the Add to playlist sheet for a playlist's songs once they are read.
 */
@Composable
fun LibraryItemSheet(
    item: LibraryUiItem,
    accountName: String,
    viewModel: LibraryViewModel,
    navController: NavController,
    scope: CoroutineScope,
    onMessage: (String) -> Unit,
    onReorder: () -> Unit,
    onAddToPlaylist: (songs: List<SongsModel>, fromId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val kind = kindOf(item)
    val entry = item as? LibraryUiItem.Entry
    val playlistId = entry?.value?.spotifyId?.takeIf { kind == RowKind.PLAYLIST }
    val cover = when (item) {
        is LibraryUiItem.Entry -> item.value.coverUri
        is LibraryUiItem.Artist -> item.value.coverUri
    }

    // Ownership is first guessed from the subtitle, then confirmed from the playlist itself.
    var owned by remember(item.stableKey) {
        mutableStateOf(entry != null && accountName.isNotBlank() && ownerOf(entry).equals(accountName, ignoreCase = true))
    }
    var description by remember(item.stableKey) { mutableStateOf<String?>(null) }
    var ownerName by remember(item.stableKey) { mutableStateOf(entry?.let { ownerOf(it) }.orEmpty()) }
    var collaborative by remember(item.stableKey) { mutableStateOf(false) }
    LaunchedEffect(playlistId) {
        if (playlistId == null) return@LaunchedEffect
        runCatching {
            if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) return@runCatching
            val playlist = async { Spotify.playlist(playlistId).getOrNull() }
            val me = async { Spotify.userId().getOrNull() }
            val details = playlist.await() ?: return@runCatching
            description = details.description.orEmpty()
            collaborative = details.collaborative == true
            details.owner?.displayName?.takeIf { it.isNotBlank() }?.let { ownerName = it }
            val myId = me.await()
            if (!myId.isNullOrBlank() && !details.owner?.id.isNullOrBlank()) owned = details.owner?.id == myId
        }
    }

    // The playlist page's editing tools decide from the same lookup, so a playlist that offers
    // Edit there offers it here too, even when the subtitle does not name the account.
    var role by remember(item.stableKey) { mutableStateOf(playlistId?.let { PlaylistEdit.knownRole(it) }) }
    LaunchedEffect(playlistId, "role") {
        if (playlistId == null) return@LaunchedEffect
        val found = PlaylistEdit.role(context, playlistId)
        role = found
        if (found.canEdit) owned = true
    }
    // Public or private, read with the listener's account; the row appears once it is known.
    var readVisibility by remember(item.stableKey) { mutableStateOf(playlistId?.let { PlaylistEdit.knownVisibility(it) }) }
    LaunchedEffect(playlistId, "visibility") {
        if (playlistId == null) return@LaunchedEffect
        PlaylistEdit.visibility(context, playlistId)?.let { readVisibility = it }
    }
    val visibility = playlistId?.let { PlaylistEdit.shownVisibility(it) } ?: readVisibility
    val canEdit = kind == RowKind.PLAYLIST && (owned || role?.canEdit == true)
    val canAdd = kind == RowKind.PLAYLIST && (canEdit || role?.canAdd == true)

    // Opens a page of the playlist editor for this row. The songs the Library holds for the
    // playlist are used when there are any; otherwise its first songs are read, so Add songs can
    // mark the songs already in it and the cover art editor can offer their artwork.
    fun openEditing(page: EditPage) {
        val id = playlistId ?: return
        val current = entry ?: return
        scope.launch {
            val held = viewModel.heldPlaylistSongs(id)
            val details = if (description == null) Spotify.playlist(id).getOrNull() else null
            val trackIds: List<String>
            val artwork: List<String>
            if (held.isNotEmpty()) {
                trackIds = held.map { it.spotifyTrackId }.filter { it.isNotBlank() }
                artwork = held.asSequence().map { it.coverUri }.filter { it.isNotBlank() }.distinct().take(12).toList()
            } else {
                val tracks = Spotify.playlistTracks(id, limit = 50).getOrNull()?.items.orEmpty().mapNotNull { it.track }
                trackIds = tracks.map { it.id }.filter { it.isNotBlank() }
                artwork = tracks.asSequence()
                    .mapNotNull { track -> track.album?.images?.maxByOrNull { it.width ?: 0 }?.url }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .take(12)
                    .toList()
            }
            val target = PlaylistEdit.Target(
                id = id,
                name = current.value.name,
                description = description ?: details?.description.orEmpty(),
                cover = current.value.coverUri,
                trackIds = trackIds,
                artwork = artwork,
            )
            when (page) {
                EditPage.ADD -> PlaylistEdit.openAdd(target)
                EditPage.REORDER -> PlaylistEdit.openReorder(target, held)
                EditPage.DETAILS -> PlaylistEdit.openEdit(target)
                EditPage.COVER -> PlaylistEdit.openCoverEditor(target)
            }
        }
    }

    // Reads the playlist's songs, then runs [action] with them; says so when there are none.
    // With [held], the list the playlist page last kept is used when there is one, so a sheet
    // that needs the songs opens at once instead of after the playlist is read again.
    fun withSongs(held: Boolean = false, action: (List<SongsModel>) -> Unit) {
        val id = playlistId ?: return
        scope.launch {
            val kept = if (held) runCatching { viewModel.heldPlaylistSongs(id) }.getOrNull().orEmpty() else emptyList()
            val songs = kept.ifEmpty { runCatching { viewModel.playlistSongs(id) }.getOrDefault(emptyList()) }
            if (songs.isEmpty()) onMessage("Couldn't load the songs of ${item.title}. Try again.") else action(songs)
        }
    }

    var confirmRemove by remember { mutableStateOf(false) }

    if (confirmRemove) {
        val deleting = kind == RowKind.PLAYLIST && canEdit
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            containerColor = ZiroSurfaceRaised,
            title = {
                Text(
                    if (deleting) "Are you sure you want to delete ${item.title}?" else "Unfollow ${item.title}?",
                    color = ZiroTextPrimary,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = if (deleting) null else ({
                Text(
                    "${item.title} will be removed from Your Library.",
                    color = ZiroTextSecondary,
                )
            }),
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    onDismiss()
                    remove(context, item, kind, viewModel, scope, onMessage, deleting)
                }) { Text(if (deleting) "Delete" else "Unfollow", color = ZiroRed, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) { Text("Cancel", color = ZiroTextPrimary) }
            },
        )
        return
    }

    val options = buildList {
        shareLink(item, kind)?.let { link ->
            add(
                MenuOption(MenuGlyphs.Share, Lang.t("Share")) {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, link)
                    }
                    context.startActivity(Intent.createChooser(send, "Share"))
                },
            )
        }
        if (playlistId != null) {
            val kept = KeptDownloads.isKept(context, KeptDownloads.PLAYLIST, playlistId)
            add(
                MenuOption(
                    if (kept) MenuGlyphs.Downloaded else MenuGlyphs.Download,
                    Lang.t(if (kept) "Downloaded" else "Download"),
                    tint = if (kept) ZiroRed else null,
                ) {
                    withSongs { songs ->
                        com.music.spotui.stream.DownloadPanel.show(
                            context, songs, null, KeptDownloads.PLAYLIST, playlistId, item.title, cover,
                        )
                    }
                },
            )
            if (canAdd) add(MenuOption(MenuGlyphs.PlusCircle, Lang.t("Add to this playlist")) { openEditing(EditPage.ADD) })
            if (canEdit) {
                add(MenuOption(MenuGlyphs.Lines, Lang.t("Edit playlist")) { openEditing(EditPage.REORDER) })
                add(MenuOption(MenuGlyphs.Pencil, Lang.t("Name & details")) { openEditing(EditPage.DETAILS) })
                add(MenuOption(MenuGlyphs.CoverArt, Lang.t("Create cover art")) { openEditing(EditPage.COVER) })
                add(MenuOption(MenuGlyphs.Trash, Lang.t("Delete playlist"), close = false) { confirmRemove = true })
            }
        }
        if (LibraryPins.canPin(item)) {
            val pinned = isPinnedItem(item)
            val noun = when (kind) {
                RowKind.ARTIST -> "artist"
                RowKind.ALBUM -> "album"
                else -> "playlist"
            }
            add(
                MenuOption(
                    MenuGlyphs.Pin,
                    Lang.t((if (pinned) "Unpin " else "Pin ") + noun),
                    tint = if (pinned) ZiroRed else null,
                ) { LibraryPins.togglePin(context, item)?.let(onMessage) },
            )
        }
        add(MenuOption(MenuGlyphs.Sort, Lang.t("Reorder"), close = false, onClick = onReorder))
        if (playlistId != null) {
            add(MenuOption(MenuGlyphs.PlusCircle, Lang.t("Add to other playlist")) { withSongs(held = true) { onAddToPlaylist(it, playlistId) } })
            if (canEdit) {
                add(MenuOption(MenuGlyphs.PersonPlus, Lang.t("Invite collaborators")) {
                    scope.launch { PlaylistEdit.invite(context, playlistId, item.title) }
                })
            }
            if (PlaylistEditLogic.offersVisibilityChange(role, visibility)) {
                val makePublic = visibility == PlaylistVisibility.PRIVATE
                add(
                    MenuOption(
                        if (makePublic) MenuGlyphs.Globe else MenuGlyphs.Lock,
                        Lang.t(if (makePublic) "Make public" else "Make private"),
                    ) {
                        // The sheet's scope outlives the sheet, so the change finishes after it closes.
                        scope.launch { PlaylistEdit.setPublic(context, playlistId, makePublic) }
                    },
                )
            }
        }
        if (kind == RowKind.ALBUM && entry != null && entry.value.artists.isNotBlank()) {
            add(MenuOption(MenuGlyphs.Artist, Lang.t("Go to artist")) {
                navController.navigate(artistRoute(entry.value.artists.substringBefore(',').trim(), ""))
            })
        }
        when (kind) {
            RowKind.PLAYLIST -> if (!canEdit) {
                add(MenuOption(MenuGlyphs.Checked, Lang.t("Remove from Your Library"), tint = ZiroRed) {
                    remove(context, item, kind, viewModel, scope, onMessage, deleting = false)
                })
            }
            RowKind.ALBUM -> add(MenuOption(MenuGlyphs.Checked, Lang.t("Remove from Your Library"), tint = ZiroRed) {
                remove(context, item, kind, viewModel, scope, onMessage, deleting = false)
            })
            RowKind.ARTIST -> add(MenuOption(MenuGlyphs.Checked, Lang.t("Unfollow"), tint = ZiroRed, close = false) { confirmRemove = true })
            RowKind.SHORTCUT -> Unit
        }
        val codeKind = when (kind) {
            RowKind.PLAYLIST -> "playlist"
            RowKind.ALBUM -> "album"
            RowKind.ARTIST -> "artist"
            RowKind.SHORTCUT -> null
        }
        val codeId = when (item) {
            is LibraryUiItem.Entry -> item.value.spotifyId
            is LibraryUiItem.Artist -> item.value.id
        }
        // As in the official app, a private playlist offers no Spotify Code: others could not open it.
        val privatePlaylist = kind == RowKind.PLAYLIST && visibility != PlaylistVisibility.PUBLIC
        if (codeKind != null && codeId.isNotBlank() && !privatePlaylist) {
            add(MenuOption(MenuGlyphs.Code, Lang.t("Show Spotify Code")) {
                com.music.spotui.codes.SpotifyCodeState.show("spotify:$codeKind:$codeId", item.title, ownerName, cover)
            })
        }
    }

    val subtitle = when (kind) {
        RowKind.PLAYLIST -> buildString {
            if (ownerName.isNotBlank()) append(Lang.t("by {}").replace("{}", ownerName))
            val type = when {
                collaborative -> Lang.t("Collaborative playlist")
                visibility == PlaylistVisibility.PRIVATE -> Lang.t("Private playlist")
                visibility == PlaylistVisibility.PUBLIC -> Lang.t("Public playlist")
                else -> ""
            }
            if (type.isNotBlank()) {
                if (isNotEmpty()) append(" • ")
                append(type)
            }
        }.ifBlank { Lang.t("Playlist") }
        RowKind.ALBUM -> (item as LibraryUiItem.Entry).value.subtitle
        RowKind.ARTIST -> Lang.t("Artist")
        RowKind.SHORTCUT -> item.subtitle
    }

    OptionsMenuSheet(
        onDismiss = onDismiss,
        header = {
            MenuSheetHeader(
                cover = cover,
                title = item.title,
                subtitle = subtitle,
                round = kind == RowKind.ARTIST,
                artwork = { LibraryArtwork(item, Modifier.fillMaxSize(), 3.dp, glyphSize = 22.dp) },
            )
        },
    ) {
        MenuOptionRows(options, onDismiss)
        val extensionKind = when (kind) {
            RowKind.PLAYLIST -> "playlist"
            RowKind.ALBUM -> "album"
            RowKind.ARTIST -> "artist"
            RowKind.SHORTCUT -> null
        }
        val extensionId = when (item) {
            is LibraryUiItem.Entry -> item.value.spotifyId
            is LibraryUiItem.Artist -> item.value.id
        }
        if (extensionKind != null && extensionId.isNotBlank()) {
            com.music.spotui.ui.extensions.OrpheonMenuEntries(
                kind = extensionKind,
                uri = "spotify:$extensionKind:$extensionId",
                title = item.title,
                subtitle = item.subtitle,
                onDone = onDismiss,
            )
        }
    }
}

/** Removes a row from the Library at once and sends the change to the account. */
private fun remove(
    context: Context,
    item: LibraryUiItem,
    kind: RowKind,
    viewModel: LibraryViewModel,
    scope: CoroutineScope,
    onMessage: (String) -> Unit,
    deleting: Boolean,
) {
    val app = context.applicationContext
    if (!deleting) LibraryPins.forget(app, item.stableKey)
    when (item) {
        is LibraryUiItem.Artist -> {
            viewModel.removeArtistLocally(item.value.id)
            SpotifySync.setArtistFollowed(app, item.value.id, false)
            onMessage("Unfollowed ${item.title}")
        }
        is LibraryUiItem.Entry -> {
            val id = item.value.spotifyId
            if (!deleting) viewModel.removeEntryLocally(id)
            scope.launch {
                // Read before the request: the in-memory library changes only for this account.
                val account = Api.HomeCache.scope(app)
                val ok = SpotifyTokenProvider.ensureToken(app) && when (kind) {
                    RowKind.PLAYLIST -> Spotify.removePlaylist(id).isSuccess
                    else -> Spotify.removeFromLibrary(listOf("spotify:album:$id")).isSuccess
                }
                if (ok) {
                    Api.HomeCache.editLibrary(app, account) { entries -> entries.filterNot { it.spotifyId == id } }
                    if (deleting) {
                        viewModel.removeEntryLocally(id)
                        LibraryPins.forget(app, item.stableKey)
                        showPlaylistDeletedNotice()
                    } else {
                        onMessage("Removed ${item.title} from Your Library")
                    }
                } else {
                    onMessage("Couldn't remove ${item.title}. Try again.")
                    delay(300)
                    viewModel.refresh()
                }
            }
        }
    }
}

private fun shareLink(item: LibraryUiItem, kind: RowKind): String? = when {
    kind == RowKind.SHORTCUT -> null
    item is LibraryUiItem.Artist -> item.value.id.takeIf { it.isNotBlank() }?.let { "https://open.spotify.com/artist/$it" }
    item is LibraryUiItem.Entry -> item.value.spotifyId.let { id ->
        if (kind == RowKind.PLAYLIST) "https://open.spotify.com/playlist/$id" else "https://open.spotify.com/album/$id"
    }
    else -> null
}

/** A push pin, outlined or filled, for the pin and unpin actions and pinned rows. */
@Composable
fun PinGlyph(modifier: Modifier, color: Color, filled: Boolean = true) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = (w * 0.085f).coerceAtLeast(1.2f)
        // The pin leans to the right, like the official pin mark.
        val head = Path().apply {
            moveTo(w * 0.56f, h * 0.08f)
            lineTo(w * 0.92f, h * 0.44f)
            lineTo(w * 0.80f, h * 0.52f)
            lineTo(w * 0.64f, h * 0.50f)
            lineTo(w * 0.50f, h * 0.64f)
            lineTo(w * 0.52f, h * 0.82f)
            lineTo(w * 0.44f, h * 0.88f)
            lineTo(w * 0.12f, h * 0.56f)
            lineTo(w * 0.18f, h * 0.48f)
            lineTo(w * 0.36f, h * 0.50f)
            lineTo(w * 0.50f, h * 0.36f)
            lineTo(w * 0.48f, h * 0.20f)
            close()
        }
        if (filled) drawPath(head, color) else drawPath(head, color, style = Stroke(stroke, join = StrokeJoin.Round))
        drawLine(color, Offset(w * 0.30f, h * 0.70f), Offset(w * 0.08f, h * 0.92f), stroke * 1.1f, StrokeCap.Round)
    }
}
