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

package com.music.spotui.preview

import androidx.navigation.NavController
import com.metrolist.spotify.SpotifyWatchFeed
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.dj.ReelSeed
import com.music.spotui.stream.Lang

/**
 * Hands a list's songs to the Previews feed opened from a playlist or album page. That feed shows
 * the songs in their order, one preview clip per screen, under the list's name, instead of
 * the discovery feed. The feed of a tag and that of songs like another one open the same way,
 * without songs of their own. A list of songs is too large for a navigation argument, so the request is
 * held here until the feed's view model takes it.
 */
object PlaylistPreviews {
    /** Navigation route of the feed opened for one playlist. */
    const val ROUTE = "previews/playlist"

    /** The most songs one playlist feed shows. */
    const val MAX_SONGS = 500

    /**
     * The songs a playlist feed shows, from [startAt], with the playlist's name for its top bar. A feed of
     * songs [like] another one finds its songs itself.
     */
    data class Request(val title: String, val songs: List<SongsModel>, val startAt: Int = 0, val source: Source? = null, val like: ReelSeed? = null)

    /**
     * Where the details of a feed's songs come from: the feed [kind] of [id] in the preview
     * service. [ordered] is true when the songs shown are in that feed's own order, so its
     * answers, which hold many songs each, are asked for as the listener moves on.
     */
    data class Source(val kind: String, val id: String, val ordered: Boolean = true)

    @Volatile
    private var pending: Request? = null

    /** Opens the playlist feed for [request]. */
    fun open(navController: NavController, request: Request) {
        pending = request
        navController.navigate(ROUTE) { launchSingleTop = true }
    }

    /**
     * Opens the feed of the tag [id] named [title]. From a tag's feed ([replace]) it takes that
     * feed's place, so Back always leads to the feed the first tag was chosen in.
     */
    fun openTag(navController: NavController, id: String, title: String, replace: Boolean) {
        pending = Request(title, emptyList(), source = Source(SpotifyWatchFeed.TAG, id))
        navController.navigate(ROUTE) { if (replace) popUpTo(ROUTE) { inclusive = true } }
    }

    /** Opens the feed of songs like the catalog song [trackId], which goes on as long as the listener swipes. */
    fun openLike(navController: NavController, trackId: String, title: String, artist: String) {
        pending = Request(Lang.format("More like {}", title), emptyList(), like = ReelSeed(trackId, title, artist))
        navController.navigate(ROUTE)
    }

    /** The request waiting for the feed that is opening, or null when there is none. */
    fun peek(): Request? = pending

    /** Lets go of [request] once a feed has taken it, so its song list is not kept. */
    fun taken(request: Request) {
        if (pending === request) pending = null
    }
}
