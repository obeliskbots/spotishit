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

import com.metrolist.spotify.Spotify.PlaylistAccess
import com.metrolist.spotify.Spotify.PlaylistAdder
import com.metrolist.spotify.Spotify.SpotifyException
import com.metrolist.spotify.SpotifyRequests.SPCLIENT
import com.metrolist.spotify.SpotifyRequests.getJson
import com.metrolist.spotify.SpotifyRequests.invalidAnswer
import com.metrolist.spotify.SpotifyRequests.log
import com.metrolist.spotify.SpotifyRequests.queryData
import com.metrolist.spotify.SpotifyRequests.readObject
import com.metrolist.spotify.SpotifyRequests.resolveToken
import com.metrolist.spotify.SpotifyRequests.succeeded
import com.metrolist.spotify.SpotifyRequests.totalOf
import com.metrolist.spotify.models.SpotifyPaging
import com.metrolist.spotify.models.SpotifyPlaylist
import com.metrolist.spotify.models.SpotifyPlaylistOwner
import com.metrolist.spotify.models.SpotifyPlaylistTrack
import com.metrolist.spotify.models.SpotifyPlaylistTracksRef
import com.metrolist.spotify.models.SpotifySimpleAlbum
import com.metrolist.spotify.models.SpotifySimpleArtist
import com.metrolist.spotify.models.SpotifyTrack
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Base64

/** Reads playlists (GQL: fetchPlaylist): their description, their rows and what the user may do with them. */
internal object PlaylistCatalog {
    /** How many rows a playlist's description is asked with. */
    private const val HEADER_ROWS = 25

    /** How many rows are read at a time to see who added them. */
    private const val ADDERS_PAGE = 100

    suspend fun playlist(playlistId: String): SpotifyPlaylist {
        val signedIn = resolveToken(allowPublicToken = false) != null
        val playlist = fetch(playlistId, 0, HEADER_ROWS, watchFeed = true, allowPublicToken = true)
            ?: throw invalidAnswer("fetchPlaylist")
        val ownerData = playlist.obj("ownerV2")?.obj("data")
        val ownerUri = ownerData?.str("uri") ?: ""
        return SpotifyPlaylist(
            id = playlistId,
            name = playlist.str("name") ?: "",
            description = playlist.str("description"),
            images = parseGqlPlaylistImages(playlist.obj("images")),
            owner = SpotifyPlaylistOwner(
                id = ownerUri.substringAfterLast(":"),
                displayName = ownerData?.str("name"),
                uri = ownerUri.ifEmpty { null },
                image = ownerAvatar(ownerData),
            ),
            tracks = SpotifyPlaylistTracksRef(total = playlist.obj("content")?.int("totalCount") ?: 0),
            collaborative = (playlist.obj("members")?.arr("items")?.size ?: 0) > 1,
            firstRows = headerRows(playlist),
            access = if (signedIn && playlist.obj("currentUserCapabilities") != null) parsePlaylistAccess(playlist) else null,
        )
    }

    suspend fun tracks(playlistId: String, limit: Int, offset: Int): SpotifyPaging<SpotifyPlaylistTrack> {
        val playlist = fetch(playlistId, offset, limit, allowPublicToken = true)
        val content = playlist?.obj("content") ?: throw SpotifyException(500, "No content in fetchPlaylist response")
        val tracks = withAddresses(playlistId, offset, rowsIn(content))

        val revisionId = playlist.str("revisionId")
        val reported = tracks.count { it.track?.isPlayable != null }
        val blocked = tracks.count { it.track?.isPlayable == false }
        val withDuration = tracks.count { (it.track?.durationMs ?: 0) > 0 }
        log("D", "playlistTracks: ${tracks.size} rows at offset $offset, $reported with a playability value, $blocked reported unplayable, $withDuration with a duration")

        return SpotifyPaging(items = tracks, total = totalOf(content, offset, "fetchPlaylist"), limit = limit, offset = offset, revisionId = revisionId)
    }

    suspend fun access(playlistId: String): PlaylistAccess =
        parsePlaylistAccess(fetch(playlistId, 0, 1) ?: throw invalidAnswer("fetchPlaylist"))

