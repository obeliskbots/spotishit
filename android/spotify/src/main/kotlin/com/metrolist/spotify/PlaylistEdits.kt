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

import com.metrolist.spotify.Spotify.PlaylistItemRef
import com.metrolist.spotify.Spotify.SpotifyException
import com.metrolist.spotify.SpotifyRequests.SPCLIENT
import com.metrolist.spotify.SpotifyRequests.accountToken
import com.metrolist.spotify.SpotifyRequests.answer
import com.metrolist.spotify.SpotifyRequests.checked
import com.metrolist.spotify.SpotifyRequests.client
import com.metrolist.spotify.SpotifyRequests.graphqlPost
import com.metrolist.spotify.SpotifyRequests.log
import com.metrolist.spotify.SpotifyRequests.postJson
import com.metrolist.spotify.SpotifyRequests.succeeded
import com.metrolist.spotify.SpotifyRequests.textField
import com.metrolist.spotify.models.SpotifyPlaylist
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType

/** Creates playlists and changes their rows, their details and their picture. */
internal object PlaylistEdits {
    private const val ADD_TIMEOUT_MS = 20_000L

    suspend fun addTracks(playlistId: String, trackUris: List<String>) {
        val variables = buildJsonObject {
            put("playlistUri", "spotify:playlist:$playlistId")
            putJsonArray("playlistItemUris") { trackUris.forEach { add(it) } }
            put("newPosition", position(beforeUid = null))
        }
        log("D", "addTracksToPlaylist: sending mutation for $playlistId with ${trackUris.size} tracks, vars=$variables")
        withTimeout(ADD_TIMEOUT_MS) { graphqlPost("addToPlaylist", variables) }
        log("D", "addTracksToPlaylist: added ${trackUris.size} tracks to $playlistId")
    }

    suspend fun removeTracks(playlistId: String, items: List<PlaylistItemRef>) {
        val variables = buildJsonObject {
            put("playlistUri", "spotify:playlist:$playlistId")
            putJsonArray("uids") { items.forEach { item -> add(item.uid) } }
        }
        graphqlPost("removeFromPlaylist", variables)
        log("D", "removeTracksFromPlaylist: removed ${items.size} items from $playlistId")
    }

    suspend fun moveItems(playlistId: String, uids: List<String>, beforeUid: String?) {
        val variables = buildJsonObject {
            put("playlistUri", "spotify:playlist:$playlistId")
            putJsonArray("uids") { uids.forEach { add(it) } }
            put("newPosition", position(beforeUid))
        }
        graphqlPost("moveItemsInPlaylist", variables)
        log("D", "moveItemsInPlaylist: moved ${uids.size} items (before=$beforeUid) in $playlistId")
    }

    /** The place before the row [beforeUid], or the end of the playlist when it is null. */
    private fun position(beforeUid: String?): JsonObject = buildJsonObject {
        put("moveType", if (beforeUid != null) "BEFORE_UID" else "BOTTOM_OF_PLAYLIST")
        put("fromUid", beforeUid)
    }

    suspend fun editDetails(playlistId: String, newName: String?, newDescription: String?) {
        if (newName == null && newDescription == null) return
        // The playlist service's attribute change is tried first, as the web player uses it;
        // the catalog mutation remains as a fallback.
        val direct = answer {
            postListAttributes(
                playlistId = playlistId,
                token = accountToken(),
                category = "playlist-details",
                values = playlistDetailValues(newName, newDescription),
                noValue = playlistDetailNoValue(newDescription),
            )
        }
        if (direct.isSuccess) {
            log("D", "editPlaylistAttributes: updated $playlistId through the playlist service")
            return
        }
        log("W", "editPlaylistAttributes: playlist service refused (${direct.exceptionOrNull()?.message}), trying the catalog mutation")
        val variables = buildJsonObject {
            put("playlistUri", "spotify:playlist:$playlistId")
            if (newName != null) put("newName", newName)
            if (newDescription != null) put("newDescription", newDescription)
        }
        graphqlPost("editPlaylistAttributes", variables)
        log("D", "editPlaylistAttributes: updated $playlistId (name=$newName)")
    }

    /**
     * The attribute values for a name or description change. A blank description is not sent as
     * a value; it is cleared through [playlistDetailNoValue] instead.
     */
    internal fun playlistDetailValues(name: String?, description: String?): JsonObject = buildJsonObject {
        if (name != null) put("name", name)
        if (!description.isNullOrEmpty()) put("description", description)
        putJsonArray("formatAttributes") {}
        putJsonArray("pictureSize") {}
    }

