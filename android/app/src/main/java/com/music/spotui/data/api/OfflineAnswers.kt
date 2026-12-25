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
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.getDownloadedSongs
import com.music.spotui.stream.PlaybackOfflineNetwork
import java.text.Normalizer
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Answers catalog requests from the saved snapshots while the device has no usable internet
 * connection, so Home, Library and saved lists stay usable.
 */
internal class OfflineAnswers(private val context: Context) {
    /**
     * The saved answer to the request [name], or null when the device is online. [read] gets the
     * key of the signed-in account and returns what is saved for it.
     */
    fun <T : Any> saved(name: String, read: (accountKey: String) -> T?): Flow<Response<T>>? = whenOffline(name) {
        val request = AccountRequest(context)
        // Saved account data is shown only while the account it was read for is still current.
        read(request.key)?.takeIf { request.isCurrent() }
    }

    /** Like [saved], for a playlist; the lists of downloaded and cached songs are always local, so they give null. */
    fun <T : Any> savedPlaylist(name: String, playlistId: String, read: (accountKey: String) -> T?): Flow<Response<T>>? =
        if (playlistId == HomeCache.DOWNLOADS_ID || playlistId == HomeCache.CACHED_ID) null else saved(name, read)

    /** The downloads that match [query], or null when the device is online. */
    fun search(query: String): Flow<Response<List<SongsModel>>>? =
        whenOffline("searchTracks") { searchDownloaded(getDownloadedSongs(context), query) }

    private fun <T : Any> whenOffline(name: String, read: () -> T?): Flow<Response<T>>? {
        PlaybackOfflineNetwork.install(context)
        if (!PlaybackOfflineNetwork.offline()) return null
        return flow { emit(answer(name, read)) }.flowOn(Dispatchers.IO)
    }

    private fun <T : Any> answer(name: String, read: () -> T?): Response<T> = try {
        val data = read()
        if (data == null) Response.Error("Not saved offline yet. Connect once to load this page.")
        else Response.Success(data)
    } catch (t: Throwable) {
        Log.e("Api", "offline snapshot for $name failed", t)
        Response.Error("Saved library couldn't be opened. Your downloads are still available.")
    }

    /** Saved songs whose title, artist or album contain every word of [query], ignoring accents and case. */
    private fun searchDownloaded(songs: List<SongsModel>, query: String): List<SongsModel> {
        val accents = Regex("\\p{M}+")
        fun normalize(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFD).replace(accents, "").trim().lowercase(Locale.ROOT)
        val words = normalize(query).split(Regex("\\s+"))
        return songs.filter { song ->
            val text = normalize("${song.title} ${song.singer} ${song.album}")
            words.all { text.contains(it) }
        }
    }
}
