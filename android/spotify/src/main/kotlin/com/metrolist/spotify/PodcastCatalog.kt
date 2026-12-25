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

package com.metrolist.spotify

import com.metrolist.http.HttpStatusCode
import com.metrolist.spotify.Spotify.SpotifyException
import com.metrolist.spotify.SpotifyRequests.SPCLIENT
import com.metrolist.spotify.SpotifyRequests.accountToken
import com.metrolist.spotify.SpotifyRequests.client
import com.metrolist.spotify.SpotifyRequests.graphqlPost
import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.SpotifyRequests.nullWhenMissing
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.SpotifyRequests.readObject
import com.metrolist.spotify.SpotifyRequests.spclientJson
import com.metrolist.spotify.SpotifyRequests.succeeded
import com.metrolist.spotify.models.SpotifyEpisodeAudio
import com.metrolist.spotify.models.SpotifyEpisodeDetails
import com.metrolist.spotify.models.SpotifyEpisodePage
import com.metrolist.spotify.models.SpotifyShowDetails
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder

/**
 * Podcast shows, their episodes and the comments on them. The show page, its episode list and
 * single episodes use the same catalog queries as the web player. The listening state (position,
 * finished) comes with each episode.
 *
 * What Now Playing needs of an episode (transcript, chapters, comments) is returned as the
 * service's JSON, which the application turns into its own models. The field names follow the web
 * player's Now Playing view for episodes.
 */
internal object PodcastCatalog {
    suspend fun showDetails(showId: String): SpotifyShowDetails {
        val variables = buildJsonObject {
            put("uri", "spotify:show:$showId")
            put("includeContentCapabilityTrait", true)
            put("includeEpisodeContentRatingsV2", true)
        }
        val show = queryData("queryShowMetadataV2", variables, allowPublicToken = true)?.obj("podcastUnionV2")
            ?: throw invalidAnswer("queryShowMetadataV2")
        return parseGqlShow(show) ?: throw SpotifyException(404, "Show $showId not found")
    }

    suspend fun episodePage(showId: String, offset: Int, limit: Int): SpotifyEpisodePage {
        val variables = buildJsonObject {
            put("uri", "spotify:show:$showId")
            put("offset", offset)
            put("limit", limit)
            put("includeEpisodeContentRatingsV2", true)
        }
        val episodes = queryData("queryPodcastEpisodes", variables, allowPublicToken = true)
            ?.obj("podcastUnionV2")?.obj("episodesV2")
            ?: throw invalidAnswer("queryPodcastEpisodes")
        val rows = episodes.arr("items").orEmpty()
        val items = rows.mapNotNull { row ->
            (row as? JsonObject)?.obj("entity")?.obj("data")?.let(::parseGqlEpisode)
        }
        val total = episodes.int("totalCount") ?: (offset + rows.size)
        val next = episodes.obj("pagingInfo")?.int("nextOffset")
            ?: (offset + rows.size).takeIf { rows.isNotEmpty() && it < total }
        return SpotifyEpisodePage(items, total, next)
    }

    suspend fun episodeDetails(episodeId: String): SpotifyEpisodeDetails {
        val variables = buildJsonObject {
            put("uri", "spotify:episode:$episodeId")
            put("includeEpisodeContentRatingsV2", true)
        }
        val episode = queryData("getEpisodeOrChapter", variables, allowPublicToken = true)?.obj("episodeUnionV2")
            ?: throw invalidAnswer("getEpisodeOrChapter")
        return parseGqlEpisode(episode)?.copy(htmlDescription = episode.str("htmlDescription")?.trim().orEmpty())
            ?: throw SpotifyException(404, "Episode $episodeId not found")
    }

    suspend fun nowPlaying(episodeId: String): JsonObject {
        val variables = buildJsonObject { put("uri", "spotify:episode:$episodeId") }
        return graphqlPost("queryNpvEpisode", variables, allowPublicToken = true)
    }

