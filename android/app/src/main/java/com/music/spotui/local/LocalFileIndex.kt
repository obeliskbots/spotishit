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

import com.metrolist.spotify.SpotifyLocalFile
import com.music.spotui.stream.DownloadRecognitionRules
import java.util.Locale
import kotlin.math.abs

/**
 * Finds the file on this phone that a playlist means by a local file. The two are often copies made
 * on different devices, so the title decides which files are compared, and the artist, album and
 * length decide whether one of them is the same recording.
 */
class LocalFileIndex(songs: List<LocalSong>) {
    private val byTitle = HashMap<String, MutableList<LocalSong>>(songs.size * 2)

    init {
        for (song in songs) {
            // A file without a title tag is known by its name, on the phone as on the computer.
            val name = song.filePath.substringAfterLast('/').substringBeforeLast('.')
            for (title in setOf(titleKey(song.title), titleKey(name))) {
                if (title.isNotEmpty()) byTitle.getOrPut(title) { ArrayList(1) }.add(song)
            }
        }
    }

    /** The best copy of [wanted] on this phone, or null when none of the files is the same recording. */
    fun find(wanted: SpotifyLocalFile): LocalSong? =
        byTitle[titleKey(wanted.title)].orEmpty()
            .mapNotNull { song -> compare(wanted, song) }
            .minWithOrNull(compareBy({ !it.sameArtist }, { !it.sameAlbum }, { it.apartMs }))
            ?.song

    private class Candidate(val song: LocalSong, val sameArtist: Boolean, val sameAlbum: Boolean, val apartMs: Long)

    private fun compare(wanted: SpotifyLocalFile, song: LocalSong): Candidate? {
        val artistKnown = wanted.artist.isNotEmpty() && song.artist != LocalSong.UNKNOWN_ARTIST
        val sameArtist = artistKnown && DownloadRecognitionRules.samePrimaryArtist(wanted.artist, song.artist)
        val sameAlbum = wanted.album.isNotEmpty() && plain(wanted.album) == plain(song.album)
        val apart = if (wanted.durationMs > 0 && song.durationMs > 0) abs(wanted.durationMs - song.durationMs) else UNKNOWN_MS
        val same = when {
            sameArtist -> apart <= SAME_SONG_MS || apart == UNKNOWN_MS
            artistKnown -> sameAlbum && apart <= SAME_LENGTH_MS
            else -> apart <= SAME_LENGTH_MS
        }
        return if (same) Candidate(song, sameArtist, sameAlbum, apart) else null
    }

    private companion object {
        /** How far the lengths of two copies of one recording lie apart; addresses hold whole seconds. */
        const val SAME_LENGTH_MS = 3_000L

        /** The same with an equal title and artist, which leave little room for another recording. */
        const val SAME_SONG_MS = 10_000L

        const val UNKNOWN_MS = Long.MAX_VALUE

        fun plain(text: String): String = DownloadRecognitionRules.normalizePlain(text)

        /** Titles made of signs only have no plain form and are compared as they are. */
        fun titleKey(title: String): String =
            DownloadRecognitionRules.normalizeTitle(title).ifEmpty { title.trim().lowercase(Locale.ROOT) }
    }
}
