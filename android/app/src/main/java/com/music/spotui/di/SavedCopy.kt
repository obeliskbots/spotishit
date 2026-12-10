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

package com.music.spotui.di

import android.content.Context
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.downloadedPathForQuery
import com.music.spotui.data.preferences.findSpotifyCachedPath
import com.music.spotui.stream.PlaybackOfflineLibrary
import com.music.spotui.stream.Tune

/**
 * Finds the local copy of a queue row that playback plays before the streaming routes: a saved
 * download from the download index, or a Spotify playback cache entry. The lookup is the one
 * [SongPlayer.playSong] uses, so the transition guard and the start path agree on which rows have a
 * copy.
 */
object SavedCopy {
    /** Smallest cache file that counts as a copy, as in [SongPlayer]. */
    private const val MIN_CACHE_BYTES = 64L * 1024L

    /**
     * Returns the path of the saved download of [song], or of its Spotify playback cache entry when
     * the song is not pinned to another source. Returns null when neither exists.
     */
    @JvmStatic
    fun path(context: Context, song: SongsModel): String? {
        val download = PlaybackOfflineLibrary.savedPath(context, song, downloadedPathForQuery(context, song.url))
        if (!download.isNullOrEmpty()) return download
        if (!Tune.cacheAllowed(context, song)) return null
        return findSpotifyCachedPath(context, song, MIN_CACHE_BYTES)
    }

    /** Returns true when [path] finds a saved download or cache entry for [song]. */
    @JvmStatic
    fun exists(context: Context, song: SongsModel): Boolean = path(context, song) != null
}
