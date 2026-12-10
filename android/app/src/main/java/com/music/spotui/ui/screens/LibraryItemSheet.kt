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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.metrolist.spotify.Spotify
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.SpotifyTokenProvider
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.ui.create.EdgeToEdgeWindow
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.theme.AppBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroSurface
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import com.music.spotui.ui.viewmodel.LibraryViewModel
import com.music.spotui.ui.extensions.DragHandle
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

/**
 * Long-press menu of a Library row, in the layout of the official app's item menu: the row's
 * artwork and name, then the actions that apply to it. Playlists the listener owns can be renamed,
 * described and deleted; other playlists and albums can be removed from the Library; artists can be
 * unfollowed; these rows can be pinned to the top of the Library.
 *
 * Changes are sent to the account through [scope], which outlives the sheet, and shown in the list
 * at once through [viewModel]. [onMessage] receives a short confirmation for the snackbar.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalGlideComposeApi::class)
@Composable
fun LibraryItemSheet(
    item: LibraryUiItem,
    accountName: String,
    viewModel: LibraryViewModel,
    navController: NavController,
    scope: CoroutineScope,
    onMessage: (String) -> Unit,
    onReorder: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val kind = kindOf(item)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val entry = item as? LibraryUiItem.Entry
    val playlistId = entry?.value?.spotifyId?.takeIf { kind == RowKind.PLAYLIST }

    // Ownership is first guessed from the subtitle, then confirmed from the playlist itself.
    var owned by remember(item.stableKey) {
        mutableStateOf(entry != null && accountName.isNotBlank() && ownerOf(entry).equals(accountName, ignoreCase = true))
    }
    var description by remember(item.stableKey) { mutableStateOf<String?>(null) }
    var ownerName by remember(item.stableKey) { mutableStateOf(entry?.let { ownerOf(it) }.orEmpty()) }
    LaunchedEffect(playlistId) {
        if (playlistId == null) return@LaunchedEffect
        runCatching {
            if (!SpotifyTokenProvider.ensureToken(context.applicationContext)) return@runCatching
            val playlist = async { Spotify.playlist(playlistId).getOrNull() }
            val me = async { Spotify.userId().getOrNull() }
            val details = playlist.await() ?: return@runCatching
            description = details.description.orEmpty()
            details.owner?.displayName?.takeIf { it.isNotBlank() }?.let { ownerName = it }
            val myId = me.await()
            if (!myId.isNullOrBlank() && !details.owner?.id.isNullOrBlank()) owned = details.owner?.id == myId
        }
    }

    var confirmRemove by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }

    if (editing && entry != null) {
        PlaylistDetailsEditor(
            name = entry.value.name,
            description = description.orEmpty(),
            cover = entry.value.coverUri,
            onSave = { name, text ->
                editing = false
                onDismiss()
                val id = entry.value.spotifyId
                if (name != entry.value.name) viewModel.renameEntryLocally(id, name)
                scope.launch {
                    val ok = SpotifyTokenProvider.ensureToken(context.applicationContext) &&
                        Spotify.editPlaylistAttributes(
                            id,
                            newName = name.takeIf { it != entry.value.name },
                            newDescription = text.takeIf { it != description.orEmpty() },
                        ).isSuccess
                    onMessage(if (ok) "Saved changes to $name" else "Couldn't save the changes")
                    if (!ok && name != entry.value.name) viewModel.renameEntryLocally(id, entry.value.name)
                }
            },
            onDismiss = { editing = false },
        )
        return
    }

    if (confirmRemove) {
        val deleting = kind == RowKind.PLAYLIST && owned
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

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = ZiroSurface,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 10.dp)) {
            SheetHeader(item, kind, ownerName, owned)
            HorizontalDivider(color = ZiroSurfaceRaised)
            Spacer(Modifier.height(6.dp))

            val link = shareLink(item, kind)
            if (link != null) {
                MenuRow(icon = { Icon(Icons.Outlined.Share, null, tint = ZiroTextPrimary, modifier = Modifier.size(26.dp)) }, label = "Share") {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, link)
                    }
                    context.startActivity(Intent.createChooser(send, "Share"))
                    onDismiss()
                }
            }
            if (kind == RowKind.PLAYLIST && owned) {
                MenuRow(icon = { Icon(Icons.Outlined.Edit, null, tint = ZiroTextPrimary, modifier = Modifier.size(26.dp)) }, label = "Name & details") {
                    editing = true
                }
            }
            val pinned = isPinnedItem(item)
            MenuRow(
                icon = { DragHandle(ZiroTextPrimary, Modifier.size(26.dp)) },
                label = "Reorder",
                onClick = onReorder,
            )
            if (LibraryPins.canPin(item)) {
                MenuRow(
                    icon = { PinGlyph(Modifier.size(26.dp), if (pinned) AppPalette else ZiroTextPrimary, filled = pinned) },
                    label = (if (pinned) "Unpin " else "Pin ") + when (kind) {
                        RowKind.ARTIST -> "artist"
                        RowKind.ALBUM -> "album"
                        else -> "playlist"
                    },
                ) {
                    LibraryPins.togglePin(context, item)?.let(onMessage)
                    onDismiss()
                }
            }
            if (kind == RowKind.ALBUM && entry != null && entry.value.artists.isNotBlank()) {
                MenuRow(icon = { Icon(Icons.Outlined.Person, null, tint = ZiroTextPrimary, modifier = Modifier.size(26.dp)) }, label = "Go to artist") {
                    navController.navigate(artistRoute(entry.value.artists.substringBefore(',').trim(), ""))
                    onDismiss()
                }
            }
            when (kind) {
                RowKind.PLAYLIST -> if (owned) {
                    MenuRow(icon = { Icon(Icons.Outlined.Delete, null, tint = ZiroTextPrimary, modifier = Modifier.size(26.dp)) }, label = "Delete playlist") {
                        confirmRemove = true
                    }
                } else {
                    MenuRow(
                        icon = { Icon(Icons.Filled.CheckCircle, null, tint = AppPalette, modifier = Modifier.size(26.dp)) },
                        label = "Remove from Your Library",
                    ) {
                        onDismiss()
                        remove(context, item, kind, viewModel, scope, onMessage, deleting = false)
                    }
                }
                RowKind.ALBUM -> MenuRow(
                    icon = { Icon(Icons.Filled.CheckCircle, null, tint = AppPalette, modifier = Modifier.size(26.dp)) },
                    label = "Remove from Your Library",
                ) {
                    onDismiss()
                    remove(context, item, kind, viewModel, scope, onMessage, deleting = false)
                }
                RowKind.ARTIST -> MenuRow(
                    icon = { Icon(Icons.Outlined.Person, null, tint = ZiroTextPrimary, modifier = Modifier.size(26.dp)) },
                    label = "Unfollow",
                ) { confirmRemove = true }
                RowKind.SHORTCUT -> Unit
            }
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
                val ok = SpotifyTokenProvider.ensureToken(app) && when (kind) {
                    RowKind.PLAYLIST -> Spotify.removePlaylist(id).isSuccess
                    else -> Spotify.removeFromLibrary(listOf("spotify:album:$id")).isSuccess
                }
                if (ok) {
                    Api.HomeCache.library = Api.HomeCache.library?.filterNot { it.spotifyId == id }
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

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun SheetHeader(item: LibraryUiItem, kind: RowKind, ownerName: String, owned: Boolean) {
    val cover = when (item) {
        is LibraryUiItem.Entry -> item.value.coverUri
        is LibraryUiItem.Artist -> item.value.coverUri
    }
    val subtitle = when (kind) {
        RowKind.PLAYLIST -> buildString {
            if (ownerName.isNotBlank()) append("by ").append(ownerName)
            if (owned) {
                if (isNotEmpty()) append(" • ")
                append("Your playlist")
            }
        }.ifBlank { "Playlist" }
        RowKind.ALBUM -> (item as LibraryUiItem.Entry).value.subtitle
        RowKind.ARTIST -> "Artist"
        RowKind.SHORTCUT -> item.subtitle
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shape = if (kind == RowKind.ARTIST) CircleShape else RoundedCornerShape(6.dp)
        Box(Modifier.size(58.dp).clip(shape).background(ZiroSurfaceRaised), contentAlignment = Alignment.Center) {
            if (cover.isNotBlank()) {
                GlideImage(model = cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(item.title, color = ZiroTextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, color = ZiroTextSecondary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun MenuRow(icon: @Composable () -> Unit, label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { icon() }
        Spacer(Modifier.width(20.dp))
        Text(label, color = ZiroTextPrimary, fontSize = 17.sp)
    }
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

/**
 * Full-screen editor for a playlist's name and description, laid out like the official app's
 * "Edit playlist" page, on the page background.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun PlaylistDetailsEditor(
    name: String,
    description: String,
    cover: String,
    onSave: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    var title by remember { mutableStateOf(TextFieldValue(name, TextRange(name.length))) }
    var about by remember(description) { mutableStateOf(description) }
    val changed = title.text.trim().isNotEmpty() && (title.text.trim() != name || about.trim() != description.trim())
    LaunchedEffect(Unit) {
        delay(150)
        runCatching { focus.requestFocus() }
        keyboard?.show()
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        EdgeToEdgeWindow(resize = true)
        Column(
            Modifier
                .fillMaxSize()
                .background(AppBackground)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            Row(
                Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { keyboard?.hide(); onDismiss() }) {
                    Text("Cancel", color = ZiroTextPrimary, fontSize = 16.sp)
                }
                Text(
                    "Edit playlist",
                    color = ZiroTextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = changed,
                    onClick = {
                        keyboard?.hide()
                        onSave(title.text.trim(), about.trim())
                    },
                ) {
                    Text("Save", color = if (changed) ZiroTextPrimary else ZiroTextSecondary.copy(alpha = 0.5f), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(18.dp))
                Box(
                    Modifier.size(170.dp).clip(RoundedCornerShape(6.dp)).background(ZiroSurfaceRaised),
                    contentAlignment = Alignment.Center,
                ) {
                    if (cover.isNotBlank()) {
                        GlideImage(model = cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    } else {
                        NotesMark(Modifier.size(64.dp))
                    }
                }
                Spacer(Modifier.height(30.dp))
                BasicTextField(
                    value = title,
                    onValueChange = { if (it.text.length <= 100) title = it },
                    singleLine = true,
                    cursorBrush = SolidColor(ZiroTextPrimary),
                    textStyle = TextStyle(color = ZiroTextPrimary, fontSize = 26.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    decorationBox = { inner ->
                        Column {
                            Box(Modifier.fillMaxWidth().padding(bottom = 8.dp), contentAlignment = Alignment.Center) { inner() }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(ZiroTextSecondary.copy(alpha = 0.5f)))
                        }
                    },
                )
                Spacer(Modifier.height(28.dp))
                BasicTextField(
                    value = about,
                    onValueChange = { if (it.length <= 300) about = it },
                    cursorBrush = SolidColor(ZiroTextPrimary),
                    textStyle = TextStyle(color = ZiroTextPrimary, fontSize = 15.sp, lineHeight = 21.sp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 96.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(ZiroSurfaceRaised)
                                .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(8.dp))
                                .padding(14.dp),
                        ) {
                            if (about.isEmpty()) Text("Add an optional description", color = ZiroTextSecondary, fontSize = 15.sp)
                            inner()
                        }
                    },
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** Two beamed notes, shown for a playlist without a picture. */
@Composable
private fun NotesMark(modifier: Modifier) {
    Canvas(modifier) {
        val stroke = size.width * 0.06f
        val w = size.width
        val h = size.height
        val r = w * 0.14f
        val c = ZiroTextSecondary
        drawCircle(c, r, Offset(w * 0.26f, h * 0.78f), style = Stroke(stroke))
        drawCircle(c, r, Offset(w * 0.74f, h * 0.70f), style = Stroke(stroke))
        drawLine(c, Offset(w * 0.40f, h * 0.78f), Offset(w * 0.40f, h * 0.16f), stroke, StrokeCap.Round)
        drawLine(c, Offset(w * 0.88f, h * 0.70f), Offset(w * 0.88f, h * 0.08f), stroke, StrokeCap.Round)
        drawLine(c, Offset(w * 0.40f, h * 0.16f), Offset(w * 0.88f, h * 0.08f), stroke, StrokeCap.Round)
    }
}
