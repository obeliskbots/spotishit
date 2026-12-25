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

package com.music.spotui.local

import android.content.Context
import com.metrolist.spotify.SpotifyLocalFile
import com.music.spotui.data.entity.SongsModel

/**
 * The local files that Spotify playlists list. Such a row plays the listener's own copy on this
 * phone. Without a copy, the sources that search by title and artist are asked for the song.
 */
object PlaylistFiles {
    @Volatile
    private var latest: Pair<List<LocalSong>, LocalFileIndex>? = null

    /**
     * The row for the local file with the address [uri], or null for any other address. The catalog
     * has no picture of it: [cover] is the one of the copy on this phone.
     */
    fun songOf(uri: String, cover: String = ""): SongsModel? {
        val file = SpotifyLocalFile.of(uri) ?: return null
        return SongsModel(
            id = "local:$uri".hashCode() and Int.MAX_VALUE,
            title = file.title.take(128),
            album = file.album,
            singer = file.artist,
            coverUri = cover,
            url = uri,
            durationMs = file.durationMs,
            spotifyPlayable = false,
        )
    }

    /** The copy on this phone of the local file [uri]; null when there is none, or for any other address. */
    fun find(context: Context, uri: String?): LocalSong? {
        val wanted = SpotifyLocalFile.of(uri) ?: return null
        return index(context).find(wanted)
    }

    /** The address the player opens for the local file [uri], or null without a copy on this phone. */
    @JvmStatic
    fun address(context: Context, uri: String?): String? = find(context, uri)?.contentUri?.toString()

    /** The ids of those [songs] that are local files with a copy on this phone. */
    fun onPhone(context: Context, songs: List<SongsModel>): Set<Int> =
        songs.filter { find(context, it.url) != null }.mapTo(HashSet()) { it.id }

    /**
     * Whether only the listener's own copy can play [uri]: a file of the phone's music library, or
     * a playlist's local file without an artist, for which a search would accept any song of that
     * title.
     */
    fun needsOwnCopy(uri: String?): Boolean =
        uri?.startsWith("content://") == true || SpotifyLocalFile.of(uri)?.artist?.isEmpty() == true

    private fun index(context: Context): LocalFileIndex {
        val songs = LocalLibraryStore.songs(context)
        latest?.let { (known, index) -> if (known === songs) return index }
        return LocalFileIndex(songs).also { latest = songs to it }
    }
}
