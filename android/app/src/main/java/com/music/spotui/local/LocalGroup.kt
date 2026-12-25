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

/** Names a folder in the address of its page. */
val LocalFolder.key: String get() = path.ifBlank { name }

/**
 * What a page of the phone's own music shows: one album, artist or folder with its songs, and in
 * [albums] the albums of the artist (for an album, the artist's other albums).
 */
data class LocalGroup(
    val kind: Kind,
    val title: String,
    /** The artist of an album; empty for the other kinds. */
    val artist: String,
    val artUri: Uri?,
    val songs: List<LocalSong>,
    val albums: List<LocalAlbum>,
) {
    enum class Kind(val label: String) { ALBUM("Album"), ARTIST("Artist"), FOLDER("Folder") }

    companion object {
        /** Names an album in the address of its page. Two albums with one name are told apart by their [id]. */
        fun albumKey(id: Long, name: String): String = "$id:$name"

        /** The group of [kind] that [key] names in [library], or null when the phone holds none (any more). */
        fun find(library: LocalLibrarySnapshot, kind: Kind, key: String): LocalGroup? = when (kind) {
            Kind.ALBUM -> library.albums.firstOrNull { albumKey(it.id, it.name) == key }?.let { album ->
                LocalGroup(
                    kind, album.name, album.artist, album.artUri, album.songs,
                    albumsOf(library, album.artist).filter { albumKey(it.id, it.name) != key },
                )
            }
            Kind.ARTIST -> library.artists.firstOrNull { it.name == key }?.let { artist ->
                LocalGroup(kind, artist.name, "", artist.artUri, artist.songs, albumsOf(library, artist.name))
            }
            Kind.FOLDER -> library.folders.firstOrNull { it.key == key }?.let { folder ->
                LocalGroup(kind, folder.name, "", folder.songs.firstNotNullOfOrNull { it.albumArtUri }, folder.songs, emptyList())
            }
        }

        /** The albums that hold a song of [artist]; none for files that name no artist, which have nothing in common. */
        private fun albumsOf(library: LocalLibrarySnapshot, artist: String): List<LocalAlbum> =
            if (artist == LocalSong.UNKNOWN_ARTIST) emptyList()
            else library.albums.filter { album -> album.songs.any { it.artist == artist } }
    }
}
