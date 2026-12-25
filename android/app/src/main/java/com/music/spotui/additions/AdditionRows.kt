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
import com.music.spotui.di.PlaybackTransitionGuard

/** Joins the rows of a playlist with the songs the listener added on this phone. */
internal object AdditionRows {
    /**
     * True for a row whose song Spotify no longer plays: a row without a name, or one it reports
     * as unplayable.
     */
    fun isGone(row: SongsModel): Boolean = row.spotifyPlayable == false || PlaybackTransitionGuard.blank(row)

    /**
     * [rows] with [additions]: a song that replaces a row stands in its place while that row is
     * gone, the others follow at the end once [whole] says that every row of the playlist is
     * listed. A song that [rows] hold already gives no second row, and a song that replaces a row
     * gives way as soon as that row plays again. Returns [rows] itself when nothing changes.
     */
    fun join(rows: List<SongsModel>, additions: List<Addition>, whole: Boolean): List<SongsModel> {
        if (additions.isEmpty()) return rows
        val listed = rows.mapTo(HashSet(rows.size * 2)) { it.additionKey }
        val fresh = additions.filter { it.key !in listed }
        if (fresh.isEmpty()) return rows
        val (replacing, following) = fresh.partition { it.replaces in listed && it.replaces.isNotEmpty() }
        val places = replacing.associateBy { it.replaces }
        var replaced = false
        val used = HashSet<String>()
        val joined = rows.mapTo(ArrayList(rows.size + following.size)) { row ->
            val stand = places[row.additionKey]?.takeIf { isGone(row) && used.add(it.key) }
            if (stand != null) replaced = true
            stand?.song ?: row
        }
        if (whole) following.mapTo(joined) { it.song }
        return if (replaced || joined.size != rows.size) joined else rows
    }

    /**
     * The keys of the [additions] that are not among [rows], which the playlist holds itself. A
     * song added here that the playlist has as well counts as the playlist's own.
     */
    fun keysOutside(rows: List<SongsModel>, additions: List<Addition>): Set<String> {
        if (additions.isEmpty()) return emptySet()
        val keys = additions.mapTo(HashSet()) { it.key }
        rows.forEach { keys.remove(it.additionKey) }
        return keys
    }

    /**
     * How many songs [additions] add to a playlist. One that stands in the place of a removed song,
     * or that the playlist has itself, adds none. [rows] is null while the playlist is not held.
     */
    fun extra(rows: List<SongsModel>?, additions: List<Addition>): Int =
        if (rows == null) additions.count { it.replaces.isEmpty() } else join(rows, additions, whole = true).size - rows.size

    /**
     * [additions] with [added] at the end. A song that is there already is not added again, and a
     * song that replaces a row takes the place of an earlier one for the same row.
     */
    fun with(additions: List<Addition>, added: List<Addition>): List<Addition> {
        val result = LinkedHashMap<String, Addition>()
        additions.forEach { result[it.key] = it }
        for (addition in added) {
            if (addition.replaces.isNotEmpty()) {
                result.values.removeAll { it.replaces == addition.replaces }
                result.remove(addition.key)
            }
            result.putIfAbsent(addition.key, addition)
        }
        return result.values.toList()
    }
}