    /** The attributes to clear: the description (kind 2) when it is set to an empty text. */
    internal fun playlistDetailNoValue(description: String?): List<Int> =
        if (description != null && description.isEmpty()) listOf(2) else emptyList()

    /** The operation (kind 6) that sets the attributes [values] of a playlist and clears [noValue]. */
    private fun attributeChange(values: JsonObject, noValue: List<Int>): JsonObject = buildJsonObject {
        put("kind", 6)
        putJsonObject("updateListAttributes") {
            putJsonObject("newAttributes") {
                put("values", values)
                putJsonArray("noValue") { noValue.forEach { add(it) } }
            }
        }
    }

    /** Applies one attribute change to [playlistId] through the playlist service's changes endpoint. */
    private suspend fun postListAttributes(
        playlistId: String,
        token: String,
        category: String,
        values: JsonObject,
        noValue: List<Int>,
    ) {
        val changes = SpotifyFolders.changes(listOf(attributeChange(values, noValue)))
        val changed = postJson(SPCLIENT + "playlist/v2/playlist/$playlistId/changes", token, changes)
        checked(changed, category, playlistId, "playlist attribute change")
    }

    suspend fun setCover(playlistId: String, jpeg: ByteArray) {
        val token = accountToken()
        val uploaded = client.post("https://image-upload.spotify.com/v4/playlist") {
            header("Authorization", "Bearer $token")
            setBody(jpeg, "image/jpeg".toMediaType())
        }
        checked(uploaded, "playlist-image-upload", playlistId, "image upload")
        val uploadToken = textField(uploaded.bodyAsText(), "uploadToken")
            ?: throw SpotifyException(500, "image upload returned no token")

        val registered = postJson(
            SPCLIENT + "playlist/v2/playlist/$playlistId/register-image",
            token,
            buildJsonObject { put("uploadToken", uploadToken) },
        )
        checked(registered, "playlist-image-register", playlistId, "image register")
        val picture = textField(registered.bodyAsText(), "picture")
            ?: throw SpotifyException(500, "image register returned no picture")

        postListAttributes(
            playlistId = playlistId,
            token = token,
            category = "playlist-image-set",
            values = buildJsonObject {
                put("picture", picture)
                putJsonArray("formatAttributes") {}
                putJsonArray("pictureSize") {}
            },
            noValue = emptyList(),
        )
        log("D", "setPlaylistCover: updated $playlistId (${jpeg.size} bytes)")
    }

    suspend fun create(token: String, name: String): SpotifyPlaylist {
        val userId = Spotify.currentUserId()
        val createBody = buildJsonObject {
            putJsonArray("ops") { add(attributeChange(playlistDetailValues(name, description = null), noValue = emptyList())) }
        }
        val created = postJson(SPCLIENT + "playlist/v2/playlist", token, createBody)
        Spotify.hooks.recordNetworkRequest("playlist-create", name, created.status.value)
        val createdText = created.bodyAsText()
        if (!created.succeeded) {
            throw SpotifyException(created.status.value, "playlist create HTTP ${created.status.value}: ${createdText.take(160)}")
        }
        val uri = textField(createdText, "uri")
            ?: Regex("spotify:playlist:[A-Za-z0-9]{22}").find(createdText)?.value
            ?: throw SpotifyException(500, "playlist create returned no uri")
        val id = uri.substringAfterLast(":")

        val placed = RootlistRequests.send(userId, token, SpotifyFolders.changes(listOf(placeFirst(uri))))
        Spotify.hooks.recordNetworkRequest("playlist-rootlist", id, placed.status.value)
        if (!placed.succeeded) {
            // The playlist exists but is not in the library yet; report it so the caller does not
            // create a second one, and log the refusal for diagnosis.
            log("W", "createPlaylist($name) rootlist add HTTP ${placed.status.value}: ${placed.bodyAsText().take(160)}")
        }
        log("D", "createPlaylist($name) OK via playlist service — $id")
        return SpotifyPlaylist(id = id, name = name, uri = uri, public = false)
    }

    /** The operation that puts the new playlist [uri] at the top of the library, as the web player sends it. */
    private fun placeFirst(uri: String): JsonObject = buildJsonObject {
        put("kind", 2)
        putJsonObject("add") {
            putJsonArray("items") {
                add(
                    buildJsonObject {
                        put("uri", uri)
                        putJsonObject("attributes") {
                            put("timestamp", System.currentTimeMillis().toString())
                            putJsonArray("formatAttributes") {}
                            putJsonArray("availableSignals") {}
                        }
                    },
                )
            }
            put("addFirst", true)
        }
    }
}
