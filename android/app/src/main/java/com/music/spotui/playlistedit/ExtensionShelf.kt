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

package com.music.spotui.playlistedit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.spotui.R
import com.music.spotui.additions.EngineIcon
import com.music.spotui.additions.EngineList
import com.music.spotui.additions.EngineShelf
import com.music.spotui.additions.PhoneMusic
import com.music.spotui.additions.SongEngine
import com.music.spotui.di.SongPlayer
import com.music.spotui.library.ServerLibrary
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.stream.Lang
import com.music.spotui.ui.components.ResilientArtworkImage
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlinx.coroutines.launch

/**
 * The place in the lists of one [engine] while the Add to this playlist page is open. Coming back
 * to an extension shows the same list where it was left.
 */
@Stable
internal class ExtensionBrowser(val engine: SongEngine) {
    /** One page of the engine: [list], or without one what the engine shows first. */
    class Level(val list: EngineList?) {
        /** What the page holds; null while it is read. */
        var shelf by mutableStateOf<Result<EngineShelf>?>(null)
        val scroll = LazyListState()
    }

    private val path = mutableStateListOf(Level(null))

    val level: Level get() = path.last()

    /** Whether one of the lists is open, so there is a way back. */
    val inList: Boolean get() = path.size > 1

    /** Where the songs found in this engine are scrolled to. */
    val found = LazyListState()

    fun open(list: EngineList) {
        path += Level(list)
    }

    fun back() {
        path.removeAt(path.lastIndex)
    }

    /** Reads [level] unless it has been read. */
    suspend fun read(level: Level) {
        if (level.shelf?.isSuccess == true) return
        level.shelf = null
        level.shelf = engine.shelf(level.list?.id.orEmpty())
    }
}

/** Whether the music on this phone may be read; it changes when the listener allows it. */
@Composable
internal fun rememberPhoneReadable(): Boolean {
    val context = LocalContext.current
    val library by LocalLibraryStore.snapshot.collectAsState()
    return remember(library) { LocalLibraryStore.hasAudioPermission(context) }
}

/** The lists and songs of an extension, with the list that is open in the place of the others. */
@Composable
internal fun ExtensionShelf(browser: ExtensionBrowser, padding: PaddingValues, stateOf: (AddCandidate) -> AddState, onAdd: (AddCandidate) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = remember { SongPlayer.currentState() }
    val engine = browser.engine
    val level = browser.level
    val shelf = level.shelf
    LaunchedEffect(level) { browser.read(level) }
    key(level) {
        LazyColumn(Modifier.fillMaxSize(), level.scroll, padding) {
            level.list?.let { list -> item(key = "back") { BackRow(list.name, browser::back) } }
            if (shelf == null) {
                items(6, key = { "placeholder$it" }) { PlaceholderRow() }
                return@LazyColumn
            }
            val content = shelf.getOrElse {
                item(key = "failed") {
                    Message(Lang.format("Couldn't load {}", level.list?.let { Lang.name(it.name) } ?: nameOf(engine)), Lang.t("Try again")) {
                        scope.launch { browser.read(level) }
                    }
                }
                return@LazyColumn
            }
            if (content.lists.isEmpty() && content.songs.isEmpty()) {
                item(key = "empty") { if (browser.inList) Message(Lang.t("No songs yet"), null, null) else SearchHint(engine) }
            }
            items(content.lists, key = { "list:" + it.id }) { list -> ListRow(engine, list) { browser.open(list) } }
            if (content.songs.isNotEmpty() && content.songsTitle.isNotEmpty()) item(key = "songs") { SongsTitle(content.songsTitle) }
            items(content.songs, key = { it.id }) { song ->
                CandidateRow(
                    song = song,
                    state = stateOf(song),
                    marked = false,
                    player = player,
                    onPlay = { playCandidate(context, song, content.songs) },
                    onAdd = { onAdd(song) },
                )
            }
        }
    }
}

/** The name of the open list, which leads back to the page it was opened from. */
@Composable
private fun BackRow(name: String, onBack: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClickLabel = Lang.t("Back"), onClick = onBack).heightIn(min = 48.dp).padding(horizontal = 16.dp),
    ) {
        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(24.dp))
        Text(
            Lang.name(name),
            color = ZiroTextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 12.dp).semantics { heading() },
        )
    }
}

@Composable
private fun SongsTitle(title: String) = Text(
    Lang.t(title),
    color = ZiroTextPrimary,
    fontSize = 18.sp,
    fontWeight = FontWeight.Bold,
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp).semantics { heading() },
)

/** A list of [engine]: its picture, or a folder without one, and its name. */
@Composable
private fun ListRow(engine: SongEngine, list: EngineList, onOpen: () -> Unit) {
    val context = LocalContext.current
    val cover by produceState(list.cover, list) {
        if (list.artworkId.isNotEmpty()) value = ServerLibrary.artwork(context, engine.id, list.artworkId)?.path.orEmpty()
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).heightIn(min = 64.dp).padding(horizontal = 16.dp),
    ) {
        val picture = Modifier.size(48.dp).clip(RoundedCornerShape(2.dp))
        if (cover.isNotEmpty()) {
            ResilientArtworkImage(url = cover, compact = true, modifier = picture)
        } else {
            Box(picture.background(ZiroSurfaceRaised), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_folder), contentDescription = null, tint = ZiroTextSecondary, modifier = Modifier.size(24.dp))
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(Lang.name(list.name), color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (list.line.isNotEmpty()) {
                Text(Lang.name(list.line), color = ZiroTextSecondary, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** What an extension without lists shows: its icon and that it can be searched. */
@Composable
private fun SearchHint(engine: SongEngine) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
    ) {
        EngineIcon(engine.id, 56.dp, ZiroTextSecondary, Modifier.clearAndSetSemantics {}, engine.name)
        Text(
            if (engine.id == PhoneMusic.ID) Lang.t("No music files found on this phone.") else Lang.format("Search {}", nameOf(engine)),
            color = ZiroTextSecondary,
            fontSize = 16.sp,
        )
    }
}
