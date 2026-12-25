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

package com.metrolist.spotify.models

/**
 * Personalized Spotify home feed returned by the `home` GQL operation.
 * Mirrors what open.spotify.com shows on its landing page: Daily Mix,
 * Discover Weekly, Release Radar, Jump back in, recently played, etc.
 */
data class SpotifyHomeFeed(
    val greeting: String?,
    val sections: List<SpotifyHomeFeedSection>,
    /** The filter chips the service offers above the feed (for example Music or Podcasts). */
    val chips: List<SpotifyHomeChip> = emptyList(),
)

/**
 * One filter chip of the home feed. [id] is the value the `home` operation takes as its facet
 * to return only that kind of content; [label] is the chip's display text.
 */
data class SpotifyHomeChip(
    val id: String,
    val label: String,
)

data class SpotifyHomeFeedSection(
    val sectionUri: String,
    val title: String?,
    val typename: String,
    val totalCount: Int,
    val items: List<SpotifyHomeFeedItem>,
)

sealed class SpotifyHomeFeedItem {
    abstract val uri: String

    data class Playlist(
        override val uri: String,
        val id: String,
        val name: String,
        val description: String?,
        val format: String?,
        val totalCount: Int,
        val imageUrl: String?,
        val extractedColorHex: String?,
        val ownerName: String?,
    ) : SpotifyHomeFeedItem() {
        /** The line under the playlist's name: what the service says about it, or else who made it. */
        val about: String
            get() = description?.takeIf { it.isNotBlank() }
                ?: ownerName?.takeIf { it.isNotBlank() }?.let { "Playlist • $it" }
                ?: "Playlist"
    }

    data class Album(
        override val uri: String,
        val id: String,
        val name: String,
        val albumType: String?,
        val artists: List<SpotifySimpleArtist>,
        val imageUrl: String?,
    ) : SpotifyHomeFeedItem()

    data class Artist(
        override val uri: String,
        val id: String,
        val name: String,
        val imageUrl: String?,
    ) : SpotifyHomeFeedItem()

    /** The listener's own Liked Songs, which the service names only by their address. */
    data class LikedSongs(override val uri: String) : SpotifyHomeFeedItem()

    /** A podcast show, or an audiobook when [audiobook] is true. */
    data class Show(
        override val uri: String,
        val id: String,
        val name: String,
        val publisher: String,
        val imageUrl: String?,
        val audiobook: Boolean,
    ) : SpotifyHomeFeedItem()

    /** A podcast episode or an audiobook chapter. */
    data class Episode(
        override val uri: String,
        val details: SpotifyEpisodeDetails,
    ) : SpotifyHomeFeedItem()
}
