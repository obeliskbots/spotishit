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
import com.music.spotui.data.entity.SongsModel

/**
 * Hands a playlist's songs to the Previews feed opened from the playlist page. That feed shows
 * the songs in their order, one preview clip per screen, under the playlist's name, instead of
 * the discovery feed. A list of songs is too large for a navigation argument, so the request is
 * held here until the feed's view model takes it.
 */
object PlaylistPreviews {
    /** Navigation route of the feed opened for one playlist. */
    const val ROUTE = "previews/playlist"

    /** The most songs one playlist feed shows. */
    const val MAX_SONGS = 500

    /** The songs a playlist feed shows, from [startAt], with the playlist's name for its top bar. */
    data class Request(val title: String, val songs: List<SongsModel>, val startAt: Int = 0)

    @Volatile
    private var pending: Request? = null

    /** Opens the playlist feed for [request]. */
    fun open(navController: NavController, request: Request) {
        pending = request
        navController.navigate(ROUTE) { launchSingleTop = true }
    }

    /** The request waiting for the feed that is opening, or null when there is none. */
    fun peek(): Request? = pending

    /** Lets go of [request] once a feed has taken it, so its song list is not kept. */
    fun taken(request: Request) {
        if (pending === request) pending = null
    }
}
