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

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.library.FindText
import com.music.spotui.library.LibraryFolders
import com.music.spotui.playlistedit.onAccent
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.AppModalBottomSheet
import com.music.spotui.ui.components.SheetPeek
import com.music.spotui.ui.components.folderCountText
import com.music.spotui.ui.create.CreateFlow
import com.music.spotui.ui.create.NamePlaylistScreen
import com.music.spotui.ui.theme.ZiroRed
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary

/** How the save sheet opens. */
internal enum class SaveSheetStart {
    /** Low, after a tap on a song's save button; it can be pulled up to the full sheet. */
    LOW,

    /** At its full height for one song, from "Add to playlist". */
    FULL,

    /** At its full height for songs chosen in a list; leaving it without Done changes nothing. */
    CHOOSE,
}

/** The line under the saved places of the low sheet, and the tile of New playlist. */
private val PickerLine = Color(0xFF3A3A3A)
private val PickerTile = Color(0xFF333333)

// How much of the space above moves away while the sheet is low.
private val TopBarShift = 48.dp
private val FindShift = 64.dp

// The other playlists that show beneath the saved ones in the low sheet, about a row and a half.
private val LowOthers = 111.dp
private const val LOW_SAVED_ROWS = 4

/** How visible the full sheet's controls are while the sheet is raised by [raised]. */
private fun shown(raised: Float): Float = ((raised - 0.25f) / 0.6f).coerceIn(0f, 1f)

/**
 * The save sheet: where a song is saved, and the playlists it can be added to. It serves the save
 * button of a song and "Add to playlist" ([com.music.spotui.ui.components.SaveSheet]), Select mode
 * and a playlist's options, and follows the official app's sheet.
 *
 * "Saved in" lists Liked Songs and the playlists that already hold every chosen song, each with a
 * filled check; New playlist creates one and adds the songs to it. Below, Find playlist filters
 * the other playlists, Sort changes their order, a folder opens to its playlists, and each playlist
 * has an outline plus that turns into a check when tapped. The playlists of others in the library
 * stand together behind one row at the end. Leaving the sheet applies the choices:
 * songs are added to the newly checked playlists, removed from the unchecked ones and liked or
 * unliked. Cancel changes nothing.
 *
 * With [SaveSheetStart.LOW] the sheet opens low, with the saved places and the first other
 * playlists, over the page as it is; pulling it up brings in Cancel and Done, the find field and
 * the rest of the list as it rises. The list is laid out once at its full size and only moves, so
 * the sheet follows the finger without laying out again.
 *
 * [songs] are the chosen songs. [fromId] is the playlist they were chosen in, shown under Saved
 * in when the listener can change it, and [fromRows] the rows its page shows, used to take a
 * failed removal back. A playlist with the id [excludeId] is not offered at all; the whole
 * playlist's songs are offered to other playlists this way, so they cannot be taken out of it
 * by mistake.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddToPlaylistSheet(
    songs: List<SongsModel>,
    fromId: String?,
    fromRows: List<SongsModel>,
    onDismiss: () -> Unit,
    excludeId: String? = null,
    start: SaveSheetStart = SaveSheetStart.CHOOSE,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val save = remember { SaveChoices(context, songs, fromId, excludeId, start) }
    save.fromRows = fromRows
    var sortOpen by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    ReadChoices(save)

    fun done() {
        focus.clearFocus()
        save.apply()
        save.peek.close(onDismiss)
    }

    fun cancel() {
        focus.clearFocus()
        save.drop()
        save.peek.close(onDismiss)
    }

    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navigation = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // The full sheet reaches to just under the status bar.
    val contentHeight = (windowHeight - statusTop - 2.dp - SaveHandleHeight - navigation).coerceAtLeast(320.dp)
    if (start == SaveSheetStart.LOW) OpenLow(save, windowHeight, navigation)
    val dismissed by rememberUpdatedState(onDismiss)
    // The full sheet's own controls are left out for touch and accessibility while the sheet is low.
    val risen by remember { derivedStateOf { save.peek.raised > 0.05f } }

    AppModalBottomSheet(
        onDismissRequest = {
            if (save.single) save.apply()
            dismissed()
        },
        containerColor = PickerSheet,
        shape = PlaylistSheetShape,
        scrimColor = if (start == SaveSheetStart.LOW) Color.Transparent else BottomSheetDefaults.ScrimColor,
        dragHandle = { SaveSheetHandle() },
        peek = save.peek,
    ) {
        Box(Modifier.fillMaxWidth().height(contentHeight).clipToBounds()) {
            SaveSheetBar(save.peek, risen, onCancel = ::cancel, onDone = ::done)
            SaveList(save, risen, onSort = { sortOpen = true }, onNew = { naming = true })
            DoneButton(save, risen, onDone = ::done)
            if (sortOpen) {
                SortChooser(save.order, onPick = { save.order = it; sortOpen = false }, onDismiss = { sortOpen = false })
            }
        }
        if (save.openFolder != null && save.query.isBlank()) {
            BackHandler { save.openFolder = LibraryFolders.tree.folder(save.openFolder)?.parent }
        }
    }
    if (naming) {
        val names = save.playlists.orEmpty().filterNot { it.kept }.map { it.name }
        NamePlaylistScreen(
            initial = remember(names) { CreateFlow.suggestedName(names) },
            onCreated = { id, name ->
                naming = false
                save.fill(id, name)
                save.peek.close(onDismiss)
            },
            onDismiss = { naming = false },
        )
    }
}

/** Opens the sheet of [save] low: as high as the saved places and the first of the other playlists need. */
@Composable
private fun OpenLow(save: SaveChoices, windowHeight: Dp, navigation: Dp) {
    val low = SaveHandleHeight + SaveTopBarHeight - TopBarShift + SaveHeadHeight + SaveRowHeight * save.savedRows.coerceIn(1, LOW_SAVED_ROWS) +
        (SaveFindHeight - FindShift) + LowOthers + (navigation - 24.dp).coerceAtLeast(0.dp)
    // The sheet grows softly when a playlist that holds the song is found after it opened.
    val height = animateFloatAsState(with(LocalDensity.current) { low.coerceAtMost(windowHeight * 0.66f).toPx() }, tween(220), label = "save-sheet-height")
    val peek = save.peek
    if (peek.heightPx == 0f) peek.heightPx = height.value
    LaunchedEffect(height) { snapshotFlow { height.value }.collect { peek.heightPx = it } }
}

