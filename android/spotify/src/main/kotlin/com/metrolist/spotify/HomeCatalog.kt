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

import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.SpotifyRequests.log
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.models.SpotifyHomeChip
import com.metrolist.spotify.models.SpotifyHomeFeed
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyHomeFeedSection
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The personalized home feed (GQL: home): Daily Mix, Discover Weekly, Release Radar, "Jump back
 * in", "More like <artist>", daylist and others. Its shape matches the open.spotify.com landing
 * page, with one request for about 21 sections.
 */
internal object HomeCatalog {
    suspend fun home(sectionItemsLimit: Int, timeZone: String, facet: String): SpotifyHomeFeed {
        log("D", "spotifyHome: GQL home() request — timeZone=$timeZone limit=$sectionItemsLimit facet=$facet")
        val variables = buildJsonObject {
            put("homeEndUserIntegration", "INTEGRATION_WEB_PLAYER")
            put("timeZone", timeZone)
            put("sp_t", "")
            put("facet", facet)
            put("sectionItemsLimit", sectionItemsLimit)
            put("includeEpisodeContentRatingsV2", false)
        }
        val data = queryData("home", variables)
        val home = data?.obj("home")
        if (home == null) {
            log("E", "spotifyHome: GQL response has no data.home — keys=${data?.keys}")
            throw invalidAnswer("home")
        }
        val greeting = home.obj("greeting")?.str("transformedLabel")
        val chips = parseHomeChips(home.objects("homeChips")).distinctBy { it.id }
        log("D", "spotifyHome: GQL home() OK greeting='$greeting' chips=${chips.joinToString { it.label + "=" + it.id }}")
        return SpotifyHomeFeed(greeting = greeting, sections = parseHomeSections(home), chips = chips)
    }

    private fun parseHomeSections(home: JsonObject): List<SpotifyHomeFeedSection> {
        val rows = home.obj("sectionContainer")?.obj("sections")?.arr("items")
        if (rows == null) {
            log("W", "spotifyHome: no sectionContainer.sections.items in response")
            return emptyList()
        }
        log("D", "spotifyHome: parsing ${rows.size} raw sections")
        val sections = rows.filterIsInstance<JsonObject>().mapNotNull(::parseHomeSection)
        log("D", "spotifyHome: parsed ${sections.size}/${rows.size} sections successfully")
        return sections
    }

    /**
     * The filter chips of a home response. Each chip names its facet id and its label; nested
     * chips (sub-filters) follow their parent. Unknown shapes are left out.
     */
    private fun parseHomeChips(chips: List<JsonObject>): List<SpotifyHomeChip> =
        chips.flatMap { chip ->
            val id = chip.str("id") ?: chip.str("uri")
            val label = chip.obj("label")?.let(::labelText) ?: chip.str("label") ?: chip.obj("title")?.str("transformedLabel")
            val own = if (id.isNullOrBlank() || label.isNullOrBlank()) emptyList() else listOf(SpotifyHomeChip(id, label))
            own + parseHomeChips(chip.objects("subChips"))
        }

    /** The text of a title or a chip, which is given in one of three fields. */
    private fun labelText(label: JsonObject): String? =
        label.str("transformedLabel") ?: label.str("translatedBaseText") ?: label.str("text")

    internal fun parseHomeSection(sectionObj: JsonObject): SpotifyHomeFeedSection? {
        val sectionData = sectionObj.obj("data") ?: return null
        val typename = sectionData.str("__typename") ?: return null
        val sectionItems = sectionObj.obj("sectionItems")
        val items = sectionItems?.objects("items")?.mapNotNull(::parseHomeItem)
        if (items.isNullOrEmpty()) return null
        return SpotifyHomeFeedSection(
            sectionUri = sectionObj.str("uri") ?: "",
            title = sectionData.obj("title")?.let(::labelText),
            typename = typename,
            totalCount = sectionItems.int("totalCount") ?: 0,
            items = items,
        )
    }

    private fun parseHomeItem(itemObj: JsonObject): SpotifyHomeFeedItem? {
        // Liked Songs comes without a kind or content of its own; only its address tells what it is.
        itemObj.str("uri")?.takeIf(::isLikedSongs)?.let { return SpotifyHomeFeedItem.LikedSongs(it) }
        val content = itemObj.obj("content") ?: return null
        val wrapper = content.str("__typename") ?: return null
        val data = content.obj("data") ?: return null

        return when (wrapper) {
            "PlaylistResponseWrapper" -> parseHomePlaylist(data)
            "AlbumResponseWrapper" -> parseHomeAlbum(data)
            "ArtistResponseWrapper" -> parseHomeArtist(data)
            "PodcastOrAudiobookResponseWrapper", "PodcastResponseWrapper", "AudiobookResponseWrapper" ->
                parseHomeShow(data)
            "EpisodeOrChapterResponseWrapper", "EpisodeResponseWrapper", "ChapterResponseWrapper" ->
                parseGqlEpisode(data)?.let { SpotifyHomeFeedItem.Episode(it.uri, it) }
            else -> null
        }
    }

    /** Whether [uri] is a listener's Liked Songs (`spotify:user:<name>:collection` or `spotify:collection:tracks`). */
    private fun isLikedSongs(uri: String): Boolean =
        uri == "spotify:collection" || uri == "spotify:collection:tracks" ||
            (uri.startsWith("spotify:user:") && uri.endsWith(":collection"))

    private fun parseHomePlaylist(data: JsonObject): SpotifyHomeFeedItem.Playlist? {
        val uri = data.str("uri") ?: return null
        val imageItem = data.obj("images")?.objects("items")?.firstOrNull()
                return SpotifyHomeFeedItem.Playlist(
            uri = uri,
            id = uri.substringAfterLast(":"),
            name = data.str("name") ?: "",
            description = data.str("description")?.let { plainText(it).replace('\n', ' ').trim() },
            format = data.str("format"),
            totalCount = data.obj("content")?.int("totalCount") ?: 0,
            imageUrl = firstPicture(imageItem),
            extractedColorHex = imageItem?.obj("extractedColors")?.obj("colorDark")?.str("hex"),
            ownerName = data.obj("ownerV2")?.obj("data")?.str("name"),
        )
    }

    private fun parseHomeAlbum(data: JsonObject): SpotifyHomeFeedItem.Album? {
        val uri = data.str("uri") ?: return null
        return SpotifyHomeFeedItem.Album(
            uri = uri,
            id = uri.substringAfterLast(":"),
            name = data.str("name") ?: "",
            albumType = data.str("type")?.lowercase(),
            artists = simpleArtists(data),
            imageUrl = firstPicture(data.obj("coverArt")),
        )
    }

    private fun parseHomeArtist(data: JsonObject): SpotifyHomeFeedItem.Artist? {
        val uri = data.str("uri") ?: return null
        return SpotifyHomeFeedItem.Artist(
            uri = uri,
            id = uri.substringAfterLast(":"),
            name = data.obj("profile")?.str("name") ?: "",
            imageUrl = firstPicture(data.obj("visuals")?.obj("avatarImage")),
        )
    }

    private fun firstPicture(image: JsonObject?): String? =
        image?.objects("sources")?.firstOrNull()?.str("url")
}
