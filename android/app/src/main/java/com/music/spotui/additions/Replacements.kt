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

package com.music.spotui.additions

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.podcast.npv.EpisodeNow
import com.music.spotui.youtube.YouTubeTrackMatch

/** Finds the songs of the engines that are the same recording as a song Spotify no longer plays. */
internal object Replacements {
    /**
     * What to search the engines for when [gone] is looked for: its title and first artist. The
     * artist of a podcast episode is its show, which says nothing about a song, so it is left out.
     */
    fun searchText(gone: SongsModel): String =
        if (EpisodeNow.episodeId(gone.url) != null) gone.title else YouTubeTrackMatch.searchText(target(gone))

    /**
     * The songs of [answers], one list per engine, for the place of [gone]: first those that are
     * the same recording by the app's usual rules, the closest first, then all others with the
     * engines taking turns. The song itself is left out.
     */
    fun ranked(gone: SongsModel, answers: List<List<AddCandidate>>): List<AddCandidate> {
        val target = target(gone)
        val turns = (0 until (answers.maxOfOrNull { it.size } ?: 0)).flatMap { turn -> answers.mapNotNull { it.getOrNull(turn) } }
            .filter { it.id != gone.additionKey }
            .distinctBy { it.id }
        val scores = turns.mapNotNull { song -> score(target, song)?.let { song.id to it } }.toMap()
        val (same, others) = turns.partition { it.id in scores }
        return same.sortedByDescending { scores.getValue(it.id) } + others
    }

    private fun score(target: YouTubeTrackMatch.Target, song: AddCandidate): Double? = YouTubeTrackMatch.score(
        target,
        YouTubeTrackMatch.Candidate(
            videoId = song.id,
            title = song.title,
            artists = song.artists.split(", ").filter { it.isNotBlank() },
            durationMs = song.durationMs.toLong(),
            kind = YouTubeTrackMatch.Kind.SONG,
        ),
        video = false,
    )

    private fun target(gone: SongsModel) =
        YouTubeTrackMatch.Target(gone.additionKey, gone.title, gone.singer, gone.durationMs.toLong())
}
