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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.navigation.NavController
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.stream.Lang
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.theme.ZiroTextPrimary
import com.music.spotui.update.NetworkSavedSongs

/**
 * The last list of cached songs the Cached page found, kept for the life of the process. The page
 * starts from it when it opens again, for example on returning from Now Playing, and looks again
 * in the background, so the list returns to its saved scroll position instead of the top.
 */
private object CachedMemory {
    @Volatile var found: List<NetworkSavedSongs.CachedSong>? = null
}

private val CachedSongs = LocalSongsKind(
    id = "cached",
    title = "Cached",
    route = Routes.Cached.route,
    look = CachedLook,
    // A cached copy has no file of its own to measure.
    sortFields = LocalSortField.entries.filter { it != LocalSortField.SIZE },
    noMatch = "No cached songs match ‘{}’",
    emptyTitle = "Nothing cached yet",
    emptyText = "Songs you play are kept here once they are cached in full.",
)

/**
 * The Cached list in the Library, laid out like a playlist: songs the playback cache holds in full,
 * so they play without a connection. Each row names the extension whose copy is cached and its
 * quality; the Sort, Extension and Select chips work as on Downloaded. Songs come from
 * [NetworkSavedSongs.findCachedSongs], newest first where the order is known; downloads are on the
 * Downloaded page instead.
 */
@Composable
fun CachedSongsScreen(navController: NavController) {
    val context = LocalContext.current
    val found by produceState(CachedMemory.found) {
        value = runCatching { NetworkSavedSongs.findCachedSongs(context) }.getOrDefault(emptyList())
            .also { CachedMemory.found = it }
    }
    val nameColor = ZiroTextPrimary
    val entries = remember(found, nameColor) {
        val list = found.orEmpty()
        val keys = uniqueKeys(list.map { it.song.spotifyTrackId.ifBlank { "id:" + it.song.id } })
        list.mapIndexed { index, cached ->
            LocalEntry(
                song = cached.song,
                key = keys[index],
                extension = cached.source,
                quality = tierRank(cached.tier),
                sizeBytes = 0L,
                // The lookup lists the newest copies first, so a higher number is newer.
                addedAt = (list.size - index).toLong(),
                detail = cachedLine(cached, nameColor),
            )
        }
    }

    LocalSongsPage(
        navController = navController,
        kind = CachedSongs,
        entries = entries,
        loaded = found != null,
        countText = when {
            found == null -> Lang.t("Looking for cached songs…")
            entries.isEmpty() -> Lang.t("Nothing cached yet")
            else -> songCount(entries.size) + " · " + Lang.t("plays offline")
        },
    )
}

/** How good a cached copy is, from its quality tier: lossless first, then by bit rate. */
private fun tierRank(tier: String?): Int = when {
    tier == null -> 0
    tier == PluginContract.Quality.LOSSLESS -> 1_000_000
    else -> tier.toIntOrNull() ?: 0
}

/** The row's source line, for example "Monochrome · Lossless". */
private fun cachedLine(cached: NetworkSavedSongs.CachedSong, nameColor: Color): AnnotatedString {
    val lossless = cached.tier == PluginContract.Quality.LOSSLESS
    val quality = if (lossless) Lang.t("Lossless") else cached.tier?.takeIf { it.toIntOrNull() != null }?.let { "$it kbps" }
    return copyLine(cached.source, lossless, listOfNotNull(quality), nameColor)
}
