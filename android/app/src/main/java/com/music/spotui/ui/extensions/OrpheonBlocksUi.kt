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
@file:OptIn(ExperimentalGlideComposeApi::class)

package com.music.spotui.ui.extensions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.orpheon.OrpheonBlock
import com.music.spotui.orpheon.OrpheonPlayer
import com.music.spotui.orpheon.OrpheonRuntime
import com.music.spotui.orpheon.OrpheonSurface
import com.music.spotui.orpheon.OrpheonSurfaces
import com.music.spotui.stream.Lang
import com.music.spotui.stream.LookUi
import com.music.spotui.ui.components.themedBackground
import com.music.spotui.ui.theme.AppPalette
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.ui.theme.ZiroTextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * The screen parts that show what Orpheon extensions add: Home sections, search results, song
 * details, player buttons and ⋯ menu entries. The blocks come from [OrpheonSurfaces] and are drawn
 * here with Spotishit's own fonts, colours and icons.
 */

/** How many times a screen asks again for blocks an extension did not give in time. */
private const val MAX_RETRIES = 3

/** Loads the blocks of [surface] for [contextKey] and [argument], again whenever they are refreshed. */
@Composable
private fun rememberContributions(
    surface: OrpheonSurface,
    contextKey: String,
    argument: Map<String, Any?>,
): List<OrpheonSurfaces.Contribution> {
    val revisions by OrpheonSurfaces.revisions.collectAsState()
    val runtimeRevision by OrpheonRuntime.revision.collectAsState()
    var contributions by remember(surface, contextKey) {
        mutableStateOf(OrpheonSurfaces.cached(surface, contextKey).orEmpty())
    }
    LaunchedEffect(surface, contextKey, revisions[surface.hook], runtimeRevision) {
        if (!OrpheonSurfaces.anyFor(surface)) {
            contributions = emptyList()
            return@LaunchedEffect
        }
        contributions = runCatching { OrpheonSurfaces.ask(surface, contextKey, argument) }.getOrDefault(contributions)
        // An extension that was busy (its own work runs on the same script thread) is asked
        // again a few times while the screen stays open.
        var retries = 0
        while (retries < MAX_RETRIES && OrpheonSurfaces.needsRetry(surface, contextKey)) {
            delay(OrpheonSurfaces.RETRY_MS + 500L)
            retries++
            contributions = runCatching { OrpheonSurfaces.ask(surface, contextKey, argument) }.getOrDefault(contributions)
        }
    }
    return contributions
}

/** Home sections from Orpheon extensions (`home.sections`). */
@Composable
fun OrpheonHomeSections(navController: NavController) {
    val contributions = rememberContributions(OrpheonSurface.HOME, "", emptyMap())
    if (contributions.isEmpty()) return
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        for (contribution in contributions) {
            for (block in contribution.blocks) {
                val section = block as? OrpheonBlock.Section
                Column(Modifier.fillMaxWidth()) {
                    if (section != null && section.title.isNotBlank()) {
                        SectionHeading(section.title, section.subtitle, contribution.extensionName)
                    }
                    val inner = section?.blocks ?: listOf(block)
                    Blocks(inner, contribution.extensionId, OrpheonSurface.HOME, emptyMap(), navController)
                }
            }
        }
    }
}

/** Search results from Orpheon extensions (`search.provide`) for [query]. */
@Composable
fun OrpheonSearchBlocks(query: String, navController: NavController) {
    val trimmed = query.trim()
    if (trimmed.length < 2) return
    val contributions = rememberContributions(OrpheonSurface.SEARCH, trimmed, mapOf("query" to trimmed))
    if (contributions.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        for (contribution in contributions) {
            SectionHeading(contribution.extensionName, null, null)
            Blocks(contribution.blocks, contribution.extensionId, OrpheonSurface.SEARCH, mapOf("query" to trimmed), navController)
        }
    }
}

/**
 * Blocks from Orpheon extensions under the playing song's details (`trackinfo.provide`). Only
 * contributions with something to open or look at (cards, lists of items or pictures) are shown.
 * A contribution made of text alone, such as a source extension's note on the order in which it
 * asks its services, is left out: Now Playing already names the source and its quality.
 */
@Composable
fun OrpheonTrackInfoBlocks(track: Map<String, Any?>?, navController: NavController) {
    if (track == null) return
    val key = track["uri"]?.toString() ?: track["title"]?.toString() ?: return
    val contributions = rememberContributions(OrpheonSurface.TRACK_INFO, key, track)
        .filter { contribution -> contribution.blocks.any(::hasContent) }
    if (contributions.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (contribution in contributions) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(LookUi.round(16f))
                    .themedBackground(ZiroSurfaceRaised, LookUi.round(16f))
                    .padding(vertical = 14.dp),
            ) {
                SectionHeading(contribution.extensionName, null, null)
                Blocks(contribution.blocks, contribution.extensionId, OrpheonSurface.TRACK_INFO, track, navController)
            }
        }
    }
}

