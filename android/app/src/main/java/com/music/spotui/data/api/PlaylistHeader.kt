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

import android.content.Context
import android.util.Log
import androidx.core.text.HtmlCompat
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyPlaylist
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.playlistedit.PlaylistEdit
import com.music.spotui.playlistedit.PlaylistEditLogic
import com.music.spotui.playlistedit.PlaylistRole
import com.music.spotui.update.NetworkNotice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** The name, picture and description of a playlist; see [Api.getPlaylist]. */
internal fun playlistHeader(
    context: Context,
    playlistId: String,
    firstSongs: suspend (List<SongsModel>) -> Unit,
): Flow<Response<AlbumsModel>> = flow {
    val account = AccountRequest(context)
    val cached = account.read({ HomeCache.playlists[playlistId] ?: account.catalog.playlist(account.key, playlistId) }) {
        if (HomeCache.playlists[playlistId] == null) HomeCache.playlists[playlistId] = it
    }
    if (cached != null) PlaylistEdit.rememberStoredRole(playlistId, cached.role, account.generation)
    emitHeld(cached)
    if (playlistId.isBlank()) {
        emit(Response.Error("missing playlist id"))
        return@flow
    }
    val lastUpdated = account.catalog.playlistUpdatedAtMs(account.key, playlistId)
    if (cached != null && ListFreshness.isFresh(System.currentTimeMillis(), lastUpdated)) return@flow
    if (cached != null && NetworkNotice.isPoorOrOffline(context)) return@flow
    if (!hasCatalogToken(context)) {
        if (cached == null) emit(Response.Error("Spotify catalog unavailable"))
        return@flow
    }
    catalogRequest(context) { Spotify.playlist(playlistId) }.fold(
        onSuccess = { playlist ->
            // Shown while the session is unchanged, also without an account (a public
            // playlist opened while signed out); kept only for the signed-in account.
            if (!account.isUnchanged()) return@fold
            val role = playlist.listenersRole()
            if (role != null) PlaylistEdit.rememberRole(playlistId, role, account.generation)
            val model = playlist.toModel(playlistId, cached, role)
            if (account.publish { HomeCache.playlists[playlistId] = model }) {
                account.catalog.savePlaylist(account.key, playlistId, model)
            }
            emit(Response.Success(model))
            val rows = playlist.firstRows.mapNotNull { it.toPlaylistSong(context) }
            if (rows.isNotEmpty()) firstSongs(rows)
        },
        onFailure = {
            Log.e("Api", "getPlaylist failed", it)
            if (cached == null) emit(Response.Error(it.message ?: "error"))
        },
    )
}

/** What the listener may change in this playlist, or null while that cannot be said. */
private fun SpotifyPlaylist.listenersRole(): PlaylistRole? {
    val me = Spotify.knownUserId
    return access?.takeIf { it.canEditMetadata || me != null }
        ?.let { PlaylistEditLogic.role(it.ownerId, me, it.canEditItems, it.canEditMetadata) }
}

/** The header, with what the answer leaves out taken from the [cached] one. */
private fun SpotifyPlaylist.toModel(playlistId: String, cached: AlbumsModel?, role: PlaylistRole?): AlbumsModel = AlbumsModel(
    id = stableId("playlist:$id"),
    artists = owner?.displayName ?: "",
    coverUri = images.firstOrNull { it.url.isNotBlank() }?.url
        ?: cached?.coverUri?.takeIf { it.isNotBlank() }
        ?: HomeCache.playlistCover(playlistId),
    name = name,
    time = withoutHtml(description),
    type = "playlist",
    trackCount = tracks?.total ?: cached?.trackCount ?: 0,
    collaborative = collaborative,
    descriptionHtml = description.orEmpty(),
    ownerImageUri = owner?.image?.takeIf { it.isNotBlank() } ?: cached?.ownerImageUri.orEmpty(),
    role = role?.name.orEmpty(),
)

private fun withoutHtml(text: String?): String =
    if (text.isNullOrBlank()) "" else HtmlCompat.fromHtml(text, HtmlCompat.FROM_HTML_MODE_LEGACY).toString().trim()
