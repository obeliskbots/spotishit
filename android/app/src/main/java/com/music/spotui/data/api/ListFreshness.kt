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


package com.music.spotui.data.api

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.PlaybackTransitionGuard

/** When a stored track list is read again, and how often one that is still loading is saved. */
internal object ListFreshness {
    private const val WINDOW_MS = 120_000L
    private const val PLAYLIST_FULL_REFRESH_MS = 30 * 60_000L
    /** The fewest new rows for which a list that is still loading is saved again. */
    private const val CHECKPOINT_ROWS = 400

    /** The length of a catalog id. */
    private const val TRACK_ID_LENGTH = 22

    /** Whether a list that was compared with the library at [updatedAtMs] is shown without asking again. */
    fun isFresh(nowMs: Long, updatedAtMs: Long): Boolean =
        updatedAtMs > 0L && nowMs - updatedAtMs in 0..WINDOW_MS

    /**
     * Whether a held list was written before rows carried their durations, so it is read again
     * in full. Most rows of such a list have none. A few rows without a duration, which the
     * catalog itself sends for some tracks and which a new read would not fill, do not count;
     * otherwise every visit to a list holding one would read the whole list again.
     *
     * A list from before local files were understood counts as well: such a row has the length
     * of its file in place of a track id.
     */
    fun outdatedRows(rows: List<SongsModel>): Boolean {
        var tracks = 0
        var missing = 0
        for (row in rows) {
            // A song that was taken down never gets a length.
            if (row.spotifyTrackId.isBlank() || PlaybackTransitionGuard.blank(row)) continue
            if (row.spotifyTrackId.length < TRACK_ID_LENGTH) return true
            tracks++
            if (row.durationMs <= 0) missing++
        }
        return missing > 0 && missing * 2 >= tracks
    }

    /**
     * Whether a list that is still loading is saved again, now that it has [loaded] rows and
     * the stored copy has [saved]. Each save writes the whole list, so the next one waits
     * until the list has grown by half: the rows written stay in proportion to the list,
     * however many pages it has. The first page is always saved.
     */
    fun worthCheckpoint(loaded: Int, saved: Int): Boolean =
        if (saved == 0) loaded > 0 else loaded - saved >= maxOf(saved / 2, CHECKPOINT_ROWS)


    /** Whether the first row and the length of a playlist, read in full at [fullyRefreshedAtMs], still tell that it is unchanged. */
    fun canProbePlaylist(nowMs: Long, fullyRefreshedAtMs: Long): Boolean =
        fullyRefreshedAtMs > 0L && nowMs - fullyRefreshedAtMs in 0 until PLAYLIST_FULL_REFRESH_MS
}
