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

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import com.music.spotui.podcast.ShowDates
import com.music.spotui.podcast.ShowInfo
import com.music.spotui.stream.Lang
import com.music.spotui.ui.DateText
import com.music.spotui.ui.components.MenuGlyphs
import com.music.spotui.ui.podcast.PodcastGlyphs
import com.music.spotui.ui.theme.ZiroSurfaceRaised
import com.music.spotui.ui.theme.ZiroTextSecondary
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

/** [shows] in [order]; [latest] holds the time of each show's latest episode by show id. */
internal fun sortedShows(shows: List<ShowInfo>, order: LibrarySortOrder, latest: Map<String, Long>): List<ShowInfo> =
    when (order) {
        LibrarySortOrder.RECENTS, LibrarySortOrder.ADDED, LibrarySortOrder.CUSTOM -> shows
        LibrarySortOrder.UPDATED -> ShowDates.order(shows, latest)
        LibrarySortOrder.ALPHABETICAL -> shows.sortedBy { it.name.lowercase(Locale.ROOT) }
        LibrarySortOrder.CREATOR ->
            shows.sortedWith(compareBy({ it.publisher.lowercase(Locale.ROOT) }, { it.name.lowercase(Locale.ROOT) }))
    }

/**
 * The rows of the followed [shows] in the Library, headed by "New Episodes" as soon as one of them is a podcast.
 * [latest] holds the time of each show's latest episode. With [dated] a row tells that day, as below the filter
 * "Podcasts"; among the other entries of the Library it tells what kind of entry it is.
 */
internal fun podcastRows(shows: List<ShowInfo>, latest: Map<String, Long>, dated: Boolean, today: LocalDate = LocalDate.now()): List<LibraryUiItem> {
    val podcasts = shows.filterNot { it.audiobook }
    fun day(at: Long?) = at?.takeIf { it > 0L }?.let { updatedText(it, today) }
    val news = if (podcasts.isEmpty()) emptyList() else {
        listOf(LibraryUiItem.NewEpisodes(day(podcasts.mapNotNull { latest[it.id] }.maxOrNull()) ?: Lang.t("Podcasts")))
    }
    return news + shows.map { show ->
        val kind = day(latest[show.id]).takeIf { dated } ?: Lang.t(if (show.audiobook) "Audiobook" else "Podcast")
        LibraryUiItem.Show(show, listOf(kind, Lang.name(show.publisher)).filter { it.isNotBlank() }.joinToString(" • "))
    }
}

/** "Updated today", "Updated yesterday" or "Updated Dec 22, 2026", with the day that the catalog names (UTC). */
internal fun updatedText(at: Long, today: LocalDate = LocalDate.now()): String =
    when (val day = minOf(Instant.ofEpochMilli(at).atZone(ZoneOffset.UTC).toLocalDate(), today)) {
        today -> Lang.t("Updated today")
        today.minusDays(1) -> Lang.t("Updated yesterday")
        else -> Lang.format("Updated {}", DateText.of(day, "yMMMd", Locale.forLanguageTag(Lang.tag())))
    }

private val NewEpisodesFill = Color(0xFF64397E)
private val NewEpisodesMark = Color(0xFF1ED760)

/** The picture of "New Episodes": a green bell on violet, as in the official app. */
@Composable
internal fun NewEpisodesArtwork(modifier: Modifier, shape: Shape) =
    DrawnArtwork(PodcastGlyphs.BellOn, NewEpisodesMark, NewEpisodesFill, modifier, shape)

/** The picture of the row that leads to podcasts to follow. */
@Composable
internal fun AddPodcastsArtwork(modifier: Modifier, shape: Shape) =
    DrawnArtwork(MenuGlyphs.Plus, ZiroTextSecondary, ZiroSurfaceRaised, modifier, shape)

@Composable
private fun DrawnArtwork(glyph: ImageVector, tint: Color, fill: Color, modifier: Modifier, shape: Shape) =
    Box(modifier.clip(shape).background(fill), contentAlignment = Alignment.Center) {
        Icon(glyph, contentDescription = null, tint = tint, modifier = Modifier.fillMaxSize(0.46f))
    }
