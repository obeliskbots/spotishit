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

package com.music.spotui.additions

import android.content.Context
import com.music.spotui.data.api.HomeCache
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.hasAccountToken
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SpotifyPlaybackContext
import com.music.spotui.play.LikeBus
import com.music.spotui.ui.widget.SpotishitWidgets
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Liked songs that are not in the Spotify catalog. They are kept on this phone among the
 * [Additions], under a list id of their own, and stand between the songs of Spotify by the time
 * they were liked.
 */
internal object LikedAdditions {
    /** The list id of Liked Songs among the additions. */
    const val LIST = "liked-songs"

    private fun held(context: Context): List<Addition> {
        Additions.load(context)
        return Additions.of(LIST)
    }

    /** Whether the song with the local id [songId] is liked and not in the Spotify catalog. */
    fun holds(context: Context, songId: String): Boolean = held(context).any { it.song.id.toString() == songId }

    /**
     * Likes or unlikes the song [songId], which has no Spotify id; [song] describes it. Returns false
     * for one that cannot be kept, such as a file of the phone that was not liked from its list.
     */
    fun set(context: Context, songId: String, song: SongsModel?, liked: Boolean): Boolean {
        val held = held(context).filter { it.song.id.toString() == songId || it.key == song?.additionKey }
        when {
            !liked -> if (held.isEmpty()) return false else Additions.remove(context, LIST, held.mapTo(HashSet()) { it.key })
            song == null || song.spotifyTrackId.isNotBlank() || EngineSongs.engineOf(song.url) == null -> return false
            held.isEmpty() -> Additions.add(context, LIST, listOf(Addition(song.copy(addedAt = System.currentTimeMillis()))))
        }
        LikeBus.changed(context, songId, liked)
        SpotishitWidgets.likeChanged(context.applicationContext, songId)
        return true
    }

    /**
     * [rows], the newest first, with [additions] at the places of their dates. Until the list is
     * [whole], those older than its last row are left out.
     */
    fun join(rows: List<SongsModel>, additions: List<Addition>, whole: Boolean): List<SongsModel> {
        if (additions.isEmpty()) return rows
        val listed = rows.mapTo(HashSet(rows.size * 2)) { it.additionKey }
        val waiting = ArrayDeque(additions.filter { it.key !in listed }.map { it.song }.sortedByDescending { it.addedAt ?: 0L })
        if (waiting.isEmpty()) return rows
        val joined = ArrayList<SongsModel>(rows.size + waiting.size)
        for (row in rows) {
            val at = row.addedAt
            while (at != null && waiting.isNotEmpty() && (waiting.first().addedAt ?: 0L) >= at) joined += waiting.removeFirst()
            joined += row
        }
        if (whole) joined += waiting
        return joined
    }

    /** The complete list [rows] with the songs kept here. Blocking at the first call. */
    fun join(context: Context, rows: List<SongsModel>): List<SongsModel> = join(rows, held(context), whole = true)

    /** Liked Songs as [rows] report them, joined with the songs kept here. Without an account there are only those. */
    fun joined(context: Context, rows: Flow<Response<List<SongsModel>>>): Flow<Response<List<SongsModel>>> = flow {
        val app = context.applicationContext
        Additions.load(app)
        var last: List<SongsModel>? = null
        var whole = false
        rows.collect { response ->
            when {
                response is Response.Success -> {
                    last = response.data
                    whole = HomeCache.isComplete(HomeCache.LIKED_LIST, response.data)
                    emit(Response.Success(join(response.data, held(app), whole)))
                }
                response is Response.Error && last == null && held(app).isNotEmpty() && !hasAccountToken(app) ->
                    emit(Response.Success(join(emptyList(), held(app), whole = true)))
                else -> emit(response)
            }
        }
        val listed = last ?: return@flow
        if (!whole && held(app).isNotEmpty()) emit(Response.Success(join(listed, held(app), whole = true)))
    }

    /** True when [songs], started from the list [context], hold a liked song that Spotify does not know. */
    fun touches(context: SpotifyPlaybackContext, songs: List<SongsModel>): Boolean {
        if (context != SpotifyPlaybackContext.likedSongs()) return false
        val keys = Additions.of(LIST).ifEmpty { return false }.mapTo(HashSet()) { it.key }
        return songs.any { it.additionKey in keys }
    }
}
