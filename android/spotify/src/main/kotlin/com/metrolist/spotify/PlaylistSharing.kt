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

import com.metrolist.http.HttpRequestBuilder
import com.metrolist.http.HttpResponse
import com.metrolist.spotify.Spotify.PlaylistPermission
import com.metrolist.spotify.Spotify.SpotifyException
import com.metrolist.spotify.SpotifyRequests.SPCLIENT
import com.metrolist.spotify.SpotifyRequests.accountToken
import com.metrolist.spotify.SpotifyRequests.answer
import com.metrolist.spotify.SpotifyRequests.checked
import com.metrolist.spotify.SpotifyRequests.client
import com.metrolist.spotify.SpotifyRequests.getJson
import com.metrolist.spotify.SpotifyRequests.log
import com.metrolist.spotify.SpotifyRequests.postJson
import com.metrolist.spotify.SpotifyRequests.readObject
import com.metrolist.spotify.SpotifyRequests.succeeded
import com.metrolist.spotify.SpotifyRequests.textField
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.net.URLEncoder

/**
 * Who may open a playlist: its base permission and invitations, from the playlist-permission
 * service, and whether the account's profile lists it.
 */
internal object PlaylistSharing {
    private const val INVITE_LIFETIME_MS = 604_800_000L

    suspend fun basePermission(playlistId: String): String? {
        answer { PlaylistCatalog.access(playlistId) }.getOrNull()?.basePermission?.let { return it }
        val response = getJson(basePermissionUrl(playlistId), accountToken())
        Spotify.hooks.recordNetworkRequest("playlist-permission", playlistId, response.status.value)
        return if (response.succeeded) parseBasePermission(response.bodyAsText()) else null
    }

    suspend fun setPublic(playlistId: String, public: Boolean) {
        val token = accountToken()
        val level = if (public) PlaylistPermission.PUBLIC else PlaylistPermission.PRIVATE
        // Once a base permission has been set, the service accepts a change only with the
        // revision it was read at (it answers 409 otherwise), so the current one is read first.
        var response = sendBasePermission(playlistId, token, level, baseRevision(token, playlistId))
        if (response.status.value == 409) {
            log("W", "setPlaylistPublic($playlistId): 409, reading the revision again")
            response = sendBasePermission(playlistId, token, level, baseRevision(token, playlistId))
        }
        Spotify.hooks.recordNetworkRequest("playlist-visibility", playlistId, response.status.value)
        if (!response.succeeded) {
            throw SpotifyException(response.status.value, "base permission HTTP ${response.status.value}: ${response.bodyAsText().take(160)}")
        }
        log("D", "setPlaylistPublic($playlistId, $public) OK")
        if (!public) {
            answer { removeFromProfile(token, playlistId) }
                .onFailure { log("W", "setPlaylistPublic($playlistId): profile listing kept: ${it.message}") }
        }
    }

    suspend fun inviteLink(playlistId: String): String {
        val body = buildJsonObject {
            putJsonObject("permission") { put("permissionLevel", PlaylistPermission.COLLABORATIVE) }
            put("ttlMs", INVITE_LIFETIME_MS)
        }
        val response = postJson(SPCLIENT + "playlist-permission/v1/playlist/$playlistId/permission-grant", accountToken(), body)
        checked(response, "playlist-invite", playlistId, "permission grant")
        val grant = textField(response.bodyAsText(), "token")
            ?: throw SpotifyException(500, "permission grant returned no token")
        return "https://open.spotify.com/playlist/$playlistId?pt=" + URLEncoder.encode(grant, "UTF-8")
    }

    private fun basePermissionUrl(playlistId: String): String =
        SPCLIENT + "playlist-permission/v1/playlist/$playlistId/permission/base"

    private suspend fun sendBasePermission(playlistId: String, token: String, level: String, revision: String?): HttpResponse {
        val request: HttpRequestBuilder.() -> Unit = {
            header("Authorization", "Bearer $token")
            header("Accept", "application/json")
            setJson(
                buildJsonObject {
                    put("permissionLevel", level)
                    if (!revision.isNullOrBlank()) put("revision", revision)
                }.toString(),
            )
        }
        val url = basePermissionUrl(playlistId)
        val answer = client.put(url, request)
        // The service has taken this change as a POST as well; try it once.
        return if (answer.status.value == 404 || answer.status.value == 405) client.post(url, request) else answer
    }