/** Cancel and Done above the list of the full sheet. */
@Composable
private fun SaveSheetBar(peek: SheetPeek, risen: Boolean, onCancel: () -> Unit, onDone: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(SaveTopBarHeight)
            .graphicsLayer { alpha = shown(peek.raised) }
            .then(if (risen) Modifier else Modifier.clearAndSetSemantics { })
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            Lang.t("Cancel"),
            color = ZiroTextPrimary,
            fontSize = 15.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.fillMaxHeight().clickable(enabled = risen, role = Role.Button) { onCancel() }.wrapContentHeight(),
        )
        Text(
            Lang.t("Done"),
            color = ZiroTextPrimary,
            fontSize = 15.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxHeight().clickable(enabled = risen, role = Role.Button) { onDone() }.wrapContentHeight(),
        )
    }
}

/** The saved places, the find field and the playlists the songs can be added to. */
@Composable
private fun SaveList(save: SaveChoices, risen: Boolean, onSort: () -> Unit, onNew: () -> Unit) {
    val peek = save.peek
    val view = LocalView.current
    val list = save.playlists
    val listed = save.listed
    val tree = LibraryFolders.tree
    val needle = save.query.trim()
    val folder = tree.folder(save.openFolder).takeIf { needle.isEmpty() }
    val ofOthers = save.openFolder == OF_OTHERS && needle.isEmpty()
    val saved = save.saved
    // Without a search, playlists kept in folders are found in their folder.
    val others = remember(list, listed, needle, tree, folder?.id, ofOthers) {
        offered(list, listed, needle, tree, folder, ofOthers)
    }
    // Rows beneath the find field close up over it while the sheet is low.
    val closedUp = Modifier.graphicsLayer { translationY = -FindShift.toPx() * (1f - peek.raised) }
    LazyColumn(
        Modifier
            .fillMaxSize()
            .padding(top = SaveTopBarHeight)
            .graphicsLayer { translationY = -TopBarShift.toPx() * (1f - peek.raised) },
        contentPadding = PaddingValues(bottom = 96.dp),
    ) {
        item(key = "saved-head") { SavedHead(saved = saved.isNotEmpty() || save.likedAtStart, onNew) }
        if (save.likedAtStart) {
            item(key = "liked") { LikedRow(save.liked) { save.toggleLiked(view) } }
        }
        items(saved, key = { "saved:" + it.id }) { choice ->
            ChoiceRow(choice, save.isChecked(choice.id), RowMotion) { save.toggle(choice.id, view) }
        }
        item(key = "find") {
            Box(Modifier.fillMaxWidth().height(SaveFindHeight).animateItem(fadeInSpec = null, fadeOutSpec = null)) {
                FindRow(save, risen, onSort)
            }
        }
        if (folder != null || ofOthers) {
            item(key = "folder-back") {
                BackRow(folder?.name ?: Lang.t("By others"), closedUp) { save.openFolder = folder?.parent }
            }
        }
        if (!save.likedAtStart && folder == null && !ofOthers && (needle.isEmpty() || FindText(needle).isIn(Lang.t("Liked Songs")))) {
            item(key = "liked-other") { LikedRow(save.liked, closedUp) { save.toggleLiked(view) } }
        }
        when {
            list == null && save.failed -> item(key = "failed") {
                Text(
                    Lang.t("Couldn't load your playlists."),
                    color = ZiroTextSecondary,
                    fontSize = 14.sp,
                    modifier = closedUp.padding(20.dp),
                )
            }
            list == null -> item(key = "loading") {
                Box(closedUp.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = ZiroTextPrimary, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                }
            }
            else -> items(others, key = { it.key }) { entry -> OfferedRow(save, entry, RowMotion, closedUp) }
        }
        item(key = "new") { NewPlaylistRow(closedUp, onNew) }
    }
}

