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

import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.MediaStore
import com.metrolist.spotify.SpotifyLocalFile
import com.music.spotui.local.LocalLibraryStore
import com.music.spotui.local.LocalSong
import com.music.spotui.local.key
import com.music.spotui.playlistedit.AddCandidate
import com.music.spotui.ui.screens.songCount
import java.util.Locale

/**
 * The music on this phone as an engine for adding songs to a playlist: the playlists other apps
 * saved on the phone, its folders and the songs that came last.
 *
 * A song is named as Spotify names a local file, by its artist, album, title and length. The same
 * playlist on another phone therefore plays the copy there, and asks the sources without one.
 */
internal object PhoneMusic {
    /** The id of this engine. */
    const val ID = "phone"

    /** Its name, which is translated. */
    const val NAME = "This phone"

    private const val PLAYLIST = "playlist:"
    private const val FOLDER = "folder:"

    fun engine(context: Context) = SongEngine(ID, NAME, { shelf(context, it) }) { search(context, it) }

    /** The songs on this phone; asking for them fails until the listener allows it, so that it is done again afterwards. */
    private fun songs(context: Context): List<LocalSong> {
        check(LocalLibraryStore.hasAudioPermission(context)) { "the music files may not be read" }
        return LocalLibraryStore.songs(context)
    }

    private fun search(context: Context, text: String): List<AddCandidate> {
        val words = text.lowercase(Locale.ROOT).split(' ').filter { it.isNotBlank() }
        return candidates(
            songs(context).filter { song ->
                val about = "${song.title} ${song.artist} ${song.album}".lowercase(Locale.ROOT)
                words.all { it in about }
            },
        )
    }

    private fun shelf(context: Context, listId: String): EngineShelf {
        val songs = songs(context)
        val library = LocalLibraryStore.snapshot.value
        return when {
            listId.startsWith(PLAYLIST) -> EngineShelf(songs = candidates(songsOf(context, listId.removePrefix(PLAYLIST).toLong(), songs)))
            listId.startsWith(FOLDER) ->
                EngineShelf(songs = candidates(library.folders.firstOrNull { it.key == listId.removePrefix(FOLDER) }?.songs.orEmpty()))
            else -> EngineShelf(
                lists = playlists(context, songs) + library.folders.map { list(FOLDER + it.key, it.name, it.songs) },
                songs = candidates(library.recentlyAdded),
                songsTitle = "Recently added",
            )
        }
    }

    private fun list(id: String, name: String, songs: List<LocalSong>) =
        EngineList(id, name, songCount(songs.size), cover = songs.firstNotNullOfOrNull { it.albumArtUri }?.toString().orEmpty())

    // Android 12 marks the shared playlists as outdated, but still lists those that apps save.
    @Suppress("DEPRECATION")
    private fun playlists(context: Context, songs: List<LocalSong>): List<EngineList> {
        val columns = arrayOf(MediaStore.Audio.Playlists._ID, MediaStore.Audio.Playlists.NAME)
        return read(context, MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI, columns, MediaStore.Audio.Playlists.NAME) { row ->
            row.getLong(0) to row.getString(1).orEmpty()
        }.map { (id, name) -> list("$PLAYLIST$id", name, songsOf(context, id, songs)) }
    }

    @Suppress("DEPRECATION")
    private fun songsOf(context: Context, playlist: Long, songs: List<LocalSong>): List<LocalSong> {
        val members = ContentUris.withAppendedId(MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI, playlist)
            .buildUpon().appendPath(MediaStore.Audio.Playlists.Members.CONTENT_DIRECTORY).build()
        val byId = songs.associateBy { it.id }
        val columns = arrayOf(MediaStore.Audio.Playlists.Members.AUDIO_ID)
        return read(context, members, columns, MediaStore.Audio.Playlists.Members.PLAY_ORDER) { it.getLong(0) }.mapNotNull { byId[it] }
    }

    private fun <T> read(context: Context, address: Uri, columns: Array<String>, order: String, row: (Cursor) -> T): List<T> =
        runCatching {
            context.contentResolver.query(address, columns, null, null, order)?.use { cursor ->
                buildList { while (cursor.moveToNext()) add(row(cursor)) }
            }
        }.getOrNull().orEmpty()

    /** [songs] as they are added; two files of one recording have one address and are offered once. */
    private fun candidates(songs: List<LocalSong>): List<AddCandidate> = songs.map(::candidate).distinctBy { it.id }

    internal fun candidate(song: LocalSong): AddCandidate {
        val artist = song.artist.takeUnless { it == LocalSong.UNKNOWN_ARTIST }.orEmpty()
        val album = song.album.takeUnless { it == LocalSong.UNKNOWN_ALBUM }.orEmpty()
        val length = song.durationMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val address = SpotifyLocalFile(artist, album, song.title, length).address
        return AddCandidate(address, song.title, artist, song.albumArtUri?.toString().orEmpty(), length, false, album, address)
    }
}