    /** The revision of [playlistId]'s current base permission, or null when it has none yet. */
    private suspend fun baseRevision(token: String, playlistId: String): String? {
        val response = getJson(basePermissionUrl(playlistId), token)
        Spotify.hooks.recordNetworkRequest("playlist-permission", playlistId, response.status.value)
        return if (response.succeeded) parseBaseRevision(response.bodyAsText()) else null
    }

    /** Reads the revision from a playlist-permission answer. */
    internal fun parseBaseRevision(text: String): String? =
        permissionsIn(text).firstNotNullOfOrNull { it.str("revision")?.takeIf(String::isNotBlank) }

    /** Reads the permission level from a playlist-permission answer. */
    internal fun parseBasePermission(text: String): String? =
        permissionsIn(text).firstNotNullOfOrNull { it.str("permissionLevel")?.takeIf(String::isNotBlank) }

    /**
     * Where a playlist-permission answer can hold a permission: it is a bare one
     * (`{"permissionLevel":…}`) or one wrapped in `permission`, `basePermission` or
     * `resultingPermission`.
     */
    private fun permissionsIn(text: String): List<JsonObject> {
        val root = runCatching { readObject(text) }.getOrNull() ?: return emptyList()
        return listOfNotNull(root, root.obj("permission"), root.obj("basePermission"), root.obj("resultingPermission"))
    }

    /**
     * Clears the "public" item attribute of [playlistId] in the user's rootlist, which is what
     * lists a playlist on the profile. The rootlist is read first so the change names the
     * playlist's current position and the revision it was read at; nothing is sent when the
     * playlist is not listed on the profile.
     */
    private suspend fun removeFromProfile(token: String, playlistId: String) {
        val userId = Spotify.currentUserId()
        val listed = RootlistRequests.read(userId, token, decorate = "revision,attributes")
        checked(listed, "playlist-rootlist-read", playlistId, "rootlist read")
        val entry = profileEntry(listed.bodyAsText(), "spotify:playlist:$playlistId") ?: return
        val changed = RootlistRequests.send(userId, token, profileRemovalChanges(entry))
        checked(changed, "playlist-unpublish", playlistId, "rootlist change")
    }

    /** Where a playlist listed on the profile sits in the rootlist, and the revision it was read at. */
    internal data class ProfileEntry(val revision: String, val index: Int, val uri: String)

    /**
     * Finds [uri] in a rootlist answer and returns its position when its "public" item attribute
     * is set. Null when the playlist is missing, not listed on the profile, or the answer has no
     * revision to base a change on.
     */
    internal fun profileEntry(rootlist: String, uri: String): ProfileEntry? {
        val root = runCatching { readObject(rootlist) }.getOrNull() ?: return null
        val revision = root.str("revision")?.takeIf { it.isNotBlank() } ?: return null
        val contents = root.obj("contents") ?: return null
        val items = contents.arr("items") ?: return null
        val at = items.indexOfFirst { (it as? JsonObject)?.str("uri") == uri }
        if (at < 0) return null
        if ((items[at] as JsonObject).obj("attributes")?.bool("public") != true) return null
        return ProfileEntry(revision, (contents.int("pos") ?: 0) + at, uri)
    }

    /** The rootlist change that clears the "public" item attribute at [entry]'s position. */
    internal fun profileRemovalChanges(entry: ProfileEntry): JsonObject {
        val change = buildJsonObject {
            put("kind", 5)
            putJsonObject("updateItemAttributes") {
                put("index", entry.index)
                putJsonObject("newAttributes") {
                    putJsonObject("values") { put("public", false) }
                    putJsonArray("noValue") {}
                }
            }
        }
        return SpotifyFolders.changes(listOf(change), entry.revision)
    }
}