/** A playlist, or a folder that opens to its playlists. The row moves by [motion] and stands at [place]. */
@Composable
private fun OfferedRow(save: SaveChoices, entry: Offered, motion: Modifier, place: Modifier) {
    val view = LocalView.current
    fun open(id: String) {
        save.openFolder = id
        save.peek.raise()
    }
    when (entry) {
        is Offered.Playlist -> ChoiceRow(entry.choice, save.isChecked(entry.choice.id), motion.then(place)) { save.toggle(entry.choice.id, view) }
        is Offered.Folder -> FolderRow(entry.folder.name, folderCountText(entry.folder), motion.then(place)) { open(entry.folder.id) }
        is Offered.OfOthers -> FolderRow(
            Lang.t("By others"),
            if (entry.count == 1) Lang.t("1 playlist") else Lang.format("{} playlists", entry.count),
            motion.then(place),
        ) { open(OF_OTHERS) }
    }
}

/** The title over the saved places, with New playlist. */
@Composable
private fun SavedHead(saved: Boolean, onNew: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(SaveHeadHeight).padding(start = 16.dp, end = 16.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            Lang.t(if (saved) "Saved in" else "Save in"),
            color = ZiroTextPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        Text(
            Lang.t("New playlist"),
            color = ZiroRed,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.clickable(role = Role.Button) { onNew() }.padding(vertical = 8.dp),
        )
    }
}

/** The find field and Sort, which only the full sheet has; the low sheet draws a line there. */
@Composable
private fun FindRow(save: SaveChoices, risen: Boolean, onSort: () -> Unit) {
    // The line between the saved places and the rest shows in the low sheet only.
    if (save.start == SaveSheetStart.LOW) Box(
        Modifier
            .padding(start = 16.dp, end = 16.dp, top = 4.dp)
            .fillMaxWidth()
            .height(1.dp)
            .graphicsLayer { alpha = 1f - save.peek.raised }
            .background(PickerLine),
    )
    Box(
        Modifier
            .graphicsLayer {
                alpha = shown(save.peek.raised)
                translationY = -FindShift.toPx() * 0.4f * (1f - save.peek.raised)
            }
            .then(if (risen) Modifier else Modifier.clearAndSetSemantics { }),
    ) {
        FindAndSort(save.query, risen, { save.query = it }, onSort)
    }
}

/** Leads back out of the open folder [name]. */
@Composable
private fun BackRow(name: String, modifier: Modifier, onBack: () -> Unit) {
    PickerRow(
        title = name,
        subtitle = null,
        modifier = modifier,
        onClick = onBack,
        tile = {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = Lang.t("Back"), tint = ZiroTextPrimary, modifier = Modifier.size(24.dp))
            }
        },
    )
}

@Composable
private fun NewPlaylistRow(modifier: Modifier, onNew: () -> Unit) {
    PickerRow(
        title = Lang.t("New playlist"),
        subtitle = null,
        modifier = modifier,
        onClick = onNew,
        tile = {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(3.dp)).background(PickerTile), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Add, contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(26.dp))
            }
        },
    )
}

/** Done, over the end of the list: for one song always, for chosen songs once something is changed. */
@Composable
private fun BoxScope.DoneButton(save: SaveChoices, risen: Boolean, onDone: () -> Unit) {
    AnimatedVisibility(
        visible = save.single || save.changed,
        enter = fadeIn(tween(140)) + slideInVertically(tween(200)) { it / 2 },
        exit = fadeOut(tween(110)) + slideOutVertically(tween(150)) { it / 2 },
        modifier = Modifier.align(Alignment.BottomCenter).graphicsLayer { alpha = shown(save.peek.raised) }.padding(bottom = 16.dp),
    ) {
        Box(
            Modifier
                .height(48.dp)
                .widthIn(min = 82.dp)
                .clip(RoundedCornerShape(50))
                .background(ZiroRed)
                .clickable(enabled = risen, role = Role.Button) { onDone() }
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(Lang.t("Done"), color = onAccent(), fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
    }
}