/** Whether [block] holds something to open or look at, not text alone. */
private fun hasContent(block: OrpheonBlock): Boolean = when (block) {
    is OrpheonBlock.Card, is OrpheonBlock.Items, is OrpheonBlock.Image -> true
    is OrpheonBlock.Section -> block.blocks.any(::hasContent)
    is OrpheonBlock.Text, is OrpheonBlock.Button, is OrpheonBlock.MenuEntry -> false
}

/** Buttons from Orpheon extensions for the playing song (`player.buttons`). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OrpheonPlayerButtons(track: Map<String, Any?>?, modifier: Modifier = Modifier) {
    if (track == null) return
    val key = track["uri"]?.toString() ?: track["title"]?.toString() ?: return
    val contributions = rememberContributions(OrpheonSurface.PLAYER, key, track)
    if (contributions.isEmpty()) return
    val scope = rememberCoroutineScope()
    FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (contribution in contributions) {
            for (block in contribution.blocks) {
                val button = block as? OrpheonBlock.Button ?: continue
                Pill(button.label, button.icon) {
                    scope.launch { OrpheonSurfaces.tap(contribution.extensionId, button.action, OrpheonSurface.PLAYER, track) }
                }
            }
        }
    }
}

/**
 * ⋯ menu entries from Orpheon extensions (`menu.items`) for one item. [kind] is `track`,
 * `album`, `playlist` or `artist`; [onDone] runs after a tap, for example to close the menu.
 */