    suspend fun adders(playlistId: String, maxItems: Int): List<PlaylistAdder> {
        val out = ArrayList<PlaylistAdder>()
        var offset = 0
        while (offset < maxItems) {
            val content = contentPage(playlistId, offset, ADDERS_PAGE)
            val items = content.arr("items") ?: break
            out += parsePlaylistAdders(items)
            offset += items.size
            if (items.isEmpty() || offset >= (content.int("totalCount") ?: 0)) break
        }
        log("D", "playlistAdders: ${out.size} items with a user in $playlistId")
        return out
    }

    /** The playlist with [limit] of its rows from [offset], or null when the answer holds none. */
    private suspend fun fetch(
        playlistId: String,
        offset: Int,
        limit: Int,
        watchFeed: Boolean = false,
        allowPublicToken: Boolean = false,
    ): JsonObject? {
        val variables = buildJsonObject {
            put("uri", "spotify:playlist:$playlistId")
            put("offset", offset)
            put("limit", limit)
            put("enableWatchFeedEntrypoint", watchFeed)
        }
        return queryData("fetchPlaylist", variables, allowPublicToken)?.obj("playlistV2")
    }

    private suspend fun contentPage(playlistId: String, offset: Int, limit: Int, allowPublicToken: Boolean = false): JsonObject =
        fetch(playlistId, offset, limit, allowPublicToken = allowPublicToken)?.obj("content")
            ?: throw SpotifyException(500, "No content in fetchPlaylist response")

    /**
     * The profile picture of a playlist owner from the owner object of a playlist answer: the
     * smallest source at least 64 pixels wide, else the first one, or null when there is none.
     */
    private fun ownerAvatar(ownerData: JsonObject?): String? {
        val sources = parseGqlImages(ownerData?.obj("avatar")?.arr("sources")).filter { it.url.isNotBlank() }
        val fitting = sources.filter { (it.width ?: 0) >= 64 }.minByOrNull { it.width ?: Int.MAX_VALUE }
        return (fitting ?: sources.firstOrNull())?.url
    }

    /**
     * The rows a `playlistV2` answer holds. There are none when one of them has no address: those
     * are looked up by [tracks], and a list with gaps is not worth showing before that.
     */
    internal fun headerRows(playlist: JsonObject): List<SpotifyPlaylistTrack> =
        rowsIn(playlist.obj("content"))
            .takeIf { rows -> rows.none { it.track?.uri == null } }
            .orEmpty()

    /** The rows of a page. An entry that cannot be read is a row without a track, like one that is no longer available. */
    private fun rowsIn(content: JsonObject?): List<SpotifyPlaylistTrack> =
        content?.arr("items").orEmpty().map { parseGqlPlaylistRow(it as? JsonObject ?: JsonObject(emptyMap())) }

    /**
     * One row of a playlist. A row whose content is no longer available has no track; it is kept,
     * because the next page is asked for by the number of rows read.
     */
    internal fun parseGqlPlaylistRow(row: JsonObject): SpotifyPlaylistTrack {
        val wrapper = row.obj("itemV2")
        val data = wrapper?.obj("data")
        val uri = wrapper?.str("_uri") ?: wrapper?.str("uri")
        return SpotifyPlaylistTrack(
            track = data?.let { parseGqlEpisodeRow(it, uri) ?: parseGqlTrack(it, uriOverride = uri) },
            uid = row.str("uid") ?: wrapper?.str("uid"),
            addedAt = row.obj("addedAt")?.str("isoString"),
        )
    }

