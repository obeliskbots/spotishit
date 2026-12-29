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

import com.metrolist.http.HttpResponse
import com.metrolist.spotify.Spotify.SpotifyException
import com.metrolist.spotify.SpotifyRequests.SPCLIENT
import com.metrolist.spotify.SpotifyRequests.accountToken
import com.metrolist.spotify.SpotifyRequests.answer
import com.metrolist.spotify.SpotifyRequests.checked
import com.metrolist.spotify.SpotifyRequests.getJson
import com.metrolist.spotify.SpotifyRequests.log
import com.metrolist.spotify.SpotifyRequests.postJson
import com.metrolist.spotify.SpotifyRequests.succeeded
import kotlinx.serialization.json.JsonObject
import java.net.URLEncoder

/** The account's list of playlists and folders, which the playlist service calls the rootlist. */
internal object RootlistRequests {
    suspend fun rootlist(): Rootlist {
        val token = accountToken()
        val answer = read(Spotify.currentUserId(), token, decorate = "revision,length,attributes,timestamp")
        checked(answer, "rootlist-read", "", "rootlist read")
        return SpotifyFolders.parse(answer.bodyAsText()) ?: throw SpotifyException(500, "rootlist answer without a revision")
    }

    suspend fun change(ops: List<JsonObject>, revision: String? = null) {
        val token = accountToken()
        val answer = send(Spotify.currentUserId(), token, SpotifyFolders.changes(ops, revision))
        Spotify.hooks.recordNetworkRequest("rootlist-change", "", answer.status.value)
        if (!answer.succeeded) {
            log("W", "rootlist change HTTP ${answer.status.value}: ${answer.bodyAsText().take(200)}")
            throw SpotifyException(answer.status.value, "rootlist change HTTP ${answer.status.value}")
        }
    }

    suspend fun addPlaylist(playlistId: String) {
        // A failed read is not an empty list: adding then could put the playlist in twice.
        val listed = listed(playlistId) ?: throw SpotifyException(500, "rootlist read failed")
        if (listed.isNotEmpty()) return
        change(listOf(SpotifyFolders.add("spotify:playlist:$playlistId", System.currentTimeMillis())))
    }

    suspend fun removePlaylist(playlistId: String) {
        val listed = listed(playlistId)
        if (listed != null && listed.isEmpty()) return
        val uris = listed?.distinct() ?: listOf("spotify:playlist:$playlistId")
        change(listOf(SpotifyFolders.remove(uris)))
    }

    /** The addresses under which [playlistId] is in the list; null when the list cannot be read. */
    private suspend fun listed(playlistId: String): List<String>? =
        answer { rootlist() }.getOrNull()?.uris?.filter { it.endsWith(":playlist:$playlistId") }

    /** Asks for the list of [userId] with the parts named by [decorate]. */
    suspend fun read(userId: String, token: String, decorate: String): HttpResponse =
        getJson("${address(userId)}?decorate=$decorate&from=0&length=10000", token)

    /** Sends [changes] to the list of [userId]. */
    suspend fun send(userId: String, token: String, changes: JsonObject): HttpResponse =
        postJson("${address(userId)}/changes", token, changes)

    private fun address(userId: String): String =
        SPCLIENT + "playlist/v2/user/" + URLEncoder.encode(userId, "UTF-8") + "/rootlist"
}