@Composable
fun OrpheonMenuEntries(kind: String, uri: String, title: String, subtitle: String, onDone: () -> Unit) {
    val surface = when (kind) {
        "album" -> OrpheonSurface.ALBUM_MENU
        "playlist" -> OrpheonSurface.PLAYLIST_MENU
        "artist" -> OrpheonSurface.ARTIST_MENU
        else -> OrpheonSurface.TRACK_MENU
    }
    val argument = mapOf("kind" to kind, "uri" to uri, "title" to title, "subtitle" to subtitle)
    val contributions = rememberContributions(surface, "$kind|$uri|$title", argument)
    if (contributions.isEmpty()) return
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth()) {
        for (contribution in contributions) {
            for (block in contribution.blocks) {
                val entry = block as? OrpheonBlock.MenuEntry ?: continue
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            scope.launch { OrpheonSurfaces.tap(contribution.extensionId, entry.action, surface, argument) }
                            onDone()
                        }
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(iconFor(entry.icon), contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(entry.label, color = ZiroTextPrimary, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(contribution.extensionName, color = ZiroTextSecondary, fontSize = 12.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeading(title: String, subtitle: String?, from: String?) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp)) {
        if (from != null) {
            Text(from, color = AppPalette, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Text(title, color = ZiroTextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!subtitle.isNullOrBlank()) {
            Text(subtitle, color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Blocks(
    blocks: List<OrpheonBlock>,
    extensionId: String,
    surface: OrpheonSurface,
    tapContext: Map<String, Any?>,
    navController: NavController,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val go: (OrpheonBlock.Target?, String) -> Unit = { target, title ->
        when {
            target?.open != null -> OrpheonPlayer.open(context, navController, target.open, title)
            target?.action != null -> scope.launch { OrpheonSurfaces.tap(extensionId, target.action, surface, tapContext) }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val buttons = blocks.filterIsInstance<OrpheonBlock.Button>()
        for (block in blocks) {
            when (block) {
                is OrpheonBlock.Card -> CardRow(block) { go(block.target, block.title) }
                is OrpheonBlock.Items -> ItemsRow(block) { item, siblings ->
                    OrpheonPlayer.open(context, navController, item.uri, item.title, item.subtitle, siblings)
                }
                is OrpheonBlock.Text -> Text(
                    text = block.text,
                    color = if (block.style == OrpheonBlock.TextStyle.CAPTION) ZiroTextSecondary else ZiroTextPrimary,
                    fontSize = when (block.style) {
                        OrpheonBlock.TextStyle.TITLE -> 17.sp
                        OrpheonBlock.TextStyle.BODY -> 14.sp
                        OrpheonBlock.TextStyle.CAPTION -> 12.sp
                    },
                    fontWeight = if (block.style == OrpheonBlock.TextStyle.TITLE) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                is OrpheonBlock.Image -> GlideImage(
                    model = block.url,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .fillMaxWidth()
                        .aspectRatio(block.ratio)
                        .clip(LookUi.round(14f))
                        .clickable(enabled = block.target != null) { go(block.target, "") },
                )
                is OrpheonBlock.Section -> Blocks(block.blocks, extensionId, surface, tapContext, navController)
                is OrpheonBlock.Button, is OrpheonBlock.MenuEntry -> Unit
            }
        }
        if (buttons.isNotEmpty()) {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (button in buttons) {
                    Pill(button.label, button.icon) {
                        scope.launch { OrpheonSurfaces.tap(extensionId, button.action, surface, tapContext) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CardRow(card: OrpheonBlock.Card, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(LookUi.round(14f))
            .themedBackground(ZiroSurfaceRaised, LookUi.round(14f))
            .clickable(enabled = card.target != null, onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (card.image != null) {
            GlideImage(
                model = card.image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                modifier = Modifier.size(52.dp).clip(LookUi.round(8f)),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(card.title, color = ZiroTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!card.subtitle.isNullOrBlank()) {
                Text(card.subtitle, color = ZiroTextSecondary, fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ItemsRow(block: OrpheonBlock.Items, onOpen: (OrpheonBlock.Item, List<OrpheonBlock.Item>) -> Unit) {
    val siblings = if (block.kind == OrpheonBlock.ItemKind.TRACKS) block.items else emptyList()
    Column(Modifier.fillMaxWidth()) {
        if (!block.title.isNullOrBlank()) {
            Text(
                block.title,
                color = ZiroTextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp),
            )
        }
        val round = block.kind == OrpheonBlock.ItemKind.ARTISTS
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
        ) {
            // Blocks come from extensions and may repeat an item; lazy lists refuse a repeated key.
            items(block.items.distinctBy { it.uri }, key = { it.uri }) { item ->
                Column(
                    Modifier
                        .width(128.dp)
                        .clickable { onOpen(item, siblings) },
                    horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start,
                ) {
                    val shape = if (round) CircleShape else LookUi.round(8f)
                    if (item.image != null) {
                        GlideImage(
                            model = item.image,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            requestBuilderTransform = com.music.spotui.ui.components.LeanArtwork.transform,
                            modifier = Modifier.size(128.dp).clip(shape),
                        )
                    } else {
                        Spacer(
                            Modifier
                                .size(128.dp)
                                .clip(shape)
                                .themedBackground(ZiroSurfaceRaised, shape),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(Lang.name(item.title), color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!item.subtitle.isNullOrBlank()) {
                        Text(item.subtitle, color = ZiroTextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun Pill(label: String, icon: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(LookUi.round(50f))
            .themedBackground(ZiroSurfaceRaised, LookUi.round(50f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(iconFor(icon), contentDescription = null, tint = ZiroTextPrimary, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = ZiroTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

/** The icon drawn for an Orpheon icon name. */
internal fun iconFor(name: String): ImageVector = when (name) {
    "add" -> com.music.spotui.ui.components.MenuGlyphs.PlusCircle
    "album" -> com.music.spotui.ui.components.MenuGlyphs.Album
    "playlist", "queue" -> com.music.spotui.ui.components.MenuGlyphs.Queue
    "lyrics" -> Icons.Filled.List
    "artist", "mic" -> com.music.spotui.ui.components.MenuGlyphs.Artist
    "bolt", "bookmark", "star", "chart" -> Icons.Filled.Star
    "check" -> com.music.spotui.ui.components.MenuGlyphs.Checked
    "download" -> com.music.spotui.ui.components.MenuGlyphs.Download
    "edit" -> com.music.spotui.ui.components.MenuGlyphs.Pencil
    "favorite" -> Icons.Filled.Favorite
    "headphones", "music", "play" -> Icons.Filled.PlayArrow
    "info" -> com.music.spotui.ui.components.MenuGlyphs.Info
    "language", "translate" -> Icons.Filled.Place
    "link" -> Icons.Filled.Send
    "open" -> Icons.AutoMirrored.Filled.ArrowForward
    "radio" -> com.music.spotui.ui.components.MenuGlyphs.Radio
    "volume" -> Icons.Filled.Notifications
    "refresh", "repeat", "shuffle" -> Icons.Filled.Refresh
    "search" -> Icons.Filled.Search
    "settings", "tune" -> Icons.Filled.Settings
    "share" -> com.music.spotui.ui.components.MenuGlyphs.Share
    "timer" -> Icons.Filled.DateRange
    else -> Icons.Filled.Build
}

