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

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Podcast show + episode models from Spotify's REST Web API
 * (`/search?type=show,episode`, `/shows/{id}/episodes`). REST is used instead of
 * GQL here because the catalog endpoints return clean, stable, documented JSON
 * and work with the same web bearer token as track/artist reads.
 */
@Serializable
data class SpotifyShow(
    val id: String = "",
    val name: String = "",
    val publisher: String = "",
    val description: String = "",
    val images: List<SpotifyImage> = emptyList(),
    @SerialName("total_episodes") val totalEpisodes: Int = 0,
    val uri: String? = null,
)

@Serializable
data class SpotifyEpisode(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val images: List<SpotifyImage> = emptyList(),
    @SerialName("duration_ms") val durationMs: Int = 0,
    @SerialName("release_date") val releaseDate: String = "",
    val uri: String? = null,
    // Present on /shows/{id}/episodes items via a nested show; often null on search.
    val show: SpotifyShow? = null,
)

@Serializable
data class SpotifyPodcastSearchResult(
    val shows: SpotifyPaging<SpotifyShow>? = null,
    val episodes: SpotifyPaging<SpotifyEpisode>? = null,
)

/**
 * A podcast show as the web player's catalog queries describe it (`queryShowMetadataV2`, library
 * rows). [saved] is true when the show is in the listener's library. Audiobooks use the same
 * query: [audiobook] is true for them, with their [authors] and [narrators] when the answer
 * names them.
 */
@Serializable
data class SpotifyShowDetails(
    val id: String = "",
    val name: String = "",
    val publisher: String = "",
    val description: String = "",
    val images: List<SpotifyImage> = emptyList(),
    val saved: Boolean = false,
    val rating: Double? = null,
    val topics: List<String> = emptyList(),
    val uri: String = "",
    val audiobook: Boolean = false,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
)

/**
 * One podcast episode from the catalog queries (`queryPodcastEpisodes`, `getEpisodeOrChapter`).
 * [playedPositionMs] and [played] are the listening state the service stores for the account.
 */
@Serializable
data class SpotifyEpisodeDetails(
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val durationMs: Long = 0,
    /** ISO 8601 release date, for example "2026-12-01T05:00:00Z", or "" when unknown. */
    val releaseDate: String = "",
    val images: List<SpotifyImage> = emptyList(),
    val showId: String = "",
    val showName: String = "",
    val showImages: List<SpotifyImage> = emptyList(),
    val playedPositionMs: Long = 0,
    val played: Boolean = false,
    val explicit: Boolean = false,
    val playable: Boolean = true,
    val uri: String = "",
)

/** One page of a show's episodes, newest first, with the offset of the next page or null. */
@Serializable
data class SpotifyEpisodePage(
    val items: List<SpotifyEpisodeDetails> = emptyList(),
    val total: Int = 0,
    val nextOffset: Int? = null,
)

/**
 * Where an episode's audio can be fetched. [url] is the publisher's own unencrypted file, present
 * when the service reports that one may be used ([passthrough] is not "NONE"). [format] is the
 * service's format name for its own copy, for example "MP4_128".
 *
 * [copyUrls] are the addresses of the service's own copy of the episode, a Widevine-protected
 * MP4 file identified by [fileId]. That copy has the length the catalog lists for the episode,
 * which is also the timing of its transcript and chapters; the publisher's file can be longer
 * when the publisher's host adds advertisements to it on request.
 */
@Serializable
data class SpotifyEpisodeAudio(
    val url: String? = null,
    val passthrough: String = "NONE",
    val format: String = "",
    val copyUrls: List<String> = emptyList(),
    val fileId: String = "",
)
