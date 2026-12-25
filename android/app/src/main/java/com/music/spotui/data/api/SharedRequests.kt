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

import com.metrolist.spotify.NewReleasesResponse
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyHomeFeed
import com.music.spotui.data.entity.AccountModel
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry

/** The requests for account data that callers share, so the same question is not asked twice at a time. */
internal class SharedRequests {
    val library = LibraryRefresh<List<LibraryEntry>>()
    val followedArtists = LibraryRefresh<List<ArtistsModel>>()
    val account = LibraryRefresh<AccountModel>()

    // Home, Albums and Artists are requested both by the start-up warm-up and by the Home
    // screen; callers that ask at the same time share one request.
    val home = SharedFetch<SpotifyHomeFeed>()
    val albums = SharedFetch<NewReleasesResponse>()
    val artists = SharedFetch<Spotify.TopContent>()

    /** Ends every shared request; results that arrive later are not shared. */
    fun invalidate() {
        home.invalidate()
        albums.invalidate()
        artists.invalidate()
        library.invalidate()
        followedArtists.invalidate()
        account.invalidate()
    }
}
