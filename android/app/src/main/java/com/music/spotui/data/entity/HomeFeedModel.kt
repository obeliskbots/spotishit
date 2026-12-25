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

package com.music.spotui.data.entity

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Personalized home feed from the connected account: a greeting plus an ordered list of
 * titled sections, each holding albums, artists or playlists.
 */
@Serializable
data class HomeFeedModel(
    val greeting: String = "",
    val sections: List<HomeSection> = emptyList(),
)

/** One titled row of the home feed. */
@Serializable
data class HomeSection(
    val title: String,
    val items: List<HomeItem>,
)

/**
 * One card in a [HomeSection]. Each subclass carries a serial name ("album", "artist",
 * "playlist" or "liked") that identifies it in polymorphic JSON.
 */
@Serializable
sealed class HomeItem {
    abstract val name: String
    abstract val imageUrl: String

    /** An album card. [artists] is the credited artist line and [id] the catalog id, both empty when unknown. */
    @Serializable
    @SerialName("album")
    data class Album(
        override val name: String,
        override val imageUrl: String,
        val subtitle: String,
        val artists: String = "",
        val id: String = "",
    ) : HomeItem()

    /** An artist card. [id] is the Spotify artist id, empty when unknown. */
    @Serializable
    @SerialName("artist")
    data class Artist(
        override val name: String,
        override val imageUrl: String,
        val id: String = "",
    ) : HomeItem()

    /** A playlist card. [id] is the Spotify playlist id, empty when unknown. */
    @Serializable
    @SerialName("playlist")
    data class Playlist(
        override val name: String,
        override val imageUrl: String,
        val subtitle: String,
        val id: String = "",
    ) : HomeItem()

    /** The listener's own Liked Songs. It has no picture address: each screen draws its heart cover. */
    @Serializable
    @SerialName("liked")
    data object LikedSongs : HomeItem() {
        override val name: String get() = "Liked Songs"
        override val imageUrl: String get() = ""
    }
}