    /**
     * [rows] of [playlistId], read from [offset], with an address for each. The catalog answers a
     * song or an episode that was taken down with neither a name nor an address; the playlist
     * itself still says which one it was. Rows stay as they are when that cannot be read.
     */
    private suspend fun withAddresses(playlistId: String, offset: Int, rows: List<SpotifyPlaylistTrack>): List<SpotifyPlaylistTrack> {
        if (rows.none { it.track?.uri == null }) return rows
        val token = resolveToken(allowPublicToken = true) ?: return rows
        val addresses = try {
            val response = getJson(SPCLIENT + "playlist/v2/playlist/$playlistId?from=$offset&length=${rows.size}", token)
            Spotify.hooks.recordNetworkRequest("playlist-items", playlistId, response.status.value)
            if (!response.succeeded) return rows
            playlistAddresses(readObject(response.bodyAsText()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("W", "playlist-items($playlistId): ${e.message}")
            return rows
        }
        return rows.map { row ->
            val address = addresses[row.uid]?.takeIf { row.track?.uri == null } ?: return@map row
            row.copy(track = parseGqlTrack(JsonObject(emptyMap()), uriOverride = address))
        }
    }

    /** The address of each item in a playlist's own list [answer], by the item id the rows carry. */
    internal fun playlistAddresses(answer: JsonObject): Map<String, String> =
        answer.obj("contents")?.objects("items").orEmpty().mapNotNull { item ->
            val itemId = item.obj("attributes")?.str("itemId") ?: return@mapNotNull null
            val uid = Base64.getDecoder().decode(itemId).joinToString("") { "%02x".format(it) }
            item.str("uri")?.let { uid to it }
        }.toMap()

    /**
     * A podcast episode listed in a playlist, with its show in place of the artist and the album
     * and its own picture, or null when [data] is a song.
     */
    private fun parseGqlEpisodeRow(data: JsonObject, wrapperUri: String?): SpotifyTrack? {
        val uri = data.str("uri") ?: wrapperUri ?: return null
        val episode = parseGqlEpisode(JsonObject(data + ("uri" to JsonPrimitive(uri)))) ?: return null
        return SpotifyTrack(
            id = episode.id,
            name = episode.name,
            artists = listOf(SpotifySimpleArtist(name = episode.showName)),
            album = SpotifySimpleAlbum(name = episode.showName, images = episode.images.ifEmpty { episode.showImages }),
            durationMs = episode.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            explicit = episode.explicit,
            uri = uri,
            isPlayable = data.obj("playability")?.bool("playable"),
        )
    }

    /** Reads [PlaylistAccess] from a `playlistV2` object. Missing capabilities count as not allowed. */
    internal fun parsePlaylistAccess(playlist: JsonObject): PlaylistAccess {
        val caps = playlist.obj("currentUserCapabilities")
        val members = playlist.obj("members")
        return PlaylistAccess(
            ownerId = playlist.obj("ownerV2")?.obj("data")?.str("uri").orEmpty().substringAfterLast(":"),
            canEditItems = caps?.bool("canEditItems") == true,
            canEditMetadata = caps?.bool("canEditMetadata") == true,
            canAdministratePermissions = caps?.bool("canAdministratePermissions") == true,
            memberCount = members?.int("totalCount") ?: members?.arr("items")?.size ?: 0,
            basePermission = playlist.str("basePermission")?.takeIf { it.isNotBlank() },
        )
    }

    /**
     * Reads the adding user of each playlist item in [items] (the `items` array of a
     * fetchPlaylist content page). The smallest avatar picture is kept, since it is shown small.
     */
    internal fun parsePlaylistAdders(items: JsonArray): List<PlaylistAdder> =
        items.filterIsInstance<JsonObject>().mapNotNull { item ->
            val user = item.obj("addedBy")?.obj("data") ?: return@mapNotNull null
            if (user.str("__typename") != "User") return@mapNotNull null
            val wrapper = item.obj("itemV2")
            val itemUri = wrapper?.str("_uri") ?: wrapper?.obj("data")?.str("uri") ?: return@mapNotNull null
            val name = user.str("name")?.takeIf { it.isNotBlank() } ?: user.str("username").orEmpty()
            if (name.isBlank()) return@mapNotNull null
            val avatar = user.obj("avatar")?.objects("sources")
                ?.filter { !it.str("url").isNullOrBlank() }
                ?.minByOrNull { it.int("width") ?: 10_000 }
                ?.str("url").orEmpty()
            PlaylistAdder(
                itemUri = itemUri,
                uid = item.str("uid"),
                userUri = user.str("uri").orEmpty(),
                name = name,
                image = avatar,
            )
        }
}
