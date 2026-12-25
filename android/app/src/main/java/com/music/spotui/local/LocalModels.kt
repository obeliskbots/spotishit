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

import android.net.Uri
import com.music.spotui.data.entity.SongsModel
import kotlin.math.abs

/** Audio track indexed from MediaStore on this device. */
data class LocalSong(
    val id: Long,
    val contentUri: Uri,
    val filePath: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val albumArtUri: Uri?,
    val durationMs: Long,
    val dateAddedSec: Long,
    val folderPath: String,
    val folderName: String,
    /** The disc times 1000 plus the track number, as MediaStore gives it; 0 when the file names none. */
    val track: Int = 0,
) {
    /** Converts this device track into a [SongsModel] backed by its MediaStore content URI. */
    fun toSongsModel(): SongsModel {
        val stableNegativeId = -((abs(id % Int.MAX_VALUE.toLong()).toInt()).coerceAtLeast(1))
        return SongsModel(
            id = stableNegativeId,
            title = title,
            album = album,
            singer = artist,
            coverUri = albumArtUri?.toString().orEmpty(),
            url = contentUri.toString(),
            spotifyTrackId = "",
            explicit = false,
            durationMs = durationMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
            addedAt = if (dateAddedSec > 0L) dateAddedSec * 1000L else null,
            spotifyPlayable = true,
        )
    }

    companion object {
        /** Stands in for the artist of a file that names none. */
        const val UNKNOWN_ARTIST = "Unknown artist"

        /** The same for its album. */
        const val UNKNOWN_ALBUM = "Unknown album"
    }
}

/** Album grouped from [LocalSong] entries. */
data class LocalAlbum(
    val id: Long,
    val name: String,
    val artist: String,
    val artUri: Uri?,
    val songs: List<LocalSong>,
)

/** Artist grouped from [LocalSong] entries. */
data class LocalArtist(
    val name: String,
    val artUri: Uri?,
    val songs: List<LocalSong>,
)

/** Directory grouped from [LocalSong] entries. */
data class LocalFolder(
    val path: String,
    val name: String,
    val songs: List<LocalSong>,
)

/** In-memory snapshot of all indexed local audio on this device. */
data class LocalLibrarySnapshot(
    val hasPermission: Boolean = false,
    val loading: Boolean = false,
    val songs: List<LocalSong> = emptyList(),
    val recentlyAdded: List<LocalSong> = emptyList(),
    val albums: List<LocalAlbum> = emptyList(),
    val artists: List<LocalArtist> = emptyList(),
    val folders: List<LocalFolder> = emptyList(),
) {
    /** Whether the phone's music has been read and there is none. Nothing is said while it is still being read. */
    val nothingFound: Boolean get() = hasPermission && !loading && songs.isEmpty()
}
