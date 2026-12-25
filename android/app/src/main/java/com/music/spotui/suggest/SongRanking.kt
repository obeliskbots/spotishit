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

package com.music.spotui.suggest

import com.music.spotui.dj.AiPlaylistBuilder
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.preview.ReelTaste

/**
 * Chooses which of the catalogue's proposals go under a playlist, and in which order. A song counts
 * for more the higher its source lists it, when several sources name it, when the playlist already
 * holds songs by its artist, and when the listening model says the listener likes that artist or
 * artists close to them.
 */
object SongRanking {
    /** How many songs are shown together; no artist appears twice among them. */
    const val SHOWN = 6

    /** The most songs of one artist among the songs of one [order] call. */
    private const val PER_ARTIST = 3

    /** One list of proposals, best first. [weight] says how closely the source looked at the playlist. */
    class Source(val songs: List<AddCandidate>, val weight: Double)

    /**
     * The songs of [sources] in the order they are to be shown. Songs in [exclude], other versions
     * of the [present] titles, songs the listener turned down and, where the listener asked for
     * that, explicit songs are left out. [artists] are the artist lines of the playlist's songs.
     */
    fun order(
        sources: List<Source>,
        exclude: Set<String>,
        present: Collection<Pair<String, String>>,
        artists: List<String>,
        taste: ReelTaste,
    ): List<AddCandidate> {
        val shares = artistShares(artists)
        val scores = LinkedHashMap<String, Double>()
        val songs = HashMap<String, AddCandidate>()
        for (source in sources) {
            source.songs.forEachIndexed { place, song ->
                if (song.id.isBlank() || song.id in exclude) return@forEachIndexed
                songs.putIfAbsent(song.id, song)
                scores.merge(song.id, source.weight / (1 + place * PLACE_DECAY), Double::plus)
            }
        }
        val titles = present.mapTo(HashSet()) { (title, artist) -> workKey(title, artist) }
        val best = scores.keys.map { songs.getValue(it) }
            .filter { !taste.banned(it.id) && (taste.explicitOk() || !it.explicit) }
            .sortedByDescending { song ->
                scores.getValue(song.id) + 0.5 * (shares[lead(song.artists)] ?: 0.0) +
                    0.5 * taste.artistAffinity(song.artists) + 0.35 * taste.discovery(song.artists)
            }
            .filter { titles.add(workKey(it.title, it.artists)) }
        return spread(best)
    }

    /** Orders [songs] so that an artist's songs stand as far apart as the others allow, up to [SHOWN] places. */
    private fun spread(songs: List<AddCandidate>): List<AddCandidate> {
        val counts = HashMap<String, Int>()
        val left = songs.filterTo(ArrayList()) { counts.merge(lead(it.artists), 1, Int::plus)!! <= PER_ARTIST }
        val out = ArrayList<AddCandidate>(left.size)
        while (left.isNotEmpty()) {
            val at = (SHOWN - 1 downTo 0).firstNotNullOf { places ->
                val near = out.takeLast(places).mapTo(HashSet()) { lead(it.artists) }
                left.indexOfFirst { lead(it.artists) !in near }.takeIf { it >= 0 }
            }
            out += left.removeAt(at)
        }
        return out
    }

    /** How much of the playlist each lead artist holds, the most frequent one at 1. */
    private fun artistShares(artists: List<String>): Map<String, Double> {
        val counts = HashMap<String, Int>()
        for (line in artists) lead(line).takeIf { it.isNotEmpty() }?.let { counts.merge(it, 1, Int::plus) }
        val most = counts.values.maxOrNull() ?: return emptyMap()
        return counts.mapValues { it.value.toDouble() / most }
    }

    /** The first artist of an artist line, in the form names are compared in. */
    internal fun lead(artists: String): String = AiPlaylistBuilder.matchKey(artists.substringBefore(','))

    /** Names a recording's song: a sped-up or remastered version of a song has the song's own key. */
    private fun workKey(title: String, artists: String): String = AiPlaylistBuilder.baseTitle(title) + "|" + lead(artists)

    private const val PLACE_DECAY = 0.12
}