    suspend fun transcript(episodeId: String): String? {
        val path = "transcript-read-along/v2/episode/$episodeId?format=json&maxSentenceLength=100&excludeCC=false"
        return nullWhenMissing { spclientJson(path, accountToken(), "transcript", episodeId) }
    }

    suspend fun chapters(episodeId: String): String? {
        val list = "spotify:list:podcast-chapters:" + URLEncoder.encode("spotify:episode:$episodeId", "UTF-8")
        val path = "context-resolve/v1/" + URLEncoder.encode(list, "UTF-8")
        return nullWhenMissing { spclientJson(path, accountToken(), "chapters", episodeId) }
    }

    suspend fun comments(episodeId: String, pageToken: String?): JsonObject {
        val variables = buildJsonObject {
            put("uri", "spotify:episode:$episodeId")
            put("token", pageToken)
        }
        return graphqlPost("getCommentsForEntity", variables)
    }

    suspend fun replies(commentUri: String, pageToken: String?): JsonObject {
        val variables = buildJsonObject {
            put("commentUri", commentUri)
            put("pageToken", pageToken)
        }
        return graphqlPost("getReplies", variables)
    }

    suspend fun addComment(episodeId: String, text: String): Boolean {
        val variables = buildJsonObject {
            put("entityUri", "spotify:episode:$episodeId")
            put("text", text)
        }
        return saysSuccess(queryData("addComment", variables)?.obj("createComment"), "SuccessCreateComment")
    }

    suspend fun addReply(commentUri: String, text: String): Boolean {
        val variables = buildJsonObject {
            put("commentUri", commentUri)
            put("text", text)
        }
        return saysSuccess(queryData("addCommentReply", variables)?.obj("createCommentReply"), "SuccessCreateCommentReply")
    }

    suspend fun setReaction(commentUri: String, reactionUnicode: String?): Boolean {
        if (reactionUnicode == null) {
            val variables = buildJsonObject { put("commentUri", commentUri) }
            val removed = queryData("deleteCommentReaction", variables)?.obj("deleteCommentReaction")
            return removed?.str("__typename") == "SuccessDeleteCommentReaction"
        }
        val variables = buildJsonObject {
            put("commentUri", commentUri)
            put("reactionUnicode", reactionUnicode)
        }
        return saysSuccess(queryData("addCommentReaction", variables)?.obj("putCommentReaction"), "SuccessPutCommentReaction")
    }

    /** Whether [result] is of the kind [successType] and reports success. */
    private fun saysSuccess(result: JsonObject?, successType: String): Boolean =
        result?.str("__typename") == successType && result.bool("success") == true

    suspend fun audio(episodeId: String): SpotifyEpisodeAudio {
        val response = client.get(SPCLIENT + "soundfinder/v1/unauth/episode/$episodeId/com.widevine.alpha") {
            Spotify.accessToken?.let { header("Authorization", "Bearer $it") }
            header("Accept", "application/json")
        }
        Spotify.hooks.recordNetworkRequest("spclient", "soundfinder", response.status.value)
        if (response.status == HttpStatusCode.NotFound) return SpotifyEpisodeAudio()
        if (!response.succeeded) throw SpotifyException(response.status.value, "soundfinder HTTP ${response.status.value}")
        val root = readObject(response.bodyAsText())
        val pass = root.str("passthrough")?.uppercase().orEmpty().ifBlank { "NONE" }
        return SpotifyEpisodeAudio(
            url = root.str("passthroughUrl")?.takeIf { it.startsWith("http") && pass != "NONE" },
            passthrough = pass,
            format = root.str("format").orEmpty(),
            copyUrls = root.arr("url").orEmpty().mapNotNull { element ->
                (element as? JsonPrimitive)?.content?.takeIf { it.startsWith("https://") }
            },
            fileId = root.str("fileId").orEmpty().takeIf { it.matches(Regex("[0-9a-f]{40}")) }.orEmpty(),
        )
    }
}
